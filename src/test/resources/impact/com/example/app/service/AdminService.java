package com.example.app.service;

public class AdminService extends BaseService {

    /** 親クラスのメソッドを、クラスの名前を付けずに呼ぶ */
    public Object report() {
        return loadFirst();
    }

    /** 親クラスで宣言したフィールドの mapper を使う */
    public void reset() {
        mapper.updateEmail(1L, "");
    }
}
