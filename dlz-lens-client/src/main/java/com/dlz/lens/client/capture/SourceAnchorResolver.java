package com.dlz.lens.client.capture;

import com.dlz.lens.client.config.CaptureConfig;
import com.dlz.lens.protocol.model.*;
import com.dlz.lens.protocol.plugin.*;

import java.util.List;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.ServiceLoader;

/** Converts stack/MyBatis evidence into explicit Caller V2 anchors. */
public class SourceAnchorResolver {
    private final CaptureConfig config;
    private final List<SourceAnchorContributor> contributors = new ArrayList<>();

    public SourceAnchorResolver(CaptureConfig config) {
        this.config = config;
        for (SourceAnchorContributor contributor : ServiceLoader.load(SourceAnchorContributor.class)) {
            contributors.add(contributor);
        }
        contributors.sort(Comparator.comparingInt(SourceAnchorContributor::order));
    }

    public synchronized void register(SourceAnchorContributor contributor) {
        if (contributor == null) return;
        contributors.add(contributor);
        contributors.sort(Comparator.comparingInt(SourceAnchorContributor::order));
    }

    public SourceAnchorSet resolve(CaptureRecord record) {
        SourceAnchorSet result = SourceAnchorSet.empty();
        if (record.getSourceAnchors() != null) {
            for (SourceAnchor anchor : record.getSourceAnchors().getAnchors()) result.add(anchor);
        }
        CallerInfo caller = record.getCaller();
        if (caller != null) {
            result.add(fromCaller(caller, SourceAnchorRole.BUSINESS_ORIGIN,
                    SourceAnchorProvenance.STACK_TRACE, isFirstParty(caller.getClassName()) ? 0.95 : 0.65,
                    isFirstParty(caller.getClassName()) ? "matched first-party package" : "first non-framework stack frame"));
        }
        List<StackFrame> stack = record.getCallStack();
        if (stack != null && !stack.isEmpty()) {
            int candidate = 0;
            for (StackFrame frame : stack) {
                if (candidate >= 3) break;
                if (!isFirstParty(frame.getClassName()) && candidate > 0) continue;
            SourceAnchor direct = new SourceAnchor();
            direct.setRole(SourceAnchorRole.DIRECT_CALLER);
            direct.setProvenance(SourceAnchorProvenance.STACK_TRACE);
            direct.setClassName(frame.getClassName());
            direct.setMethodName(frame.getMethodName());
            direct.setFileName(frame.getFileName());
            direct.setFilePath(frame.getFilePath());
            direct.setRepoRelativePath(repoRelative(frame.getFilePath()));
            direct.setLineNumber(frame.getLineNumber());
                direct.setConfidence(isFirstParty(frame.getClassName()) ? 0.90 - candidate * 0.08 : 0.35);
                direct.setSelectionReason(candidate == 0 ? "nearest captured runtime frame"
                        : "alternative first-party runtime frame #" + (candidate + 1));
            result.add(direct);
                candidate++;
            }
        }
        MapperLocation mapper = record.getMapperLocation();
        if (mapper != null) addMapperAnchors(result, mapper);
        addFrameworkOwner(result, record);
        synchronized (this) {
            for (SourceAnchorContributor contributor : contributors) contributor.contribute(record, result);
        }
        return result;
    }

    private void addFrameworkOwner(SourceAnchorSet result, CaptureRecord record) {
        if (record.getFrameworkOwner() == null) return;
        SourceAnchor owner = new SourceAnchor();
        owner.setRole(SourceAnchorRole.FRAMEWORK_OWNER);
        owner.setProvenance(SourceAnchorProvenance.FEIGN_METADATA);
        owner.setClassName(record.getFrameworkOwner());
        owner.setMethodName(record.getFrameworkMethod());
        owner.setDescriptor(record.getFrameworkRouteTemplate());
        owner.setFileName(simpleName(record.getFrameworkOwner()) + ".java");
        owner.setConfidence(0.98);
        owner.setSelectionReason("Feign MethodMetadata owns this outbound request");
        result.add(owner);
    }

