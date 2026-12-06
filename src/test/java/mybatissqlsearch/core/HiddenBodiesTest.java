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
 * フィールドの初期値、コンストラクター、enum の定数のメソッド、レコードのコンパクトコンストラクターのように、
 * ふつうのメソッドの外に書いた mapper の呼び出しから、影響範囲の経路が入口まで届くかを確かめる。
 * ソースは src/test/resources/hidden にある
 */
class HiddenBodiesTest {

    private static LoadResult result;
    private static CallGraph graph;

    @BeforeAll
    static void load() throws Exception {
        Path root = Paths.get(HiddenBodiesTest.class.getResource("/hidden").toURI());
        result = MapperScanner.load(root, null, false);
        graph = CallGraph.build(new JavaSources(root, result.sourceFiles(), w -> { }), result.sourceFiles(), n -> { });
    }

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
    void fieldInitializersRunInEveryConstructor() {
        // ラムダを入れたフィールド lazy は、同じファイルの中で使うところが無いので、初期値（コンストラクター）から呼ぶものとする
        assertEquals(List.of("GET /places: Api.places → Places.Places → Places.lazy（フィールドのラムダ）"), routes("s1"));
        assertEquals(List.of("GET /places: Api.places → Places.Places"), routes("s2"));
    }

    @Test
    void methodsOfEnumConstantsAndCompactConstructors() {
        assertEquals(List.of("GET /kind: Api.kind → Places.Kind.go"), routes("s5"));
        assertEquals(List.of("GET /record: Api.record → Places.R.R"), routes("s6"));
    }

    @Test
    void everyCallerHasAMethodInTheGraph() {
        for (SqlStatement s : result.statements()) {
            assertEquals(false, s.callers().isEmpty(), s.fullId());
            s.callers().forEach(c -> assertEquals(true, graph.methodAt(c.file(), c.line()) != null,
                    s.fullId() + " " + c.relativePath() + ":" + c.line()));
        }
    }
}
