package mybatissqlsearch.search;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import mybatissqlsearch.core.MapperScanner;
import mybatissqlsearch.model.LoadResult;
import mybatissqlsearch.model.SqlStatement;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * ストアドプロシージャか関数を呼ぶ文は、その中で使うテーブルが分からない。文の注意に書き、
 * 「ここに入っていません」の注記に数えることを確かめる
 */
class RoutineGapsTest {

    @TempDir
    static Path dir;

    private static LoadResult result;

    @BeforeAll
    static void load() throws Exception {
        Path xml = dir.resolve("m/P.xml");
        Files.createDirectories(xml.getParent());
        Files.writeString(xml, """
                <?xml version="1.0" encoding="UTF-8"?>
                <!DOCTYPE mapper PUBLIC "-//mybatis.org//DTD Mapper 3.0//EN" "https://mybatis.org/dtd/mybatis-3-mapper.dtd">
                <mapper namespace="m.P">
                  <update id="refresh">CALL refresh_stats(#{id})</update>
                  <select id="rows">SELECT u.name FROM users u JOIN get_rows(#{id}) r ON r.user_id = u.id</select>
                  <select id="ids">SELECT x FROM unnest(#{ids}) AS t(x)</select>
                  <select id="plain">SELECT id FROM orders</select>
                </mapper>
                """, StandardCharsets.UTF_8);
        result = MapperScanner.load(dir, null);
    }

    private static SqlStatement statement(String id) {
        return result.statements().stream().filter(s -> s.id().equals(id)).findFirst().orElseThrow();
    }

    private static Gaps gaps(String q) {
        return Gaps.of(result, SearchQuery.compile(q, new SearchQuery.Options(SearchQuery.Mode.ALL, false, false,
                false, Set.of("SELECT", "INSERT", "UPDATE", "DELETE"))));
    }

    @Test
    void notesNameTheRoutines() {
        assertTrue(statement("refresh").notes().stream().anyMatch(n -> n.contains("refresh_stats")),
                statement("refresh").notes().toString());
        assertTrue(statement("rows").notes().stream().anyMatch(n -> n.contains("get_rows")),
                statement("rows").notes().toString());
        assertTrue(statement("ids").notes().stream().noneMatch(n -> n.contains("プロシージャ")));
        assertTrue(statement("plain").notes().stream().noneMatch(n -> n.contains("プロシージャ")));
    }

    @Test
    void countedWhenTheSearchCouldMatchIgnoringTables() {
        // テーブルの条件の無い検索では、2 件とも一覧に入るが、プロシージャの中のテーブルは CRUD 表に入らない
        assertEquals(2, gaps("").routines());
        assertEquals(0, gaps("").routinesOutside());
        // table:users では、rows は一致し、refresh はテーブルが分からないので外れる
        assertEquals(2, gaps("table:users").routines());
        assertEquals(1, gaps("table:users").routinesOutside());
        assertEquals(2, gaps("update:orders").routinesOutside());
        // テーブルのほかの条件（検索語や source:）で外れる文は数えない
        assertEquals(1, gaps("table:users refresh_stats").routines());
        assertEquals(1, gaps("table:users refresh_stats").routinesOutside());
        assertEquals(0, gaps("source:annotation").routines());
    }
}
