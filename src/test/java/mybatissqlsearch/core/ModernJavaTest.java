package mybatissqlsearch.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;
import mybatissqlsearch.javasrc.CallGraph;
import mybatissqlsearch.javasrc.JavaSources;
import mybatissqlsearch.model.LoadResult;
import mybatissqlsearch.model.SqlStatement;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * 新しい Java の書き方（パターンの switch、レコードのパターン、var、名前の無い変数 _）と、SqlSession に渡す文の id の
 * 組み立て方（Class.getName()、String.format、String.join、StringBuilder）を、呼び出し元の検索と影響範囲が読むかを確かめる。
 * ソースは src/test/resources/modernjava にある
 */
class ModernJavaTest {

    private static LoadResult result;
    private static CallGraph graph;

    @BeforeAll
    static void load() throws Exception {
        Path root = Paths.get(ModernJavaTest.class.getResource("/modernjava").toURI());
        result = MapperScanner.load(root, null, false);
        graph = CallGraph.build(new JavaSources(root, result.sourceFiles(), w -> { }), result.sourceFiles(), n -> { });
    }

    private static int index(String fullId) {
        List<SqlStatement> list = result.statements();
        for (int i = 0; i < list.size(); i++) {
            if (list.get(i).fullId().equals(fullId)) {
                return i;
            }
        }
        throw new AssertionError("文がありません: " + fullId);
    }

    private static Set<String> callers(String fullId) {
        return result.statements().get(index(fullId)).callers().stream().map(c -> c.method())
                .collect(Collectors.toCollection(TreeSet::new));
    }

    private static Set<String> routes(String fullId) {
        Set<String> out = new TreeSet<>();
        for (Impact.Route route : Impact.analyze(graph, result.statements(), List.of(index(fullId))).routes()) {
            CallGraph.Method top = graph.method(route.top());
            String head = top.entry() != null ? top.entry().label() : route.kind().name();
            out.add(head + ": " + route.path().stream().map(m -> graph.method(m).displayName())
                    .collect(Collectors.joining(" → ")));
        }
        return out;
    }

    @Test
    void filesWithUnnamedVariablesAreRead() {
        assertTrue(result.warnings().stream().noneMatch(w -> w.contains("Modern.java")), result.warnings()::toString);
        assertTrue(callers("n.m.TMapper.touch").containsAll(List.of("Modern.unnamed", "Modern.underscoreLambda")));
    }

    @Test
    void modernSyntaxAndVarVariables() {
        assertEquals(Set.of("Modern.async", "Modern.chainedVar", "Modern.forEachVar", "Modern.localVarType",
                "Modern.patternSwitch", "Modern.recordPattern", "Modern.textBlock", "Modern.underscoreLambda",
                "Modern.unnamed", "Modern.viaSession", "Modern.yieldSwitch", "TMapper.touchTwice"),
                callers("n.m.TMapper.touch"));
        Set<String> routes = routes("n.m.TMapper.touch");
        for (String r : List.of("GET /i: Modern.localVarType", "GET /k: Modern.forEachVar", "GET /l: Modern.chainedVar",
                "GET /m: Modern.underscoreLambda", "GET /f: Modern.viaDefault → TMapper.touchTwice")) {
            assertTrue(routes.contains(r), r + " がありません: " + routes);
        }
    }

    @Test
    void statementIdsBuiltWithMethods() {
        assertEquals(Set.of("Dao.w1", "Dao.w2", "Dao.w3", "Ids.builder", "Ids.canonical", "Ids.className",
                "Ids.constFromClass", "Ids.format", "Ids.join", "Ids.method", "Ids.simpleOnly",
                "Modern.viaSessionLiteral"), callers("n.m.TMapper.raw"));
    }

    @Test
    void getNameOfANestedInterfaceUsesDollar() {
        // MyBatis の namespace は n.m.Outer$Inner。getTypeName も $ でつなぐ。getCanonicalName は n.m.Outer.Inner になり、一致しない
        assertEquals(Set.of("Ids.nested", "Ids.nestedTypeName"), callers("n.m.Outer$Inner.q"));
    }
}
