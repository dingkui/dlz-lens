package com.dlz.lens.protocol.model;

import lombok.Getter;
import lombok.Setter;

import java.io.Serializable;

/**
 * 构建身份信息：标识产生某次观测数据的代码版本与运行环境。
 *
 * <p>用于将采集到的运行时事件与服务端代码版本/部署环境对齐，
 * 方便在排查问题时确认事件来自哪个应用、哪个提交版本。
 * 实现 {@link Serializable} 以支持跨进程/网络传输。</p>
 */
@Getter
@Setter
public class BuildIdentity implements Serializable {
    private static final long serialVersionUID = 1L;
    /** 构建唯一标识（通常由构建系统生成） */
    private String buildId;
    /** 应用名称 */
    private String appName;
    /** 应用版本号 */
    private String version;
    /** 代码仓库的 Git 提交哈希 */
    private String gitCommit;
    /** 运行环境标识（如 dev / test / prod） */
    private String environment;
    /** 应用启动时间戳（毫秒） */
    private long startedAt;
    /** 该构建信息的可信度（0~1），用于标识信息完整/可靠程度 */
    private double confidence;

    /** 供 Jackson 反序列化使用的无参构造器 */
    public BuildIdentity() {}

}