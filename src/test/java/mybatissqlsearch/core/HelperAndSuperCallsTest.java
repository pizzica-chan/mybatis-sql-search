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
 * 引数に渡したクラスの型を返すヘルパー（SpringUtils.getBean(UserMapper.class) のような &lt;T&gt; T bean(Class&lt;T&gt;)）と、
 * 渡した値と同じ型を返すヘルパー（&lt;T&gt; T getAopProxy(T invoker)）と、super.フィールド からの mapper の呼び出しを、
 * 呼び出し元の検索と呼び出しの木の両方が見つけることを確かめる
 */
class HelperAndSuperCallsTest {

    @TempDir
    static Path dir;
    private static LoadResult result;
    private static CallGraph graph;

    private static final List<String> IDS = List.of("helper", "helperVar", "helperTypeArg", "helperField",
            "helperSecondArg", "listHelper", "objectHelper", "superField", "superGetter", "proxyArg");

    private static void write(String relative, String text) throws Exception {
        Path p = dir.resolve(relative);
        Files.createDirectories(p.getParent());
        Files.writeString(p, text, StandardCharsets.UTF_8);
    }

    @BeforeAll
    static void load() throws Exception {
        StringBuilder xml = new StringBuilder("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
                + "<!DOCTYPE mapper PUBLIC \"-//mybatis.org//DTD Mapper 3.0//EN\" "
                + "\"https://mybatis.org/dtd/mybatis-3-mapper.dtd\">\n<mapper namespace=\"m.UserMapper\">");
        StringBuilder java = new StringBuilder("package m; public interface UserMapper {");
        for (String id : IDS) {
            xml.append("<select id=\"").append(id).append("\">SELECT * FROM t_").append(id).append("</select>");
            java.append(" Object ").append(id).append("();");
        }
        write("m/UserMapper.xml", xml.append("</mapper>").toString());
        write("m/UserMapper.java", java.append(" }").toString());
        write("s/Beans.java", """
                package s;
                import java.util.List;
                public final class Beans {
                    public static <T> T get(Class<T> type) { return null; }
                    public static <K, T extends Object> T named(String name, Class<? extends T> type) { return null; }
                    public static <T> List<T> all(Class<T> type) { return null; }
                    public static Object any(Class<?> type) { return null; }
                    public static <T> T proxy(T invoker) { return invoker; }
                }
                """);
        write("s/Base.java", """
                package s;
                import m.UserMapper;
                public abstract class Base {
                    protected UserMapper baseMapper;
                    protected UserMapper getBase() { return baseMapper; }
                }
                """);
        write("s/Svc.java", """
                package s;
                import m.UserMapper;
                public class Svc extends Base {
                    private final UserMapper field = Beans.get(UserMapper.class);
                    public Object a() { return Beans.get(UserMapper.class).helper(); }
                    public Object b() { var m = Beans.get(UserMapper.class); return m.helperVar(); }
                    public Object c() { return Beans.<UserMapper>get(UserMapper.class).helperTypeArg(); }
                    public Object d() { return field.helperField(); }
                    public Object e() { return Beans.named("user", UserMapper.class).helperSecondArg(); }
                    public Object f() { return Beans.all(UserMapper.class).listHelper(); }
                    public Object g() { return Beans.any(UserMapper.class).objectHelper(); }
                    public Object h() { return super.baseMapper.superField(); }
                    public Object i() { return super.getBase().superGetter(); }
                    public Object j() { return Beans.proxy(field).proxyArg(); }
                    public Object k() { return Beans.proxy(this).a(); }
                    public Object l() { var p = Beans.proxy(this); return p.b(); }
                }
                """);
        result = MapperScanner.load(dir, null, true);
        graph = CallGraph.build(new JavaSources(dir, result.sourceFiles(), w -> { }), result.sourceFiles(), n -> { });
    }

    private static List<String> callers(String id) {
        SqlStatement s = result.statements().stream().filter(x -> x.id().equals(id)).findFirst()
                .orElseThrow(() -> new AssertionError("文がありません: " + id));
        return s.callers().stream().map(c -> c.method()).toList();
    }

    private static List<String> graphCallers(String id) {
        return graph.callsTo("m.UserMapper", id).stream().map(c -> graph.method(c.from()).displayName()).toList();
    }

    @Test
    void helpersReturningTheClassOfTheArgument() {
        assertEquals(List.of("Svc.a"), callers("helper"));
        assertEquals(List.of("Svc.b"), callers("helperVar"));
        assertEquals(List.of("Svc.c"), callers("helperTypeArg"));
        assertEquals(List.of("Svc.d"), callers("helperField"));
        assertEquals(List.of("Svc.e"), callers("helperSecondArg"));
        assertEquals(List.of("Svc.a"), graphCallers("helper"));
        assertEquals(List.of("Svc.b"), graphCallers("helperVar"));
        assertEquals(List.of("Svc.c"), graphCallers("helperTypeArg"));
        assertEquals(List.of("Svc.d"), graphCallers("helperField"));
        assertEquals(List.of("Svc.e"), graphCallers("helperSecondArg"));
    }

    @Test
    void helpersReturningAnotherTypeAreNotTheMapper() {
        // List<T> や Object を返すメソッドの戻り値は mapper ではない
        assertEquals(List.of(), callers("listHelper"));
        assertEquals(List.of(), callers("objectHelper"));
        assertEquals(List.of(), graphCallers("listHelper"));
        assertEquals(List.of(), graphCallers("objectHelper"));
    }

    @Test
    void helpersReturningTheTypeOfTheValue() {
        // <T> T proxy(T invoker) の戻り値は、渡した値の型（RuoYi の SpringUtils.getAopProxy(this) など）
        assertEquals(List.of("Svc.j"), callers("proxyArg"));
        assertEquals(List.of("Svc.j"), graphCallers("proxyArg"));
        assertEquals(List.of("Svc.k"), methodCallers("Svc.a"));
        assertEquals(List.of("Svc.l"), methodCallers("Svc.b"));
    }

    /** 呼び出しの木で、メソッドを呼んでいるメソッド */
    private static List<String> methodCallers(String displayName) {
        for (int i = 0; i < graph.size(); i++) {
            if (graph.method(i).displayName().equals(displayName)) {
                return graph.callersOf(i).stream().map(c -> graph.method(c.from()).displayName()).toList();
            }
        }
        throw new AssertionError("メソッドがありません: " + displayName);
    }

    @Test
    void superFieldsAndMethods() {
        assertEquals(List.of("Svc.h"), callers("superField"));
        assertEquals(List.of("Svc.i"), callers("superGetter"));
        assertEquals(List.of("Svc.h"), graphCallers("superField"));
        assertEquals(List.of("Svc.i"), graphCallers("superGetter"));
    }
}
