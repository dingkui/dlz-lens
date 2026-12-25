package com.dlz.lens.protocol.plugin;

/**
 * 插件状态上报接口：用于向运行时汇报某个采集适配器（adapter）的安装/降级状态。
 *
 * <p>运行时据此决定是否启用对应的采集能力；当适配器安装失败或运行异常时，
 * 通过 {@link #degraded(String)} 上报降级，运行时可将该能力标记为不可用。</p>
 *
 * <p>用法：由 Starter/运行时实现并注入给适配器，适配器在初始化与失败时回调。</p>
 */
public interface PluginStatusReporter {
    /**
     * 上报适配器已成功安装且可用。
     *
     * @param adapter 适配器标识
     */
    void installed(String adapter);

    /**
     * 上报适配器已降级（安装失败或运行时异常，无法继续采集）。
     *
     * @param adapter 适配器标识
     */
    void degraded(String adapter);
}