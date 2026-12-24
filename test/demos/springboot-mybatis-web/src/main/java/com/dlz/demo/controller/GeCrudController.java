package com.dlz.demo.controller;

import com.dlz.demo.service.GeCrudService;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

/**
 * 模拟 dlz-admin PRD A.6.1 的 Ge 动态表 CRUD（配置驱动，无 SQL 注入）。
 * <p>code 取自 admin_code 配置：todo → business_todo；employee → business_employee。</p>
 */
@RestController
@RequestMapping("/api/ge")
public class GeCrudController {

    private final GeCrudService geCrudService;

    public GeCrudController(GeCrudService geCrudService) {
        this.geCrudService = geCrudService;
    }

    /**
     * A.6.1 动态表分页：SELECT admin_code → SELECT COUNT → SELECT LIMIT/OFFSET。
     * <p>示例：/api/ge/todo/list?page=1&size=10</p>
     */
    @GetMapping("/{code}/list")
    public Map<String, Object> list(@PathVariable String code,
                                    @RequestParam(defaultValue = "1") int page,
                                    @RequestParam(defaultValue = "10") int size) {
        return geCrudService.page(code, page, size);
    }

    /**
     * A.6.1 动态表新增（参数化 INSERT + 表名白名单）：
     * <p>todo 请求体：{"title":"新待办","done":0}；employee：{"name":"张三","deptId":2,"salary":12000}</p>
     */
    @PostMapping("/{code}")
    public Map<String, Object> create(@PathVariable String code, @RequestBody Map<String, Object> body) {
        return geCrudService.create(code, body);
    }

    /**
     * A.6.1 验收：未配置的 code（表名越权/注入尝试）→ 400，无 SQL 执行风险。
     * <p>示例：/api/ge/unknown/reject</p>
     */
    @GetMapping("/{code}/reject")
    public Map<String, Object> reject(@PathVariable String code) {
        return geCrudService.rejectUnknownTable(code);
    }
}
