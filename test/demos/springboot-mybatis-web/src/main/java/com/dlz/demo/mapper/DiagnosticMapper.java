package com.dlz.demo.mapper;

import org.apache.ibatis.annotations.Param;

import java.util.List;
import java.util.Map;

/**
 * 诊断场景专用 SQL：慢 SQL / 错误 SQL / 主键冲突。
 * <p>故意制造问题，用于演示 Lens 的 SLOW 标签与错误记录。</p>
 */
public interface DiagnosticMapper {

    /**
     * 慢 SQL 演示：递归 CTE 逐行计数，max 足够大时耗时超过 slowSqlThresholdMs（默认 1000ms）。
     */
    long slowCount(@Param("max") long max);

    /**
     * 错误 SQL 演示：查询不存在的表，触发 SQLiteException(no such table)。
     */
    List<Map<String, Object>> selectFromMissingTable();

    /**
     * 错误 SQL 演示：向已存在主键插入，触发 UNIQUE constraint failed。
     */
    int insertUserWithFixedId(@Param("id") Integer id, @Param("name") String name, @Param("age") Integer age);
}
