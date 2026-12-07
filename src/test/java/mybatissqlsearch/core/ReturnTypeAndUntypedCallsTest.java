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
 * ほかのクラスのメソッドが返す mapper からの呼び出し（xxl-job の Bootstrap.getInstance().getLogMapper().find()）と、
 * 型が決まらない式から文の id と同じ名前のメソッドを呼ぶ所の警告を確かめる
 */
class ReturnTypeAndUntypedCallsTest {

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
        write("m/LogMapper.xml", """
                <?xml version="1.0" encoding="UTF-8"?>
                <!DOCTYPE mapper PUBLIC "-//mybatis.org//DTD Mapper 3.0//EN" "https://mybatis.org/dtd/mybatis-3-mapper.dtd">
                <mapper namespace="m.LogMapper">
                  <select id="findFailed" resultType="long">SELECT id FROM job_log</select>
                  <select id="findByHolder" resultType="long">SELECT id FROM job_log</select>
                  <select id="findUntyped" resultType="long">SELECT id FROM job_log</select>
                </mapper>
                """);
        write("m/LogMapper.java", "package m; public interface LogMapper { Object findFailed(); Object findByHolder();"
                + " Object findUntyped(); }");
        write("b/Bootstrap.java", """
                package b;
                import m.LogMapper;
                public class Bootstrap {
                    private static Bootstrap instance;
                    private LogMapper logMapper;
                    public static Bootstrap getInstance() { return instance; }
                    public LogMapper getLogMapper() { return logMapper; }
                }
                """);
        write("s/Monitor.java", """
                package s;
                import b.Bootstrap;
                import org.springframework.beans.factory.BeanFactory;
                import static org.mockito.Mockito.verify;
                public class Monitor {
                    private Bootstrap holder;
                    private BeanFactory factory;
                    public Object run() { return Bootstrap.getInstance().getLogMapper().findFailed(); }
                    public Object held() { return holder.getLogMapper().findByHolder(); }
                    public Object untyped() { return factory.getBean("logMapper").findUntyped(); }
                    public void mock() { verify(factory.getBean("logMapper")).findUntyped(); }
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
        return graph.callsTo("m.LogMapper", id).stream().map(c -> graph.method(c.from()).displayName()).toList();
    }

    @Test
    void mapperReturnedByAMethodOfAnotherClass() {
        assertEquals(List.of("Monitor.run"), callers("findFailed"));
        assertEquals(List.of("Monitor.held"), callers("findByHolder"));
        assertEquals(List.of("Monitor.run"), graphCallers("findFailed"));
        assertEquals(List.of("Monitor.held"), graphCallers("findByHolder"));
    }

    @Test
    void untypedCallsAreWarned() {
        // getBean("logMapper") の型は決まらないので呼び出し元には入れず、警告に出す。Mockito の verify(...) は数えない
        assertEquals(List.of(), callers("findUntyped"));
        List<String> warnings = result.warnings().stream().filter(w -> w.startsWith("型が決まらない式から")).toList();
        assertEquals(1, warnings.size(), result.warnings().toString());
        assertTrue(warnings.get(0).contains("1 か所") && warnings.get(0).contains("Monitor.java:10"), warnings.get(0));
    }
}
