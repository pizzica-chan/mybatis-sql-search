package com.example.app.role;

import com.example.app.mapper.UserMapper;

/** 子クラスが mapper を受け取るメソッド。文の詳細の「呼び出し元」は、親クラスのメソッドの戻り値を見ない */
public abstract class BaseRoleApi {

    private UserMapper userMapper;

    protected UserMapper mapper() {
        return userMapper;
    }
}
