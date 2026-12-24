package com.dlz.demo.api;

import feign.Param;
import feign.RequestLine;

/**
 * Feign 演示 API - 调用本应用 /api/users
 */
public interface FeignDemoApi {

    @RequestLine("GET /api/users")
    String listUsers();

    @RequestLine("GET /api/users/{id}")
    String getUser(@Param("id") Long id);
}
