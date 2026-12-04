package mybatissqlsearch.core;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import mybatissqlsearch.javasrc.CallGraph;
import mybatissqlsearch.javasrc.JavaSources;
import mybatissqlsearch.model.LoadResult;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** 呼び出しの木の、変数の型の決め方と Spring の Bean の選び方を確かめる */
class CallGraphTest {

    private static CallGraph graph;

    @BeforeAll
    static void load() throws Exception {
        Path root = Paths.get(CallGraphTest.class.getResource("/callgraph").toURI());
        LoadResult result = MapperScanner.load(root, null);
        graph = CallGraph.build(new JavaSources(root, result.sourceFiles(), w -> { }), result.sourceFiles(),
                result.xmlBeans(), n -> { });
    }

    /** メソッドを呼んでいるメソッドの名前 */
    private static Set<String> callers(String displayName) {
        Set<String> out = new TreeSet<>();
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
    void variablesAssignedAgainUseTheDeclaredType() {
        // new SmsNotifier() で作ったあとに MailNotifier を入れ直すので、どちらも呼びうる
        assertEquals(Set.of("CtorAlias.run", "LambdaUser.all", "LambdaUser.typed", "ParamShadow.run",
                "ReassignField.run", "ReassignLocal.run"), callers("MailNotifier.send"));
    }

    @Test
    void constructorParametersChooseBeans() {
        // 引数の名前（mailNotifier）と、引数に付けた @Qualifier を、代入したフィールドのものにする
        // setter に付けた @Autowired と、引数に付けた @Qualifier
        assertEquals(Set.of("CtorQualifier.run", "LambdaUser.all", "LambdaUser.typed", "ParamShadow.run",
                "ReassignField.run", "ReassignLocal.run", "SetterUser.run"), callers("SmsNotifier.send"));
    }

    @Test
    void beanMethodsReadPrimaryAndQualifier() {
        assertEquals(Set.of("SenderUser.primary"), callers("FastSender.post"));
        assertEquals(Set.of("SenderUser.qualified"), callers("SlowSender.post"));
        assertEquals(Set.of(), callers("PlainSender.post"));
    }

    @Test
    void theMostSpecificDefaultMethodRuns() {
        assertEquals(Set.of("AUser.call"), callers("B.x"));
        assertEquals(Set.of(), callers("A.x"));
    }

    @Test
    void lambdaParametersTakeTheElementType() {
        TreeMap<String, Integer> alternatives = new TreeMap<>();
        for (CallGraph.CallSite c : graph.callersOf(method("MailNotifier.send").id())) {
            alternatives.put(graph.method(c.from()).displayName(), c.alternatives());
        }
        assertEquals(2, alternatives.get("LambdaUser.all"));
        assertEquals(2, alternatives.get("ParamShadow.run"));
        assertEquals(1, alternatives.get("CtorAlias.run"));
    }

    @Test
    void customStereotypesMakeBeans() {
        // @DomainUseCase → @UseCase → @Service とたどり、HelloGreeting を Bean にする。Bean ではない ByeGreeting は注入しない
        assertEquals(Set.of("GreetingUser.run"), callers("HelloGreeting.say"));
        assertEquals(Set.of(), callers("ByeGreeting.say"));
    }

    @Test
    void beansInXmlAreInjected() {
        // XML で登録した inkPrinter を、フィールドの名前で選ぶ。property 要素の ref で入れる Bean も読む
        assertEquals(Set.of("PrintJob.run", "PrintUser.run"), callers("InkPrinter.print"));
        assertEquals(Set.of(), callers("LaserPrinter.print"));
        assertEquals(Set.of(), callers("ToyPrinter.print"));
    }

    @Test
    void publishedEventsReachListeners() {
        java.util.List<CallGraph.Method> on = new java.util.ArrayList<>();
        for (int i = 0; i < graph.size(); i++) {
            if (graph.method(i).displayName().equals("OrderListener.on")) {
                on.add(graph.method(i));
            }
        }
        on.sort(java.util.Comparator.comparingInt(CallGraph.Method::line));
        assertEquals(Set.of("OrderService.place", "OrderService.placeLater"), callersOf(on.get(0)));
        assertEquals(Set.of(), callersOf(on.get(1)));
        assertEquals(Set.of("OrderService.place", "OrderService.placeLater"), callers("OrderListener.any"));
        assertEquals(Set.of("OrderService.place", "OrderService.placeLater"), callers("AuditListener.onApplicationEvent"));
    }

    @Test
    void returnValuesOfMethodsAreReceivers() {
        // static メソッドの戻り値、同じクラスのメソッドの戻り値、戻り値をつないだ呼び出し。引数の数で戻り値の型を選ぶ
        assertEquals(Set.of("ChainUser.getter", "ChainUser.single", "SaveTask.doInTransactionWithoutResult"),
                callers("Dao.save"));
        assertEquals(Set.of("ChainUser.other"), callers("OtherDao.save"));
        assertEquals(Set.of("ChainUser.chain"), callers("JdbcRepo.load"));
    }

    @Test
    void transactionCallbacksRunWhereTheyAreCreated() {
        assertEquals(Set.of("TxUser.run"), callers("SaveTask.doInTransactionWithoutResult"));
    }

    private static Set<String> callersOf(CallGraph.Method m) {
        Set<String> out = new TreeSet<>();
        for (CallGraph.CallSite c : graph.callersOf(m.id())) {
            out.add(graph.method(c.from()).displayName());
        }
        return out;
    }
}
