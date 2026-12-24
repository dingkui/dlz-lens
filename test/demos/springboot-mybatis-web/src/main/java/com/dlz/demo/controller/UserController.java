package com.dlz.demo.controller;

import com.dlz.demo.entity.User;
import com.dlz.demo.service.UserService;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/users")
public class UserController {

    private final UserService userService;

    public UserController(UserService userService) {
        this.userService = userService;
    }

    @GetMapping("/{id}")
    public User get(@PathVariable Integer id) {
        return userService.getById(id);
    }

    @GetMapping
    public List<User> list() {
        return userService.listAll();
    }

    /** N+1 演示接口 */
    @GetMapping("/n1")
    public List<User> listWithN1() {
        return userService.listWithDetails();
    }

    /** 事务演示接口 */
    @GetMapping("/tx/{id}")
    public User getInTransaction(@PathVariable Integer id) {
        return userService.getInTransaction(id);
    }

    @PostMapping
    public User create(@RequestBody User user) {
        return userService.create(user);
    }
}