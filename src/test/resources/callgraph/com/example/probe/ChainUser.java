package com.example.probe;

/** メソッドの戻り値からの呼び出し */
public class ChainUser {

    public void single() {
        Dao.getInstance().save();
    }

    public void chain() {
        Dao.getInstance().repo().load();
    }

    public void getter() {
        dao().save();
    }

    public void other() {
        dao(1).save();
    }

    private Dao dao() {
        return Dao.getInstance();
    }

    private OtherDao dao(int n) {
        return new OtherDao();
    }
}
