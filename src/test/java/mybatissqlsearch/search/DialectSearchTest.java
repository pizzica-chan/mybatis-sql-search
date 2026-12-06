package mybatissqlsearch.search;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.TreeSet;
import mybatissqlsearch.core.MapperScanner;
import mybatissqlsearch.model.LoadResult;
import mybatissqlsearch.model.SqlStatement;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** DB ごとの書き方（SQL Server の角かっこの名前や OUTPUT など）の文と、入力の途中の検索語で、文を漏らさないか。 */
class DialectSearchTest {

    @TempDir
    static Path dir;

    private static LoadResult result;

    @BeforeAll
    static void load() throws Exception {
        Path xml = dir.resolve("m/D.xml");
        Files.createDirectories(xml.getParent());
        Files.writeString(xml, """
                <?xml version="1.0" encoding="UTF-8"?>
                <!DOCTYPE mapper PUBLIC "-//mybatis.org//DTD Mapper 3.0//EN" "https://mybatis.org/dtd/mybatis-3-mapper.dtd">
                <mapper namespace="m.D">
                  <select id="bracket">SELECT TOP 10 [o].[Id] FROM [dbo].[Orders] AS [o] WHERE [o].[UserId] = #{id}</select>
                  <insert id="output">INSERT INTO logs (msg) OUTPUT inserted.id VALUES (#{msg})</insert>
                  <select id="share">SELECT id FROM stock WHERE item = #{item} LOCK IN SHARE MODE</select>
                  <insert id="insertAll">INSERT ALL INTO a_t (x) VALUES (1) INTO b_t (y) VALUES (2) SELECT * FROM dual</insert>
                  <select id="array">SELECT tags[1] FROM posts WHERE id = #{id}</select>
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
    void dialectStatementsAreParsed() {
        for (SqlStatement s : result.statements()) {
            if (!s.id().equals("insertAll")) {
                assertTrue(s.analysis().parsed(), s.id() + ": " + s.analysis().error());
            }
        }
        assertEquals(Set.of("bracket"), ids("where:orders.userid"));
        assertEquals(Set.of("bracket"), ids("col:dbo.orders.id"));
        assertEquals(Set.of("output"), ids("set:logs.msg"));
        assertEquals(Set.of("share"), ids("where:stock.item"));
        assertEquals(Set.of("array"), ids("selcol:posts.tags"));
    }

    @Test
    void everyInsertAllTargetIsWritten() {
        assertEquals(Set.of("insertAll"), ids("insert:a_t"));
        assertEquals(Set.of("insertAll"), ids("insert:b_t"));
        assertEquals(Set.of(), ids("select:b_t"));
    }

    @Test
    void unclosedQuoteIsIgnored() {
        assertEquals(Set.of("bracket"), ids("\"orders"));
        assertEquals(Set.of("output"), ids("\"output inserted"));
    }
}
