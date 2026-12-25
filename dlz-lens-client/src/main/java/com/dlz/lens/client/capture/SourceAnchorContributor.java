package com.dlz.lens.client.capture;

import com.dlz.lens.protocol.model.SourceAnchorSet;
import com.dlz.lens.protocol.plugin.CaptureRecord;

/**
 * 来源证据贡献者扩展点：允许框架插件或扩展模块为事件补充自定义的 {@code SourceAnchor}。
 *
 * <p>由 {@link SourceAnchorResolver} 通过 {@link java.util.ServiceLoader} 自动发现并加载，
 * 也可在运行时通过 {@code register} 手动注册。多个贡献者按 {@link #order()} 升序执行。</p>
 *
 * <p>实现约束：只能向 anchors 添加证据，不得修改已有锚点；失败应自行降级，避免影响其他贡献者。</p>
 */
public interface SourceAnchorContributor {
    /**
     * 为指定采集记录补充来源锚点。
     *
     * @param record  当前采集记录（已包含基础字段）
     * @param anchors 当前已解析的来源锚点集合（可追加）
     */
    void contribute(CaptureRecord record, SourceAnchorSet anchors);

    /** 执行顺序（越小越先执行），默认 0 */
    default int order() { return 0; }
}