package com.dlz.lens.client.config;

import lombok.Getter;
import lombok.Setter;

/** Canonical Lens settings. Collection and Admin run in separate applications. */
public class LensClientProperties {
    @Getter @Setter private boolean performanceEnabled = false;
    @Getter @Setter private boolean stackFilterEnabled = false;
    @Getter @Setter private int bufferMaxBytes = 52428800;
    @Getter @Setter private int spoolMaxFiles = 20;
    @Getter @Setter private int spoolRecordsPerFile = 1000;
    @Getter @Setter private int heartbeatIntervalMs = 15000;
    @Getter @Setter private int fileReplayIntervalMs = 10000;
    @Getter @Setter private boolean enabled = false;
    @Getter @Setter private String appName = "default";
    @Getter private String instanceId = System.getProperty("dlz.lens.instance-id", "local");
    @Getter @Setter private String buildVersion = null;
    @Getter @Setter private String serverUrl;
    @Getter @Setter private String token;
    private Integer transportBatchSize;
    private Long transportFlushIntervalMs;
    private Integer transportQueueCapacity;
    @Getter @Setter private long transportConnectTimeoutMs = 1000;
    @Getter @Setter private long transportRequestTimeoutMs = 3000;
    @Getter @Setter private boolean spoolEnabled = false;
    @Getter @Setter private String spoolPath = ".dlz-lens/spool";
    @Getter @Setter private long spoolMaxBytes = 1073741824L;
    @Getter @Setter private int queueCapacity = 10000;
    @Getter @Setter private long slowSqlThresholdMs = 1000;
    @Getter @Setter private long storyAsyncTimeoutMs = 2000;
    @Getter @Setter private String[] includePackages = null;
    @Getter @Setter private String[] excludePackages = null;
    @Getter @Setter private boolean captureParameters = false;
    @Getter @Setter private boolean captureBoundSql = false;
    @Getter @Setter private boolean maskSqlLiterals = true;
    @Getter @Setter private int maxSqlLength = 4000;
    @Getter @Setter private int maxParameterLength = 256;
    @Getter @Setter private int maxUrlLength = 2000;
    @Getter @Setter private int maxErrorLength = 1000;
    @Getter @Setter private int maxStackFrames = 40;
    @Getter @Setter private String[] sourceRoots = null;
    @Getter @Setter private boolean captureEnabled = true;
    @Getter @Setter private double sampleRate = 1.0;
    @Getter @Setter private String stackStrategy = "FULL";
    @Getter @Setter private long captureDurationMs = 0;

    public void setInstanceId(String value) {
        instanceId = value == null || value.trim().isEmpty() ? "local" : value.trim();
    }

    public String getServerEndpoint() {
        return serverUrl == null || serverUrl.trim().isEmpty()
                ? null
                : AdminEndpoint.resolve(serverUrl);
    }

    public int getTransportBatchSize() {
        return transportBatchSize == null ? (performanceEnabled ? 500 : 200) : transportBatchSize;
    }

    public void setTransportBatchSize(int value) {
        transportBatchSize = value;
    }

    public long getTransportFlushIntervalMs() {
        return transportFlushIntervalMs == null ? (performanceEnabled ? 5000L : 1000L) : transportFlushIntervalMs;
    }

    public void setTransportFlushIntervalMs(long value) {
        transportFlushIntervalMs = value;
    }

    public int getTransportQueueCapacity() {
        return transportQueueCapacity == null ? (performanceEnabled ? 5000 : 20000) : transportQueueCapacity;
    }

    public void setTransportQueueCapacity(int value) {
        transportQueueCapacity = value;
    }

}
