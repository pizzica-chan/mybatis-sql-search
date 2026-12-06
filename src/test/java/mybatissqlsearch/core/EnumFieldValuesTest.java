package mybatissqlsearch.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import mybatissqlsearch.model.LoadResult;
import mybatissqlsearch.model.SqlStatement;
import mybatissqlsearch.model.SqlVariable;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * 並び順の列のように、enum の定数のフィールド（Sort.NAME.column、Sort.NAME.getColumn()）で渡す値を、
 * ${...} の値（VariableTracer）と Provider の SQL（ExprEvaluator）の両方が読むことを確かめる
 */
class EnumFieldValuesTest {

    @TempDir
    static Path dir;
    private static LoadResult result;

    private static final List<String> IDS = List.of("field", "getter", "variable", "variableGetter", "lombok",
            "initializer", "notFinal", "overridden");

    private static void write(String relative, String text) throws Exception {
        Path p = dir.resolve(relative);
        Files.createDirectories(p.getParent());
        Files.writeString(p, text, StandardCharsets.UTF_8);
    }

    @BeforeAll
    static void load() throws Exception {
        StringBuilder xml = new StringBuilder("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
                + "<!DOCTYPE mapper PUBLIC \"-//mybatis.org//DTD Mapper 3.0//EN\" "
                + "\"https://mybatis.org/dtd/mybatis-3-mapper.dtd\">\n<mapper namespace=\"m.SortMapper\">");
        StringBuilder java = new StringBuilder("""
                package m;
                import org.apache.ibatis.annotations.Param;
                import org.apache.ibatis.annotations.SelectProvider;
                public interface SortMapper {
                    @SelectProvider(type = s.Prov.class, method = "byField") Object provField();
                    @SelectProvider(type = s.Prov.class, method = "byGetter") Object provGetter();
                    @SelectProvider(type = s.Prov.class, method = "byName") Object provName();
                """);
        for (String id : IDS) {
            xml.append("<select id=\"").append(id).append("\">SELECT * FROM t ORDER BY ${col}</select>");
            java.append(" Object ").append(id).append("(@Param(\"col\") String col);");
        }
        write("m/SortMapper.xml", xml.append("</mapper>").toString());
        write("m/SortMapper.java", java.append(" }").toString());
        write("s/Sort.java", """
                package s;
                public enum Sort {
                    NAME("name"), DATE("created_at");
                    public final String column;
                    public final String fixed = "fixed_col";
                    public String loose;
                    Sort(String column) { this.column = column; }
                    public String getColumn() { return column; }
                }
                """);
        write("s/LSort.java", """
                package s;
                import lombok.Getter;
                @Getter
                public enum LSort {
                    A("la"), B("lb");
                    private final String col;
                    LSort(String col) { this.col = col; }
                }
                """);
        write("s/BSort.java", """
                package s;
                public enum BSort {
                    A("ba") { @Override public String col() { return "other"; } }, B("bb");
                    private final String c;
                    BSort(String c) { this.c = c; }
                    public String col() { return c; }
                }
                """);
        write("s/Svc.java", """
                package s;
                import m.SortMapper;
                public class Svc {
                    private SortMapper mapper;
                    public void a() { mapper.field(Sort.NAME.column); }
                    public void b() { mapper.getter(Sort.DATE.getColumn()); }
                    public void c(Sort sort) { mapper.variable(sort.column); }
                    public void d(Sort sort) { mapper.variableGetter(sort.getColumn()); }
                    public void e() { mapper.lombok(LSort.B.getCol()); }
                    public void f() { mapper.initializer(Sort.NAME.fixed); }
                    public void g() { mapper.notFinal(Sort.NAME.loose); }
                    public void h(BSort b) { mapper.overridden(b.col()); }
                }
                """);
        write("s/Prov.java", """
                package s;
                public class Prov {
                    public String byField() { return "SELECT * FROM t1 ORDER BY " + Sort.NAME.column; }
                    public String byGetter() { return "SELECT * FROM t2 ORDER BY " + Sort.DATE.getColumn(); }
                    public String byName() { return "SELECT * FROM t3 ORDER BY " + Sort.DATE.name(); }
                }
                """);
        result = MapperScanner.load(dir, null, true);
    }

    private static SqlStatement statement(String id) {
        return result.statements().stream().filter(x -> x.id().equals(id)).findFirst()
                .orElseThrow(() -> new AssertionError("文がありません: " + id));
    }

    private static SqlVariable.Site site(String id) {
        List<SqlVariable> vars = statement(id).variables();
        assertEquals(1, vars.size(), id);
        assertEquals(1, vars.get(0).sites().size(), id);
        return vars.get(0).sites().get(0);
    }

    private static List<String> values(String id) {
        SqlVariable.Site s = site(id);
        assertEquals(SqlVariable.Kind.CONSTANT, s.kind(), id + ": " + s.detail());
        return s.values();
    }

    @Test
    void constantsOfAnEnumGiveTheirFieldValues() {
        assertEquals(List.of("name"), values("field"));
        assertEquals(List.of("created_at"), values("getter"));
        assertEquals(List.of("lb"), values("lombok"));
        assertEquals(List.of("fixed_col"), values("initializer"));
        // 値を書いた所は、定数の引数
        assertEquals(Path.of("s", "Sort.java").toString(), site("field").originPath());
    }

    @Test
    void variablesOfAnEnumTypeGiveEveryConstant() {
        assertEquals(List.of("name", "created_at"), values("variable"));
        assertEquals(List.of("name", "created_at"), values("variableGetter"));
    }

    @Test
    void fieldsThatCanChangeAreNotTraced() {
        assertEquals(SqlVariable.Kind.UNKNOWN, site("notFinal").kind());
        assertTrue(site("notFinal").detail().contains("final"), site("notFinal").detail());
        // 定数 A がメソッドを上書きしているので、col() の値は 1 つに決まらない
        assertEquals(SqlVariable.Kind.UNKNOWN, site("overridden").kind());
    }

    @Test
    void providersReadTheSameEnumFields() {
        assertEquals("SELECT * FROM t1 ORDER BY name", statement("provField").plainSql());
        assertEquals("SELECT * FROM t2 ORDER BY created_at", statement("provGetter").plainSql());
        assertEquals("SELECT * FROM t3 ORDER BY DATE", statement("provName").plainSql());
    }
}
