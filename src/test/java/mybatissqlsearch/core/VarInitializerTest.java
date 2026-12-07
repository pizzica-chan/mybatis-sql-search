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
import mybatissqlsearch.model.SqlVariable;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * メソッドの戻り値や enum の定数で初期化した var の変数（var m = holder.mapper();）を、初期値の式の型として、
 * 呼び出し元、呼び出しの木、${...} の値、Provider の SQL で読むことを確かめる
 */
class VarInitializerTest {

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
                import org.apache.ibatis.annotations.SelectProvider;
                public interface UserMapper {
                    Object sorted(@Param("col") String col);
                    @SelectProvider(type = Prov.class, method = "byVar") Object byVar();
                    @SelectProvider(type = Prov.class, method = "byType") Object byType();
                    @SelectProvider(type = Prov.class, method = "byGetter") Object byGetter();
                }
                """);
        write("m/Holder.java", """
                package m;
                public class Holder {
                    public static Holder of() { return new Holder(); }
                    public UserMapper mapper() { return null; }
                    public void touch() { }
                }
                """);
        write("m/Key.java", """
                package m;
                public enum Key {
                    NAME("key_name"), DATE("key_date");
                    public final String col;
                    Key(String col) { this.col = col; }
                    public String getCol() { return col; }
                }
                """);
        write("m/Prov.java", """
                package m;
                public class Prov {
                    public static String byVar() { var k = Key.NAME; return "SELECT * FROM " + k.col; }
                    public static String byType() { Key k = Key.DATE; return "SELECT * FROM " + k.col; }
                    public static String byGetter() { var k = Key.NAME; return "SELECT * FROM " + k.getCol(); }
                }
                """);
        write("s/Svc.java", """
                package s;
                import m.*;
                public class Svc {
                    private Holder holder;
                    public void staticReturn() { var h = Holder.of(); h.mapper().sorted("a"); }
                    public void fieldReturn() { var m = holder.mapper(); m.sorted("b"); }
                    public void chained() { var m = Holder.of().mapper(); m.sorted("c"); }
                    public void ownReturn() { var m = own(); m.sorted("d"); }
                    public void enumField(boolean b) { var k = Key.NAME; if (b) { k = Key.DATE; } holder.mapper().sorted(k.col); }
                    public void enumGetter() { var k = Key.NAME; holder.mapper().sorted(k.getCol()); }
                    public void blocks() {
                        { var m = holder.mapper(); m.sorted("e"); }
                        { var m = Holder.of(); m.touch(); }
                    }
                    public void byName() { var userMapper = java.util.Objects.requireNonNull(holder.mapper()); userMapper.sorted("f"); }
                    public void lambdaVar(java.util.List<UserMapper> mappers) { mappers.forEach((var m) -> m.sorted("g")); }
                    UserMapper own() { return null; }
                }
                """);
        result = MapperScanner.load(dir, null, true);
        graph = CallGraph.build(new JavaSources(dir, result.sourceFiles(), w -> { }), result.sourceFiles(), n -> { });
    }

    private static SqlStatement statement(String id) {
        return result.statements().stream().filter(s -> s.id().equals(id)).findFirst().orElseThrow();
    }

    private static List<String> graphCallers(String type, String method) {
        return graph.callsTo(type, method).stream()
                .map(c -> graph.method(c.from()).displayName() + ":" + c.line()).toList();
    }

    @Test
    void mapperCallsThroughVar() {
        SqlStatement s = statement("sorted");
        assertEquals(List.of("Svc.staticReturn", "Svc.fieldReturn", "Svc.chained", "Svc.ownReturn", "Svc.enumField",
                "Svc.enumGetter", "Svc.blocks", "Svc.byName", "Svc.lambdaVar"), s.callers().stream().map(c -> c.method()).toList());
        assertEquals(List.of("Svc.staticReturn:5", "Svc.fieldReturn:6", "Svc.chained:7", "Svc.ownReturn:8", "Svc.enumField:9",
                "Svc.enumGetter:10", "Svc.blocks:12", "Svc.byName:15", "Svc.lambdaVar:16"), graphCallers("m.UserMapper", "sorted"));
        // ライブラリのメソッドの戻り値のように初期値の型が決まらない var の変数（byName の userMapper）は、
        // 型の分からないほかの変数と同じく名前から推定する。
        // ラムダの (var m) は型を書かないラムダの引数と同じく、ラムダを渡した所から型を決める
        // ブロックごとに、そのブロックで宣言した m の型にする
        assertEquals(List.of("Svc.blocks:13"), graphCallers("m.Holder", "touch"));
    }

    @Test
    void enumConstantsThroughVar() {
        // あとで別の定数を入れることもあるので、型を書いた変数と同じく、enum のすべての定数の値にする
        List<List<String>> values = statement("sorted").variables().stream().map(SqlVariable::sites)
                .flatMap(List::stream).filter(x -> x.method().startsWith("Svc.enum")).map(x -> x.values()).toList();
        assertEquals(List.of(List.of("key_name", "key_date"), List.of("key_name", "key_date")), values);
        assertEquals("SELECT * FROM key_name", statement("byVar").plainSql());
        assertEquals("SELECT * FROM key_date", statement("byType").plainSql());
        assertEquals("SELECT * FROM key_name", statement("byGetter").plainSql());
    }
}
