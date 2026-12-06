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
 * mapper XML の無い継承元（BaseMapper&lt;T&gt;）と、型変数（M extends BaseMapper&lt;T&gt;）の変数から呼ぶ呼び出しを、
 * 実行する mapper の文の呼び出し元にするかを確かめる。ソースは src/test/resources/generics にある
 */
class GenericMapperTest {

    private static LoadResult result;
    private static CallGraph graph;

    @BeforeAll
    static void load() throws Exception {
        Path root = Paths.get(GenericMapperTest.class.getResource("/generics").toURI());
        result = MapperScanner.load(root, null, false);
        graph = CallGraph.build(new JavaSources(root, result.sourceFiles(), w -> { }), result.sourceFiles(), n -> { });
    }

    private static SqlStatement statement(String fullId) {
        return result.statements().stream().filter(s -> s.fullId().equals(fullId)).findFirst()
                .orElseThrow(() -> new AssertionError("文がありません: " + fullId));
    }

    private static List<String> callers(String fullId) {
        return statement(fullId).callers().stream().map(c -> c.method()).toList();
    }

    @Test
    void callsThroughTheBaseInterfaceReachEveryMapperThatHasTheStatement() {
        // BaseMapper の default メソッドと、BaseMapper<?> の変数とメソッドの型変数からの呼び出し
        assertEquals(List.of("BaseMapper.mustFind", "AbstractCrudService.get", "ItemService.c"),
                callers("x.m.ItemMapper.findById"));
        assertEquals(List.of("BaseMapper.mustFind", "AbstractCrudService.get", "UserService.a"),
                callers("x.m.UserMapper.findById"));
        assertEquals(List.of("Generic.d", "Mid.total", "UserService.b", "Util.countOf"),
                callers("x.m.UserMapper.count"));
    }

    @Test
    void typeVariablesAreBoundByTheTypeArgumentsOfSubclasses() {
        // AbstractCrudService の M は、ItemService が ItemMapper に、Mid を通して UserCrud が UserMapper にする。
        // OrderMapper にする子クラスは無いので、AbstractCrudService.get は OrderMapper の呼び出し元にしない
        assertEquals(List.of("BaseMapper.mustFind"), callers("x.m.OrderMapper.findById"));
    }

    @Test
    void routesReachTheApiThroughTheInheritedMethod() {
        List<SqlStatement> list = result.statements();
        int idx = list.indexOf(statement("x.m.ItemMapper.findById"));
        List<String> out = new ArrayList<>();
        for (Impact.Route route : Impact.analyze(graph, list, List.of(idx)).routes()) {
            CallGraph.Method top = graph.method(route.top());
            String head = top.entry() != null ? top.entry().label() : route.kind().name();
            out.add(head + ": " + route.path().stream().map(m -> graph.method(m).displayName())
                    .collect(Collectors.joining(" → ")));
        }
        assertEquals(true, out.contains("GET /items: ItemController.get → AbstractCrudService.get"), out.toString());
    }
}
