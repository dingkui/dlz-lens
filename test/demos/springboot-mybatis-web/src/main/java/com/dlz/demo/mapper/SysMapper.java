package com.dlz.demo.mapper;

import org.apache.ibatis.annotations.Param;

import java.util.List;
import java.util.Map;

/**
 * 模拟 dlz-admin PRD 中的系统管理 SQL（用户/角色/菜单/部门/字典/日志/对话/Ge 配置）。
 */
public interface SysMapper {

    // ==================== A.5 认证 ====================

    Map<String, Object> findUserByUsername(@Param("username") String username);

    List<String> findRoleCodesByUserId(@Param("userId") Integer userId);

    // ==================== A.9.2 用户管理 ====================

    /** 分页 + 用户名/姓名搜索（参数化 LIKE，无 SQL 注入） */
    List<Map<String, Object>> pageUsers(@Param("offset") int offset, @Param("size") int size,
                                        @Param("keyword") String keyword);

    long countUsers(@Param("keyword") String keyword);

    int insertAdminUser(Map<String, Object> user);

    int insertAdminUserRole(@Param("userId") Integer userId, @Param("roleId") Integer roleId);

    int countUserRolesByRoleId(@Param("roleId") Integer roleId);

    // ==================== A.9.3 角色管理 ====================

    int insertAdminRole(Map<String, Object> role);

    int insertAdminRoleMenu(@Param("roleId") Integer roleId, @Param("menuId") Integer menuId);

    int deleteAdminRoleMenus(@Param("roleId") Integer roleId);

    int markRoleDeleted(@Param("roleId") Integer roleId);

    // ==================== A.9.5 菜单管理 ====================

    List<Map<String, Object>> listMenus();

    int countSubMenu(@Param("parentId") Integer parentId);

    /** 逻辑删除（deleted=1） */
    int markMenuDeleted(@Param("menuId") Integer menuId);

    /** 菜单树逐节点查询（N+1 演示） */
    List<Map<String, Object>> listMenusByParentId(@Param("parentId") Integer parentId);

    // ==================== A.9.4 部门树（递归 CTE + ancestors） ====================

    List<Map<String, Object>> listDeptTree();

    /** 部门下用户数（删除校验） */
    long countDeptChildren(@Param("deptId") Integer deptId);

    // ==================== A.9.6 字典 ====================

    List<Map<String, Object>> listDictItems(@Param("dictCode") String dictCode);

    // ==================== A.4.1 API 日志 ====================

    int insertApiLog(@Param("traceId") String traceId, @Param("requestUri") String requestUri,
                     @Param("requestMethod") String requestMethod, @Param("clientIp") String clientIp,
                     @Param("params") String params, @Param("resultStatus") Integer resultStatus,
                     @Param("errorMsg") String errorMsg, @Param("costMs") Integer costMs,
                     @Param("createTime") String createTime);

    // ==================== A.7 对话历史 ====================

    int insertChatHistory(@Param("sessionId") String sessionId, @Param("role") String role,
                          @Param("content") String content, @Param("tokens") Integer tokens,
                          @Param("createTime") String createTime);

    List<Map<String, Object>> listChatHistory(@Param("sessionId") String sessionId);

    // ==================== A.6.1 Ge 配置 ====================

    Map<String, Object> findCodeConfig(@Param("codeKey") String codeKey);
}
