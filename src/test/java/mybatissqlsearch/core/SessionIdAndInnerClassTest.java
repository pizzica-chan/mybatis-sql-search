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
import mybatissqlsearch.model.SqlVariable;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * SqlSession に渡す文の id の一部を条件演算子で選ぶ書き方と、id の値が決まらない呼び出しの警告、
 * 外側のオブジェクトから作った内部クラス（holder.new Inner()）のメソッドの呼び出しを確かめる
 */
class SessionIdAndInnerClassTest {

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
                  <select id="findAll" resultType="map">SELECT * FROM users ORDER BY ${col}</select>
                  <select id="findMine" resultType="map">SELECT * FROM users WHERE id = 1 ORDER BY ${col}</select>
                  <select id="partial" resultType="map">SELECT * FROM partial_t</select>
                  <select id="inner" resultType="map">SELECT * FROM inner_t</select>
                  <select id="wrapped" resultType="map">SELECT * FROM wrapped_t</select>
                </mapper>
                """);
        write("m/UserMapper.java", "package m; public interface UserMapper { Object inner(); }");
        write("s/Dao.java", """
                package s;
                import org.apache.ibatis.session.SqlSession;
                public class Dao {
                    private static final String NS = "m.UserMapper.";
                    private SqlSession session;
                    Object choose(boolean admin) { return session.selectList(NS + (admin ? "findAll" : "findMine"), "name"); }
                    Object partial(String name) { return session.selectList(NS + (name != null ? name : "partial")); }
                    Object byType(Class<?> type) { return session.selectList(idOf(type)); }
                    Object list(String id) { return session.selectList(NS + id); }
                    Object useList() { return list("wrapped"); }
                    String idOf(Class<?> type) { return type.getName(); }
                }
                """);
        write("s/Holder.java", """
                package s;
                import m.UserMapper;
                public class Holder {
                    UserMapper mapper;
                    public class Inner { public Object run() { return mapper.inner(); } }
                }
                """);
        write("s/Api.java", """
                package s;
                public class Api {
                    private Holder holder;
                    public Object a() { return holder.new Inner().run(); }
                    public Object b() { Holder.Inner i = holder.new Inner(); return i.run(); }
                    public Object c() { var i = holder.new Inner(); return i.run(); }
                    public Object d() { return new Holder().new Inner().run(); }
                    public Object e() { return this.holder.new Inner().run(); }
                }
                """);
        result = MapperScanner.load(dir, null, true);
        graph = CallGraph.build(new JavaSources(dir, result.sourceFiles(), w -> { }), result.sourceFiles(), n -> { });
    }

    private static SqlStatement statement(String id) {
        return result.statements().stream().filter(x -> x.id().equals(id)).findFirst()
                .orElseThrow(() -> new AssertionError("文がありません: " + id));
    }

    private static List<String> callers(String id) {
        return statement(id).callers().stream().map(c -> c.method()).toList();
    }

    @Test
    void conditionalInsideTheConcatenatedIdCallsBothStatements() {
        assertEquals(List.of("Dao.choose"), callers("findAll"));
        assertEquals(List.of("Dao.choose"), callers("findMine"));
        // ${...} の値も、条件演算子で選ぶ両方の文で、呼び出し元から読む
        for (String id : List.of("findAll", "findMine")) {
            SqlVariable v = statement(id).variables().get(0);
            assertEquals(List.of("name"), v.sites().get(0).values(), id);
        }
    }

    @Test
    void undeterminedIdsAreWarned() {
        // 決まる方の id は呼び出し元にし、決まらない方があることと、id の全体が決まらない呼び出しを警告に出す
        assertEquals(List.of("Dao.partial"), callers("partial"));
        List<String> warnings = result.warnings().stream()
                .filter(w -> w.startsWith("文の id の値が決まらない SqlSession の呼び出し")).toList();
        assertEquals(1, warnings.size(), result.warnings().toString());
        assertTrue(warnings.get(0).contains("2 か所"), warnings.get(0));
        assertTrue(warnings.get(0).contains("Dao.java:7") && warnings.get(0).contains("Dao.java:8"), warnings.get(0));
        // id を引数で受け取って渡す共通の DAO のメソッドは、呼び出し元で id を読むので警告しない
        assertEquals(List.of("Dao.useList"), callers("wrapped"));
    }

    @Test
    void innerClassCreatedFromAnOuterObject() {
        assertEquals(List.of("Inner.run"), callers("inner"));
        List<String> run = graph.callsTo("m.UserMapper", "inner").stream()
                .map(c -> graph.method(c.from()).displayName()).toList();
        assertEquals(List.of("Holder.Inner.run"), run);
        int inner = graph.callsTo("m.UserMapper", "inner").get(0).from();
        List<String> api = graph.callersOf(inner).stream().map(c -> graph.method(c.from()).displayName())
                .distinct().sorted().toList();
        assertEquals(List.of("Api.a", "Api.b", "Api.c", "Api.d", "Api.e"), api);
    }
}
