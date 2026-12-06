package mybatissqlsearch.core;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;
import mybatissqlsearch.javasrc.CallGraph;
import mybatissqlsearch.javasrc.JavaSources;
import mybatissqlsearch.model.LoadResult;
import mybatissqlsearch.model.SqlStatement;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * 型変数の型の変数（class BaseCtl&lt;S extends Svc&gt; の S service、&lt;T extends Svc&gt; の T t）からの呼び出しを、
 * 影響範囲の経路でたどるかを確かめる。ソースは src/test/resources/typevars にある
 */
class TypeVariableRoutesTest {

    private static LoadResult result;
    private static CallGraph graph;

    @BeforeAll
    static void load() throws Exception {
        Path root = Paths.get(TypeVariableRoutesTest.class.getResource("/typevars").toURI());
        result = MapperScanner.load(root, null, false);
        graph = CallGraph.build(new JavaSources(root, result.sourceFiles(), w -> { }), result.sourceFiles(), n -> { });
    }

    private static List<String> routes(String fullId) {
        List<SqlStatement> list = result.statements();
        int idx = -1;
        for (int i = 0; i < list.size(); i++) {
            if (list.get(i).fullId().equals(fullId)) {
                idx = i;
            }
        }
        List<String> out = new ArrayList<>();
        for (Impact.Route route : Impact.analyze(graph, list, List.of(idx)).routes()) {
            CallGraph.Method top = graph.method(route.top());
            String head = top.entry() != null ? top.entry().label() : route.kind().name();
            out.add(head + ": " + route.path().stream().map(m -> graph.method(m).displayName())
                    .collect(Collectors.joining(" → ")));
        }
        return out;
    }

    @Test
    void classTypeVariablesAreBoundByTheTypeArgumentsOfSubclasses() {
        // BaseCtl の S は ACtl が ASvc に、BaseLocal の S は OnlyBound が BSvc にする。
        // BaseCtl.handle は BSvc.run を、BaseLocal.go は ASvc.run を呼ばない
        assertEquals(List.of("GET /a: ACtl.get → BaseCtl.handle → ASvc.run", "GET /gen: Gen.g → Gen.call → ASvc.run"),
                routes("x.m.AMapper.all"));
        assertEquals(List.of("GET /b: OnlyBound.b → BaseLocal.go → BSvc.run", "GET /gen: Gen.g → Gen.call → BSvc.run",
                "NO_CALLER: BaseLocal.viaThis → BSvc.run"), routes("x.m.BMapper.all"));
    }
}
