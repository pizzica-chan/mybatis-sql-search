package mybatissqlsearch.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import mybatissqlsearch.model.LoadResult;
import mybatissqlsearch.model.SqlStatement;
import mybatissqlsearch.search.SearchQuery;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** 読み込むフォルダの選び方と、検索やテーブルの一覧から漏れやすい SQL の書き方を確かめる */
class LoadPatternsTest {

    @TempDir
    Path dir;

    private static final String HEAD = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
            + "<!DOCTYPE mapper PUBLIC \"-//mybatis.org//DTD Mapper 3.0//EN\" "
            + "\"https://mybatis.org/dtd/mybatis-3-mapper.dtd\">\n";

    private LoadResult result;

    private void write(String relative, String text) throws Exception {
        Path p = dir.resolve(relative);
        Files.createDirectories(p.getParent());
        Files.writeString(p, text, StandardCharsets.UTF_8);
    }

    @BeforeEach
    void setUp() throws Exception {
        write("src/main/resources/m/A.xml", HEAD + """
                <mapper namespace="m.A">
                  <insert id="seq">
                    <selectKey keyProperty="id" resultType="long" order="BEFORE">SELECT users_seq.NEXTVAL FROM dual</selectKey>
                    INSERT INTO members (id) VALUES (#{id})
                  </insert>
                  <insert id="maxId">
                    <selectKey keyProperty="id" resultType="long" order="BEFORE">SELECT MAX(id) + 1 FROM id_counter</selectKey>
                    INSERT INTO members (id) VALUES (#{id})
                  </insert>
                  <insert id="myUpsert">INSERT INTO t_a (id, name) VALUES (#{id}, #{name}) ON DUPLICATE KEY UPDATE name = VALUES(name)</insert>
                  <insert id="pgUpsert">INSERT INTO t_a (id, name) VALUES (#{id}, #{name}) ON CONFLICT (id) DO UPDATE SET name = EXCLUDED.name</insert>
                  <insert id="pgIgnore">INSERT INTO t_a (id) VALUES (#{id}) ON CONFLICT (id) DO NOTHING</insert>
                  <update id="mergeDelete">MERGE INTO t_w w USING t_x x ON (w.id = x.id) WHEN MATCHED THEN UPDATE SET w.v = x.v DELETE WHERE w.v IS NULL</update>
                  <insert id="mergeInsert">MERGE INTO t_w w USING t_x x ON (w.id = x.id) WHEN NOT MATCHED THEN INSERT (id) VALUES (x.id)</insert>
                </mapper>
                """);
        // パッケージの名前が out のソース。ソースのフォルダの中なので読む
        write("src/main/java/com/ex/batch/out/OutMapper.java", """
                package com.ex.batch.out;

                import org.apache.ibatis.annotations.Select;

                public interface OutMapper {
                    @Select("SELECT * FROM out_table")
                    java.util.List<Object> all();
                }
                """);
        // ビルドの出力にある mapper XML のコピー。ソースのフォルダの外なので読まない
        write("target/classes/m/A.xml", HEAD + "<mapper namespace=\"m.A\"><select id=\"copy\">SELECT 1</select></mapper>");
        write("out/production/m/A.xml", HEAD + "<mapper namespace=\"m.A\"><select id=\"copy2\">SELECT 1</select></mapper>");
        result = MapperScanner.load(dir, null, false);
    }

    private SqlStatement get(String id) {
        return result.statements().stream().filter(s -> s.id().equals(id)).findFirst()
                .orElseThrow(() -> new AssertionError("文がありません: " + id));
    }

    private List<String> search(String text) {
        SearchQuery q = SearchQuery.compile(text, new SearchQuery.Options(SearchQuery.Mode.ALL, false, false, false,
                java.util.Set.of("SELECT", "INSERT", "UPDATE", "DELETE")));
        return result.statements().stream().filter(q::matches).map(SqlStatement::id).toList();
    }

    @Test
    void readsBuildOutputNamesOnlyInsideSourceFolders() {
        assertEquals(List.of("out_table"), List.copyOf(get("all").analysis().tables().keySet()));
        assertEquals(false, result.statements().stream().anyMatch(s -> s.id().startsWith("copy")));
    }

    @Test
    void selectKeySqlIsSearchedAndItsTablesAreListed() {
        assertEquals(List.of("seq"), search("users_seq"));
        assertEquals(List.of("maxId"), search("table:id_counter"));
        assertEquals("members(C), id_counter(R)", get("maxId").tables());
    }

    @Test
    void upsertsAndMergesUpdateTheirTables() {
        assertEquals("t_a(CU)", get("myUpsert").tables());
        assertEquals("t_a(CU)", get("pgUpsert").tables());
        assertEquals("t_a(C)", get("pgIgnore").tables());
        assertEquals("t_w(UD), t_x(R)", get("mergeDelete").tables());
        assertEquals("t_w(C), t_x(R)", get("mergeInsert").tables());
        assertTrue(search("update:t_a").containsAll(List.of("myUpsert", "pgUpsert")));
    }
}
