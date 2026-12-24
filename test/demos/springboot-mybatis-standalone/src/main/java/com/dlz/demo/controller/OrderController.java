package com.dlz.demo.controller;

import com.dlz.demo.mapper.OrderMapper;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class OrderController {
    private final OrderMapper mapper;
    public OrderController(OrderMapper mapper) { this.mapper = mapper; }
    @GetMapping("/api/orders/{id}")
    public Object find(@PathVariable long id) { return mapper.findById(id); }
}
