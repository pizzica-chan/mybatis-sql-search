package mybatissqlsearch.search;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import mybatissqlsearch.core.MapperScanner;
import mybatissqlsearch.model.LoadResult;
import mybatissqlsearch.model.SqlStatement;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** SELECT * や列を書かない INSERT を、列の検索で見つけられるか。 */
class StarColumnSearchTest {

    @TempDir
    static Path dir;

    private static LoadResult result;

    @BeforeAll
    static void load() throws Exception {
        Path xml = dir.resolve("m/S.xml");
        Files.createDirectories(xml.getParent());
        Files.writeString(xml, """
                <?xml version="1.0" encoding="UTF-8"?>
                <!DOCTYPE mapper PUBLIC "-//mybatis.org//DTD Mapper 3.0//EN" "https://mybatis.org/dtd/mybatis-3-mapper.dtd">
                <mapper namespace="m.S">
                  <select id="all">SELECT * FROM users WHERE id = #{id}</select>
                  <select id="named">SELECT id, email FROM users</select>
                  <select id="tableAll">SELECT u.*, o.amount FROM users u JOIN orders o ON o.user_id = u.id</select>
                  <select id="count">SELECT COUNT(*) FROM users</select>
                  <select id="exists">SELECT id FROM orders o WHERE EXISTS (SELECT * FROM users u WHERE u.id = o.user_id)</select>
                  <insert id="copy">INSERT INTO users_bak SELECT * FROM users</insert>
                </mapper>
                """, StandardCharsets.UTF_8);
        result = MapperScanner.load(dir, null);
    }

    private static Set<String> ids(String q) {
        SearchQuery query = SearchQuery.compile(q, new SearchQuery.Options(SearchQuery.Mode.ALL, false, false, false,
                Set.of("SELECT", "INSERT", "UPDATE", "DELETE")));
        Set<String> set = new TreeSet<>();
        for (SqlStatement s : result.statements()) {
            if (query.matches(s)) {
                set.add(s.id());
            }
        }
        return set;
    }

    @Test
    void columnWithTableAlsoMatchesStarOfThatTable() {
        assertEquals(Set.of("all", "named", "tableAll", "copy"), ids("col:users.email"));
        assertEquals(Set.of("all", "named", "tableAll", "copy"), ids("selcol:users.email"));
        // users のどれかの列を SELECT で読む文
        assertEquals(Set.of("all", "named", "tableAll", "copy"), ids("selcol:users.*"));
        // 除外にも同じ照合を使う
        assertEquals(Set.of("count", "exists"), ids("-col:users.email"));
        // 句が違えば一致しない
        assertEquals(Set.of(), ids("where:users.email"));
        // 列を書かない INSERT は、すべての列に書き込む
        assertEquals(Set.of("copy"), ids("set:users_bak.email"));
        // orders の * はどこにもない
        assertEquals(Set.of(), ids("col:orders.status"));
    }

    private static List<String> highlighted(String q, String sql) {
        SearchQuery query = SearchQuery.compile(q, new SearchQuery.Options(SearchQuery.Mode.ALL, false, false, false,
                Set.of("SELECT")));
        List<String> words = new ArrayList<>();
        for (int[] r : query.findRanges(sql)) {
            words.add(sql.substring(r[0], r[1]));
        }
        return words;
    }

    @Test
    void wildcardOnlyNamesDoNotHighlightEveryWord() {
        String sql = "SELECT u.email FROM users u WHERE u.id = 1";
        // 列の部分が * だけなら、テーブルの名前に色を付ける
        assertEquals(List.of("users"), highlighted("selcol:users.*", sql));
        assertEquals(List.of("email"), highlighted("col:users.email", sql));
        assertEquals(List.of("email"), highlighted("col:users.e*", sql));
        // 名前が * だけなら色を付けない
        assertEquals(List.of(), highlighted("table:*", sql));
        assertEquals(List.of(), highlighted("col:*.*", sql));
        assertEquals(List.of(), highlighted("col:*", sql));
        // 検索語の色は、これまでどおり付ける
        assertEquals(List.of("users"), highlighted("table:* users", sql));
    }

    @Test
    void columnWithoutTableOrWithWildcardTableDoesNotMatchStar() {
        assertEquals(Set.of("named"), ids("col:email"));
        assertEquals(Set.of("named"), ids("col:*.email"));
        assertEquals(Set.of("named"), ids("col:user?.email"));
    }
}
