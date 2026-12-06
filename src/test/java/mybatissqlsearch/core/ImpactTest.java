package mybatissqlsearch.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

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

/** 呼び出し元を入口までさかのぼる処理を、Spring の作りをまねたテスト用のプロジェクトで確かめる */
class ImpactTest {

    private static LoadResult result;
    private static CallGraph graph;

    @BeforeAll
    static void load() throws Exception {
        Path root = Paths.get(ImpactTest.class.getResource("/impact").toURI());
        result = MapperScanner.load(root, null);
        graph = CallGraph.build(new JavaSources(root, result.sourceFiles(), w -> { }), result.sourceFiles(), n -> { });
    }

    private static int idx(String id) {
        List<SqlStatement> list = result.statements();
        for (int i = 0; i < list.size(); i++) {
            if (list.get(i).id().equals(id)) {
                return i;
            }
        }
        throw new AssertionError("文が見つかりません: " + id);
    }

    private static Impact.Result analyze(String id) {
        return Impact.analyze(graph, result.statements(), List.of(idx(id)));
    }

    /** 経路を「上の端の説明: メソッド → メソッド」の形の文字列にする */
    private static List<String> routes(Impact.Result r) {
        List<String> out = new ArrayList<>();
        for (Impact.Route route : r.routes()) {
            CallGraph.Method top = graph.method(route.top());
            String head = top.entry() != null ? top.entry().label() : route.kind().name();
            out.add(head + ": " + route.path().stream().map(id -> graph.method(id).displayName())
                    .collect(Collectors.joining(" → ")));
        }
        return out;
    }

    @Test
    void followsInterfacesLambdasInheritedMappingsAndTests() {
        List<String> routes = routes(analyze("findById"));
        assertTrue(routes.contains("GET /users/{id}: UserController.show → UserServiceImpl.find"), routes.toString());
        assertTrue(routes.contains("GET /users, /users/all: UserController.list → UserServiceImpl.find"),
                routes.toString());
        // インターフェースに書いたマッピングを、実装したメソッドの入口にする
        assertTrue(routes.contains("GET /api/users/{id}: ApiController.get → UserServiceImpl.find"), routes.toString());
        assertTrue(routes.contains("@Test: UserServiceTest.find → UserServiceImpl.find"), routes.toString());
    }

    @Test
    void followsSuperclassMethodsAndNestedClasses() {
        List<String> routes = routes(analyze("findById"));
        assertTrue(routes.contains("@Scheduled(cron = \"0 0 3 * * *\"): Jobs.nightly → Jobs.Runner.run → Jobs.report"
                + " → AdminService.report → BaseService.loadFirst"), routes.toString());
    }

    @Test
    void followsPrivateMethodsInheritedFieldsAndVar() {
        List<String> routes = routes(analyze("updateEmail"));
        assertTrue(routes.contains("POST /users/{id}/email: UserController.changeEmail → UserServiceImpl.changeEmail"
                + " → UserServiceImpl.update"), routes.toString());
        assertTrue(routes.contains("main: Main.main → AdminService.reset"), routes.toString());
        assertEquals(2, routes.size(), routes.toString());
    }

    @Test
    void reportsMethodsWithoutCallersAndStatementsWithoutCallers() {
        List<String> routes = routes(analyze("findOrders"));
        assertEquals(List.of("NO_CALLER: ItemService.first", "NO_CALLER: OrphanService.orphan",
                "NO_CALLER: OrphanService.unused"), routes);
        // private のメソッドかどうかで、使われていない可能性の高さを見分ける
        assertTrue(method("OrphanService.unused").privateMethod());
        assertTrue(!method("OrphanService.orphan").privateMethod());
        assertTrue(method("UserServiceImpl.update").privateMethod());

        Impact.Result none = analyze("deleteAll");
        assertTrue(none.routes().isEmpty());
        assertTrue(none.statements().get(0).starts().isEmpty());
    }

    @Test
    void overloadsWithOtherArgumentCountsAreNotCallers() {
        CallGraph.Method overload = null;
        for (int i = 0; i < graph.size(); i++) {
            CallGraph.Method m = graph.method(i);
            if (m.displayName().equals("UserServiceImpl.find") && m.params() == 2) {
                overload = m;
            }
        }
        assertNotNull(overload);
        assertTrue(graph.callersOf(overload.id()).isEmpty());
    }

