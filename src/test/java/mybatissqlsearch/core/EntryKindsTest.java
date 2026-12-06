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
 * 影響範囲の入口の種類と、static import したメソッドの呼び出しを確かめる。
 * ソースは src/test/resources/entrykinds にあり、どのクラスも Core.touch を通して TMapper.touch の文を呼ぶ
 */
class EntryKindsTest {

    private static Set<String> routes;

    @BeforeAll
    static void load() throws Exception {
        Path root = Paths.get(EntryKindsTest.class.getResource("/entrykinds").toURI());
        LoadResult result = MapperScanner.load(root, null, false);
        CallGraph graph = CallGraph.build(new JavaSources(root, result.sourceFiles(), w -> { }), result.sourceFiles(),
                n -> { });
        routes = new TreeSet<>();
        for (Impact.Route route : Impact.analyze(graph, result.statements(), List.of(0)).routes()) {
            CallGraph.Method top = graph.method(route.top());
            String head = top.entry() != null ? top.entry().kind() + " " + top.entry().label() : route.kind().name();
            routes.add(head + ": " + route.path().stream().map(m -> graph.method(m).displayName())
                    .collect(Collectors.joining(" → ")));
        }
    }

    @Test
    void jaxRsResources() {
        assertContains("HTTP GET /r/{id}: Resource.find → Core.touch");
        assertContains("HTTP POST /r: Resource.create → Core.touch");
    }

    @Test
    void retrofitClientsAreNotEntries() {
        assertContains("NO_CALLER: FakeClient.list → Core.touch");
    }

    @Test
    void startupMethods() {
        assertContains("STARTUP CommandLineRunner: Startup.Cli.run → Core.touch");
        assertContains("STARTUP ApplicationRunner: Startup.App.run → Core.touch");
        assertContains("STARTUP @PostConstruct: Startup.Warm.warm → Core.touch");
        assertContains("STARTUP InitializingBean: Startup.Props.afterPropertiesSet → Core.touch");
    }

    @Test
    void quartzAndSpringBatch() {
        assertContains("SCHEDULED Quartz のジョブ: Jobs.Quartz.execute → Core.touch");
        assertContains("BATCH Tasklet: Jobs.Step.execute → Core.touch");
        assertContains("BATCH ItemReader: Jobs.Reader.read → Core.touch");
        assertContains("BATCH ItemProcessor: Jobs.Processor.process → Core.touch");
        assertContains("BATCH ItemWriter: Jobs.Writer.write → Core.touch");
    }

    @Test
    void staticImportsAndMethodsThatShadowThem() {
        assertContains("NO_CALLER: StaticImports.imported → Core.util → Core.touch");
        // Shadowed.own は自分の util を呼ぶので、Core.util を通らない
        assertContains("NO_CALLER: Shadowed.own → Shadowed.util → Core.touch");
        assertEquals(1, routes.stream().filter(r -> r.contains("Core.util")).count(), routes::toString);
    }

    private static void assertContains(String route) {
        assertEquals(true, routes.contains(route), () -> route + " がありません: " + String.join("\n", routes));
    }
}
