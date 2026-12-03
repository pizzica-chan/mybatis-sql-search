package mybatissqlsearch.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import mybatissqlsearch.model.LoadResult;
import mybatissqlsearch.model.SqlAnalysis;
import mybatissqlsearch.model.SqlStatement;
import mybatissqlsearch.sql.SqlAnalyzer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** MyBatis 3.5.14 で実際に組み立てた SQL と突き合わせて見つけた違いを、直したことを確かめる。 */
class MyBatisCompatTest {

    @TempDir
    Path dir;

    private LoadResult load() throws Exception {
        return MapperScanner.load(dir, null);
    }

    private void write(String relative, String text) throws Exception {
        Path p = dir.resolve(relative);
        Files.createDirectories(p.getParent());
        Files.writeString(p, text, StandardCharsets.UTF_8);
    }

    private static SqlStatement get(LoadResult r, String fullId) {
        return r.statements().stream().filter(s -> s.fullId().equals(fullId)).findFirst()
                .orElseThrow(() -> new AssertionError("文がありません: " + fullId));
    }

    private static final String HEAD = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
            + "<!DOCTYPE mapper PUBLIC \"-//mybatis.org//DTD Mapper 3.0//EN\" "
            + "\"https://mybatis.org/dtd/mybatis-3-mapper.dtd\">\n";

    @Test
    void setRemovesLeadingCommaToo() throws Exception {
        write("m/T.xml", HEAD + "<mapper namespace=\"m.T\">"
                + "<update id=\"u\">UPDATE t <set><if test=\"a\">, a = #{a}</if><if test=\"b\">, b = #{b}</if></set>"
                + " WHERE id = #{id}</update></mapper>");
        assertEquals("UPDATE t SET a = #{a} , b = #{b} WHERE id = #{id}", get(load(), "m.T.u").searchText());
    }

    @Test
    void nestedIncludeIsSearchedWithStatementNamespace() throws Exception {
        write("m/C.xml", HEAD + "<mapper namespace=\"m.C\">"
                + "<sql id=\"outer\">a, <include refid=\"inner\"/></sql><sql id=\"inner\">b</sql>"
                + "<select id=\"own\">SELECT <include refid=\"outer\"/> FROM t</select></mapper>");
        write("m/U.xml", HEAD + "<mapper namespace=\"m.U\">"
                + "<select id=\"other\">SELECT <include refid=\"m.C.outer\"/> FROM t</select></mapper>");
        LoadResult r = load();
        // SQL は表示するが、MyBatis では m.U.inner を探して失敗するので警告する
        assertEquals("SELECT a, b FROM t", get(r, "m.U.other").searchText());
        List<String> w = r.warnings().stream().filter(x -> x.contains("refid=\"inner\"")).toList();
        assertEquals(1, w.size(), r.warnings().toString());
        assertTrue(w.get(0).contains("m.U.inner"), w.get(0));
        // 同じ mapper の文からなら MyBatis でも見つかる
        assertEquals("SELECT a, b FROM t", get(r, "m.C.own").searchText());
    }

    @Test
    void javaExpressionsLikeMyBatis() throws Exception {
        write("p/M.java", """
                package p;
                import org.apache.ibatis.annotations.*;
                public interface M {
                    @SelectProvider(type = P.class, method = "joined")
                    Object joined();
                    @SelectProvider(type = P.class, method = "chained")
                    Object chained(long id);
                    @SelectProvider(type = P.class)
                    Object byName();
                    @Select("<script>SELECT * FROM t <include refid='m.C.where'/></script>")
                    Object scripted();
                }
                """);
        write("p/P.java", """
                package p;
                import java.util.List;
                public class P {
                    public static String joined() {
                        List<String> cols = List.of("a", "b");
                        StringBuilder sb = new StringBuilder("SELECT ");
                        sb.append(String.join(", ", cols)).append(" FROM t");
                        sb.append(String.join(" ", java.util.Arrays.asList(" WHERE", "x = 1")));
                        return sb.toString();
                    }
                    public static String chained(long id) {
                        return new StringBuilder().append("SELECT * ").append("FROM t ").append("WHERE id = #{id}").toString();
                    }
                    public static String byName() {
                        return "SELECT 1";
                    }
                }
                """);
        write("m/C.xml", HEAD + "<mapper namespace=\"m.C\"><sql id=\"where\">WHERE x = 1</sql></mapper>");
        LoadResult r = load();
        assertEquals("SELECT a, b FROM t WHERE x = 1", get(r, "p.M.joined").searchText());
        assertEquals("SELECT * FROM t WHERE id = #{id}", get(r, "p.M.chained").searchText());

        // method を省くと MyBatis は provideSql を探す。無いので実行時エラーだが、同じ名前のメソッドで表示する
        SqlStatement byName = get(r, "p.M.byName");
        assertEquals("SELECT 1", byName.searchText());
        assertTrue(byName.notes().stream().anyMatch(n -> n.contains("provideSql が無い")), byName.notes().toString());

        // <script> の中の include は MyBatis では使えない
        SqlStatement scripted = get(r, "p.M.scripted");
        assertEquals("SELECT * FROM t WHERE x = 1", scripted.searchText());
        assertTrue(scripted.notes().stream().anyMatch(n -> n.contains("<include> は MyBatis では使えず")),
                scripted.notes().toString());
        assertTrue(r.warnings().stream().anyMatch(w -> w.contains("<script> の中の <include>")), r.warnings().toString());
    }

