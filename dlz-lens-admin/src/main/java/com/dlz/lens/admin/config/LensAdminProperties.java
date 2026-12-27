package com.dlz.lens.admin.config;

import lombok.Getter;
import lombok.Setter;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Admin 服务端专属配置：服务地址与端口、接收令牌/控制台访问认证、数据保留与清理、性能模式、故事目录与 MCP 等开关。
 *
 * <p>提供派生判断：{@code isPerformanceEnabled()} 与 {@code isAuthEnabled()}（认证是否实际生效）。</p>
 */
@ConfigurationProperties(prefix = "dlz.lens")
public class LensAdminProperties {

    @Setter private boolean performanceEnabled = false;
    public boolean isPerformanceEnabled() { return performanceEnabled || storage.isSplit(); }
    @Getter @Setter private int maxInflightBytes = 67108864;
    @Getter @Setter private int computeThreads = 2;
    @Getter @Setter private int computeQueueCapacity = 10000;
    @Getter @Setter private int writeQueueCapacity = 2000;
    @Getter @Setter private int fileQueueMaxFiles = 20;
    @Getter @Setter private String appName = "default";
    @Getter @Setter private String buildVersion = null;
    @Getter @Setter private boolean ingestionEnabled = false;
    @Getter @Setter private String ingestionToken = null;
    @Getter @Setter private boolean consoleEnabled = true;
    @Getter @Setter private boolean demoEnabled = false;
    @Getter @Setter private String path = "/lens";
    @Getter @Setter private String username = null;
    @Getter @Setter private String password = null;
    @Getter @Setter private boolean insecureLocalMode = false;
    @Getter @Setter private String[] allowedOrigins = new String[0];
    @Getter @Setter private boolean websocketEnabled = true;
    @Getter @Setter private int maxRecords = 1000;
    @Getter @Setter private int maxTraces = 2000;

    @Getter @Setter private int nPlusOneThreshold = 4;
    @Getter @Setter private long slowRequestThresholdMs = 1500;
    private final com.dlz.lens.admin.security.ConsoleSettings settings = new com.dlz.lens.admin.security.ConsoleSettings();
    public com.dlz.lens.admin.security.ConsoleSettings settings(){return settings;}
    @Getter @Setter private boolean managedPassword = false;
    @Getter @Setter private long slowSqlThresholdMs = 1000;
    @Getter @Setter private long largeTxDurationMs = 2000;
    @Getter @Setter private int largeTxStatementCount = 20;
    @Getter @Setter private boolean storyEnabled = true;
    @Getter @Setter private boolean storyPersistenceEnabled = true;

    @Getter @Setter private int maxStoryTypes = 5000;
    @Getter @Setter private int maxStoryRevisions = 20000;
    @Getter @Setter private int storyRetentionDays = 90;

    @Getter private final StorageProperties storage = new StorageProperties();

    public boolean isAuthEnabled() {
        return username != null && !username.isEmpty() && password != null && !password.isEmpty();
    }

    public static class StorageProperties {
        @Getter private String mode="legacy";
        @Getter private final FileStore main=new FileStore("data/split/lens-main-v3.db");
        @Getter private final FileStore events=new FileStore("data/split/lens-events-v3.db");
        public void setMode(String mode){
            if(!"legacy".equals(mode) && !"split".equals(mode)) throw new IllegalArgumentException("Invalid storage.mode");
            this.mode=mode;
        }
        public boolean isSplit(){return "split".equals(mode);}
        public static class FileStore {
            @Getter @Setter private String path;
            @Getter @Setter private String type="sqlite";
            @Getter @Setter private int retentionDays=7;
            @Getter @Setter private int readerThreads=2;
            @Getter @Setter private int writerThreads=1;
            private org.springframework.util.unit.DataSize maxTotalSize=org.springframework.util.unit.DataSize.ofGigabytes(10);
            FileStore(String path){this.path=path;}
            public String getMaxTotalSize(){return maxTotalSize.toString();}
            public long capacity(){return maxTotalSize.toBytes();}
            public void setMaxTotalSize(String size){maxTotalSize=org.springframework.util.unit.DataSize.parse(size.replace("iB","B"));}
        }
        @Getter @Setter private boolean enabled = true;

        @Getter @Setter private String type = "sqlite";
        @Getter @Setter private String path;
        @Getter @Setter private String jdbcUrl;
        @Getter @Setter private String username;
        @Getter @Setter private String password;
        @Getter @Setter private String driverClassName;

        @Getter @Setter private int retentionDays = 90;
        @Getter @Setter private Integer maxRecords;
        @Getter @Setter private Integer maxTraces;

    }
}
