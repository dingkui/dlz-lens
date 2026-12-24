package com.dlz.demo.config;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 模拟 dlz-admin PRD B.2.1 的统一错误消息体系：
 * <p>所有异常返回统一格式（code + message），业务校验类异常 → 400，其余保持 500。</p>
 */
@RestControllerAdvice
public class GlobalExceptionHandler {

    /** 参数校验/业务规则拒绝（如 Ge 表名越权、用户名重复、菜单有子节点）→ 400 */
    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<Map<String, Object>> onBadRequest(IllegalArgumentException e) {
        return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(error(400, e.getMessage()));
    }

    private static Map<String, Object> error(int code, String message) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("code", code);
        result.put("message", message);
        return result;
    }
}
