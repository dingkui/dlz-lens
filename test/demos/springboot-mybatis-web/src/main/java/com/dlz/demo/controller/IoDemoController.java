package com.dlz.demo.controller;

import com.dlz.demo.entity.User;
import com.dlz.demo.mapper.UserMapper;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.task.AsyncTaskExecutor;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.client.RestTemplate;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

/**
 * P1 故事回放演示：HTTP（RestTemplate）+ SQL + 事务风险 + 异步 Trace。
 */
@RestController
@RequestMapping("/api/demo")
public class IoDemoController {

    private final RestTemplate restTemplate;
    private final UserMapper userMapper;
    private final AsyncTaskExecutor taskExecutor;

    public IoDemoController(RestTemplate restTemplate, UserMapper userMapper,
                            @Qualifier("applicationTaskExecutor") AsyncTaskExecutor taskExecutor) {
        this.restTemplate = restTemplate;
        this.userMapper = userMapper;
        this.taskExecutor = taskExecutor;
    }

    /** HTTP 演示：自调本应用 /api/users，一次请求同时展示 HTTP 调用 + 内部 SQL */
    @GetMapping("/http")
    public Map<String, Object> httpDemo() {
        String url = "http://localhost:8081/api/users";
        Object body = restTemplate.getForObject(url, Object.class);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("target", url);
        result.put("body", body);
        return result;
    }

    /** 事务风险演示：事务内调 HTTP + 大量 SQL（触发 TX_HTTP_RISK / TX_LARGE） */
    @GetMapping("/tx-risk")
    @Transactional
    public Map<String, Object> txRiskDemo() {
        Map<String, Object> result = new LinkedHashMap<>();
        // 事务内调 HTTP（自调 /api/users）
        String url = "http://localhost:8081/api/users";
        Object body = restTemplate.getForObject(url, Object.class);
        result.put("httpInTx", url);
        result.put("httpBody", body);
        // 事务内大量 SQL（触发大事务；用不同 ID 避免 MyBatis 一级缓存命中）
        int n = 25;
        for (int i = 0; i < n; i++) {
            userMapper.findById(i + 1);
        }
        result.put("sqlCountInTx", n);
        return result;
    }

    /** 异步 Trace 演示：Boot 默认线程池会自动透传 Trace ID。 */
    @GetMapping("/async")
    public Map<String, Object> asyncDemo() throws Exception {
        Map<String, Object> result = new LinkedHashMap<>();
        Future<User> future = taskExecutor.submit(() -> userMapper.findById(1));
        User u = future.get(5, TimeUnit.SECONDS);
        result.put("asyncUser", u);
        return result;
    }
}
