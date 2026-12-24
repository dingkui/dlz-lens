package com.dlz.lens.admin;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.autoconfigure.jdbc.DataSourceAutoConfiguration;

/** Centralized server. Console storage owns its private database connection. */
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
