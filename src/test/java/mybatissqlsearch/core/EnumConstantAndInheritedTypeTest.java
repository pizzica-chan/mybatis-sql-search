package mybatissqlsearch.core;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import mybatissqlsearch.javasrc.CallGraph;
import mybatissqlsearch.javasrc.JavaSources;
import mybatissqlsearch.model.LoadResult;
import mybatissqlsearch.model.SqlStatement;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * enum の定数の引数に書いた呼び出し（xxl-job の DO_NOTHING(I18nUtil.getString("..."))）と、親クラスで宣言した入れ子のクラスを
 * 子クラスで名前だけで書いたもの（JeecgBoot の QueryTable）を、呼び出しの木と ${...} の値と呼び出し元で読むことを確かめる
 */
class EnumConstantAndInheritedTypeTest {

    @TempDir
    static Path dir;
    private static LoadResult result;
    private static CallGraph graph;

    private static void write(String relative, String text) throws Exception {
        Path p = dir.resolve(relative);
        Files.createDirectories(p.getParent());
        Files.writeString(p, text, StandardCharsets.UTF_8);
    }

    @BeforeAll
    static void load() throws Exception {
        write("u/I18n.java", "package u; public class I18n { public static String get(String k) { return k; } }");
        write("u/Strategy.java", """
                package u;
                public enum Strategy {
                    NOTHING(I18n.get("a")),
                    ONCE(I18n.get("b")) {
                        @Override public String run() { return I18n.get("c"); }
                    },
                    PLAIN;
                    private final String title;
                    Strategy() { this("d"); }
                    Strategy(String title) { this.title = title; }
                    public String run() { return title; }
                }
                """);
        write("a/BaseDao.xml", """
                <?xml version="1.0" encoding="UTF-8"?>
                <!DOCTYPE mapper PUBLIC "-//mybatis.org//DTD Mapper 3.0//EN" "https://mybatis.org/dtd/mybatis-3-mapper.dtd">
                <mapper namespace="a.BaseDao$ItemMapper">
                  <select id="sorted" resultType="long">SELECT id FROM items ORDER BY ${col}</select>
                </mapper>
                """);
        write("a/BaseDao.java", """
                package a;
                import org.apache.ibatis.annotations.Param;
                public abstract class BaseDao {
                    public interface ItemMapper {
                        Object sorted(@Param("col") String col);
                    }
                    protected static class Cols {
                        public static final String NAME = "item_name";
                    }
                    protected static class QueryTable {
                        public void addField(String f) { }
                    }
                }
                """);
        write("b/ItemDao.java", """
                package b;
                import a.BaseDao;
                public class ItemDao extends BaseDao {
                    private ItemMapper mapper;
                    public Object sort() { return mapper.sorted(Cols.NAME); }
                    public void parse() {
                        QueryTable table = new QueryTable();
                        table.addField("x");
                    }
                }
                """);
        result = MapperScanner.load(dir, null, true);
        graph = CallGraph.build(new JavaSources(dir, result.sourceFiles(), w -> { }), result.sourceFiles(), n -> { });
    }

    private static List<String> graphCallers(String type, String method) {
        return graph.callsTo(type, method).stream()
                .map(c -> graph.method(c.from()).displayName() + ":" + c.line()).toList();
    }

    @Test
    void callsInEnumConstantsRunInTheStaticInitializer() {
        assertEquals(List.of("Strategy（static の初期化）:3", "Strategy（static の初期化）:4", "Strategy.run:5"),
                graphCallers("u.I18n", "get"));
        // 定数を作るときのコンストラクターの呼び出しも、static の初期化から呼ぶ
        assertEquals(List.of("Strategy（static の初期化）:3", "Strategy（static の初期化）:4", "Strategy（static の初期化）:7",
                "Strategy.Strategy:9"), graphCallers("u.Strategy", "<init>"));
    }

    @Test
    void nestedTypesDeclaredInParentClasses() {
        assertEquals(List.of("ItemDao.parse:8"), graphCallers("a.BaseDao.QueryTable", "addField"));
        SqlStatement s = result.statements().stream().filter(x -> x.id().equals("sorted")).findFirst().orElseThrow();
        assertEquals(List.of("ItemDao.sort"), s.callers().stream().map(c -> c.method()).toList());
        assertEquals(List.of("item_name"), s.variables().get(0).sites().get(0).values());
    }
}