    @Test
    void followsConstructorCalls() {
        List<String> routes = routes(analyze("countUsers"));
        assertEquals(List.of("@EventListener: Warmup.onStart → Warmup.Warmup → Warmup.Warmup"), routes);
    }

    @Test
    void superCallsDoNotReachOverridingMethods() {
        List<String> routes = routes(analyze("findById"));
        assertTrue(routes.contains("@Scheduled(fixedDelay = 1000): AuditService.audit → BaseService.loadFirst"),
                routes.toString());
        for (int i = 0; i < graph.size(); i++) {
            CallGraph.Method m = graph.method(i);
            if (m.displayName().equals("AuditService.loadFirst")) {
                assertTrue(graph.callersOf(m.id()).isEmpty(), "super.loadFirst() は親クラスのメソッドだけを呼ぶ");
            }
        }
    }

    @Test
    void interfaceCallsReachMethodsInheritedFromSuperclasses() {
        // CrudService の変数からの get() は、ItemService が親クラスから受け継いだ AbstractCrudService.get を呼ぶ
        List<String> routes = routes(analyze("findById"));
        assertTrue(routes.stream().anyMatch(r -> r.endsWith("CrudController.show → AbstractCrudService.get")),
                routes.toString());
    }

    @Test
    void mappingsOfSuperclassesUseThePathsOfSubclasses() {
        List<String> routes = routes(analyze("findById"));
        assertTrue(routes.contains("GET /items/{id}: CrudController.show → AbstractCrudService.get"), routes.toString());
    }

    @Test
    void callersIncludeFieldsDeclaredInSuperclassesUnderOtherNames() {
        List<String> callers = new ArrayList<>();
        for (var c : result.statements().get(idx("findOrders")).callers()) {
            callers.add(c.method() + ":" + c.line());
        }
        assertTrue(callers.contains("ItemService.first:7"), callers.toString());
        List<String> mains = new ArrayList<>();
        for (var c : result.statements().get(idx("updateEmail")).callers()) {
            mains.add(c.method());
        }
        assertTrue(mains.contains("AdminService.reset"), mains.toString());
    }

    @Test
    void springInjectionChoosesBeansByQualifierAndFieldName() {
        // フィールドの名前で MailNotifyService、@Qualifier で SmsNotifyService。Bean ではない FakeNotifyService は注入しない
        assertEquals(java.util.Set.of("NotifyController.mail", "NotifyController.any", "NotifyController.byResourceType",
                "NotifyTester.check"),
                callers("MailNotifyService.send"));
        // 名前を書かない @Resource はフィールドの名前の Bean。new SmsNotifyService() で作った変数からの呼び出しも呼ぶ
        assertEquals(java.util.Set.of("NotifyController.sms", "NotifyController.any", "NotifyController.byResource",
                "NotifyController.byResourceType", "NotifyCli.main", "NotifyTester.check"),
                callers("SmsNotifyService.send"));
        // Bean ではないクラスのフィールドには、Bean ではない実装も入りうる
        assertEquals(java.util.Set.of("NotifyTester.check"), callers("FakeNotifyService.send"));
        assertTrue(routes(analyze("insertSms")).contains(
                "main: NotifyCli.main → SmsNotifyService.send"), routes(analyze("insertSms")).toString());
    }

    @Test
    void callsWithSeveralImplementationsAreMarked() {
        CallGraph.Method send = method("MailNotifyService.send");
        java.util.Map<String, Integer> alternatives = new java.util.TreeMap<>();
        for (CallGraph.CallSite c : graph.callersOf(send.id())) {
            alternatives.put(graph.method(c.from()).displayName(), c.alternatives());
        }
        assertEquals(java.util.Map.of("NotifyController.any", 2, "NotifyController.mail", 1,
                "NotifyController.byResourceType", 2, "NotifyTester.check", 3), alternatives);
    }

