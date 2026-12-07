package mybatissqlsearch.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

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
 * Java 14 以降の書き方（レコード、switch 式、レコードのパターン）を、呼び出し元、呼び出しの木、${...} の値、
 * Provider の SQL で読むことを確かめる
 */
class ModernSyntaxTest {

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
        write("m/UserMapper.xml", """
                <?xml version="1.0" encoding="UTF-8"?>
                <!DOCTYPE mapper PUBLIC "-//mybatis.org//DTD Mapper 3.0//EN" "https://mybatis.org/dtd/mybatis-3-mapper.dtd">
                <mapper namespace="m.UserMapper">
                  <select id="sorted" resultType="long">SELECT id FROM users ORDER BY ${col}</select>
                </mapper>
                """);
        write("m/UserMapper.java", """
                package m;
                import org.apache.ibatis.annotations.Param;
                import org.apache.ibatis.annotations.Select;
                import org.apache.ibatis.annotations.SelectProvider;
                public interface UserMapper {
                    boolean ARCHIVE = false;
                    Object sorted(@Param("col") String col);
                    @SelectProvider(type = Prov.class, method = "bySwitch") Object bySwitch(@Param("k") int k);
                    @SelectProvider(type = Prov.class, method = "byYield") Object byYield(@Param("k") int k);
                    @SelectProvider(type = Prov.class, method = "byCondition") Object byCondition(@Param("b") boolean b);
                    @Select(ARCHIVE ? "SELECT * FROM archive_t" : "SELECT * FROM live_t") Object annotated();
                }
                """);
        write("m/Prov.java", """
                package m;
                public class Prov {
                    public static String bySwitch(int k) {
                        String t = switch (k) { case 1 -> "one_t"; default -> "other_t"; };
                        return "SELECT * FROM " + t;
                    }
                    public static String byYield(int k) {
                        return "SELECT * FROM " + switch (k) { case 1: yield "first_t"; default: yield "rest_t"; };
                    }
                    public static String byCondition(boolean b) { return "SELECT * FROM " + (b ? "yes_t" : "no_t"); }
                }
                """);
        write("s/Repo.java", """
                package s;
                import m.UserMapper;
                public record Repo(UserMapper mapper) {
                    public Object all() { return mapper.sorted("rec"); }
                    public Object viaAccessor() { return mapper().sorted("acc"); }
                }
                """);
        write("s/Svc.java", """
                package s;
                import m.UserMapper;
                public class Svc {
                    private UserMapper userMapper;
                    private Repo repo;
                    public void sw(int k) {
                        String col = switch (k) { case 1 -> "name"; case 2 -> { yield "age"; } default -> "id"; };
                        userMapper.sorted(col);
                    }
                    public void viaRecord() { repo.mapper().sorted("x"); }
                    public void inSwitch(int k) {
                        switch (k) { case 1 -> userMapper.sorted("s1"); default -> { } }
                    }
                    public void pattern(Object o) {
                        if (o instanceof Repo(UserMapper m)) { m.sorted("pat"); }
                    }
                }
                """);
        result = MapperScanner.load(dir, null, true);
        graph = CallGraph.build(new JavaSources(dir, result.sourceFiles(), w -> { }), result.sourceFiles(), n -> { });
    }

    private static SqlStatement statement(String id) {
        return result.statements().stream().filter(s -> s.id().equals(id)).findFirst().orElseThrow();
    }

    @Test
    void callsFromRecordsAndSwitches() {
        SqlStatement s = statement("sorted");
        List<String> callers = List.of("Repo.all", "Repo.viaAccessor", "Svc.sw", "Svc.viaRecord", "Svc.inSwitch",
                "Svc.pattern");
        assertEquals(callers, s.callers().stream().map(c -> c.method()).toList());
        assertEquals(callers, graph.callsTo("m.UserMapper", "sorted").stream()
                .map(c -> graph.method(c.from()).displayName()).toList());
        // switch 式の ${...} の値はすべての case の値
        assertEquals(List.of("name", "age", "id"), s.variables().get(0).sites().stream()
                .filter(x -> x.method().equals("Svc.sw")).findFirst().orElseThrow().values());
        // 直す前は、レコードの成分の取り出し（repo.mapper()）の型が決まらず、呼び出し元に入っているのに警告に出ていた
        assertTrue(result.warnings().stream().noneMatch(w -> w.contains("Svc.java:10")), result.warnings().toString());
    }

    @Test
    void providerUsesOneValueAndSaysSo() {
        // 直す前は switch 式を ${switch(k) ...} のまま残していた
        assertEquals("SELECT * FROM one_t", statement("bySwitch").plainSql());
        assertEquals("SELECT * FROM first_t", statement("byYield").plainSql());
        assertEquals("SELECT * FROM yes_t", statement("byCondition").plainSql());
        assertEquals("SELECT * FROM archive_t", statement("annotated").plainSql());
        for (String id : List.of("bySwitch", "byYield", "byCondition", "annotated")) {
            assertTrue(statement(id).notes().stream().anyMatch(n -> n.contains("ほかの値で使うテーブルと列は入っていません")),
                    id + ": " + statement(id).notes());
        }
    }
}
