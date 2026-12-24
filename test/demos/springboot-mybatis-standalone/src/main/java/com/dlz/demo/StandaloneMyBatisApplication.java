package com.dlz.demo;

import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

import java.net.HttpURLConnection;
import java.net.URL;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

@SpringBootApplication
@MapperScan("com.dlz.demo.mapper")
public class StandaloneMyBatisApplication {
    public static void main(String[] args) throws Exception {
        int port = SpringApplication.run(StandaloneMyBatisApplication.class, args)
                .getEnvironment().getRequiredProperty("local.server.port", Integer.class);
        // 启动后用真实 HTTP 请求触发 Mapper，配置上报后可在 Admin 查看 SQL。
        for (String path : new String[]{"/api/orders/1", "/api/orders/2", "/api/orders/1"}) {
            HttpURLConnection connection = (HttpURLConnection) new URL("http://127.0.0.1:" + port + path).openConnection();
            connection.setRequestMethod("GET");
            byte[] body = readAll(connection.getInputStream());
            System.out.println("HTTP " + connection.getResponseCode() + " " + path + " => " + new String(body, StandardCharsets.UTF_8));
            connection.disconnect();
        }
    }

    private static byte[] readAll(InputStream input) throws Exception {
        try (InputStream in = input; ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[1024];
            int count;
            while ((count = in.read(buffer)) >= 0) out.write(buffer, 0, count);
            return out.toByteArray();
        }
    }
}
