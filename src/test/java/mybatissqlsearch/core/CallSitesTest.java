package mybatissqlsearch.core;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;
import mybatissqlsearch.javasrc.CallGraph;
import mybatissqlsearch.javasrc.JavaSources;
import mybatissqlsearch.model.LoadResult;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * パターンの変数、配列の要素、条件演算子からの mapper の呼び出しと、ラムダやメソッド参照を入れたフィールドを通る呼び出しを、
 * 呼び出し元の検索と影響範囲が見つけるかを確かめる。ソースは src/test/resources/callsites にある
 */
class CallSitesTest {

    private static LoadResult result;
    private static CallGraph graph;

    @BeforeAll
    static void load() throws Exception {
        Path root = Paths.get(CallSitesTest.class.getResource("/callsites").toURI());
        result = MapperScanner.load(root, null, false);
        graph = CallGraph.build(new JavaSources(root, result.sourceFiles(), w -> { }), result.sourceFiles(), n -> { });
    }

    private static int touch() {
        for (int i = 0; i < result.statements().size(); i++) {
            if (result.statements().get(i).fullId().equals("n.m.TMapper.touch")) {
                return i;
            }
        }
        throw new AssertionError("n.m.TMapper.touch がありません");
    }

    @Test
    void callsOnPatternVariablesArraysAndConditionals() {
        Set<String> callers = result.statements().get(touch()).callers().stream().map(c -> c.method())
                .collect(Collectors.toCollection(TreeSet::new));
        for (String m : List.of("Exprs.ternary", "Exprs.instanceOf", "Exprs.array", "Exprs.varargs", "Exprs.caseLabel")) {
            assertEquals(true, callers.contains(m), m + " がありません: " + callers);
        }
        // フィールドの初期値の中の呼び出しは、フィールドの名前で表示する
        assertEquals(true, callers.containsAll(List.of("Lam.task", "Lam.sup", "Lam.FN", "Lam2.job")), callers.toString());
    }

    @Test
    void lambdasStoredInFieldsRunWhereTheFieldIsUsed() {
        Set<String> routes = new TreeSet<>();
        for (Impact.Route route : Impact.analyze(graph, result.statements(), List.of(touch())).routes()) {
            CallGraph.Method top = graph.method(route.top());
            String head = top.entry() != null ? top.entry().label() : route.kind().name();
            routes.add(head + ": " + route.path().stream().map(m -> graph.method(m).displayName())
                    .collect(Collectors.joining(" → ")));
        }
        for (String r : List.of("GET /a: Lam.a → Lam.task（フィールドのラムダ）", "GET /b: Lam.b → Lam.sup（フィールドのラムダ）",
                "GET /c: Lam.c → Lam.FN（フィールドのラムダ）", "GET /e: Lam.e → Lam.ref（フィールドのラムダ） → Lam.work",
                "GET /f: Lam2.f → Lam2.job（フィールドのラムダ）", "GET /g: Lam2.g → Lam2.getCall → Lam2.call（フィールドのラムダ）",
                "GET /x2: Exprs.instanceOf", "GET /x3: Exprs.array")) {
            assertEquals(true, routes.contains(r), r + " がありません: " + routes);
        }
        // 使うところのあるフィールドのラムダは、コンストラクターからは呼ばない
        assertEquals(true, routes.stream().noneMatch(r -> r.contains("Lam.Lam")), routes.toString());
    }

    @Test
    void methodReferenceToOwnStatementInDefaultMethod() {
        // MyBatis Dynamic SQL の default メソッドが this::selectMany で文を呼ぶ
        mybatissqlsearch.model.SqlStatement s = result.statements().stream()
                .filter(x -> x.fullId().equals("n.m.DMapper.selectMany")).findFirst().orElseThrow();
        assertEquals("[DMapper.select]", s.callers().stream().map(c -> c.method()).toList().toString());
        assertEquals(true, s.notes().stream().anyMatch(n -> n.contains("MyBatis Dynamic SQL")), s.notes().toString());
        int idx = result.statements().indexOf(s);
        List<String> routes = Impact.analyze(graph, result.statements(), List.of(idx)).routes().stream()
                .map(r -> graph.method(r.top()).entry().label() + ": " + r.path().stream()
                        .map(m -> graph.method(m).displayName()).collect(Collectors.joining(" → ")))
                .toList();
        assertEquals("[GET /dyn: Dyn.list → DMapper.select]", routes.toString());
    }
}
