package mybatissqlsearch.core;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;
import mybatissqlsearch.javasrc.CallGraph;
import mybatissqlsearch.javasrc.JavaSources;
import mybatissqlsearch.model.LoadResult;
import mybatissqlsearch.model.SqlStatement;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * 文の id の前に namespace を付けて SqlSession に渡す共通の DAO（session.selectList(namespace + "." + id, p)）を通した
 * 呼び出しを確かめる。namespace が決まれば、その mapper の文だけの呼び出し元にする。決まらなければ、同じ id の文を
 * すべて「namespace 不明」の印を付けた呼び出し元にする。ソースは src/test/resources/daoprefix にある
 */
class DaoPrefixTest {

    private static LoadResult result;
    private static CallGraph graph;

    @BeforeAll
    static void load() throws Exception {
        Path root = Paths.get(DaoPrefixTest.class.getResource("/daoprefix").toURI());
        result = MapperScanner.load(root, null, false);
        graph = CallGraph.build(new JavaSources(root, result.sourceFiles(), w -> { }), result.sourceFiles(), n -> { });
    }

    private static SqlStatement statement(String fullId) {
        return result.statements().stream().filter(s -> s.fullId().equals(fullId)).findFirst()
                .orElseThrow(() -> new AssertionError("文がありません: " + fullId));
    }

    /** 呼び出し元を「メソッド」か「メソッド（印）」の形にする */
    private static List<String> callers(String fullId) {
        return statement(fullId).callers().stream()
                .map(c -> c.method() + (c.note().isEmpty() ? "" : "（" + c.note() + "）")).toList();
    }

    @Test
    void namespacesPassedToTheBaseDaoNarrowTheStatement() {
        // a: super(session, "x.m.OrderMapper")、b: super(session, ItemMapper.class.getName())、
        // c: 子クラスのメソッドが返す namespace。f は setter で入れる namespace なので決まらない
        assertEquals(List.of("Service.a", "Service.f（namespace 不明）"), callers("x.m.OrderMapper.findByUser"));
        assertEquals(List.of("Service.b", "Service.f（namespace 不明）"), callers("x.m.ItemMapper.findByUser"));
        assertEquals(List.of("Service.c", "Service.f（namespace 不明）"), callers("x.m.UserMapper.findByUser"));
    }

    @Test
    void constantPrefixesAndWrappedDaosAreCertain() {
        // d: BaseDao の型の変数からの呼び出しは namespace が決まらない。e: 定数の途中までの namespace、
        // g: OrderDao を包んだメソッド、h: 同じ DAO のほかのメソッドを通した呼び出し
        assertEquals(List.of("Service.d（namespace 不明）", "Service.e", "Service.g", "Service.h"),
                callers("x.m.OrderMapper.findAll"));
        assertEquals(List.of("Service.d（namespace 不明）"), callers("x.m.ItemMapper.findAll"));
        assertEquals(List.of("Service.d（namespace 不明）"), callers("x.m.UserMapper.findAll"));
    }

    @Test
    void classArgumentsHelperMethodsAndForeignTemplates() throws Exception {
        // src/test/resources/daoprefix2:
        // OrderDaoImpl は super(OrderMapper.class) で渡し、BaseDao が mapper.getName() を namespace にする。
        // ItemDao の all(id) は、namespace() + "." + id を返す自分のメソッド statement(id) を通して渡す。
        // Jdbc の purge(table) は JdbcTemplate に渡すので、文の id を受け取るメソッドではない
        Path root = Paths.get(DaoPrefixTest.class.getResource("/daoprefix2").toURI());
        LoadResult other = MapperScanner.load(root, null, false);
        java.util.Map<String, List<String>> got = new java.util.TreeMap<>();
        for (SqlStatement s : other.statements()) {
            got.put(s.fullId(), s.callers().stream()
                    .map(c -> c.method() + (c.note().isEmpty() ? "" : "（" + c.note() + "）")).toList());
        }
        assertEquals(List.of("OrderDaoImpl.byUser"), got.get("x.m.OrderMapper.findByUser"));
        assertEquals(List.of("Service.a"), got.get("x.m.ItemMapper.findAll"));
        assertEquals(List.of(), got.get("x.m.OrderMapper.findAll"));
        assertEquals(List.of(), got.get("x.m.UserMapper.findAll"));
    }

    @Test
    void routesCarryTheNote() {
        List<SqlStatement> list = result.statements();
        int idx = list.indexOf(statement("x.m.ItemMapper.findAll"));
        List<Impact.Route> routes = Impact.analyze(graph, list, List.of(idx)).routes();
        assertEquals(1, routes.size());
        assertEquals("namespace 不明", routes.get(0).note());
    }
}
