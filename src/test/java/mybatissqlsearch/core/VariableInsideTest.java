package mybatissqlsearch.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.stream.Collectors;
import mybatissqlsearch.model.LoadResult;
import mybatissqlsearch.model.SqlStatement;
import mybatissqlsearch.model.SqlVariable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Map や Entity を mapper に渡すとき、${...} に入る値を、呼び出し元で入れた値から読む処理を確かめる */
class VariableInsideTest {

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
        write("a/M.xml", HEAD + """
                <mapper namespace="a.M">
                  <select id="byMap">SELECT * FROM t ORDER BY ${orderBy}</select>
                  <select id="byCond">SELECT * FROM t ORDER BY ${sortColumn}</select>
                  <select id="byParam">SELECT * FROM t ORDER BY ${cond.sortColumn}</select>
                  <select id="byOther">SELECT * FROM t ORDER BY ${sortColumn}</select>
                  <select id="bySession">SELECT ${groupColumn}, COUNT(*) FROM t GROUP BY ${groupColumn}</select>
                </mapper>
                """);
        write("a/M.java", """
                package a;

                import java.util.List;
                import java.util.Map;
                import org.apache.ibatis.annotations.Param;

                public interface M {
                    List<Object> byMap(Map<String, Object> params);
                    List<Object> byCond(Cond cond);
                    List<Object> byParam(@Param("cond") Cond cond, @Param("limit") int limit);
                    List<Object> byOther(Object o);
                }
                """);
        write("a/Cond.java", """
                package a;

                public class Cond {
                    private String sortColumn = "id";
                    public String name;

                    public static Builder builder() { return new Builder(); }
                    public void setSortColumn(String s) { sortColumn = s; }

                    public static class Builder {
                        private final Cond c = new Cond();
                        public Builder sortColumn(String s) { c.setSortColumn(s); return this; }
                        public Cond build() { return c; }
                    }
                }
                """);
        // 値を変えるかもしれないコードを持つクラス。1 つのファイルに 1 つずつ置く
        write("a/Ctor.java", "package a;" + """
                class Ctor { String sortColumn; Ctor() { sortColumn = "id"; } }
                """);
        write("a/Plain.java", "package a;" + """
                class Plain {
                    String sortColumn = "a";
                    public Plain setSortColumn(String s) { this.sortColumn = s; return this; }
                    public String getSortColumn() { return this.sortColumn; }
                }
                """);
        write("a/Child.java", "package a;" + """
                class Child extends Plain { Child() { setSortColumn("x"); } }
                """);
        write("a/Block.java", "package a;" + """
                class Block { String sortColumn = "a"; { sortColumn = "b"; } }
                """);
        write("a/TwoCtor.java", "package a;" + """
                class TwoCtor { String sortColumn = "id"; TwoCtor() { } TwoCtor(String s) { sortColumn = s; } }
                """);
        write("a/Getter.java", "package a;" + """
                class Getter {
                    String sortColumn;
                    public String getSortColumn() { return sortColumn == null ? "id" : sortColumn; }
                    public void setSortColumn(String s) { this.sortColumn = s; }
                }
                """);
        write("a/Upper.java", "package a;" + """
                class Upper {
                    String sortColumn;
                    public void setSortColumn(String s) { this.sortColumn = s.toUpperCase(); }
                }
                """);
        write("a/T.java", """
                package a;

                import java.util.HashMap;
                import java.util.List;
                import java.util.Map;

                class T {
                    private M m;

                    void ctor() { Ctor c = new Ctor(); m.byOther(c); }
                    void fluent() { Plain c = new Plain(); c.setSortColumn("name"); m.byOther(c); }
                    void plain() { Plain c = new Plain(); m.byOther(c); }
                    void child() { Child c = new Child(); m.byOther(c); }
                    void block() { Block c = new Block(); m.byOther(c); }
                    void twoCtor() { var c = new TwoCtor(); m.byOther(c); }
                    void getter() { Getter c = new Getter(); c.setSortColumn("name"); m.byOther(c); }
                    void upper() { Upper c = new Upper(); c.setSortColumn("name"); m.byOther(c); }
                    void loopAfter(List<String> xs) {
                        Map<String, Object> p = new HashMap<>();
                        p.put("orderBy", "a");
                        for (String x : xs) {
                            m.byMap(p);
                            p.put("orderBy", "b");
                        }
                    }
                }
                """);
        write("a/S.java", """
                package a;

                import java.util.HashMap;
                import java.util.Map;
                import org.apache.ibatis.session.SqlSession;

                class S {
                    private static final String NS = "a.M.";
                    private M m;
                    private SqlSession session;

                    void put() { Map<String, Object> p = new HashMap<>(); p.put("orderBy", "name"); m.byMap(p); }
                    void of() { m.byMap(Map.of("orderBy", "created_at DESC", "x", 1)); }
                    void entries() { m.byMap(Map.ofEntries(Map.entry("orderBy", "email"))); }
                    void ifPut(boolean b) { Map<String, Object> p = new HashMap<>(); if (b) { p.put("orderBy", "a"); } m.byMap(p); }
                    void overwrite() { Map<String, Object> p = new HashMap<>(); p.put("orderBy", "a"); p.put("orderBy", "b"); m.byMap(p); }
                    void escape() { Map<String, Object> p = new HashMap<>(); p.put("orderBy", "a"); fill(p); m.byMap(p); }
                    void keyVar(String k) { Map<String, Object> p = new HashMap<>(); p.put(k, "a"); m.byMap(p); }
                    void putAll(Map<String, Object> o) { Map<String, Object> p = new HashMap<>(); p.putAll(o); m.byMap(p); }
                    void noKey() { Map<String, Object> p = new HashMap<>(); p.put("other", "a"); m.byMap(p); }
                    void fromArg(String col) { Map<String, Object> p = new HashMap<>(); p.put("orderBy", col); m.byMap(p); }
                    void loop(java.util.List<String> cols) { Map<String, Object> p = new HashMap<>(); for (String c : cols) { p.put("orderBy", "z"); } m.byMap(p); }

                    void setter() { Cond c = new Cond(); c.setSortColumn("name"); m.byCond(c); }
                    void defaults() { Cond c = new Cond(); m.byCond(c); }
                    void ifSet(boolean b) { Cond c = new Cond(); if (b) { c.setSortColumn("email"); } m.byCond(c); }
                    void builder() { m.byCond(Cond.builder().sortColumn("price").build()); }
                    void param(Cond c) { c.setSortColumn("updated_at"); m.byCond(c); }
                    void paramUnset(Cond c) { m.byCond(c); }
                    void reassign() { Cond c = new Cond(); c = other(); m.byCond(c); }

                    void withParam(Cond c) { c.setSortColumn("score"); m.byParam(c, 10); }

                    void sessionOf() { session.selectList(NS + "bySession", Map.of("groupColumn", "status")); }
                    void sessionPut() { Map<String, Object> p = new HashMap<>(); p.put("groupColumn", "city"); session.selectList("a.M.bySession", p); }

                    void fill(Map<String, Object> p) { }
                    Cond other() { return new Cond(); }
                }
                """);
        result = MapperScanner.load(dir, null);
    }

    private SqlVariable var(String id, String name) {
        SqlStatement s = result.statements().stream().filter(x -> x.id().equals(id)).findFirst().orElseThrow();
        return s.variables().stream().filter(v -> v.name().equals(name)).findFirst()
                .orElseThrow(() -> new AssertionError("変数がありません: " + name + " " + s.variables()));
    }

    /** 呼び出し元のメソッドごとの値。定数は値を | でつなぎ（空の文字列は「空」）、決まらなければ「?」 */
    private static String byMethod(SqlVariable v) {
        return v.sites().stream().map(s -> s.method().replaceFirst("^.*\\.", "") + "=" + switch (s.kind()) {
            case CONSTANT -> s.values().stream().map(x -> x.isEmpty() ? "空" : x).collect(Collectors.joining("|"));
            case PARAMETER -> "引数 " + s.detail();
            case UNKNOWN -> "?";
        }).collect(Collectors.joining(", "));
    }

    private static String detail(SqlVariable v, String method) {
        return v.sites().stream().filter(s -> s.method().endsWith("." + method)).findFirst().orElseThrow().detail();
    }

    @Test
    void readsValuesPutIntoMaps() {
        SqlVariable v = var("byMap", "orderBy");
        assertEquals("put=name, of=created_at DESC, entries=email, ifPut=空|a, overwrite=b, escape=?, keyVar=?, "
                + "putAll=?, noKey=?, fromArg=?, loop=空|z, loopAfter=a|b", byMethod(v));
        assertTrue(v.note().contains("キー orderBy"), v.note());
        assertTrue(detail(v, "escape").contains("fill"), detail(v, "escape"));
        assertTrue(detail(v, "noKey").contains("空の文字列"), detail(v, "noKey"));
        assertTrue(detail(v, "fromArg").contains("col"), detail(v, "fromArg"));
    }

    @Test
    void readsPropertiesOfEntities() {
        SqlVariable v = var("byCond", "sortColumn");
        assertEquals("setter=name, defaults=id, ifSet=id|email, builder=price, param=updated_at, paramUnset=?, "
                + "reassign=?", byMethod(v));
        assertTrue(v.note().contains("プロパティ sortColumn"), v.note());
        assertTrue(detail(v, "reassign").contains("入れ直して"), detail(v, "reassign"));
    }

    /** コンストラクター、初期化ブロック、値を変える getter と setter（ループの次の回に届く書き込みは readsValuesPutIntoMaps の loopAfter） */
    @Test
    void doesNotGuessValuesThatCodeMayChange() {
        assertEquals("ctor=?, fluent=name, plain=a, child=?, block=?, twoCtor=id, getter=?, upper=?",
                byMethod(var("byOther", "sortColumn")));
    }

    @Test
    void readsPropertiesOfParamArguments() {
        assertEquals("withParam=score", byMethod(var("byParam", "cond.sortColumn")));
    }

    @Test
    void readsMapsPassedToSqlSession() {
        assertEquals("sessionOf=status, sessionPut=city", byMethod(var("bySession", "groupColumn")));
    }
}
