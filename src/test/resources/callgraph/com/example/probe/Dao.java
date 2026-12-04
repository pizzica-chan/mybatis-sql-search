package com.example.probe;

/** static メソッドで自分を返す、シングルトンのクラス */
public class Dao {

    private static final Dao INSTANCE = new Dao();

    public static Dao getInstance() {
        return INSTANCE;
    }

    public Repo repo() {
        return new JdbcRepo();
    }

    public void save() {
    }
}
