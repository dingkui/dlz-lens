package com.dlz.demo.service;

import com.dlz.demo.mapper.SysMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 模拟 dlz-admin PRD（四阶段实施规格书）中的系统管理业务。
 * <p>覆盖故事：A.5.1 登录、A.5.3 sys POJO + 菜单逻辑删除、A.9.2 用户+角色分配、
 * A.9.3 角色+菜单分配、A.9.4 部门树、A.9.5 菜单树、A.9.6 字典缓存。</p>
 */
@Service
public class SysService {

    private static final DateTimeFormatter TS = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private final SysMapper sysMapper;

    /** A.9.6 字典缓存（模拟 DictCache：先查内存，miss 时回源 DB） */
    private final Map<String, List<Map<String, Object>>> dictCache = new java.util.concurrent.ConcurrentHashMap<>();

    public SysService(SysMapper sysMapper) {
        this.sysMapper = sysMapper;
    }

    // ==================== A.9.2 用户管理 ====================

    /**
     * 创建用户 + 分配角色（PRD A.9.2）：
     * <p>单事务内 INSERT admin_user（回填自增 id）→ INSERT admin_user_role × N → 逻辑删除冲突用户演示。</p>
     * <p>userId 为空时演示"先建后删"的多表写故事；username 已存在时抛异常整体回滚。</p>
     */
    @Transactional
    public Map<String, Object> createUserWithRoles(String username, String realName,
                                                   List<Integer> roleIds, boolean rollbackDemo) {
        Map<String, Object> existing = sysMapper.findUserByUsername(username);
        if (existing != null) {
            throw new IllegalArgumentException("用户名已存在: " + username);
        }
        Map<String, Object> user = new LinkedHashMap<>();
        user.put("username", username);
        user.put("password", "{md5}" + username);
        user.put("realName", realName);
        user.put("createTime", LocalDateTime.now().format(TS));
        sysMapper.insertAdminUser(user);
        Integer userId = (Integer) user.get("id");
        for (Integer roleId : roleIds) {
            sysMapper.insertAdminUserRole(userId, roleId);
        }
        if (rollbackDemo) {
            throw new IllegalStateException("模拟创建失败：用户 " + username
                    + " 及角色关联已写入，事务将整体回滚");
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("userId", userId);
        result.put("username", username);
        result.put("roleIds", roleIds);
        return result;
    }

    /** 用户分页列表（分页 + 搜索，PRD A.9.2）：COUNT + LIMIT/OFFSET 两条参数化 SQL。 */
    public Map<String, Object> pageUsers(int page, int size, String keyword) {
        long total = sysMapper.countUsers(keyword);
        List<Map<String, Object>> records = sysMapper.pageUsers((page - 1) * size, size, keyword);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("total", total);
        result.put("page", page);
        result.put("size", size);
        result.put("records", records);
        return result;
    }

    // ==================== A.9.3 角色管理 ====================

    /** 创建角色 + 分配菜单（PRD A.9.3）：INSERT role → INSERT role_menu × N。 */
    @Transactional
    public Map<String, Object> createRoleWithMenus(String roleCode, String roleName, List<Integer> menuIds) {
        Map<String, Object> role = new LinkedHashMap<>();
        role.put("roleCode", roleCode);
        role.put("roleName", roleName);
        sysMapper.insertAdminRole(role);
        Integer roleId = (Integer) role.get("id");
        for (Integer menuId : menuIds) {
            sysMapper.insertAdminRoleMenu(roleId, menuId);
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("roleId", roleId);
        result.put("roleCode", roleCode);
        result.put("menuIds", menuIds);
        return result;
    }

    /**
     * 删除角色（级联回滚演示，PRD A.9.3）：
     * <p>有用户关联该角色时抛异常 → 整体回滚（DELETE role_menu 先执行也会被撤销）。</p>
     */
    @Transactional
    public Map<String, Object> deleteRoleCascade(Integer roleId) {
        long userCount = sysMapper.countUserRolesByRoleId(roleId);
        if (userCount > 0) {
            throw new IllegalStateException("角色 " + roleId + " 仍有 " + userCount
                    + " 个用户关联，先删角色菜单再失败 → 回滚");
        }
        sysMapper.deleteAdminRoleMenus(roleId);
        sysMapper.markRoleDeleted(roleId);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("deletedRoleId", roleId);
        return result;
    }

    // ==================== A.9.5 菜单管理 ====================

    /**
     * 菜单树构建（PRD A.9.5）：一次查出全部 + 逐节点查子节点（故意 N+1）。
     * <p>树形数据 parent_id 逐层查询是最典型的 N+1 场景。</p>
     */
    public List<Map<String, Object>> buildMenuTree() {
        List<Map<String, Object>> roots = sysMapper.listMenusByParentId(0);
        for (Map<String, Object> root : roots) {
            fillChildren(root);
        }
        return roots;
    }

    @SuppressWarnings("unchecked")
    private void fillChildren(Map<String, Object> node) {
        Integer id = (Integer) node.get("id");
        List<Map<String, Object>> children = sysMapper.listMenusByParentId(id);
        node.put("children", children);
        for (Map<String, Object> child : children) {
            fillChildren(child);
        }
    }

    /**
     * 菜单删除保护（PRD A.9.5 验收：有子菜单不允许删）：
     * <p>查出子菜单数后走 UPDATE 逻辑删除；有子节点时抛异常（事务内先执行的查询构成完整故事）。</p>
     */
    @Transactional
    public Map<String, Object> deleteMenu(Integer menuId) {
        int childCount = sysMapper.countSubMenu(menuId);
        if (childCount > 0) {
            throw new IllegalStateException("菜单 " + menuId + " 有 " + childCount
                    + " 个子菜单，不允许删除（PRD A.9.5 验收标准）");
        }
        sysMapper.markMenuDeleted(menuId);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("deletedMenuId", menuId);
        return result;
    }

    // ==================== A.9.4 部门树 ====================

    /** 部门树（PRD A.9.4）：递归 CTE + ancestors 双字段，一条 SQL 出全树。 */
    public List<Map<String, Object>> deptTree() {
        return sysMapper.listDeptTree();
    }

    /** 部门删除校验（PRD A.9.4：有子部门拒绝）：查询 + 抛异常演示。 */
    public Map<String, Object> checkDeptDeletable(Integer deptId) {
        long children = sysMapper.countDeptChildren(deptId);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("deptId", deptId);
        result.put("childCount", children);
        result.put("deletable", children == 0);
        return result;
    }

    // ==================== A.9.6 字典缓存 ====================

    /**
     * 字典查询（PRD A.9.6 / A.4.2 缓存）：
     * <p>第一次调用 miss → 查 DB 并写缓存；第二次同 code 命中缓存（无 SQL）。
     * <p>Lens 故事中两次调用的 SQL 数差异即为缓存生效的直接证据。</p>
     */
    public Map<String, Object> getDict(String code) {
        boolean cacheHit = dictCache.containsKey(code);
        List<Map<String, Object>> items;
        if (cacheHit) {
            items = dictCache.get(code);
        } else {
            items = sysMapper.listDictItems(code);
            dictCache.put(code, items);
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("dictCode", code);
        result.put("cacheHit", cacheHit);
        result.put("items", items);
        return result;
    }

    /** 字典缓存刷新（PRD A.9.6：修改后自动刷新）：清缓存 + 查一次 DB 验证。 */
    public Map<String, Object> refreshDict(String code) {
        dictCache.remove(code);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("dictCode", code);
        result.put("cacheCleared", true);
        result.put("reloadedItems", sysMapper.listDictItems(code));
        return result;
    }

    // ==================== 大事务（PRD B.5.2 集成测试场景扩展） ====================

    /**
     * 批量导入用户（大事务演示）：单事务内 INSERT × count + 角色关联，触发 TX_LARGE。
     */
    @Transactional
    public Map<String, Object> importUsers(int count) {
        List<Integer> createdIds = new ArrayList<>();
        for (int i = 1; i <= count; i++) {
            Map<String, Object> user = new LinkedHashMap<>();
            user.put("username", "import_" + System.currentTimeMillis() + "_" + i);
            user.put("password", "{md5}import");
            user.put("realName", "导入用户" + i);
            user.put("createTime", LocalDateTime.now().format(TS));
            sysMapper.insertAdminUser(user);
            sysMapper.insertAdminUserRole((Integer) user.get("id"), 2);
            createdIds.add((Integer) user.get("id"));
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("imported", createdIds.size());
        return result;
    }
}
