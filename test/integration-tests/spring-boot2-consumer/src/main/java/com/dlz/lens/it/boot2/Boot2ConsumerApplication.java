package com.dlz.lens.it.boot2;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@SpringBootApplication
@RestController
public class Boot2ConsumerApplication {
    private final JdbcTemplate jdbcTemplate;

    public Boot2ConsumerApplication(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public static void main(String[] args) {
        SpringApplication.run(Boot2ConsumerApplication.class, args);
    }

    @GetMapping("/probe")
    public Integer probe() {
        return jdbcTemplate.queryForObject("select 1", Integer.class);
    }
}
