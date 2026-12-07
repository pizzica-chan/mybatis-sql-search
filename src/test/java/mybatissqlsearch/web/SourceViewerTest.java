package mybatissqlsearch.web;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import mybatissqlsearch.core.MapperScanner;
import mybatissqlsearch.javasrc.CallGraph;
import mybatissqlsearch.javasrc.JavaSources;
import mybatissqlsearch.model.LoadResult;
import mybatissqlsearch.model.SqlStatement;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * ソースのタブで使う、宣言を押したときの親と子のメソッドと呼び出し元（{@link CallGraph#declarationAt}、
 * {@link CallGraph#relatedOf}）と、文を呼んでいる行（{@link WebServer#statementCalls}）を確かめる
 */
class SourceViewerTest {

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
                  <select id="find" resultType="long">SELECT id FROM users WHERE id = #{id}</select>
                  <delete id="remove">DELETE FROM users WHERE id = #{id}</delete>
                  <resultMap id="withRolesMap" type="map">
                    <collection property="roles" column="id" select="roles"/>
                  </resultMap>
                  <select id="withRoles" resultMap="withRolesMap">SELECT id FROM users</select>
                  <select id="roles" resultType="map">SELECT * FROM roles WHERE user_id = #{id}</select>
                </mapper>
                """);
        write("m/UserMapper.java", """
                package m;
                public interface UserMapper {
                    Long find(long id);
                    int remove(long id);
                    Object withRoles();
                }
                """);
        // 入れ子のインターフェースの namespace は Outer$CountMapper と書く
        write("m/CountMapper.xml", """
                <?xml version="1.0" encoding="UTF-8"?>
                <!DOCTYPE mapper PUBLIC "-//mybatis.org//DTD Mapper 3.0//EN" "https://mybatis.org/dtd/mybatis-3-mapper.dtd">
                <mapper namespace="m.Outer$CountMapper">
                  <select id="count" resultType="long">SELECT COUNT(*) FROM users</select>
                </mapper>
                """);
        write("m/Outer.java", """
                package m;
                public class Outer {
                    public interface CountMapper {
                        long count();
                    }
                }
                """);
        write("s/Task.java", """
                package s;
                public interface Task {
                    void run(int x);
                }
                """);
        write("s/Base.java", """
                package s;
                public abstract class Base {
                    public abstract void run(int x);
                    public void run(int x, int y) { }
                }
                """);
        // 5 行目にアノテーション、6 行目に名前
        write("s/Job.java", """
                package s;
                import m.UserMapper;
                public class Job extends Base implements Task {
                    private UserMapper userMapper;
                    @Override
                    public void run(int x) {
                        userMapper.find(x);
                        userMapper.remove(x); userMapper.find(1);
                    }
                    public Job() { }
                    public Object nested() { return userMapper.withRoles(); }
                }
                """);
        write("s/SubJob.java", """
                package s;
                public class SubJob extends Job {
                    @Override public void run(int x) { }
                }
                """);
        write("s/Starter.java", """
                package s;
                public class Starter {
                    private Base base;
                    private Job job;
                    public void viaBase() { base.run(1); }
                    public void viaJob() { job.run(2); }
                    public void create() { new Job(); }
                }
                """);
        result = MapperScanner.load(dir, null, true);
        graph = CallGraph.build(new JavaSources(dir, result.sourceFiles(), w -> { }), result.sourceFiles(), n -> { });
    }

    private static Path file(String relative) {
        return dir.resolve(relative);
    }

    @Test
    void declarationIsTheLineOfTheName() {
        CallGraph.Method run = graph.declarationAt(file("s/Job.java"), 6, "run");
        assertEquals("Job.run", run.displayName());
        // アノテーションの行と、宣言の中の呼び出しの行は宣言ではない
        assertNull(graph.declarationAt(file("s/Job.java"), 5, "run"));
        assertNull(graph.declarationAt(file("s/Job.java"), 7, "find"));
        // 引数の名前は宣言したメソッドの名前ではない
        assertNull(graph.declarationAt(file("s/Job.java"), 6, "x"));
        // コンストラクターはクラスの名前で探す
        assertEquals("Job.Job", graph.declarationAt(file("s/Job.java"), 10, "Job").displayName());
    }

    @Test
    void relatedAreSuperAndOverridingMethods() {
        CallGraph.Method run = graph.declarationAt(file("s/Job.java"), 6, "run");
        List<String> related = graph.relatedOf(run).stream().map(d -> d.kind() + ":" + d.label()).toList();
        // 引数の数がちがう Base.run(int, int) は入れない
        assertEquals(List.of("super:Base.run", "super:Task.run", "override:SubJob.run"), related);
        // 直す前は、宣言の名前を押すと、同じ名前のメソッドをすべて「定義」に並べていた
        assertEquals(List.of(), graph.relatedOf(graph.declarationAt(file("s/Job.java"), 10, "Job")));
    }

    @Test
    void callersOfTheDeclaredMethodIncludeCallsThroughTheParentType() {
        CallGraph.Method run = graph.declarationAt(file("s/Job.java"), 6, "run");
        List<String> callers = graph.callersOf(run.id()).stream()
                .map(c -> graph.method(c.from()).displayName() + ":" + c.line()).toList();
        assertEquals(List.of("Starter.viaBase:5", "Starter.viaJob:6"), callers);
        CallGraph.Method constructor = graph.declarationAt(file("s/Job.java"), 10, "Job");
        assertEquals(List.of("Starter.create:7"), graph.callersOf(constructor.id()).stream()
                .map(c -> graph.method(c.from()).displayName() + ":" + c.line()).toList());
    }

    @Test
    void statementOfANestedMapperInterface() {
        // 直す前は、namespace の $ と、メソッドのクラスの名前の . を比べていたので、文が見つからなかった
        CallGraph.Method count = graph.declarationAt(file("m/Outer.java"), 4, "count");
        assertEquals("m.Outer.CountMapper", count.type());
        SqlStatement s = result.statements().stream().filter(x -> x.id().equals("count")).findFirst().orElseThrow();
        assertTrue(WebServer.isStatementOf(s, count.type(), count.name()));
    }

    @Test
    void statementCallsAreTheLinesThatCallMapperMethods() {
        List<Map<String, Object>> calls = WebServer.statementCalls(result.statements(), graph, file("s/Job.java"));
        List<String> lines = calls.stream().map(m -> m.get("line") + ":" + m.get("label")).toList();
        // 同じ行の文は、文の一覧の順に並べる。1 行に 2 回呼んでいても、同じ文は 1 つにまとめる
        // resultMap のネストした select で動く文（roles）は、コードが呼ぶ文（withRoles）の行に入れない
        assertEquals(List.of("7:UserMapper.find（SELECT）", "8:UserMapper.find（SELECT）", "8:UserMapper.remove（DELETE）",
                "11:UserMapper.withRoles（SELECT）"), lines);
        SqlStatement roles = result.statements().stream().filter(x -> x.id().equals("roles")).findFirst().orElseThrow();
        assertTrue(roles.callers().stream().anyMatch(c -> c.line() == 11 && !c.via().isEmpty()), roles.callers().toString());
        // 呼び出しの木を作る前は、呼び出し元の検索の結果だけを使う
        assertEquals(lines, WebServer.statementCalls(result.statements(), null, file("s/Job.java")).stream()
                .map(m -> m.get("line") + ":" + m.get("label")).toList());
        assertTrue(WebServer.statementCalls(result.statements(), graph, file("s/Starter.java")).isEmpty());
    }
}
