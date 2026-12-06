package mybatissqlsearch.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Map;
import java.util.TreeMap;
import mybatissqlsearch.model.LibraryType;
import mybatissqlsearch.model.LoadResult;
import org.junit.jupiter.api.Test;

/**
 * MyBatis-Plus の文が使うテーブルの推定を確かめる。schema を付けること、Wrapper に書いた SQL のテーブルを足すこと、
 * テーブル名の作り方が分からないとき（設定ファイルによって値が違う、Java のコードや Spring の XML で設定した、
 * Wrapper の SQL を変数で渡した）は推定しないこと。ソースは src/test/resources/mpnaming にある
 */
class MybatisPlusNamingTest {

    private static LoadResult load(String dir) throws Exception {
        Path root = Paths.get(MybatisPlusNamingTest.class.getResource("/mpnaming/" + dir).toURI());
        return MapperScanner.load(root, null, false);
    }

    private static Map<String, String> tables(LoadResult r) {
        Map<String, String> m = new TreeMap<>();
        for (LibraryType t : r.libraryTypes()) {
            m.put(t.type(), String.valueOf(t.tables()));
        }
        return m;
    }

    @Test
    void schemaAndWrapperTables() throws Exception {
        LoadResult r = load("schema");
        // @TableName の schema を優先し、書かなければ application.properties の schema を付ける。
        // Wrapper の apply と inSql に書いた SQL の from と join のテーブルを足す（Files.exists は見ない）
        String wrapper = "order_line, orders, stock, warehouse]";
        assertEquals(Map.of("p.UserMapper", "[app.users, " + wrapper, "p.ItemMapper", "[s1.item, " + wrapper,
                "p.OrderMapper", "null"), tables(r));
        LibraryType user = r.libraryTypes().stream().filter(t -> t.type().equals("p.UserMapper")).findFirst()
                .orElseThrow();
        // mapper に書いたメソッドは、ライブラリが作る文のメソッドに入れない
        assertTrue(user.generatedMethods().contains("selectById"));
        assertTrue(!user.generatedMethods().contains("findWithOrders"));
        // mybatis-plus-join の MPJBaseMapper も、ライブラリの型として見つける
        assertEquals(java.util.List.of("MyBatis-Plus", "MyBatis-Plus-Join"), r.libraries());
        assertTrue(r.warnings().stream().anyMatch(w -> w.startsWith("SQL の見つからない mapper の呼び出し: UserMapper の")
                && w.contains("selectById はライブラリが起動時に作る文です。findWithOrders は UserMapper に書いたメソッドで、"
                        + "ライブラリが作る文ではありません")), r.warnings().toString());
    }

    @Test
    void unknownNaming() throws Exception {
        // application.yml と application-dev.yml の table-prefix が違う
        assertEquals(Map.of("p.ItemMapper", "null"), tables(load("conflict")));
        // 1 つの application.yml の中で、--- で区切ったプロファイルごとに table-prefix が違う
        assertEquals(Map.of("p.ItemMapper", "null"), tables(load("multidoc")));
        // { } で書いた値は読まない
        assertEquals(Map.of("p.ItemMapper", "null"), tables(load("flow")));
        // bootstrap.yml で Nacos から設定を読む
        assertEquals(Map.of("p.ItemMapper", "null"), tables(load("nacos")));
        // 設定ファイルが複数あっても、値が同じなら推定する
        assertEquals(Map.of("p.ItemMapper", "[t_item]"), tables(load("sameprefix")));
        // Java のコードで setTablePrefix を呼んでいる
        assertEquals(Map.of("p.ItemMapper", "null"), tables(load("javaconfig")));
        // Spring の XML で DbConfig の tablePrefix を設定している
        assertEquals(Map.of("p.ItemMapper", "null"), tables(load("xmlconfig")));
        // inSql に変数の SQL を渡している
        LoadResult wrapper = load("wrappervar");
        assertEquals(Map.of("p.ItemMapper", "null"), tables(wrapper));
        // 推定できない理由と場所を、警告に書く
        assertTrue(wrapper.warnings().stream().anyMatch(w -> w.startsWith("MyBatis-Plus の型を継承した mapper が 1 個あります（ItemMapper）")
                && w.contains("いつも出します（Wrapper に渡した SQL のテーブルが分かりません: ") && w.contains("Svc.java:9）")),
                wrapper.warnings().toString());
    }
}
