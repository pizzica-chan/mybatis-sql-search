package mybatissqlsearch.web;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import mybatissqlsearch.core.MapperScanner;
import mybatissqlsearch.model.LoadResult;
import mybatissqlsearch.model.SqlAnalysis;
import mybatissqlsearch.model.SqlStatement;
import mybatissqlsearch.search.SearchQuery;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * 「.」を含む ${...} の列（ORDER BY ${cond.sortColumn}）を、${...} の中の「.」で「テーブル.列」に分けないことを、
 * 条件を組み立てる画面の候補、列の使われ方の表のテーブルの絞り込み、col: の条件で確かめる
 */
class DollarColumnTest {

    @TempDir
    static Path dir;
    private static LoadResult result;

    @BeforeAll
    static void load() throws Exception {
        Path xml = dir.resolve("m/MemberMapper.xml");
        Files.createDirectories(xml.getParent());
        Files.writeString(xml, """
                <?xml version="1.0" encoding="UTF-8"?>
                <!DOCTYPE mapper PUBLIC "-//mybatis.org//DTD Mapper 3.0//EN" "https://mybatis.org/dtd/mybatis-3-mapper.dtd">
                <mapper namespace="m.MemberMapper">
                  <select id="searchPage">SELECT id, name FROM members ORDER BY ${cond.sortColumn}</select>
                  <select id="plain">SELECT id FROM orders</select>
                </mapper>
                """, StandardCharsets.UTF_8);
        result = MapperScanner.load(dir, null);
    }

    private static SqlStatement statement(String id) {
        return result.statements().stream().filter(s -> s.id().equals(id)).findFirst().orElseThrow();
    }

    @Test
    void dotInsideDollarDoesNotSplit() {
        assertEquals(7, SqlAnalysis.columnDot("members.${cond.sortColumn}"));
        assertEquals(11, SqlAnalysis.columnDot("sales.users.email"));
        assertEquals(-1, SqlAnalysis.columnDot("${cond.sortColumn}"));
        assertEquals(-1, SqlAnalysis.columnDot("email"));
        assertEquals(10, SqlAnalysis.columnDot("${db.name}.users"));
    }

    @Test
    void schemaCandidatesAndColumnTableUseTheWholeDollar() {
        String column = statement("searchPage").analysis().columns().keySet().stream()
                .filter(c -> c.contains("${")).findFirst().orElseThrow();
        assertEquals("members.${cond.sortColumn}", column);
        // 直す前は、テーブルの候補に members.${cond が、列に sortColumn} が出ていた
        List<Map<String, Object>> tables = WebServer.schemaTables(result.statements());
        assertEquals(List.of("members", "orders"), tables.stream().map(t -> t.get("name")).toList());
        @SuppressWarnings("unchecked")
        List<String> memberColumns = (List<String>) tables.get(0).get("columns");
        assertTrue(memberColumns.contains("${cond.sortColumn}"), memberColumns.toString());
        // 列の使われ方の表でテーブルを members に絞ったときに、この列を落とさない
        assertEquals("members", WebServer.tableOf(column));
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
    void columnFiltersFindTheDollarColumnByTable() {
        assertEquals(Set.of("searchPage"), ids("order:members.*"));
        assertEquals(Set.of("searchPage"), ids("col:members.${cond.sortColumn}"));
        assertEquals(Set.of("searchPage"), ids("order:${cond.sortColumn}"));
    }
}
