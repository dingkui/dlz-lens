package com.dlz.lens.it.boot4;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@SpringBootApplication
@RestController
public class Boot4ConsumerApplication {
    private final JdbcTemplate jdbcTemplate;

    public Boot4ConsumerApplication(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public static void main(String[] args) {
        SpringApplication.run(Boot4ConsumerApplication.class, args);
    }

    @GetMapping("/probe")
    public Integer probe() {
        return jdbcTemplate.queryForObject("select 1", Integer.class);
    }
}
