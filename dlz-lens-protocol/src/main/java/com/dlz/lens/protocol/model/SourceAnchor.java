package com.dlz.lens.protocol.model;

import lombok.Getter;
import lombok.Setter;

import java.io.Serializable;

/**
 * 源码锚点：带显式语义角色（{@link SourceAnchorRole}）和证据来源（{@link SourceAnchorProvenance}）的源码位置。
 *
 * <p>说明：</p>
 * <ul>
 *   <li>{@link #lineNumber} 仅作为导航提示，不参与稳定标识计算；</li>
 *   <li>稳定标识由 {@link #stableKey()} 基于角色、所属类/资源、方法名、描述符生成，
 *       用于去重与跨版本比对。</li>
 * </ul>
 * <p>用法：由各采集适配器构造并填充字段，放入 {@link SourceAnchorSet} 中随事件上报。</p>
 */
public class SourceAnchor implements Serializable {
    private static final long serialVersionUID = 1L;

    /** 在事件中的语义角色，如业务起点、直接调用方等 */
    @Getter @Setter private SourceAnchorRole role;
    /** 证据来源，如堆栈、Mapper 元数据等 */
    @Getter @Setter private SourceAnchorProvenance provenance;
    /** 全限定类名 */
    @Getter @Setter private String className;
    /** 方法名 */
    @Getter @Setter private String methodName;
    /** 方法描述符/完整签名（可用时填充） */
    @Getter @Setter private String descriptor;
    /** 源文件名 */
    @Getter @Setter private String fileName;
    /** 源文件绝对路径 */
    @Getter @Setter private String filePath;
    /** 相对代码仓库根目录的路径（跨环境比对时更稳定） */
    @Getter @Setter private String repoRelativePath;
    /** 源码行号（仅作为导航提示，不参与稳定标识） */
    @Getter @Setter private int lineNumber;
    /** 该锚点的置信度（0~1），用于同角色下择优 */
    @Getter @Setter private double confidence;
    /** 选取该锚点的原因说明（便于调试与解释证据选择逻辑） */
    @Getter @Setter private String selectionReason;

    /**
     * 计算用于去重的稳定键。
     *
     * <p>所属者优先取 className，其次 repoRelativePath，最后 fileName；
     * 最终拼成 {@code role:owner:methodName:descriptor} 的形式。</p>
     */
    public String stableKey() {
        String owner = className != null ? className : repoRelativePath;
        if (owner == null) owner = fileName;
        return value(role) + ":" + value(owner) + ":" + value(methodName) + ":" + value(descriptor);
    }

    /** 空值安全的字符串转换：null 转为空字符串 */
    private String value(Object value) { return value == null ? "" : String.valueOf(value); }

}