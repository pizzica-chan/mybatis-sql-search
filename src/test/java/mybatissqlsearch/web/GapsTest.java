package mybatissqlsearch.web;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;
import java.util.Map;
import mybatissqlsearch.core.MapperScanner;
import mybatissqlsearch.model.LoadResult;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * 画面の「ここに入っていません」の注記に使う、検索ごとの漏れ（ライブラリが作る文と、SQL の見つからない mapper の
 * 呼び出しの数）を確かめる。MyBatis-Plus の文は推定したテーブル（users、t_order_line）が検索のテーブルの条件と
 * 一致するときだけ数え、テーブルを推定できないもの（MyBatis Dynamic SQL、文字列の id など）はいつも数える。
 * ソースは src/test/resources/librarymappers にある
 */
class GapsTest {

    private static LoadResult result;

    @BeforeAll
    static void load() throws Exception {
        Path root = Paths.get(GapsTest.class.getResource("/librarymappers").toURI());
        result = MapperScanner.load(root, null, false);
    }

    private static Map<String, Object> gaps(String q) {
        return WebServer.gaps(result, WebServer.query(Map.of("q", q)));
    }

    @Test
    void searchWithoutTablesCountsEverything() {
        // UserMapper 4、OrderMapper 1、CountMapper 1、ItemMapper 1、文字列の id 2
        assertEquals(Map.of("libraries", List.of("MyBatis Dynamic SQL", "MyBatis-Plus"), "unresolvedCalls", 9,
                "routines", 0, "routinesOutside", 0),
                gaps("email"));
    }

    @Test
    void tableConditionKeepsOnlyMatchingLibraryStatements() {
        // OrderMapper（t_order_line）の 1 か所を除く
        assertEquals(Map.of("libraries", List.of("MyBatis Dynamic SQL", "MyBatis-Plus"), "unresolvedCalls", 8,
                "routines", 0, "routinesOutside", 0),
                gaps("update:users"));
        // UserMapper（users）の 4 か所を除く。列の条件のテーブルでも決める
        assertEquals(Map.of("libraries", List.of("MyBatis Dynamic SQL", "MyBatis-Plus"), "unresolvedCalls", 5,
                "routines", 0, "routinesOutside", 0),
                gaps("where:t_order_line.id"));
        // MyBatis-Plus の文はどれも一致しない
        assertEquals(Map.of("libraries", List.of("MyBatis Dynamic SQL"), "unresolvedCalls", 4,
                "routines", 0, "routinesOutside", 0), gaps("table:items"));
        // テーブルを付けない列の条件と、除く条件では決めない
        assertEquals(9, gaps("where:id -table:users").get("unresolvedCalls"));
    }

    @Test
    void declaredMethodsAndWrapperSqlAreCounted() throws Exception {
        Path root = Paths.get(GapsTest.class.getResource("/mpnaming/schema").toURI());
        LoadResult r = MapperScanner.load(root, null, false);
        // UserMapper.selectById（app.users）、UserMapper.findWithOrders（mapper に書いたメソッド）、
        // ItemMapper.selectList（s1.item と、Wrapper の SQL の orders など）、OrderMapper.selectJoinList（mybatis-plus-join）
        assertEquals(Map.of("libraries", List.of("MyBatis-Plus", "MyBatis-Plus-Join"), "unresolvedCalls", 4,
                "routines", 0, "routinesOutside", 0),
                WebServer.gaps(r, WebServer.query(Map.of("q", "table:orders"))));
        assertEquals(Map.of("libraries", List.of("MyBatis-Plus", "MyBatis-Plus-Join"), "unresolvedCalls", 3,
                "routines", 0, "routinesOutside", 0),
                WebServer.gaps(r, WebServer.query(Map.of("q", "table:users"))));
        // テーブルの分からない findWithOrders と selectJoinList だけを数える
        assertEquals(Map.of("libraries", List.of("MyBatis-Plus-Join"), "unresolvedCalls", 2,
                "routines", 0, "routinesOutside", 0),
                WebServer.gaps(r, WebServer.query(Map.of("q", "table:customers"))));
    }
}
