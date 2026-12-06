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
 * 呼び出しの木が、サービスをいろいろな書き方で呼ぶメソッドまでさかのぼるかを確かめる。
 * ソースは src/test/resources/graphpatterns にあり、Ctl と Ctl2 の API が、それぞれの書き方で Svc のメソッドを呼ぶ
 */
class GraphPatternsTest {

    private static LoadResult result;
    private static CallGraph graph;

    @BeforeAll
    static void load() throws Exception {
        Path root = Paths.get(GraphPatternsTest.class.getResource("/graphpatterns").toURI());
        result = MapperScanner.load(root, null, false);
        graph = CallGraph.build(new JavaSources(root, result.sourceFiles(), w -> { }), result.sourceFiles(), n -> { });
    }

    /** 文の id の文に届く経路を「入口: メソッド → メソッド」の形にする */
    private static List<String> routes(String id) {
        List<SqlStatement> list = result.statements();
        int idx = -1;
        for (int i = 0; i < list.size(); i++) {
            if (list.get(i).id().equals(id)) {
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
    void recordComponentsAndStaticConstants() {
        assertEquals(List.of("GET /1: Ctl.e1 → Svc.a1", "GET /9: Ctl.e9 → Svc.a1"), routes("s1"));
    }

    @Test
    void gettersAndFieldsOfOtherObjects() {
        assertEquals(List.of("GET /10: Ctl2.e10 → Svc.a2", "GET /2: Ctl.e2 → Svc.a2"), routes("s2"));
        assertEquals(List.of("GET /3: Ctl.e3 → Svc.a3"), routes("s3"));
        assertEquals(List.of("GET /4: Ctl.e4 → Svc.a4"), routes("s4"));
    }

    @Test
    void elementsOfListsAndLambdaParameters() {
        assertEquals(List.of("GET /5: Ctl.e5 → Svc.a5"), routes("s5"));
        assertEquals(List.of("GET /6: Ctl.e6 → Svc.a6"), routes("s6"));
    }

    @Test
    void typeArgumentsOfTheSuperclass() {
        assertEquals(List.of("GET /7: Ctl.e7 → Svc.a7"), routes("s7"));
        assertEquals(List.of("GET /8: Ctl.e8 → Svc.a8"), routes("s8"));
    }
}
