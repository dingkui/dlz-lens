package com.dlz.lens.client.capture;

import com.dlz.lens.client.config.CaptureConfig;
import com.dlz.lens.protocol.model.*;
import com.dlz.lens.protocol.plugin.CaptureRecord;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.ServiceLoader;

/**
 * 来源锚点解析器（Caller V2）：把已有调用方、调用栈、MyBatis 位置、框架归属等证据
 * 统一转换为带角色、来源、置信度的 {@link SourceAnchorSet}。
 *
 * <p>解析顺序与证据来源：</p>
 * <ol>
 *   <li>保留记录中已有的锚点（如插件直接写入的）；</li>
 *   <li>由 {@code CallerInfo} 生成 {@code BUSINESS_ORIGIN} 锚点：命中一方业务包置信度 0.95，
 *       仅因“第一个非框架帧”选中时 0.65；</li>
 *   <li>由调用栈生成最多 3 个 {@code DIRECT_CALLER} 锚点：最近帧优先，一方帧置信度递减
 *       （0.90、0.82、0.74），非一方帧固定 0.35；</li>
 *   <li>由 {@code MapperLocation} 生成 {@code FRAMEWORK_OWNER}（Mapper 方法）、
 *       {@code DEFINITION_SITE}（接口定义）、{@code EXECUTION_SITE}（XML statement 或 Provider 方法）；</li>
 *   <li>由 {@code frameworkOwner} 字段生成 Feign 的 {@code FRAMEWORK_OWNER} 锚点；</li>
 *   <li>依次调用所有 {@link SourceAnchorContributor} 补充证据。</li>
 * </ol>
 *
 * <p>线程安全：contributors 列表通过 synchronized 保护；{@code resolve} 的贡献者遍历与
 * {@code register} 互斥。缺少证据时不构造锚点，对应字段保持未知。</p>
 */
public class SourceAnchorResolver {
    /** 采集配置（用于判断一方业务包） */
    private final CaptureConfig config;
    /** 已加载的来源贡献者（按 order 排序） */
    private final List<SourceAnchorContributor> contributors = new ArrayList<>();

    /**
     * 构造解析器：通过 ServiceLoader 自动发现并加载贡献者，然后按 order 排序。
     *
     * @param config 采集配置
     */
    public SourceAnchorResolver(CaptureConfig config) {
        this.config = config;
        for (SourceAnchorContributor contributor : ServiceLoader.load(SourceAnchorContributor.class)) {
            contributors.add(contributor);
        }
        contributors.sort(Comparator.comparingInt(SourceAnchorContributor::order));
    }

    /**
     * 注册一个来源贡献者（线程安全），注册后重新按 order 排序。
     *
     * @param contributor 贡献者，null 忽略
     */
    public synchronized void register(SourceAnchorContributor contributor) {
        if (contributor == null) return;
        contributors.add(contributor);
        contributors.sort(Comparator.comparingInt(SourceAnchorContributor::order));
    }

    /**
     * 解析一条记录的全部来源锚点。
     *
     * @param record 采集记录（读取 caller、callStack、mapperLocation、frameworkOwner 等）
     * @return 去重后的来源锚点集合
     */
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

    /** 由出站 HTTP 的框架归属字段生成 Feign FRAMEWORK_OWNER 锚点（置信度 0.98） */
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

    /**
     * 由 MyBatis 位置生成来源锚点：
     * Mapper 方法（FRAMEWORK_OWNER，0.98/0.4）、接口定义（DEFINITION_SITE，0.95/0.7）、
     * XML statement（EXECUTION_SITE，行号>1 时 0.98 否则 0.7）、Provider 方法（EXECUTION_SITE，0.95）。
     * 缺失的字段不生成对应锚点。
     */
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

    /** 由 CallerInfo 构造 BUSINESS_ORIGIN 锚点，补齐文件路径与仓内相对路径 */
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

    /**
     * 判断类名是否属于一方业务代码：排除动态代理类名；若配置了包含包，则必须匹配其一；
     * 否则不在排除包内即视为一方。
     */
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

    /**
     * 从绝对路径截取仓库相对路径：保留 {@code src/main/java/...} 或 {@code src/main/resources/...} 部分，
     * 无法识别时返回 null。
     */
    static String repoRelative(String path) {
        if (path == null) return null;
        String normalized = path.replace('\\', '/');
        int java = normalized.indexOf("/src/main/java/");
        if (java >= 0) return normalized.substring(java + 1);
        int resources = normalized.indexOf("/src/main/resources/");
        if (resources >= 0) return normalized.substring(resources + 1);
        return null;
    }

    /** 取路径最后一段作为文件名 */
    private String fileName(String path) {
        String normalized = path.replace('\\', '/');
        int slash = normalized.lastIndexOf('/');
        return slash >= 0 ? normalized.substring(slash + 1) : normalized;
    }

    /** 取全限定类名的简单类名，null 返回 "Unknown" */
    private String simpleName(String className) {
        if (className == null) return "Unknown";
        int dot = className.lastIndexOf('.');
        return dot >= 0 ? className.substring(dot + 1) : className;
    }
}