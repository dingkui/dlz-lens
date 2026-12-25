package com.dlz.lens.admin.feature;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * SQL 归一化测试：验证同模式不同参数聚合、结构不同保持不同、IN 列表归一化、注释与空白去除、null/空处理、动态过滤/排序/分页共享故事身份、JOIN/GROUP BY 保留为身份材料、写操作保留谓词结构、行锁保留为身份材料。
 */
class SqlDigestTest {

    @Test
    void samePatternDifferentParamsAggregateTogether() {
        String a = "SELECT * FROM orders WHERE id = 123 AND status = 'PAID'";
        String b = "SELECT * FROM orders WHERE id = 456 AND status = 'PENDING'";
        assertEquals(SqlDigest.normalize(a), SqlDigest.normalize(b));
    }

    @Test
    void differentStructureStaysDifferent() {
        String a = "SELECT * FROM orders WHERE id = 1";
        String b = "SELECT * FROM users WHERE id = 1";
        assertNotEquals(SqlDigest.normalize(a), SqlDigest.normalize(b));
    }

    @Test
    void inListNormalized() {
        String a = "SELECT * FROM orders WHERE id IN (1, 2, 3)";
        String b = "SELECT * FROM orders WHERE id IN (?)";
        assertEquals(SqlDigest.normalize(a), SqlDigest.normalize(b));
    }

    @Test
    void commentsAndWhitespaceRemoved() {
        String a = "SELECT * FROM orders -- comment\n WHERE id = 1";
        String b = "select * from orders where id = ?";
        assertEquals(SqlDigest.normalize(a), SqlDigest.normalize(b));
    }

    @Test
    void nullAndEmptyHandled() {
        assertEquals("", SqlDigest.normalize(null));
        assertEquals("", SqlDigest.normalize(""));
    }

    @Test
    void dynamicSelectFiltersSortingAndPaginationShareStoryIdentity() {
        String plain = "select id, status from orders";
        String filtered = "select id, status from orders where status = 'PAID' and user_id = 7 "
                + "order by create_time desc limit 20 offset 40";
        assertEquals(SqlDigest.normalizeForStoryIdentity(plain, "SELECT"),
                SqlDigest.normalizeForStoryIdentity(filtered, "SELECT"));
        assertNotEquals(SqlDigest.queryVariantSignature(plain), SqlDigest.queryVariantSignature(filtered));
    }

    @Test
    void joinsAndGroupingRemainStoryIdentityMaterial() {
        String plain = "select o.id from orders o where o.status = 'PAID'";
        String permissionJoin = "select o.id from orders o join user_permission p on p.user_id = o.user_id "
                + "where o.status = 'PAID'";
        String grouped = "select status, count(*) from orders where user_id = 1 group by status";
        assertNotEquals(SqlDigest.normalizeForStoryIdentity(plain, "SELECT"),
                SqlDigest.normalizeForStoryIdentity(permissionJoin, "SELECT"));
        assertTrue(SqlDigest.normalizeForStoryIdentity(grouped, "SELECT").contains("group by status"));
    }

    @Test
    void mutatingStatementsKeepPredicateStructure() {
        String byId = "update orders set status = 'PAID' where id = 1";
        String byBatch = "update orders set status = 'PAID' where batch_id = 1";
        assertNotEquals(SqlDigest.normalizeForStoryIdentity(byId, "UPDATE"),
                SqlDigest.normalizeForStoryIdentity(byBatch, "UPDATE"));
    }

    @Test
    void rowLockingRemainsStoryIdentityMaterial() {
        String plain = "select * from orders where id = 1";
        String locked = "select * from orders where id = 1 for update";
        assertNotEquals(SqlDigest.normalizeForStoryIdentity(plain, "SELECT"),
                SqlDigest.normalizeForStoryIdentity(locked, "SELECT"));
    }
}
