package mybatissqlsearch.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Collectors;
import mybatissqlsearch.javasrc.CallGraph;
import mybatissqlsearch.javasrc.JavaSources;
import mybatissqlsearch.javasrc.VariableTracer;
import mybatissqlsearch.model.LoadResult;
import mybatissqlsearch.model.SqlStatement;
import mybatissqlsearch.model.SqlVariable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** SQL に残った ${...} の値を、呼び出し元からたどる処理を確かめる。 */
class VariableTracerTest {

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
        write("a/ItemMapper.xml", HEAD + """
                <mapper namespace="a.ItemMapper">
                  <select id="byTable">SELECT * FROM ${table} WHERE id = #{id}</select>
                  <select id="sorted">SELECT * FROM items ORDER BY ${column} ${dir}</select>
                  <select id="single">SELECT * FROM ${anything}</select>
                  <select id="dto">SELECT * FROM ${q.table}</select>
                  <select id="dtoSingle">SELECT * FROM ${table}</select>
                  <select id="noParam">SELECT * FROM ${schema}.items</select>
                  <select id="missing">SELECT * FROM ${prefix}items</select>
                  <select id="plain">SELECT * FROM items</select>
                </mapper>
                """);
        write("a/ItemMapper.java", """
                package a;

                import java.util.List;
                import java.util.Map;
                import org.apache.ibatis.annotations.Param;

                public interface ItemMapper {
                    List<Map<String, Object>> byTable(@Param("table") String table, @Param("id") long id);
                    List<Map<String, Object>> sorted(@Param("column") String column, @Param("dir") String dir);
                    List<Map<String, Object>> single(String name);
                    List<Map<String, Object>> dto(@Param("q") Query q);
                    List<Map<String, Object>> dtoSingle(Query q);
                    List<Map<String, Object>> noParam();
                    List<Map<String, Object>> missing(@Param("x") String x);
                    List<Map<String, Object>> plain();
                }
                """);
        write("a/Names.java", """
                package a;

                public final class Names {
                    public static final String HISTORY = "items_history";
                    public static final String ARCHIVE = "items_archive";
                    static final String SUFFIX = "2024";
                }
                """);
        write("a/Kind.java", """
                package a;

                public enum Kind { ACTIVE, INACTIVE }
                """);
        write("a/ProvMapper.java", """
                package a;

                import java.util.List;
                import java.util.Map;
                import org.apache.ibatis.annotations.Param;
                import org.apache.ibatis.annotations.SelectProvider;

                public interface ProvMapper {
                    @SelectProvider(type = ProvSql.class, method = "build")
                    List<Map<String, Object>> prov(@Param("table") String table, @Param("limit") int limit);
                }
                """);
        write("a/ProvSql.java", """
                package a;

                import org.apache.ibatis.annotations.Param;

                public class ProvSql {
                    public String build(@Param("table") String table) {
                        return "SELECT * FROM " + table;
                    }
                }
                """);
        write("a/ItemService.java", """
                package a;

                import static a.Names.ARCHIVE;

                import org.apache.ibatis.session.SqlSession;

                class ItemService {
                    private static final String TABLE = "items";
                    private final String fixed = "items_fixed";
                    private String mutable = "m";
                    private ItemMapper itemMapper;
                    private ProvMapper provMapper;
                    private SqlSession sqlSession;

                    void a() { itemMapper.byTable("items", 1); }
                    void b() { itemMapper.byTable(TABLE, 2); }
                    void c() { itemMapper.byTable(Names.HISTORY, 3); }
                    void d() { itemMapper.byTable(ARCHIVE, 4); }
                    void e(boolean old) { itemMapper.byTable(old ? "items_old" : "items", 5); }
                    void f(String t) { itemMapper.byTable(t, 6); }
                    void g() { String t = "items_" + Names.SUFFIX; itemMapper.byTable(t, 7); }
                    void h() { String t = "x"; t += "y"; itemMapper.byTable(t, 8); }
                    void i() { itemMapper.byTable(mutable, 9); }
                    void j() { itemMapper.byTable(Kind.ACTIVE.name().toLowerCase(), 10); }
                    void k() { itemMapper.byTable(compute(), 11); }
                    void l() { itemMapper.byTable(this.fixed, 12); }
                    void m() { itemMapper.sorted("name", Kind.INACTIVE.name()); }
                    void n() { itemMapper.single("users"); }
                    void o() { sqlSession.selectList("a.ItemMapper.single", "sess_table"); }
                    void p() { provMapper.prov(Names.HISTORY, 10); }
                    String compute() { return "z"; }
                }
                """);
        write("a/ItemController.java", """
                package a;

                class ItemController {
                    private ItemService itemService;

                    void list() { itemService.f("items_from_controller"); }
                    void other(String name) { itemService.f(name); }
                }
                """);
        result = MapperScanner.load(dir, null);
    }

    private SqlStatement get(String fullId) {
        return result.statements().stream().filter(s -> s.fullId().equals(fullId)).findFirst()
                .orElseThrow(() -> new AssertionError("文がありません: " + fullId));
    }

    private static SqlVariable var(SqlStatement s, String name) {
        return s.variables().stream().filter(v -> v.name().equals(name)).findFirst()
                .orElseThrow(() -> new AssertionError("変数がありません: " + name + " " + s.variables()));
    }

    /** 呼び出し元のメソッドごとの値。定数は値を | でつなぎ、引数は「引数 名前」、決まらなければ「?」 */
    private static String byMethod(SqlVariable v) {
        return v.sites().stream().map(s -> s.method().replaceFirst("^.*\\.", "") + "=" + switch (s.kind()) {
            case CONSTANT -> String.join("|", s.values());
            case PARAMETER -> "引数 " + s.detail();
            case UNKNOWN -> "?";
        }).collect(Collectors.joining(", "));
    }

    @Test
    void readsConstantsPassedByTheCallers() {
        SqlVariable table = var(get("a.ItemMapper.byTable"), "table");
        assertEquals("table", table.param());
        assertEquals("", table.note());
        assertEquals("a=items, b=items, c=items_history, d=items_archive, e=items_old|items, f=引数 t, "
                + "g=items_2024, h=?, i=?, j=active, k=?, l=items_fixed", byMethod(table));
    }

    @Test
    void doesNotGuessValuesThatTheSourceDoesNotDecide() {
        SqlVariable table = var(get("a.ItemMapper.byTable"), "table");
        SqlVariable.Site reassigned = table.sites().stream().filter(s -> s.method().endsWith(".h")).findFirst()
                .orElseThrow();
        assertTrue(reassigned.detail().contains("足している"), reassigned.detail());
        SqlVariable.Site field = table.sites().stream().filter(s -> s.method().endsWith(".i")).findFirst()
                .orElseThrow();
        assertTrue(field.detail().contains("final でない"), field.detail());
        SqlVariable.Site call = table.sites().stream().filter(s -> s.method().endsWith(".k")).findFirst()
                .orElseThrow();
        assertTrue(call.detail().contains("上書きできる"), call.detail());
    }

    @Test
    void recordsWhereTheConstantIsWritten() {
        SqlVariable table = var(get("a.ItemMapper.byTable"), "table");
        SqlVariable.Site other = table.sites().stream().filter(s -> s.method().endsWith(".c")).findFirst()
                .orElseThrow();
        assertEquals("a/Names.java:4", other.originPath().replace('\\', '/') + ":" + other.originLine());
        assertEquals("Names.HISTORY", other.expr());
    }

    @Test
    void bindsEachVariableToTheMatchingParameter() {
        SqlStatement sorted = get("a.ItemMapper.sorted");
        assertEquals("m=name", byMethod(var(sorted, "column")));
        assertEquals("m=INACTIVE", byMethod(var(sorted, "dir")));
    }

    @Test
    void aSingleSimpleParameterIsUsedWhateverTheName() {
        // MyBatis は @Param の無い 1 つの String の引数を、${...} の名前に関係なく使う。SqlSession に渡す値も同じ
        assertEquals("n=users, o=sess_table", byMethod(var(get("a.ItemMapper.single"), "anything")));
    }

    @Test
    void explainsVariablesThatAreNotTraced() {
        assertTrue(var(get("a.ItemMapper.dto"), "q.table").note().contains("中の値"));
        assertTrue(var(get("a.ItemMapper.dtoSingle"), "table").note().contains("プロパティ"));
        assertTrue(var(get("a.ItemMapper.noParam"), "schema").note().contains("引数が無い"));
        assertTrue(var(get("a.ItemMapper.missing"), "prefix").note().contains("この名前はありません"));
        assertEquals(List.of(), get("a.ItemMapper.plain").variables());
    }

    @Test
    void tracesTheArgumentsOfProviderMethods() {
        SqlVariable table = var(get("a.ProvMapper.prov"), "table");
        assertEquals("table", table.param());
        assertEquals("p=items_history", byMethod(table));
    }

    @Test
    void canBeTurnedOff() throws Exception {
        LoadResult off = MapperScanner.load(dir, null, false);
        assertTrue(off.statements().stream().allMatch(s -> s.variables().isEmpty()));
    }

    @Test
    void anonymousClassesDoNotMixUpVariables() throws Exception {
        write("a/Anon.java", """
                package a;

                import java.util.function.Consumer;

                class Anon {
                    private static final String table = "field_table";
                    private ItemMapper itemMapper;

                    void run(String outer) {
                        String table = "local_table";
                        Runnable r = new Runnable() {
                            public void run() { itemMapper.byTable(table, 1); }
                        };
                        Consumer<String> c = new Consumer<String>() {
                            public void accept(String inner) { itemMapper.byTable(inner, 2); }
                        };
                    }

                    void caller() { run("from_caller"); }
                }
                """);
        LoadResult r = MapperScanner.load(dir, null);
        SqlStatement s = r.statements().stream().filter(x -> x.fullId().equals("a.ItemMapper.byTable")).findFirst()
                .orElseThrow();
        List<SqlVariable.Site> sites = var(s, "table").sites().stream()
                .filter(x -> x.relativePath().replace('\\', '/').equals("a/Anon.java")).toList();
        // 無名クラスの中の table は、外側のメソッドのローカル変数。同じ名前のフィールドの値ではない
        SqlVariable.Site captured = sites.stream().filter(x -> x.expr().equals("table")).findFirst().orElseThrow();
        assertEquals(List.of("local_table"), captured.values(), captured.toString());
        // 無名クラスのメソッドの引数は、外側のメソッドの引数ではないので、外側のメソッドの呼び出し元からはたどらない
        SqlVariable.Site inner = sites.stream().filter(x -> x.expr().equals("inner")).findFirst().orElseThrow();
        assertEquals(SqlVariable.Kind.UNKNOWN, inner.kind(), inner.toString());
        JavaSources sources = new JavaSources(dir, r.sourceFiles(), w -> { });
        CallGraph graph = CallGraph.build(sources, r.sourceFiles(), n -> { });
        Path file = dir.resolve("a/Anon.java");
        CallGraph.Method outer = graph.methodAt(file, inner.line());
        assertEquals(-1, new VariableTracer(sources).paramIndex(file, inner.line(), outer.line(), "inner"));
    }

    @Test
    void followsAParameterToTheCallersOfTheMethod() {
        SqlVariable.Site f = var(get("a.ItemMapper.byTable"), "table").sites().stream()
                .filter(s -> s.kind() == SqlVariable.Kind.PARAMETER).findFirst().orElseThrow();
        Path file = dir.resolve(f.relativePath());
        JavaSources sources = new JavaSources(dir, result.sourceFiles(), w -> { });
        CallGraph graph = CallGraph.build(sources, result.sourceFiles(), n -> { });
        VariableTracer tracer = new VariableTracer(sources);
        CallGraph.Method method = graph.methodAt(file, f.line());
        int index = tracer.paramIndex(file, f.line(), method.line(), f.detail());
        assertEquals(0, index);
        List<String> up = graph.callersOf(method.id()).stream().flatMap(cs -> {
            CallGraph.Method from = graph.method(cs.from());
            return tracer.argumentsAt(from.file(), cs.line(), from.displayName(), method.name(), false, "",
                    method.params(), method.varargs(), index).stream();
        }).map(s -> s.method() + "=" + (s.kind() == SqlVariable.Kind.CONSTANT ? s.values().get(0)
                : s.kind() + " " + s.detail())).toList();
        assertEquals(List.of("ItemController.list=items_from_controller", "ItemController.other=PARAMETER name"),
                up);
    }
}
