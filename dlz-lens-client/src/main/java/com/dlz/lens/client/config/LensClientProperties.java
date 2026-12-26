package com.dlz.lens.client.config;

import lombok.Getter;
import lombok.Setter;

/**
 * Lens 客户端规范化配置属性（可由 Spring Boot 绑定到 {@code dlz.lens.*}）。
 *
 * <p>与 {@link CaptureConfig} 的区别：本类同时包含传输层配置（serverUrl、token、批量/刷新间隔、
 * 超时、spool、心跳）以及采集配置；提供受性能模式影响的默认值推导方法。
 * 采集与 Admin 运行在不同应用中。</p>
 *
 * <p>关键约定：</p>
 * <ul>
 *   <li>{@code transportBatchSize / transportFlushIntervalMs / transportQueueCapacity} 未显式设置时，
 *       按 {@code performanceEnabled} 取不同默认值（500/5000ms/5000 或 200/1000ms/20000）；</li>
 *   <li>{@code instanceId} 默认取系统属性 {@code dlz.lens.instance-id}，否则 "local"；setter 会 trim 并兜底；</li>
 *   <li>{@code getServerEndpoint()} 为 null/空白时返回 null，否则通过 {@link AdminEndpoint#resolve} 规范化；</li>
 *   <li>采集隐私默认值：captureParameters=true、captureBoundSql=false、maskSqlLiterals=false。</li>
 * </ul>
 */
public class LensClientProperties {
    /** 性能模式开关（影响默认批量/刷新/队列值及 spool 行为） */
    @Getter @Setter private boolean performanceEnabled = false;
    /** 是否启用精简调用栈过滤 */
    @Getter @Setter private boolean stackFilterEnabled = false;
    /** 性能模式下发缓冲区最大字节数 */
    @Getter @Setter private int bufferMaxBytes = 52428800;
    /** spool 最大文件数 */
    @Getter @Setter private int spoolMaxFiles = 20;
    /** 每个 spool 文件最多记录数 */
    @Getter @Setter private int spoolRecordsPerFile = 1000;
    /** 心跳间隔（毫秒） */
    @Getter @Setter private int heartbeatIntervalMs = 15000;
    /** 文件重放间隔（毫秒） */
    @Getter @Setter private int fileReplayIntervalMs = 10000;
    /** 是否启用采集运行时 */
    @Getter @Setter private boolean enabled = false;
    /** 应用名称 */
    @Getter @Setter private String appName = "default";
    /** 实例 ID（默认取系统属性或 local） */
    @Getter private String instanceId = System.getProperty("dlz.lens.instance-id", "local");
    /** 构建版本覆盖值 */
    @Getter @Setter private String buildVersion = null;
    /** Admin Console 基础地址 */
    @Getter @Setter private String serverUrl;
    /** 上报 Bearer Token */
    @Getter @Setter private String token;
    /** 传输批量大小（null 表示按性能模式取默认） */
    private Integer transportBatchSize;
    /** 传输刷新间隔毫秒（null 表示按性能模式取默认） */
    private Long transportFlushIntervalMs;
    /** 传输队列容量（null 表示按性能模式取默认） */
    private Integer transportQueueCapacity;
    /** 传输连接超时（毫秒） */
    @Getter @Setter private long transportConnectTimeoutMs = 1000;
    /** 传输请求超时（毫秒） */
    @Getter @Setter private long transportRequestTimeoutMs = 3000;
    /** 是否启用磁盘 spool 缓冲 */
    @Getter @Setter private boolean spoolEnabled = false;
    /** spool 目录路径 */
    @Getter @Setter private String spoolPath = ".dlz-lens/spool";
    /** spool 总字节上限（默认 1 GiB） */
    @Getter @Setter private long spoolMaxBytes = 1073741824L;
    /** 节点侧事件队列容量 */
    @Getter @Setter private int queueCapacity = 10000;
    /** 慢 SQL 阈值（毫秒） */
    @Getter @Setter private long slowSqlThresholdMs = 1000;
    /** 异步分支等待超时（毫秒） */
    @Getter @Setter private long storyAsyncTimeoutMs = 2000;
    /** 业务包含包（null 表示未配置） */
    @Getter @Setter private String[] includePackages = null;
    /** 业务排除包（null 表示使用默认） */
    @Getter @Setter private String[] excludePackages = null;
    /** 是否采集 SQL 绑定参数（默认是） */
    @Getter @Setter private boolean captureParameters = true;
    /** 是否生成可执行 bound SQL（默认否） */
    @Getter @Setter private boolean captureBoundSql = false;
    /** 是否掩码 SQL 字面量（默认否） */
    @Getter @Setter private boolean maskSqlLiterals = false;
    /** SQL 最大长度 */
    @Getter @Setter private int maxSqlLength = 4000;
    /** 参数最大长度 */
    @Getter @Setter private int maxParameterLength = 256;
    /** URL 最大长度 */
    @Getter @Setter private int maxUrlLength = 2000;
    /** 错误消息最大长度 */
    @Getter @Setter private int maxErrorLength = 1000;
    /** 调用栈最大帧数 */
    @Getter @Setter private int maxStackFrames = 40;
    /** 源码根目录数组（null 表示未配置） */
    @Getter @Setter private String[] sourceRoots = null;
    /** 采集开关 */
    @Getter @Setter private boolean captureEnabled = true;
    /** 采样率 */
    @Getter @Setter private double sampleRate = 1.0;
    /** 栈策略 */
    @Getter @Setter private String stackStrategy = "FULL";
    /** 初始采集窗口时长 */
    @Getter @Setter private long captureDurationMs = 0;

    /** 设置实例 ID：trim 后为空则使用 "local" */
    public void setInstanceId(String value) {
        instanceId = value == null || value.trim().isEmpty() ? "local" : value.trim();
    }

    /** 获取规范化后的事件上报端点；serverUrl 为空时返回 null */
    public String getServerEndpoint() {
        return serverUrl == null || serverUrl.trim().isEmpty()
                ? null
                : AdminEndpoint.resolve(serverUrl);
    }

    /** 获取传输批量大小：未显式设置时按性能模式取 500 或 200 */
    public int getTransportBatchSize() {
        return transportBatchSize == null ? (performanceEnabled ? 500 : 200) : transportBatchSize;
    }

    /** 显式设置传输批量大小 */
    public void setTransportBatchSize(int value) {
        transportBatchSize = value;
    }

    /** 获取传输刷新间隔：未显式设置时按性能模式取 5000ms 或 1000ms */
    public long getTransportFlushIntervalMs() {
        return transportFlushIntervalMs == null ? (performanceEnabled ? 5000L : 1000L) : transportFlushIntervalMs;
    }

    /** 显式设置传输刷新间隔（毫秒） */
    public void setTransportFlushIntervalMs(long value) {
        transportFlushIntervalMs = value;
    }

    /** 获取传输队列容量：未显式设置时按性能模式取 5000 或 20000 */
    public int getTransportQueueCapacity() {
        return transportQueueCapacity == null ? (performanceEnabled ? 5000 : 20000) : transportQueueCapacity;
    }

    /** 显式设置传输队列容量 */
    public void setTransportQueueCapacity(int value) {
        transportQueueCapacity = value;
    }

}