    private void addMapperAnchors(SourceAnchorSet result, MapperLocation mapper) {
        SourceAnchor owner = new SourceAnchor();
        owner.setRole(SourceAnchorRole.FRAMEWORK_OWNER);
        owner.setProvenance(SourceAnchorProvenance.MYBATIS_STATEMENT);
        owner.setClassName(mapper.getMapperInterface());
        owner.setMethodName(mapper.getMapperMethod());
        owner.setDescriptor(mapper.getMapperMethodDescriptor());
        owner.setFileName(mapper.getMapperFileName());
        owner.setLineNumber(mapper.getMapperLineNumber());
        owner.setConfidence(mapper.getMapperInterface() == null ? 0.4 : 0.98);
        owner.setSelectionReason("MappedStatement id owns this SQL");
        result.add(owner);
        if (mapper.getMapperInterface() != null) {
            SourceAnchor definition = new SourceAnchor();
            definition.setRole(SourceAnchorRole.DEFINITION_SITE);
            definition.setProvenance(SourceAnchorProvenance.RESOURCE_INDEX);
            definition.setClassName(mapper.getMapperInterface());
            definition.setMethodName(mapper.getMapperMethod());
            definition.setDescriptor(mapper.getMapperMethodDescriptor());
            definition.setFileName(mapper.getMapperFileName());
            definition.setLineNumber(mapper.getMapperLineNumber());
            definition.setConfidence(mapper.getMapperLineNumber() > 0 ? 0.95 : 0.7);
            definition.setSelectionReason("Mapper interface definition");
            result.add(definition);
        }
        if (mapper.getXmlResource() != null) {
            SourceAnchor execution = new SourceAnchor();
            execution.setRole(SourceAnchorRole.EXECUTION_SITE);
            execution.setProvenance(SourceAnchorProvenance.RESOURCE_INDEX);
            execution.setRepoRelativePath(mapper.getXmlResource());
            execution.setFileName(fileName(mapper.getXmlResource()));
            execution.setMethodName(mapper.getStatementId());
            execution.setLineNumber(mapper.getXmlLineNumber());
            execution.setConfidence(mapper.getXmlLineNumber() > 1 ? 0.98 : 0.7);
            execution.setSelectionReason("MyBatis XML statement definition");
            result.add(execution);
        }
        if (mapper.getProviderClass() != null) {
            SourceAnchor provider = new SourceAnchor();
            provider.setRole(SourceAnchorRole.EXECUTION_SITE);
            provider.setProvenance(SourceAnchorProvenance.MYBATIS_STATEMENT);
            provider.setClassName(mapper.getProviderClass());
            provider.setMethodName(mapper.getProviderMethod());
            provider.setFileName(simpleName(mapper.getProviderClass()) + ".java");
            provider.setConfidence(0.95);
            provider.setSelectionReason("MyBatis Provider method builds this SQL");
            result.add(provider);
        }
    }

    private SourceAnchor fromCaller(CallerInfo caller, SourceAnchorRole role,
                                    SourceAnchorProvenance provenance, double confidence, String reason) {
        SourceAnchor anchor = new SourceAnchor();
        anchor.setRole(role);
        anchor.setProvenance(provenance);
        anchor.setClassName(caller.getClassName());
        anchor.setMethodName(caller.getMethodName());
        anchor.setFileName(caller.getFileName());
        anchor.setFilePath(caller.getFilePath());
        anchor.setRepoRelativePath(repoRelative(caller.getFilePath()));
        anchor.setLineNumber(caller.getLineNumber());
        anchor.setConfidence(confidence);
        anchor.setSelectionReason(reason);
        return anchor;
    }

    private boolean isFirstParty(String className) {
        if (className == null) return false;
        if (className.contains("$$") || className.contains("$Proxy") || className.contains("CGLIB")) return false;
        if (!config.getIncludePackages().isEmpty()) {
            for (String prefix : config.getIncludePackages()) if (className.startsWith(prefix)) return true;
            return false;
        }
        for (String prefix : config.getExcludePackages()) if (className.startsWith(prefix)) return false;
        return true;
    }

    static String repoRelative(String path) {
        if (path == null) return null;
        String normalized = path.replace('\\', '/');
        int java = normalized.indexOf("/src/main/java/");
        if (java >= 0) return normalized.substring(java + 1);
        int resources = normalized.indexOf("/src/main/resources/");
        if (resources >= 0) return normalized.substring(resources + 1);
        return null;
    }

    private String fileName(String path) {
        String normalized = path.replace('\\', '/');
        int slash = normalized.lastIndexOf('/');
        return slash >= 0 ? normalized.substring(slash + 1) : normalized;
    }

    private String simpleName(String className) {
        if (className == null) return "Unknown";
        int dot = className.lastIndexOf('.');
        return dot >= 0 ? className.substring(dot + 1) : className;
    }
}
