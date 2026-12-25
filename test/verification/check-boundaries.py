"""Run after `mvn -Padmin clean verify`; checks source, production POM edges and actual JARs."""
import re
import struct
import sys
import xml.etree.ElementTree as ET
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
NS = {"m": "http://maven.apache.org/POM/4.0.0"}
RULES = {
    "dlz-lens-protocol": ({"protocol"}, set(), 52),
    "dlz-lens-client": ({"protocol", "client"}, {"dlz-lens-protocol"}, 52),
    "dlz-lens-admin": ({"protocol", "admin"}, {"dlz-lens-protocol"}, 61),
}
for module in (ROOT / "dlz-lens-plugins").glob("*/pom.xml"):
    RULES[str(module.parent.relative_to(ROOT))] = (
        {"protocol", module.parent.name.removeprefix("dlz-lens-")},
        {"dlz-lens-protocol"}, 52)
for module in ("dlz-lens-spring-boot-starter", "dlz-lens-spring-boot3-starter", "dlz-lens-spring-boot4-starter"):
    RULES[module] = ({"protocol", "client", "starter", "mybatis", "jdbc", "http", "redis", "logback"},
                     {"dlz-lens-client", "dlz-lens-jdbc", "dlz-lens-mybatis", "dlz-lens-http", "dlz-lens-redis", "dlz-lens-logback"},
                     52 if "boot3" not in module and "boot4" not in module else 61)
errors = []
checked = []


def check_names(module, allowed, names):
    for name in names:
        for package in re.findall(r"com[./]dlz[./]lens[./]([a-zA-Z0-9_]+)", name):
            if package not in allowed:
                errors.append(f"{module}: forbidden Lens package {package}: {name[:180]}")


for module, (allowed, edges, max_major) in RULES.items():
    directory = ROOT / module
    for source in (directory / "src/main/java").rglob("*.java"):
        text = source.read_text(encoding="utf-8")
        # Check all qualified references, including inline names, but skip comments.
        text = re.sub(r"/\*.*?\*/|//[^\n]*", "", text, flags=re.S)
        check_names(module, allowed, [text])
        if module == "dlz-lens-protocol":
            if re.search(r"\b(?:org\.springframework|javax\.servlet|jakarta\.servlet|java\.sql)\.", text):
                errors.append(f"{source}: framework dependency in contract")
    pom = ET.parse(directory / "pom.xml").getroot()
    for dependency in pom.findall("m:dependencies/m:dependency", NS):
        value = lambda key: dependency.findtext("m:" + key, default="", namespaces=NS)
        if value("scope") == "test" and not module.startswith("dlz-lens-plugins"):
            continue
        artifact = value("artifactId")
        if artifact.startswith("dlz-lens-") and artifact not in edges:
            errors.append(f"{module}: forbidden production dependency {artifact}")
    jars = [jar for jar in (directory / "target").glob("*.jar")
            if not jar.name.endswith(("-sources.jar", "-tests.jar", "-javadoc.jar"))]
    if len(jars) != 1:
        errors.append(f"{module}: expected one built JAR, found {len(jars)}; run mvn -Padmin clean verify")
        continue
    with zipfile.ZipFile(jars[0]) as archive:
        if module in ("dlz-lens-spring-boot-starter", "dlz-lens-spring-boot3-starter", "dlz-lens-spring-boot4-starter"):
            modern = "boot3" in module or "boot4" in module
            registration = ("META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports"
                            if modern else "META-INF/spring.factories")
            configs = archive.read(registration).decode("utf-8")
            for name in ("DataSourceBeanPostProcessor", "MdcWebTraceAutoConfiguration", "MdcWebTraceFilter",
                         "StoryEntryInterceptor", "TraceTaskDecorator", "TraceTaskExecutionAutoConfiguration",
                         "WebTraceFilter"):
                path = f"com/dlz/lens/starter/web/{name}.class"
                if path not in archive.namelist():
                    errors.append(f"{module}: missing {path}")
                elif name == "WebTraceFilter":
                    servlet = b"jakarta/servlet/" if modern else b"javax/servlet/"
                    if servlet not in archive.read(path):
                        errors.append(f"{module}: wrong Servlet namespace")
                if name.endswith("AutoConfiguration") and f"com.dlz.lens.starter.web.{name}" not in configs:
                    errors.append(f"{module}: {name} missing from {registration}")
        for entry in archive.namelist():
            if entry.startswith("BOOT-INF/lib/dlz-lens-"):
                if not entry.startswith("BOOT-INF/lib/dlz-lens-protocol-"):
                    errors.append(f"Admin bundles a client artifact: {entry}")
            if entry.endswith(".class"):
                data = archive.read(entry)
                check_names(module, allowed, [entry])
                # Inspect class constants as well as paths, so indirect runtime references count.
                check_names(module, allowed, [data.decode("latin-1")])
                major = struct.unpack(">H", data[6:8])[0]
                if major > max_major:
                    errors.append(f"{module}: {entry} bytecode {major} exceeds {max_major}")
    checked.append(module)

if errors:
    print("\n".join(dict.fromkeys(errors)), file=sys.stderr)
    sys.exit(1)
print(f"PASS: {len(checked)} module source/POM/JAR boundaries; contract/client/plugin Java 8 bytecode, Admin Java 17.")
