package com.dlz.demo.remote.boot2;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

@Service
public class ProductService {
    private final JdbcTemplate jdbc;

    public ProductService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public List<Map<String, Object>> list() {
        return jdbc.queryForList("SELECT id, name, stock FROM demo_product ORDER BY id");
    }

    public Map<String, Object> find(long id) {
        return jdbc.queryForMap("SELECT id, name, stock FROM demo_product WHERE id = ?", id);
    }

    public List<Map<String, Object>> repeatedReads() {
        List<Map<String, Object>> rows = new ArrayList<>();
        for (int index = 0; index < 6; index++) rows.add(find(index % 2 + 1));
        return rows;
    }

    @Transactional
    public Map<String, Object> reserve(long id, boolean fail) {
        int updated = jdbc.update("UPDATE demo_product SET stock = stock - 1 WHERE id = ? AND stock > 0", id);
        if (updated != 1) throw new IllegalStateException("Product is missing or out of stock");
        Map<String, Object> product = find(id);
        if (fail) throw new IllegalStateException("Demo failure after update; the transaction is rolled back");
        return product;
    }

    public void failSql() {
        jdbc.queryForList("SELECT id FROM demo_missing_table");
    }
}

