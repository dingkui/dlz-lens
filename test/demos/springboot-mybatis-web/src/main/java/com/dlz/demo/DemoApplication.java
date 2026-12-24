package com.dlz.demo;

import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

import java.nio.file.Files;
import java.nio.file.Paths;

/**
 * DLZ Lens Demo 应用。
 * <p>通过 Starter 向独立 Lens Admin 上报。</p>
 */
@SpringBootApplication
@MapperScan("com.dlz.demo.mapper")
public class DemoApplication {

    public static void main(String[] args) throws Exception {
        // xerial SQLite 驱动不会自动创建父目录，启动前确保 ./data 存在
        Files.createDirectories(Paths.get("data"));
        SpringApplication.run(DemoApplication.class, args);
    }
}