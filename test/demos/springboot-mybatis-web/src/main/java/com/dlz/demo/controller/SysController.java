package com.dlz.demo.controller;

import com.dlz.demo.service.SysService;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

/**
 * 模拟 dlz-admin PRD A.9 系统管理故事（6 个管理页面的后端 API）：
 * 用户 / 角色 / 部门 / 菜单 / 字典，外加 B.5.2 集成测试的批量导入大事务。
 */
@RestController
@RequestMapping("/api/sys")
public class SysController {

    private final SysService sysService;

    public SysController(SysService sysService) {
        this.sysService = sysService;
    }

    // ==================== A.9.2 用户管理 ====================

    /**
     * 用户分页列表：COUNT + 分页 SELECT（参数化 LIKE 搜索）。
     * <p>示例：/api/sys/users?page=1&size=10&keyword=admin</p>
     */
    @GetMapping("/users")
    public Map<String, Object> pageUsers(@RequestParam(defaultValue = "1") int page,
                                         @RequestParam(defaultValue = "10") int size,
                                         @RequestParam(required = false) String keyword) {
        return sysService.pageUsers(page, size, keyword);
    }

    /**
     * A.9.2 创建用户 + 角色分配（编辑弹窗角色子面板的保存动作）：
     * <p>请求体：{"username":"zhangsan","realName":"张三","roleIds":[1,2],"rollbackDemo":false}</p>
     * <p>rollbackDemo=true 时完整执行后抛异常 → 事务回滚。</p>
     */
    @PostMapping("/users")
    public Map<String, Object> createUser(@RequestBody CreateUserRequest request) {
        return sysService.createUserWithRoles(request.getUsername(), request.getRealName(),
                request.getRoleIds(), Boolean.TRUE.equals(request.getRollbackDemo()));
    }

    /**
     * B.5.2 集成测试场景扩展：批量导入（大事务）。
     * <p>默认 30 条用户 + 30 条角色关联 = 60 条 SQL，超过 largeTxStatementCount(20) 触发 TX_LARGE。</p>
     */
    @PostMapping("/users/import")
    public Map<String, Object> importUsers(@RequestParam(defaultValue = "30") int count) {
        return sysService.importUsers(count);
    }

    // ==================== A.9.3 角色管理 ====================

    /**
     * A.9.3 创建角色 + 菜单分配（菜单分配子面板保存动作）：
     * <p>请求体：{"roleCode":"data_admin","roleName":"数据管理员","menuIds":[1,2,4]}</p>
     */
    @PostMapping("/roles")
    public Map<String, Object> createRole(@RequestBody CreateRoleRequest request) {
        return sysService.createRoleWithMenus(request.getRoleCode(), request.getRoleName(), request.getMenuIds());
    }

    /**
     * A.9.3 级联删除（失败回滚演示）：角色仍有用户关联时 → 500 + 整体回滚。
     * <p>角色 2（user）有用户 2 关联 → 删除被拒绝；角色 1 同理。</p>
     */
    @DeleteMapping("/roles/{id}")
    public Map<String, Object> deleteRole(@PathVariable Integer id) {
        return sysService.deleteRoleCascade(id);
    }

    // ==================== A.9.5 菜单管理 ====================

    /**
     * A.9.5 菜单树（N+1 演示）：逐节点查子菜单（树形数据最典型 N+1）。
     */
    @GetMapping("/menus/tree")
    public List<Map<String, Object>> menuTree() {
        return sysService.buildMenuTree();
    }

    /**
     * A.9.5 菜单删除保护：有子菜单 → 异常（PRD 验收标准）。
     * <p>菜单 1（系统管理）有子菜单 2/3 → 拒绝；菜单 4（按钮）无子 → 逻辑删除成功。</p>
     */
    @DeleteMapping("/menus/{id}")
    public Map<String, Object> deleteMenu(@PathVariable Integer id) {
        return sysService.deleteMenu(id);
    }

    // ==================== A.9.4 部门管理 ====================

    /** A.9.4 部门树：递归 CTE + ancestors，一条 SQL 出全树（对比菜单树 N+1）。 */
    @GetMapping("/depts/tree")
    public List<Map<String, Object>> deptTree() {
        return sysService.deptTree();
    }

    /** A.9.4 部门删除校验：有子部门拒绝。 */
    @GetMapping("/depts/{id}/deletable")
    public Map<String, Object> checkDept(@PathVariable Integer id) {
        return sysService.checkDeptDeletable(id);
    }

    // ==================== A.9.6 字典管理 ====================

    /**
     * A.9.6/A.4.2 字典查询 + 缓存：
     * <p>第一次调用 miss（查 DB + 写缓存），第二次 hit（无 SQL）。</p>
     * <p>示例：先 GET /api/sys/dicts/user_status 两次，对比两次故事的 SQL 数。</p>
     */
    @GetMapping("/dicts/{code}")
    public Map<String, Object> getDict(@PathVariable String code) {
        return sysService.getDict(code);
    }

    /** A.9.6 字典缓存刷新：清缓存后立即回源 DB。 */
    @PostMapping("/dicts/{code}/refresh")
    public Map<String, Object> refreshDict(@PathVariable String code) {
        return sysService.refreshDict(code);
    }

    // ==================== 请求体 ====================

    public static class CreateUserRequest {
        private String username;
        private String realName;
        private List<Integer> roleIds;
        private Boolean rollbackDemo;

        public String getUsername() { return username; }
        public void setUsername(String username) { this.username = username; }
        public String getRealName() { return realName; }
        public void setRealName(String realName) { this.realName = realName; }
        public List<Integer> getRoleIds() { return roleIds; }
        public void setRoleIds(List<Integer> roleIds) { this.roleIds = roleIds; }
        public Boolean getRollbackDemo() { return rollbackDemo; }
        public void setRollbackDemo(Boolean rollbackDemo) { this.rollbackDemo = rollbackDemo; }
    }

    public static class CreateRoleRequest {
        private String roleCode;
        private String roleName;
        private List<Integer> menuIds;

        public String getRoleCode() { return roleCode; }
        public void setRoleCode(String roleCode) { this.roleCode = roleCode; }
        public String getRoleName() { return roleName; }
        public void setRoleName(String roleName) { this.roleName = roleName; }
        public List<Integer> getMenuIds() { return menuIds; }
        public void setMenuIds(List<Integer> menuIds) { this.menuIds = menuIds; }
    }
}
