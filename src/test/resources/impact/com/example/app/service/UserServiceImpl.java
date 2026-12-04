package com.example.app.service;

import com.example.app.mapper.UserMapper;
import java.util.Map;

public class UserServiceImpl implements UserService {

    private final UserMapper userMapper;

    public UserServiceImpl(UserMapper userMapper) {
        this.userMapper = userMapper;
    }

    @Override
    public Map<String, Object> find(long id) {
        return userMapper.findById(id);
    }

    /** 引数の数が違うオーバーロード。find(id) の呼び出しはここには来ない */
    public Map<String, Object> find(long id, boolean cached) {
        return Map.of();
    }

    @Override
    public void changeEmail(long id, String email) {
        update(id, email);
    }

    private void update(long id, String email) {
        this.userMapper.updateEmail(id, email);
    }
}