    @Test
    void beanMethodsRegisterOnlyTheReturnedClass() {
        // @Bean のメソッドが返す PushChannel だけが Bean。引数に渡すために作った LogChannel は注入しない
        assertEquals(java.util.Set.of("ChannelUser.use"), callers("PushChannel.open"));
        assertTrue(callers("LogChannel.open").isEmpty());
    }

    @Test
    void superclassMethodsWinOverDefaultMethods() {
        // Loud と Quiet のどちらでも、親クラスの BaseGreeter.hi が動く。Greeter の default メソッドは動かない
        CallGraph.Method hi = method("BaseGreeter.hi");
        List<CallGraph.CallSite> sites = graph.callersOf(hi.id());
        assertEquals(1, sites.size(), sites.toString());
        assertEquals(1, sites.get(0).alternatives());
        assertTrue(graph.callersOf(method("Greeter.hi").id()).isEmpty());
    }

    @Test
    void runnablesRunWhereTheyAreCreated() {
        assertEquals(List.of("@Scheduled(cron = \"0 0 1 * * *\"): ExportJob.export → ExportTask.run"),
                routes(analyze("exportUsers")));
    }

    @Test
    void publishedEventsLeadToListeners() {
        // イベントを受け取るメソッドは入口のまま、publishEvent(...) で発行した API からもたどる
        assertEquals(List.of("POST /orders: OrderController.place → OrderAppService.place → AuditOnOrder.on",
                "@EventListener: AuditOnOrder.on"), routes(analyze("insertAudit")));
    }

    @Test
    void nestedSelectsRunWithTheStatementsThatUseTheResultMap() {
        // 親クラスのメソッドが返す mapper からの呼び出し（RoleApi）も経路にする
        assertEquals(List.of("GET /api/users/{id}/roles: RoleApi.roles"), routes(analyze("findUserWithRoles")).stream()
                .filter(x -> x.contains("RoleApi")).toList());
        Impact.Result r = analyze("findRoles");
        assertEquals(List.of("GET /api/users/{id}/roles: RoleApi.roles", "GET /users/{id}/roles: RoleController.roles"),
                routes(r));
        for (Impact.Route route : r.routes()) {
            assertEquals("com.example.app.mapper.UserMapper.findUserWithRoles", route.via());
        }
        SqlStatement roles = result.statements().get(idx("findRoles"));
        assertEquals(List.of("RoleApi.roles:com.example.app.mapper.UserMapper.findUserWithRoles",
                "RoleController.roles:com.example.app.mapper.UserMapper.findUserWithRoles"),
                roles.callers().stream().map(c -> c.method() + ":" + c.via()).toList());
        // 呼び出しの流れのタブも同じ場所から始める
        List<String> starts = Impact.starts(graph, roles).stream()
                .map(st -> graph.method(st.method()).displayName() + ":" + st.file().getFileName() + ":" + st.via()).toList();
        assertEquals(List.of("RoleApi.roles:RoleApi.java:com.example.app.mapper.UserMapper.findUserWithRoles",
                "RoleController.roles:RoleController.java:com.example.app.mapper.UserMapper.findUserWithRoles"), starts);
    }

    @Test
    void beanNamesFollowSpring() {
        assertEquals("userService", CallGraph.decapitalize("UserService"));
        assertEquals("URLService", CallGraph.decapitalize("URLService"));
    }

    /** メソッドを呼んでいるメソッドの名前 */
    private static java.util.Set<String> callers(String displayName) {
        java.util.Set<String> out = new java.util.HashSet<>();
        for (CallGraph.CallSite c : graph.callersOf(method(displayName).id())) {
            out.add(graph.method(c.from()).displayName());
        }
        return out;
    }

    private static CallGraph.Method method(String displayName) {
        for (int i = 0; i < graph.size(); i++) {
            if (graph.method(i).displayName().equals(displayName)) {
                return graph.method(i);
            }
        }
        throw new AssertionError("メソッドが見つかりません: " + displayName);
    }

    @Test
    void feignClientMappingsAreNotEntries() {
        for (int i = 0; i < graph.size(); i++) {
            CallGraph.Method m = graph.method(i);
            if (m.simpleType().equals("RemoteClient")) {
                assertNull(m.entry(), m.displayName());
            }
        }
    }
}
