package com.dlz.demo;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

import java.nio.file.Files;
import java.nio.file.Paths;

/**
 * DLZ Lens + dlz-db 组合示例。
 * <p>验证 dlz-lens 包装 DataSource 后，dlz-db 的 DB.pojo / DB.table / DB.sql /
 * DB.tx / DB.batch 全部 API 产生的 SQL 都被采集到独立 Admin。</p>
 */
@SpringBootApplication
public class DlzDbDemoApplication {

    public static void main(String[] args) throws Exception {
        // xerial SQLite 驱动不会自动创建父目录，启动前确保 ./data 存在
        Files.createDirectories(Paths.get("data"));
        SpringApplication.run(DlzDbDemoApplication.class, args);
    }
}
