package p.svc;

public class StaticUse {
    void a() {
        Mappers.member().searchPage(null, 1);   // 13 ほかのクラスの static メソッド
    }

    void b() {
        Mappers.MEMBER.insertAll(null);         // 14 ほかのクラスの static フィールド
    }
}