    @Test
    void unknownElementIsWarned() throws Exception {
        write("m/E.xml", HEAD + "<mapper namespace=\"m.E\">"
                + "<select id=\"bold\">SELECT * FROM t WHERE <b>x = 1</b></select>"
                + "<select id=\"bareWhen\">SELECT * FROM t <when test=\"a\">WHERE a = #{a}</when>"
                + "<otherwise>ORDER BY id</otherwise></select></mapper>");
        LoadResult r = load();
        // MyBatis は読み込みに失敗する要素。SQL は中の文字で表示する
        assertEquals("SELECT * FROM t WHERE x = 1", get(r, "m.E.bold").searchText());
        assertEquals(1, r.warnings().stream().filter(w -> w.contains("<b> は MyBatis の SQL の中では使えない")).count(),
                r.warnings().toString());
        // choose の外の when と otherwise は、mapper XML では DTD の検証で読み込みエラーになるので警告する
        assertEquals("SELECT * FROM t WHERE a = #{a} ORDER BY id", get(r, "m.E.bareWhen").searchText());
        assertTrue(get(r, "m.E.bareWhen").annotatedSql().contains("IF a"), get(r, "m.E.bareWhen").annotatedSql());
        assertEquals(1, r.warnings().stream().filter(w -> w.contains("choose の外の <when>")).count(),
                r.warnings().toString());
        assertEquals(1, r.warnings().stream().filter(w -> w.contains("choose の外の <otherwise>")).count(),
                r.warnings().toString());
        assertEquals(3, r.warnings().size(), r.warnings().toString());
    }

    @Test
    void bareWhenInScriptIsAccepted() throws Exception {
        write("p/M.java", """
                package p;
                import org.apache.ibatis.annotations.*;
                public interface M {
                    @Select("<script>SELECT * FROM t <when test='a != null'>WHERE a = #{a}</when></script>")
                    Object bare(Object a);
                }
                """);
        LoadResult r = load();
        assertEquals("SELECT * FROM t WHERE a = #{a}", get(r, "p.M.bare").searchText());
        // <script> は DTD で検証しないので、MyBatis は choose の外の when を if と同じに扱う
        assertTrue(r.warnings().isEmpty(), r.warnings().toString());
    }

    @Test
    void mapperWithoutDoctypeIsWarned() throws Exception {
        write("m/N.xml", "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
                + "<mapper namespace=\"m.N\"><select id=\"s\">SELECT 1</select></mapper>");
        LoadResult r = load();
        assertEquals("SELECT 1", get(r, "m.N.s").searchText());
        assertEquals(1, r.warnings().stream().filter(w -> w.contains("DOCTYPE がありません")).count(),
                r.warnings().toString());
    }

    @Test
    void deeplyNestedSqlDoesNotStopLoading() {
        String deep = "SELECT " + "(".repeat(3000) + "1" + ")".repeat(3000) + " FROM t";
        SqlAnalysis a = SqlAnalyzer.analyze(List.of(deep), deep, "SELECT");
        // 構文解析できなくても、例外にせず、テーブルを推定した結果を返す
        assertFalse(a.tables().isEmpty(), a.toString());
    }
}
