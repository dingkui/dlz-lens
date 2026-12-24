package com.dlz.demo.remote.boot3;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

@RestController
public class ProductController {
    private final ProductService products;

    public ProductController(ProductService products) {
        this.products = products;
    }

    @GetMapping("/api/products")
    public List<Map<String, Object>> list() {
        return products.list();
    }

    @GetMapping("/api/products/repeated-reads")
    public List<Map<String, Object>> repeatedReads() {
        return products.repeatedReads();
    }

    @GetMapping("/api/products/{id}")
    public Map<String, Object> find(@PathVariable("id") long id) {
        return products.find(id);
    }

    @PostMapping("/api/products/{id}/reserve")
    public Map<String, Object> reserve(@PathVariable("id") long id,
            @RequestParam(name = "fail", defaultValue = "false") boolean fail) {
        return products.reserve(id, fail);
    }

    @GetMapping("/api/errors/sql")
    public void failSql() {
        products.failSql();
    }
}

