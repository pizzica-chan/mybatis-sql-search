package mybatissqlsearch.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import mybatissqlsearch.model.LoadResult;
import mybatissqlsearch.model.SqlStatement;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Provider がほかのクラスや親クラスのメソッドで組み立てる SQL と、SQL の全体を ${sql} で受け取る文の、
 * テーブルと列を漏らさないかを確かめる
 */
class ProviderHelpersTest {

    @TempDir
    Path dir;

    private LoadResult result;

    private void write(String relative, String text) throws Exception {
        Path p = dir.resolve(relative);
        Files.createDirectories(p.getParent());
        Files.writeString(p, text, StandardCharsets.UTF_8);
    }

    @BeforeEach
    void setUp() throws Exception {
        write("q/sql/BaseProvider.java", """
                package q.sql;
                import org.apache.ibatis.jdbc.SQL;
                public abstract class BaseProvider {
                    protected String table() { return "base_t"; }
                    public String inheritedList() { return "SELECT * FROM " + table(); }
                    protected String selectIds() { return "SELECT id FROM " + table(); }
                    protected void softDelete(SQL sql) { sql.WHERE("deleted = 0"); }
                }
                """);
        write("q/sql/Conditions.java", """
                package q.sql;
                import org.apache.ibatis.jdbc.SQL;
                public final class Conditions {
                    public static void tenant(SQL sql) { sql.WHERE("tenant_id = #{tenantId}"); }
                    public static String cols() { return "id, name"; }
                    public static String selectAll(String t) { return "SELECT * FROM " + t; }
                    public static SQL base(String t) { return new SQL().SELECT("*").FROM(t); }
                }
                """);
        write("q/sql/ItemProvider.java", """
                package q.sql;
                import static q.sql.Conditions.cols;
                import org.apache.ibatis.jdbc.SQL;
                public class ItemProvider extends BaseProvider {
                    @Override protected String table() { return "items"; }
                    public String overridden() { return selectIds() + " WHERE x = 1"; }
                    public String otherClass() { return Conditions.selectAll("helper_t"); }
                    public String staticImport() { return "SELECT " + cols() + " FROM si_t"; }
                    public String parentTable() { return "SELECT * FROM " + super.table(); }
                    public String builderHelper() {
                        SQL sql = new SQL().SELECT("*").FROM("bh_t");
                        Conditions.tenant(sql);
                        softDelete(sql);
                        return sql.toString();
                    }
                    public String builderFromHelper() {
                        return Conditions.base("bf_t").WHERE("x = 1").toString();
                    }
                }
                """);
        write("q/m/ItemMapper.java", """
                package q.m;
                import java.util.List;
                import org.apache.ibatis.annotations.SelectProvider;
                import q.sql.ItemProvider;
                public interface ItemMapper {
                    @SelectProvider(type = ItemProvider.class, method = "otherClass") List<Object> otherClass();
                    @SelectProvider(type = ItemProvider.class, method = "staticImport") List<Object> staticImport();
                    @SelectProvider(type = ItemProvider.class, method = "parentTable") List<Object> parentTable();
                    @SelectProvider(type = ItemProvider.class, method = "inheritedList") List<Object> inheritedList();
                    @SelectProvider(type = ItemProvider.class, method = "overridden") List<Object> overridden();
                    @SelectProvider(type = ItemProvider.class, method = "builderHelper") List<Object> builderHelper();
                    @SelectProvider(type = ItemProvider.class, method = "builderFromHelper")
                    List<Object> builderFromHelper();
                }
                """);
        write("q/m/Raw.xml", """
                <?xml version="1.0" encoding="UTF-8"?>
                <!DOCTYPE mapper PUBLIC "-//mybatis.org//DTD Mapper 3.0//EN" "https://mybatis.org/dtd/mybatis-3-mapper.dtd">
                <mapper namespace="q.m.RawMapper">
                  <select id="run" resultType="map">${sql}</select>
                </mapper>
                """);
        write("q/m/RawMapper.java", """
                package q.m;
                import org.apache.ibatis.annotations.Param;
                public interface RawMapper {
                    java.util.List<Object> run(@Param("sql") String sql);
                }
                """);
        write("q/s/Report.java", """
                package q.s;
                import q.m.RawMapper;
                public class Report {
                    private static final String BASE = "SELECT r.id, r.total FROM report_daily r";
                    private RawMapper raw;
                    public Object daily() { return raw.run(BASE + " WHERE r.day = CURRENT_DATE"); }
                    public Object purge() { return raw.run("DELETE FROM report_tmp"); }
                    public Object any(String q) { return raw.run(q); }
                }
                """);
        result = MapperScanner.load(dir, null, true);
    }

    private SqlStatement get(String fullId) {
        return result.statements().stream().filter(s -> s.fullId().equals(fullId)).findFirst()
                .orElseThrow(() -> new AssertionError("文がありません: " + fullId));
    }

    @Test
    void helperMethodsInOtherClassesAreRead() {
        assertEquals("SELECT * FROM helper_t", get("q.m.ItemMapper.otherClass").plainSql());
        assertEquals("SELECT id, name FROM si_t", get("q.m.ItemMapper.staticImport").plainSql());
        assertEquals("SELECT * FROM base_t", get("q.m.ItemMapper.parentTable").plainSql());
    }

    @Test
    void methodsOverriddenInTheProviderClassAreUsed() {
        // 親クラスのメソッドから呼ぶ table() も、Java と同じく Provider のクラスで上書きしたものを使う
        assertEquals("SELECT * FROM items", get("q.m.ItemMapper.inheritedList").plainSql());
        assertEquals("SELECT id FROM items WHERE x = 1", get("q.m.ItemMapper.overridden").plainSql());
    }

    @Test
    void builderHelpersInOtherClassesAreRead() {
        assertEquals("SELECT *\nFROM bh_t\nWHERE (tenant_id = #{tenantId} AND deleted = 0)",
                get("q.m.ItemMapper.builderHelper").plainSql());
        assertEquals("SELECT *\nFROM bf_t\nWHERE (x = 1)", get("q.m.ItemMapper.builderFromHelper").plainSql());
    }

    @Test
    void wholeSqlStatementsUseTheSqlCallersPass() {
        SqlStatement s = get("q.m.RawMapper.run");
        assertEquals("report_daily(R), report_tmp(D)", s.tables());
        assertTrue(s.analysis().columns().containsKey("report_daily.total"));
        assertTrue(s.notes().stream().anyMatch(n -> n.contains("呼び出し元が渡す SQL（2 通り）")), s.notes().toString());
    }
}
