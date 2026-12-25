package com.dlz.lens.admin;

import org.springframework.boot.SpringApplication;

/**
 * Lens Admin 应用入口：独立运行的 Spring Boot 服务，负责事实接收、持久化、内存索引、故事编译与页面/REST/MCP 展示。
 *
 * <p>集中式服务端；Console 存储使用其私有数据库连接。通过 {@code SpringApplication.run} 启动。</p>
 */
@org.springframework.boot.SpringBootConfiguration
@org.springframework.boot.autoconfigure.EnableAutoConfiguration
@org.springframework.context.annotation.Import({LensAdminConfiguration.class,
        com.dlz.lens.admin.mcp.LensMcpConfiguration.class,
        com.dlz.lens.admin.persistence.AdminDataSourceConfiguration.class})
public class LensAdminApplication {
    public static void main(String[] args) {
        SpringApplication.run(LensAdminApplication.class, args);
    }
}
