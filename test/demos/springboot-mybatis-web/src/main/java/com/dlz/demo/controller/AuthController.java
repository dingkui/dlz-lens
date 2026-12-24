package com.dlz.demo.controller;

import com.dlz.demo.service.AuthService;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 模拟 dlz-admin PRD A.5 认证鉴权故事：
 * <ul>
 *   <li>A.5.1 JWT 双 Token：login / refresh / logout / verify（401）</li>
 *   <li>A.5.2 @PreAuth：requireRole（403）</li>
 * </ul>
 * <p>登录请求体：{"username":"admin","password":"admin"}（密码即用户名，模拟值）。</p>
 */
@RestController
@RequestMapping("/api/auth")
public class AuthController {

    private final AuthService authService;

    public AuthController(AuthService authService) {
        this.authService = authService;
    }

    /** A.5.1 登录：SELECT 用户 + SELECT 角色 → 双 Token。 */
    @PostMapping("/login")
    public Map<String, Object> login(@RequestBody LoginRequest request) {
        return authService.login(request.getUsername(), request.getPassword());
    }

    /** A.5.1 Token 刷新：refreshToken → 新 accessToken（无 SQL，纯内存）。 */
    @PostMapping("/refresh")
    public Map<String, Object> refresh(@RequestBody RefreshRequest request) {
        return authService.refresh(request.getRefreshToken());
    }

    /** A.5.1 登出：Token 立即失效。 */
    @PostMapping("/logout")
    public Map<String, Object> logout(@RequestHeader(value = "X-Access-Token", required = false) String accessToken) {
        return authService.logout(accessToken);
    }

    /** A.5.1 验收：无效/过期 Token → 401（此时故事内已无 SQL，对比登录的多 SQL）。 */
    @GetMapping("/me")
    public Map<String, Object> me(@RequestHeader(value = "X-Access-Token", required = false) String accessToken) {
        return authService.verify(accessToken);
    }

    /** A.5.2 验收：角色不足 → 403（先查角色 SQL 再判定）。 */
    @GetMapping("/admin-only")
    public Map<String, Object> adminOnly(@RequestHeader(value = "X-Access-Token", required = false) String accessToken) {
        return authService.requireRole(accessToken, "admin");
    }

    // ==================== 异常 → HTTP 状态码映射（401/403） ====================

    @ExceptionHandler(AuthService.UnauthorizedException.class)
    public ResponseEntity<Map<String, Object>> onUnauthorized(AuthService.UnauthorizedException e) {
        return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(error(401, e.getMessage()));
    }

    @ExceptionHandler(AuthService.ForbiddenException.class)
    public ResponseEntity<Map<String, Object>> onForbidden(AuthService.ForbiddenException e) {
        return ResponseEntity.status(HttpStatus.FORBIDDEN).body(error(403, e.getMessage()));
    }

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

    public static class LoginRequest {
        private String username;
        private String password;

        public String getUsername() { return username; }
        public void setUsername(String username) { this.username = username; }
        public String getPassword() { return password; }
        public void setPassword(String password) { this.password = password; }
    }

    public static class RefreshRequest {
        private String refreshToken;

        public String getRefreshToken() { return refreshToken; }
        public void setRefreshToken(String refreshToken) { this.refreshToken = refreshToken; }
    }
}
