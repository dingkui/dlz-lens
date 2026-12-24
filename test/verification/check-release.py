"""Check tracked public sources and Maven Central scope. Run in a Git checkout."""
import posixpath
import re
import subprocess
import sys
import xml.etree.ElementTree as ET
from pathlib import Path, PurePosixPath
from urllib.parse import unquote, urlsplit

ROOT = Path(__file__).resolve().parents[2]
files = set(subprocess.check_output(
    ["git", "ls-files", "-z"], cwd=ROOT).decode("utf-8").split("\0")) - {""}
errors = []
private = {".internal", ".ai_working", ".workbuddy", "内部文档", "AGENTS.md",
           "node_modules", "target", ".idea", ".openidea", ".env"}
for name in files:
    path = PurePosixPath(name)
    if (private.intersection(path.parts) or name == "deploy/release.py"
            or (path.name.startswith(".env.") and path.name != ".env.example")
            or path.suffix in {".db", ".sqlite", ".log", ".p12", ".key", ".asc"}):
        errors.append(f"Unexpected private or generated file: {name}")
    if path.suffix != ".md":
        continue
    text = (ROOT / name).read_text(encoding="utf-8")
    for href in re.findall(r"\]\(([^)]+)\)", text):
        url = urlsplit(href)
        if url.scheme or url.netloc or not url.path:
            continue
        dest = posixpath.normpath(posixpath.join(str(path.parent), unquote(url.path)))
        if dest not in files and not any(item.startswith(dest + "/") for item in files):
            errors.append(f"{name}: broken link {href}")

pom = ET.parse(ROOT / "pom.xml")
version = pom.findtext("{*}version")
profile = next(p for p in pom.findall("{*}profiles/{*}profile")
               if p.findtext("{*}id") == "central-publish")
excluded = {e.text for e in profile.findall(".//{*}excludeArtifact")}
if "LICENSE" not in files or "Apache License" not in (ROOT / "LICENSE").read_text(encoding="utf-8"):
    errors.append("Missing Apache License")
for name in sorted(files):
    if PurePosixPath(name).name != "pom.xml":
        continue
    module = ET.parse(ROOT / name)
    if (module.findtext("{*}version") or module.findtext("{*}parent/{*}version")) != version:
        errors.append(f"{name}: expected version {version}")
    artifact = module.findtext("{*}artifactId")
    if (artifact in excluded) != name.startswith(("test/", "dlz-lens-admin/")):
        errors.append(f"{name}: check central-publish exclusion for {artifact}")

if errors:
    sys.exit("\n".join(sorted(errors)))
print(f"PASS: {len(files)} public files, local Markdown links and {version} publication scope")
