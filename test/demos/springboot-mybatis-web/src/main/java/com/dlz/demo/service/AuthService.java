package com.dlz.demo.service;

import com.dlz.demo.mapper.SysMapper;
import org.springframework.stereotype.Service;

import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 模拟 dlz-admin PRD A.5.1 的 JWT 双 Token 认证。
 * <p>不引入真实 JWT 库，用内存签发/校验模拟登录、刷新、登出、401/403 全流程，
 * 让 Lens 记录"登录 → SQL 校验 → 签发"的完整故事。</p>
 */
@Service
public class AuthService {

    /** accessToken → username（登出即移除，模拟 PRD"logout 后 Token 立即失效"） */
    private final Map<String, String> accessTokens = new ConcurrentHashMap<>();
    /** refreshToken → username */
    private final Map<String, String> refreshTokens = new ConcurrentHashMap<>();
    /** accessToken → 过期时间戳（默认 2h，PRD 规格） */
    private final Map<String, Long> tokenExpiry = new ConcurrentHashMap<>();

    private static final long ACCESS_TTL_MS = 2 * 60 * 60 * 1000L;

    private final SysMapper sysMapper;

    public AuthService(SysMapper sysMapper) {
        this.sysMapper = sysMapper;
    }

    /**
     * 登录（PRD A.5.1）：SELECT 用户 → SELECT 角色 → 签发双 Token。
     * <p>密码校验失败抛 401 异常，形成"SQL 已执行但请求失败"的故事。</p>
     */
    public Map<String, Object> login(String username, String password) {
        Map<String, Object> user = sysMapper.findUserByUsername(username);
        if (user == null) {
            throw new UnauthorizedException("用户不存在: " + username);
        }
        if (!("{md5}" + username).equals(String.valueOf(user.get("password")))) {
            throw new UnauthorizedException("密码错误: " + username);
        }
        List<String> roles = sysMapper.findRoleCodesByUserId((Integer) user.get("id"));
        String accessToken = issueToken(username);
        String refreshToken = "rt-" + UUID.randomUUID().toString().replace("-", "");
        refreshTokens.put(refreshToken, username);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("userId", user.get("id"));
        result.put("username", username);
        result.put("realName", user.get("realName"));
        result.put("roles", roles);
        result.put("accessToken", accessToken);
        result.put("refreshToken", refreshToken);
        result.put("expiresInMs", ACCESS_TTL_MS);
        return result;
    }

    /** Token 刷新（PRD A.5.1：refreshToken 换新 accessToken）。 */
    public Map<String, Object> refresh(String refreshToken) {
        String username = refreshTokens.get(refreshToken);
        if (username == null) {
            throw new UnauthorizedException("refreshToken 无效或已登出");
        }
        String accessToken = issueToken(username);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("username", username);
        result.put("accessToken", accessToken);
        return result;
    }

    /** 登出（PRD A.5.1：logout 后 Token 立即失效）。 */
    public Map<String, Object> logout(String accessToken) {
        String username = accessTokens.remove(accessToken);
        tokenExpiry.remove(accessToken);
        if (username == null) {
            throw new UnauthorizedException("Token 无效");
        }
        refreshTokens.entrySet().removeIf(e -> username.equals(e.getValue()));
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("loggedOut", username);
        return result;
    }

    /**
     * Token 校验（PRD A.5.1：失效/过期 Token → 401）。
     * <p>校验本身不查库（纯内存），用于演示"401 故事无 SQL 事件"与"登录故事多 SQL"的对比。</p>
     */
    public Map<String, Object> verify(String accessToken) {
        if (accessToken == null || !accessToken.startsWith("at-")) {
            throw new UnauthorizedException("缺少 accessToken");
        }
        String username = accessTokens.get(accessToken);
        if (username == null) {
            throw new UnauthorizedException("Token 无效或已登出（401）");
        }
        Long expiry = tokenExpiry.get(accessToken);
        if (expiry == null || expiry < System.currentTimeMillis()) {
            throw new UnauthorizedException("Token 已过期（401），请用 refreshToken 刷新");
        }
        List<String> roles = sysMapper.findRoleCodesByUserId(
                (Integer) sysMapper.findUserByUsername(username).get("id"));
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("username", username);
        result.put("roles", roles);
        return result;
    }

    /**
     * 角色校验（PRD A.5.2 @PreAuth）：非 admin 角色访问 → 403。
     */
    public Map<String, Object> requireRole(String accessToken, String requiredRole) {
        Map<String, Object> principal = verify(accessToken);
        @SuppressWarnings("unchecked")
        List<String> roles = (List<String>) principal.get("roles");
        if (roles == null || !roles.contains(requiredRole)) {
            throw new ForbiddenException("需要角色 " + requiredRole + "，当前角色: " + roles + "（403）");
        }
        principal.put("checkedRole", requiredRole);
        return principal;
    }

    private String issueToken(String username) {
        String token = "at-" + Base64.getUrlEncoder().encodeToString(
                (username + ":" + System.nanoTime()).getBytes());
        accessTokens.put(token, username);
        tokenExpiry.put(token, System.currentTimeMillis() + ACCESS_TTL_MS);
        return token;
    }

    /** 401（PRD A.5.1 验收：无效 Token → 401） */
    public static class UnauthorizedException extends RuntimeException {
        public UnauthorizedException(String message) { super(message); }
    }

    /** 403（PRD A.5.2 验收：角色不足 → 403） */
    public static class ForbiddenException extends RuntimeException {
        public ForbiddenException(String message) { super(message); }
    }
}
