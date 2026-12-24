package com.dlz.demo.service;

import com.dlz.demo.entity.User;
import com.dlz.demo.mapper.UserMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

@Service
public class UserService {

    private final UserMapper userMapper;

    public UserService(UserMapper userMapper) {
        this.userMapper = userMapper;
    }

    public User getById(Integer id) {
        return userMapper.findById(id);
    }

    public List<User> listAll() {
        return userMapper.findAll();
    }

    /**
     * N+1 演示：一次查出列表，再逐条查详情（触发 N+1 检测）。
     */
    public List<User> listWithDetails() {
        List<User> users = userMapper.findAll();
        for (User u : users) {
            userMapper.findById(u.getId());
        }
        return users;
    }

    /**
     * 事务演示：事务内多次查询。
     */
    @Transactional
    public User getInTransaction(Integer id) {
        User u1 = userMapper.findById(id);
        User u2 = userMapper.findById(id);
        return u2 == null ? u1 : u2;
    }

    public User create(User user) {
        userMapper.insert(user);
        return user;
    }

    /**
     * 嵌套事务演示：REQUIRES_NEW 会挂起外层事务、在新连接上独立提交。
     * <p>必须由其他 Bean 调用（自调用不经过代理，传播行为不生效）。</p>
     * <p>Lens 会记录两个事务边界：外层 BEGIN...COMMIT 与内层 BEGIN...COMMIT。</p>
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public int bumpAgeInNewTx(Integer id, Integer age) {
        return userMapper.updateAge(id, age);
    }
}