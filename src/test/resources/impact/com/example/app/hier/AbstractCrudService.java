package com.example.app.hier;

import com.example.app.mapper.UserMapper;

/** インターフェースのメソッドを、インターフェースを実装しない親クラスで実装する */
public abstract class AbstractCrudService {

    /** 型の名前と違う名前のフィールド */
    protected UserMapper repo;

    public Object get(long id) {
        return repo.findById(id);
    }
}
