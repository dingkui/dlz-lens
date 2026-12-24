package com.dlz.demo.mapper;

import com.dlz.demo.entity.User;
import org.apache.ibatis.annotations.Param;

import java.util.List;

public interface UserMapper {

    User findById(@Param("id") Integer id);

    List<User> findAll();

    int insert(User user);

    int updateAge(@Param("id") Integer id, @Param("age") Integer age);

    int deleteById(@Param("id") Integer id);
}