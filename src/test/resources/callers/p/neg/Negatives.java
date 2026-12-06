package p.neg;

import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/** 呼び出し元にしてはいけない呼び出し */
public class Negatives {
    static class Dto { void search(Object o) { } }
    static class OtherDao { int insert(Object o) { return 0; } }
    private OtherDao dao;
    private final Map<String, Dto> dtos = Map.of();

    void a(List<Dto> list) {
        list.get(0).search(null);                 // N1 List<Dto> の要素
        dtos.get("x").search(null);               // N2 Map の値
        dao.insert(null);                         // N3 mapper でない型
        Consumer<Dto> c = d -> d.search(null);    // N4 関数型の型引数が mapper でない
        update(null);                             // N5 mapper でないクラスの、同じクラスのメソッド
        External.member().findById(1);            // N6 フォルダの外のクラスの static メソッド
    }

    void update(Object o) { }
}
