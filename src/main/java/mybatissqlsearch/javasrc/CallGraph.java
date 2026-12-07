package mybatissqlsearch.javasrc;

import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.expr.ClassExpr;
import com.github.javaparser.ast.expr.CastExpr;
import com.github.javaparser.ast.body.AnnotationMemberDeclaration;
import com.github.javaparser.ast.body.AnnotationDeclaration;
import com.github.javaparser.ast.Node;
import com.github.javaparser.ast.body.BodyDeclaration;
import com.github.javaparser.ast.body.CallableDeclaration;
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration;
import com.github.javaparser.ast.body.ConstructorDeclaration;
import com.github.javaparser.ast.body.EnumConstantDeclaration;
import com.github.javaparser.ast.body.EnumDeclaration;
import com.github.javaparser.ast.body.FieldDeclaration;
import com.github.javaparser.ast.body.MethodDeclaration;
import com.github.javaparser.ast.body.Parameter;
import com.github.javaparser.ast.body.RecordDeclaration;
import com.github.javaparser.ast.body.TypeDeclaration;
import com.github.javaparser.ast.body.VariableDeclarator;
import com.github.javaparser.ast.expr.AnnotationExpr;
import com.github.javaparser.ast.expr.ArrayInitializerExpr;
import com.github.javaparser.ast.expr.AssignExpr;
import com.github.javaparser.ast.expr.EnclosedExpr;
import com.github.javaparser.ast.expr.Expression;
import com.github.javaparser.ast.expr.FieldAccessExpr;
import com.github.javaparser.ast.expr.LambdaExpr;
import com.github.javaparser.ast.expr.MemberValuePair;
import com.github.javaparser.ast.expr.MethodCallExpr;
import com.github.javaparser.ast.expr.MethodReferenceExpr;
import com.github.javaparser.ast.expr.NameExpr;
import com.github.javaparser.ast.expr.NormalAnnotationExpr;
import com.github.javaparser.ast.expr.ObjectCreationExpr;
import com.github.javaparser.ast.expr.SingleMemberAnnotationExpr;
import com.github.javaparser.ast.expr.StringLiteralExpr;
import com.github.javaparser.ast.expr.SuperExpr;
import com.github.javaparser.ast.expr.ThisExpr;
import com.github.javaparser.ast.expr.TypeExpr;
import com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt;
import com.github.javaparser.ast.stmt.ReturnStmt;
import com.github.javaparser.ast.type.ClassOrInterfaceType;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.IntConsumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import mybatissqlsearch.model.XmlBean;

/**
 * 読み込んだフォルダの Java のソースの、メソッドからメソッドへの呼び出しの木。影響範囲を調べるのに使う。
 *
 * <p>{@link CallerFinder} と同じく、型を厳密には解決せず、宣言に書いた型の名前と import から呼び出し先を推定する。
 * 呼び出し先のメソッドは名前と引数の数で決め、引数の型は見ない（同じ数の引数のオーバーロードは区別しない）。
 * インターフェースや親クラスの型の変数からの呼び出しは、実装したクラスや子クラスのメソッドの呼び出しにも数える。
 */
public final class CallGraph {

    /** コンストラクターを表すメソッドの名前 */
    public static final String CONSTRUCTOR = "<init>";
    /** static のフィールドの初期値と static の初期化ブロック（クラスを読み込んだときに動く） */
    public static final String STATIC_INIT = "<clinit>";
    /**
     * フィールドに入れたラムダとメソッド参照（Runnable task = () -> ...;）を表すメソッドの名前の頭。後ろにフィールドの名前を付ける。
     * そのフィールドのメソッドを呼ぶ（task.run()）と、このメソッドを呼ぶものとする
     */
    public static final String FIELD_LAMBDA = "<lambda>";

    /** enum の定数に書いたメソッド。enum の型の変数からの呼び出しで、定数ごとにどれかが動く */
    private final Set<Integer> constantBodyMethods = new HashSet<>();

    /** 入口（ここから処理が始まるメソッド）の種類 */
    public enum EntryKind {
        HTTP("API"), SCHEDULED("定期実行"), BATCH("バッチ"), LISTENER("イベント"), STARTUP("起動時"), MAIN("main"),
        TEST("テスト");

        private final String label;

        EntryKind(String label) {
            this.label = label;
        }

        public String label() {
            return label;
        }
    }

    /** 入口。label は「GET /users/{id}」や「@Scheduled(cron = "0 0 * * * *")」のような説明 */
    public record Entry(EntryKind kind, String label) {
    }

    /**
     * メソッドかコンストラクター。
     *
     * @param type       クラスのパッケージ付きの名前（入れ子のクラスは Outer.Inner）
     * @param simpleType クラスの名前（入れ子のクラスは Outer.Inner）
     * @param params     引数の数
     * @param varargs    最後の引数が可変長か
     * @param line       宣言の最初の行（アノテーションを含む）
     * @param privateMethod private を付けたメソッドかコンストラクターか。同じクラスの中からしか呼べない
     */
    public record Method(int id, String type, String simpleType, String name, int params, boolean varargs,
                         Path file, String relativePath, int line, int endLine, Entry entry, boolean privateMethod) {

        /** 「クラス.メソッド」の形の名前 */
        public String displayName() {
            if (name.equals(STATIC_INIT)) {
                return simpleType + "（static の初期化）";
            }
            if (name.startsWith(FIELD_LAMBDA)) {
                return simpleType + "." + name.substring(FIELD_LAMBDA.length()) + "（フィールドのラムダ）";
            }
            return simpleType + "." + (name.equals(CONSTRUCTOR) ? simpleType.substring(simpleType.lastIndexOf('.') + 1)
                    : name);
        }

        Method withEntry(Entry e) {
            return new Method(id, type, simpleType, name, params, varargs, file, relativePath, line, endLine, e,
                    privateMethod);
        }
    }

    /**
     * 呼び出し。from のメソッドの line 行で呼んでいる。
     *
     * @param alternatives インターフェースや親クラスの型からの呼び出しで、実際に動くメソッドの候補の数。
     *                     2 以上なら、このメソッドを呼ぶとは限らない
     */
    public record CallSite(int from, int line, int alternatives) {
    }

    /**
     * 呼び出し先を解決したあとの呼び出し。args は引数の数（メソッド参照は -1）。
     * exact は、子クラスの上書きしたメソッドを呼ばない呼び出し（super.m() とコンストラクター）。
     * field は、フィールドの変数からの呼び出しのときのフィールドの名前、qualifier はそのフィールドの
     * {@code @Qualifier} や {@code @Resource} の Bean の名前。Spring が注入する Bean を選ぶのに使う。
     * method は、呼ぶメソッドが 1 つに決まっているとき（イベントの受け手）のその id。決まっていなければ -1
     */
    private record Call(int from, int line, String target, String name, int args, boolean exact, String field,
                        String qualifier, int method) {
    }

    /** publishEvent(...) で発行するイベント。typeName はイベントのクラスの名前 */
    private record RawEvent(int from, int line, String typeName, FileContext ctx) {
    }

    /** イベントを受け取るメソッド（@EventListener か ApplicationListener の onApplicationEvent）と、受け取るイベントの型の名前 */
    private record Listener(int method, List<String> typeNames, FileContext ctx) {
    }

    /**
     * 呼び出しの左側の式から分かったこと。field は、フィールドの変数のときのフィールドの名前。
     * kind が RETURN のときは、name が戻り値を使うメソッドの名前、inner がそのメソッドの呼び出しの左側、args がその引数の数
     */
    private record Recv(Receiver kind, String name, String field, Recv inner, int args) {

        Recv(Receiver kind, String name, String field) {
            this(kind, name, field, null, 0);
        }
    }

    /** @Bean を付けたメソッドが作るクラス。名前はメソッドの名前か、@Bean に書いた名前 */
    private record BeanFactory(List<String> typeNames, FileContext ctx, String beanName, boolean primary,
                               String qualifier) {
    }

    /** import とパッケージと、ファイルの中で宣言した型（単純名からパッケージ付きの名前）。型の名前を解決するのに使う */
    private record FileContext(Imports imports, Map<String, String> local) {
    }

    /** @GetMapping などのアノテーションの中身。パスの先頭は、クラスの @RequestMapping で決まる */
    private record HttpMapping(String verb, List<String> paths) {
    }

    private static final class TypeInfo {
        final FileContext ctx;
        /** クラスに付けた @RequestMapping のパス。付けていなければ null */
        List<String> prefixes;
        boolean feign;
        /** インターフェースか抽象クラス */
        boolean abstractType;
        /** Spring の Bean（@Service などを付けたクラスか、@Bean のメソッドで作るクラス） */
        boolean bean;
        String beanName;
        /** クラスに付けた @Qualifier の名前 */
        String qualifier;
        boolean primary;
        /**
         * フィールドの名前から、そのフィールドに付けた @Qualifier や @Named の Bean の名前。
         * 名前を書かない @Resource は、フィールドの名前の前に SOFT_NAME を付ける
         */
        final Map<String, String> fieldQualifiers = new HashMap<>();
        /** Spring が Bean を入れうるフィールド（static でなく、初期値を書いていないか、@Autowired などを付けたもの） */
        final Set<String> injectableFields = new HashSet<>();
        /** コンストラクターで受け取って入れるフィールドの名前から、その引数の名前（フィールドと違うときだけ） */
        final Map<String, String> fieldAliases = new HashMap<>();
        /** @Autowired、@Inject、@Resource を付けたフィールド */
        final Set<String> autowiredFields = new HashSet<>();
        String simpleName;
        /** アノテーションの宣言（@interface）か */
        boolean annotationType;
        /** アノテーションの宣言で、value を @AliasFor で別のアノテーション（@Component など）の value にしているか */
        boolean valueIsAlias;
        /** クラスに付けたアノテーションの単純名から、value に書いた文字列（無ければ空文字） */
        final Map<String, String> annotations = new HashMap<>();
        /** setter のプロパティの名前（setFoo なら foo）から、setter が値を入れるフィールドの名前 */
        final Map<String, String> setterFields = new HashMap<>();
        /** extends で書いた親クラス（インターフェースは除く）。無ければ null */
        String superClassName;
        String superClass;
        final List<String> superNames = new ArrayList<>();
        /** 型変数の名前（class Base&lt;S&gt; の S） */
        final List<String> typeParams = new ArrayList<>();
        /** 型変数の名前から、extends に書いた上限の型の名前（class Base&lt;S extends Svc&gt; の Svc） */
        final Map<String, String> typeParamBounds = new HashMap<>();
        /** extends や implements に書いた型の名前から、そこに書いた型引数の型の名前（Base&lt;UserService&gt; の UserService） */
        final Map<String, List<String>> superArgNames = new HashMap<>();
        boolean record;
        /** enum の定数の名前（Kind.X.go() の X） */
        final Set<String> enumConstants = new HashSet<>();
        final Map<String, String> fieldNames = new HashMap<>();
        final List<String> supers = new ArrayList<>();
        final Map<String, String> fields = new HashMap<>();
        final Map<String, List<Integer>> methods = new HashMap<>();

        /** 型を宣言したファイルと、型の名前を書いた行 */
        Path file;
        String relativePath;
        int line;

        TypeInfo(FileContext ctx) {
            this.ctx = ctx;
        }
    }

    /**
     * 呼び出し先の型の決め方。RETURN は、ほかのメソッドの戻り値（getService().find() の getService()）の型。
     * MEMBER は、ほかのオブジェクトのフィールド（holder.service）。name がフィールドの名前、inner がそのオブジェクトの式
     */
    private enum Receiver { SELF, SUPER, TYPE, FIELD, RETURN, MEMBER }

    private record RawCall(int from, int line, Receiver kind, String name, FileContext ctx, String owner,
                           String method, int args, boolean exact, String field, Recv receiver) {
    }

    private static final Pattern TYPE_DECL = Pattern.compile("\\b(?:class|interface|enum|record)\\s+([A-Za-z_$][\\w$]*)");
    private static final Set<String> HTTP_MAPPINGS = Set.of(
            "GetMapping", "PostMapping", "PutMapping", "DeleteMapping", "PatchMapping", "RequestMapping");
    /** JAX-RS（javax.ws.rs と jakarta.ws.rs）の HTTP メソッドのアノテーション */
    private static final Set<String> JAX_RS_VERBS = Set.of("GET", "POST", "PUT", "DELETE", "PATCH", "HEAD", "OPTIONS");
    private static final Set<String> LISTENERS = Set.of("EventListener", "TransactionalEventListener",
            "KafkaListener", "JmsListener", "RabbitListener", "SqsListener", "StreamListener", "MessageMapping");
    private static final Set<String> TESTS = Set.of(
            "Test", "ParameterizedTest", "RepeatedTest", "TestFactory", "TestTemplate");
    private static final Map<String, String> SERVLET_METHODS = Map.of(
            "doGet", "GET", "doPost", "POST", "doPut", "PUT", "doDelete", "DELETE", "service", "");
    private static final int MAX_LABEL = 120;
    /** Spring の Bean にするアノテーション */
    private static final Set<String> BEAN_ANNOTATIONS = Set.of(
            "Component", "Service", "Repository", "Controller", "RestController", "Named", "Configuration",
            "SpringBootApplication", "SpringBootConfiguration", "TestConfiguration", "ControllerAdvice",
            "RestControllerAdvice");
    /** イベントを受け取るメソッドに付けるアノテーション */
    private static final Set<String> EVENT_LISTENERS = Set.of("EventListener", "TransactionalEventListener");
    /** フィールドに Bean を入れるアノテーション */
    private static final Set<String> INJECT_ANNOTATIONS = Set.of("Autowired", "Inject", "Resource");
    /** 名前を書かない @Resource の印。フィールドの名前の Bean を先に探し、無ければ型で選ぶ */
    private static final String SOFT_NAME = "~";
    /**
     * new で作ると、別のスレッドなどで run() や call() が動くクラス。
     * Spring の TransactionTemplate に渡すコールバックも、渡した場所で doInTransaction(...) が動く
     */
    private static final Map<String, String> TASK_TYPES = Map.of(
            "Runnable", "run", "Thread", "run", "TimerTask", "run", "Callable", "call",
            "TransactionCallback", "doInTransaction",
            "TransactionCallbackWithoutResult", "doInTransactionWithoutResult");

    private final List<Method> methods = new ArrayList<>();
    private final Map<String, TypeInfo> types = new HashMap<>();
    private final Map<String, List<String>> subtypes = new HashMap<>();
    private final Map<String, List<Call>> callsByName = new HashMap<>();
    /** 読んでいるファイルのクラスの、ラムダかメソッド参照を入れたフィールドの名前 */
    private final Set<String> lambdaFieldNames = new HashSet<>();
    /** 読んでいるファイルの、フィールドの初期値からラムダを入れたフィールドへの呼び出し */
    private final List<Call> lambdaInitCalls = new ArrayList<>();
    private final Map<Path, List<Method>> methodsByFile = new HashMap<>();
    /** メソッドの名前を書いた行（アノテーションの行ではなく、宣言の名前の行）。ソースのタブで宣言を押したときに使う */
    private final Map<Integer, Integer> nameLines = new HashMap<>();
    private final Map<Integer, HttpMapping> httpMappings = new HashMap<>();
    private final Map<Integer, List<CallSite>> callersCache = new ConcurrentHashMap<>();
    private final List<BeanFactory> beanFactories = new ArrayList<>();
    private final List<XmlBean> xmlBeans = new ArrayList<>();
    /** 引数に渡したクラスの型を返すメソッドの名前と、その引数の位置（{@link Declarations#collectClassTypedMethods}） */
    private final Map<String, Set<Integer>> classTyped = new HashMap<>();
    /** 引数に渡した値と同じ型を返すメソッドの「名前/引数の数」と、その引数の位置 */
    private final Map<String, Set<Integer>> valueTyped = new HashMap<>();
    private final List<RawEvent> rawEvents = new ArrayList<>();
    private final List<Listener> listeners = new ArrayList<>();
    private final Map<String, Set<String>> concreteCache = new ConcurrentHashMap<>();
    private final Map<String, Integer> implCache = new ConcurrentHashMap<>();
    /** メソッドの戻り値の型の名前（クラスかインターフェースの型のものだけ） */
    private final Map<Integer, String> returnTypeNames = new HashMap<>();
    /** 本体の無いメソッド（インターフェースのメソッドと抽象メソッド） */
    private final Set<Integer> abstractMethods = new HashSet<>();

    private CallGraph() {
    }

    /**
     * ファイルを 1 つずつ解析して、呼び出しの木を作る。構文木はメモリに残さない。
     *
     * @param progress 調べたファイルの数を受け取る
     */
    public static CallGraph build(JavaSources sources, List<Path> files, IntConsumer progress) {
        return build(sources, files, List.of(), progress);
    }

    /** @param xmlBeans Spring の XML の設定ファイルで登録した Bean */
    public static CallGraph build(JavaSources sources, List<Path> files, List<XmlBean> xmlBeans, IntConsumer progress) {
        CallGraph g = new CallGraph();
        g.xmlBeans.addAll(xmlBeans);
        // 呼び出し先の型の名前が、読み込んだフォルダのクラスの名前でなければ、その呼び出しは残さない（String や List など）
        Set<String> projectNames = new HashSet<>();
        for (Path file : files) {
            String text = sources.textOnce(file);
            Matcher m = TYPE_DECL.matcher(text);
            while (m.find()) {
                projectNames.add(m.group(1));
            }
            Declarations.collectClassTypedMethods(text, g.classTyped);
            Declarations.collectValueTypedMethods(text, g.valueTyped);
        }
        List<RawCall> raw = new ArrayList<>();
        int count = 0;
        for (Path file : files) {
            count++;
            if (count % 50 == 0 || count == files.size()) {
                progress.accept(count);
            }
            Optional<CompilationUnit> unit;
            try {
                unit = sources.parseOnce(file);
            } catch (RuntimeException | StackOverflowError e) {
                continue;
            }
            if (unit.isPresent()) {
                try {
                    g.read(sources, file, unit.get(), projectNames, raw);
                } catch (RuntimeException | StackOverflowError e) {
                    // 1 つのファイルで失敗しても、ほかのファイルは調べる
                }
            }
        }
        g.resolve(raw);
        return g;
    }

    // ---- ファイルを読む ----

    private void read(JavaSources sources, Path file, CompilationUnit unit, Set<String> projectNames,
                      List<RawCall> raw) {
        Imports imports = Imports.of(unit);
        String pkg = imports.pkg();
        Map<String, String> local = new HashMap<>();
        List<TypeDeclaration<?>> declared = new ArrayList<>();
        for (TypeDeclaration<?> t : unit.findAll(TypeDeclaration.class)) {
            Optional<String> fqn = t.getFullyQualifiedName();
            if (fqn.isPresent()) {
                local.putIfAbsent(t.getNameAsString(), fqn.get());
                declared.add(t);
            }
        }
        FileContext ctx = new FileContext(imports, Map.copyOf(local));
        String relative = sources.relative(file);
        Map<Node, Integer> ids = new IdentityHashMap<>();
        lambdaFieldNames.clear();
        lambdaInitCalls.clear();
        for (TypeDeclaration<?> t : declared) {
            String fqn = t.getFullyQualifiedName().get();
            String simple = pkg.isEmpty() ? fqn : fqn.substring(pkg.length() + 1);
            TypeInfo info = types.computeIfAbsent(fqn, k -> new TypeInfo(ctx));
            if (info.file == null) {
                info.file = file;
                info.relativePath = relative;
                info.line = t.getName().getBegin().map(p -> p.line).orElse(1);
            }
            if (t instanceof ClassOrInterfaceDeclaration c) {
                c.getExtendedTypes().forEach(x -> info.superNames.add(x.getNameWithScope()));
                if (!c.isInterface() && c.getExtendedTypes().isNonEmpty()) {
                    info.superClassName = c.getExtendedTypes(0).getNameWithScope();
                }
                c.getImplementedTypes().forEach(x -> info.superNames.add(x.getNameWithScope()));
                c.getTypeParameters().forEach(tp -> {
                    info.typeParams.add(tp.getNameAsString());
                    tp.getTypeBound().getFirst().ifPresent(b -> info.typeParamBounds.put(tp.getNameAsString(),
                            Declarations.typeName(b)));
                });
                for (ClassOrInterfaceType x : concatTypes(c.getExtendedTypes(), c.getImplementedTypes())) {
                    x.getTypeArguments().ifPresent(args -> info.superArgNames.putIfAbsent(x.getNameWithScope(),
                            args.stream().map(Declarations::typeName).toList()));
                }
            } else if (t instanceof EnumDeclaration e) {
                e.getImplementedTypes().forEach(x -> info.superNames.add(x.getNameWithScope()));
                e.getEntries().forEach(c -> info.enumConstants.add(c.getNameAsString()));
            } else if (t instanceof RecordDeclaration r) {
                r.getImplementedTypes().forEach(x -> info.superNames.add(x.getNameWithScope()));
                info.record = true;
            }
            Declarations.fields(t, true).forEach(info.fieldNames::putIfAbsent);
            info.prefixes = classPaths(t);
            info.feign = hasAnnotation(t, "FeignClient");
            info.abstractType = t instanceof ClassOrInterfaceDeclaration c && (c.isInterface() || c.isAbstract())
                    || t instanceof AnnotationDeclaration;
            info.simpleName = t.getNameAsString();
            for (AnnotationExpr a : t.getAnnotations()) {
                String v = stringValue(a, "value");
                info.annotations.putIfAbsent(a.getName().getIdentifier(), v == null ? "" : v);
            }
            if (t instanceof AnnotationDeclaration ad) {
                info.annotationType = true;
                for (BodyDeclaration<?> member : ad.getMembers()) {
                    if (member instanceof AnnotationMemberDeclaration amd && amd.getNameAsString().equals("value")
                            && amd.getAnnotations().stream().anyMatch(x -> x.getName().getIdentifier().equals("AliasFor"))) {
                        info.valueIsAlias = true;
                    }
                }
            }
            readSpring(t, info, ctx);
            boolean applicationListener = info.superNames.stream()
                    .anyMatch(n -> n.equals("ApplicationListener") || n.endsWith(".ApplicationListener"));
            boolean servlet = info.superNames.stream().anyMatch(n -> n.endsWith("HttpServlet"));
            Set<String> supers = new HashSet<>();
            info.superNames.forEach(n -> supers.add(n.substring(n.lastIndexOf('.') + 1)));
            for (BodyDeclaration<?> member : t.getMembers()) {
                if (!(member instanceof CallableDeclaration<?> cd)) {
                    continue;
                }
                String name = cd instanceof ConstructorDeclaration ? CONSTRUCTOR : cd.getNameAsString();
                int params = cd.getParameters().size();
                boolean varargs = params > 0 && cd.getParameter(params - 1).isVarArgs();
                int line = cd.getBegin().map(p -> p.line).orElse(0);
                int end = cd.getEnd().map(p -> p.line).orElse(line);
                Entry entry = info.feign ? null : entry(cd, servlet, supers);
                Method m = new Method(methods.size(), fqn, simple, name, params, varargs, file, relative, line, end, entry,
                        cd.isPrivate());
                methods.add(m);
                HttpMapping mapping = info.feign ? null : httpMapping(cd);
                if (mapping != null) {
                    httpMappings.put(m.id(), mapping);
                }
                ids.put(cd, m.id());
                nameLines.put(m.id(), cd.getName().getBegin().map(p -> p.line).orElse(line));
                if (cd instanceof MethodDeclaration md) {
                    String rt = Declarations.typeName(md.getType());
                    if (!rt.isEmpty()) {
                        returnTypeNames.put(m.id(), rt);
                    }
                }
                List<String> events = listenedEvents(cd, applicationListener);
                if (!events.isEmpty()) {
                    listeners.add(new Listener(m.id(), events, ctx));
                }
                if (cd instanceof MethodDeclaration md && md.getBody().isEmpty()) {
                    abstractMethods.add(m.id());
                }
                info.methods.computeIfAbsent(name, k -> new ArrayList<>()).add(m.id());
                methodsByFile.computeIfAbsent(file, k -> new ArrayList<>()).add(m);
            }
            addHiddenBodies(t, info, fqn, simple, file, relative, ids);
        }
        Declarations declarations = new Declarations(true);
        declarations.classTypedMethods(classTyped);
        declarations.valueTypedMethods(valueTyped);
        for (MethodCallExpr call : unit.findAll(MethodCallExpr.class)) {
            Recv receiver = receiverOrNull(call.getScope().orElse(null), call, declarations);
            addCall(raw, ids, ctx, projectNames, call, receiver, call.getNameAsString(), call.getArguments().size());
            if (call.getNameAsString().equals("publishEvent") && call.getArguments().size() == 1) {
                String type = eventType(call.getArgument(0), declarations);
                Integer from = owner(call, ids);
                if (type != null && from != null) {
                    rawEvents.add(new RawEvent(from, call.getBegin().map(p -> p.line).orElse(0), type, ctx));
                }
            }
        }
        for (MethodReferenceExpr ref : unit.findAll(MethodReferenceExpr.class)) {
            String name = ref.getIdentifier().equals("new") ? CONSTRUCTOR : ref.getIdentifier();
            addCall(raw, ids, ctx, projectNames, ref, receiverOrNull(ref.getScope(), ref, declarations), name, -1);
        }
        for (ObjectCreationExpr create : unit.findAll(ObjectCreationExpr.class)) {
            String type = declarations.createdType(create);
            if (!type.isEmpty()) {
                addCall(raw, ids, ctx, projectNames, create, new Recv(Receiver.TYPE, type, null), CONSTRUCTOR,
                        create.getArguments().size());
            }
        }
        // enum の定数はその enum のコンストラクターを呼ぶ
        for (EnumDeclaration e : unit.findAll(EnumDeclaration.class)) {
            String type = e.getFullyQualifiedName().orElse(null);
            for (EnumConstantDeclaration c : type == null ? List.<EnumConstantDeclaration>of() : e.getEntries()) {
                addCall(raw, ids, ctx, projectNames, c.getName(), new Recv(Receiver.TYPE, type, null), CONSTRUCTOR,
                        c.getArguments().size());
            }
        }
        if (!lambdaFieldNames.isEmpty()) {
            addLambdaFieldReferences(unit, ids, declarations);
        }
        lambdaInitCalls.clear();
        // this(...) と super(...)。this(...) は同じクラスのコンストラクターだけを呼ぶ
        for (ExplicitConstructorInvocationStmt call : unit.findAll(ExplicitConstructorInvocationStmt.class)) {
            Integer from = owner(call, ids);
            Recv receiver = from == null ? null : call.isThis()
                    ? new Recv(Receiver.TYPE, methods.get(from).type(), null) : new Recv(Receiver.SUPER, "", null);
            addCall(raw, ids, ctx, projectNames, call, receiver, CONSTRUCTOR, call.getArguments().size());
        }
    }

    /**
     * メソッドが受け取るイベントの型の名前。@EventListener(OrderCreated.class) や classes = {...} に書いたクラスか、
     * 無ければ最初の引数の型。ApplicationListener を実装したクラスの onApplicationEvent は、引数の型。
     * イベントを受け取るメソッドでなければ空
     */
    private static List<String> listenedEvents(CallableDeclaration<?> cd, boolean applicationListener) {
        List<String> out = new ArrayList<>();
        boolean listener = false;
        for (AnnotationExpr a : cd.getAnnotations()) {
            if (!EVENT_LISTENERS.contains(a.getName().getIdentifier())) {
                continue;
            }
            listener = true;
            List<Expression> values = new ArrayList<>();
            if (a instanceof SingleMemberAnnotationExpr sm) {
                values.add(sm.getMemberValue());
            } else if (a instanceof NormalAnnotationExpr n) {
                for (MemberValuePair p : n.getPairs()) {
                    if (p.getNameAsString().equals("value") || p.getNameAsString().equals("classes")) {
                        values.add(p.getValue());
                    }
                }
            }
            for (Expression v : values) {
                List<Expression> items = v instanceof ArrayInitializerExpr arr ? arr.getValues() : List.of(v);
                for (Expression item : items) {
                    if (item instanceof ClassExpr c) {
                        out.add(Declarations.typeName(c.getType()));
                    }
                }
            }
        }
        if (!listener && !(applicationListener && cd.getNameAsString().equals("onApplicationEvent"))) {
            return List.of();
        }
        if (out.isEmpty() && cd.getParameters().size() == 1) {
            out.add(Declarations.typeName(cd.getParameter(0).getType()));
        }
        out.removeIf(String::isEmpty);
        return out;
    }

    /** publishEvent(...) に渡したイベントの型の名前。分からなければ null */
    private static String eventType(Expression e, Declarations declarations) {
        while (e instanceof EnclosedExpr en) {
            e = en.getInner();
        }
        if (e instanceof ObjectCreationExpr o) {
            String t = Declarations.typeName(o.getType());
            return t.isEmpty() ? null : t;
        }
        if (e instanceof CastExpr c) {
            String t = Declarations.typeName(c.getType());
            return t.isEmpty() ? null : t;
        }
        if (e instanceof NameExpr n) {
            Declarations.Found f = declarations.find(n, n.getNameAsString(), false);
            return f == null || f.type().isEmpty() || f.type().equals(Declarations.VAR_UNKNOWN) ? null : f.type();
        }
        return null;
    }

    /** Bean のアノテーション、フィールドの @Qualifier と @Resource、@Bean のメソッドを読む */
    private void readSpring(TypeDeclaration<?> t, TypeInfo info, FileContext ctx) {
        for (AnnotationExpr a : t.getAnnotations()) {
            String n = a.getName().getIdentifier();
            if (BEAN_ANNOTATIONS.contains(n)) {
                info.bean = true;
                String name = stringValue(a, "value");
                if (name != null && !name.isEmpty()) {
                    info.beanName = name;
                }
            } else if (n.equals("Qualifier")) {
                info.qualifier = stringValue(a, "value");
            } else if (n.equals("Primary")) {
                info.primary = true;
            }
        }
        if (info.bean && info.beanName == null) {
            info.beanName = decapitalize(t.getNameAsString());
        }
        boolean isInterface = t instanceof ClassOrInterfaceDeclaration c && c.isInterface();
        for (FieldDeclaration f : t.getFields()) {
            boolean autowired = f.getAnnotations().stream()
                    .anyMatch(a -> INJECT_ANNOTATIONS.contains(a.getName().getIdentifier()));
            for (VariableDeclarator v : f.getVariables()) {
                String name = v.getNameAsString();
                String q = injectionName(f.getAnnotations(), name);
                if (q != null) {
                    info.fieldQualifiers.put(name, q);
                }
                if (autowired) {
                    info.autowiredFields.add(name);
                }
                if (!f.isStatic() && !isInterface && (autowired || v.getInitializer().isEmpty())) {
                    info.injectableFields.add(name);
                }
            }
        }
        // コンストラクターの引数。this.target = mailNotifier; と書いたフィールドに入れるものとし、
        // 引数に付けた @Qualifier と、Bean を名前で選ぶときの引数の名前を、そのフィールドのものにする。
        // 代入が見つからなければ、引数と同じ名前のフィールド（Lombok の @RequiredArgsConstructor など）に入れるものとする
        for (ConstructorDeclaration c : t.getConstructors()) {
            Map<String, String> assignedTo = new HashMap<>();
            for (AssignExpr a : c.findAll(AssignExpr.class)) {
                Expression target = a.getTarget();
                String f = target instanceof FieldAccessExpr fa && fa.getScope() instanceof ThisExpr ? fa.getNameAsString()
                        : target instanceof NameExpr n ? n.getNameAsString() : null;
                if (f != null && a.getValue() instanceof NameExpr v) {
                    assignedTo.putIfAbsent(v.getNameAsString(), f);
                }
            }
            for (Parameter p : c.getParameters()) {
                String param = p.getNameAsString();
                String field = assignedTo.getOrDefault(param, param);
                String q = injectionName(p.getAnnotations(), null);
                if (q != null) {
                    info.fieldQualifiers.putIfAbsent(field, q);
                } else if (!field.equals(param)) {
                    info.fieldAliases.putIfAbsent(field, param);
                }
            }
        }
        // setter。setFoo(x) { this.bar = x; } なら、プロパティ foo の値を bar に入れる。
        // @Autowired などを付けた setter は、引数に付けた @Qualifier と引数の名前を、そのフィールドの Bean を選ぶのに使う
        for (MethodDeclaration m : t.getMethods()) {
            if (m.isStatic() || m.getParameters().size() != 1) {
                continue;
            }
            String param = m.getParameter(0).getNameAsString();
            String assigned = null;
            for (AssignExpr a : m.findAll(AssignExpr.class)) {
                Expression target = a.getTarget();
                String f = target instanceof FieldAccessExpr fa && fa.getScope() instanceof ThisExpr ? fa.getNameAsString()
                        : target instanceof NameExpr n ? n.getNameAsString() : null;
                if (f != null && !f.equals(param) && a.getValue() instanceof NameExpr v && v.getNameAsString().equals(param)) {
                    assigned = f;
                    break;
                }
            }
            String name = m.getNameAsString();
            String property = name.length() > 3 && name.startsWith("set") && Character.isUpperCase(name.charAt(3))
                    ? decapitalize(name.substring(3)) : null;
            if (property != null) {
                info.setterFields.putIfAbsent(property, assigned != null ? assigned : property);
            }
            boolean inject = m.getAnnotations().stream()
                    .anyMatch(a -> INJECT_ANNOTATIONS.contains(a.getName().getIdentifier()));
            String field = assigned != null ? assigned : property;
            if (!inject || field == null) {
                continue;
            }
            info.autowiredFields.add(field);
            info.injectableFields.add(field);
            String q = injectionName(m.getParameter(0).getAnnotations(), null);
            if (q == null) {
                // @Resource を付けた setter の Bean の名前は、プロパティの名前
                q = injectionName(m.getAnnotations(), property);
            }
            if (q != null) {
                info.fieldQualifiers.putIfAbsent(field, q);
            } else if (!field.equals(param)) {
                info.fieldAliases.putIfAbsent(field, param);
            }
        }
        for (MethodDeclaration m : t.getMethods()) {
            for (AnnotationExpr a : m.getAnnotations()) {
                if (a.getName().getIdentifier().equals("Bean")) {
                    String name = stringValue(a, "name");
                    if (name == null) {
                        name = stringValue(a, "value");
                    }
                    List<String> created = new ArrayList<>();
                    created.add(Declarations.typeName(m.getType()));
                    created.addAll(returnedTypes(m));
                    String qualifier = null;
                    boolean primary = false;
                    for (AnnotationExpr b : m.getAnnotations()) {
                        String n = b.getName().getIdentifier();
                        if (n.equals("Primary")) {
                            primary = true;
                        } else if (n.equals("Qualifier")) {
                            qualifier = stringValue(b, "value");
                        }
                    }
                    beanFactories.add(new BeanFactory(created, ctx,
                            name == null || name.isEmpty() ? m.getNameAsString() : name, primary, qualifier));
                }
            }
        }
    }

    /**
     * @Bean のメソッドが return で返す、new で作ったクラス。return new X(...) と、
     * X x = new X(...); ... return x; の形を読む。メソッドの中のラムダや無名クラスの return は見ない
     */
    private static List<String> returnedTypes(MethodDeclaration m) {
        List<String> out = new ArrayList<>();
        for (ReturnStmt r : m.findAll(ReturnStmt.class)) {
            if (!ownReturn(r, m) || r.getExpression().isEmpty()) {
                continue;
            }
            Expression e = r.getExpression().get();
            while (e instanceof EnclosedExpr en) {
                e = en.getInner();
            }
            if (e instanceof NameExpr n) {
                for (VariableDeclarator v : m.findAll(VariableDeclarator.class)) {
                    if (v.getNameAsString().equals(n.getNameAsString()) && v.getInitializer().isPresent()) {
                        e = v.getInitializer().get();
                    }
                }
            }
            if (e instanceof ObjectCreationExpr o && o.getAnonymousClassBody().isEmpty()) {
                out.add(Declarations.typeName(o.getType()));
            }
        }
        return out;
    }

    /** return 文が、ラムダや無名クラスの中ではなく、メソッド m 自身のものか */
    private static boolean ownReturn(ReturnStmt r, MethodDeclaration m) {
        for (Node n = r.getParentNode().orElse(null); n != null; n = n.getParentNode().orElse(null)) {
            if (n == m) {
                return true;
            }
            if (n instanceof LambdaExpr || n instanceof CallableDeclaration<?>) {
                return false;
            }
        }
        return false;
    }

    /**
     * @Qualifier("名前") や @Named("名前") の名前か、@Resource の Bean の名前。
     * 名前を書かない @Resource は、SOFT_NAME を前に付けたフィールドの名前（その名前の Bean が無ければ型で選ぶ）。
     * どれも無ければ null
     */
    private static String injectionName(List<AnnotationExpr> annotations, String fieldName) {
        for (AnnotationExpr a : annotations) {
            String n = a.getName().getIdentifier();
            if (n.equals("Qualifier") || n.equals("Named")) {
                return stringValue(a, "value");
            }
            if (n.equals("Resource")) {
                String name = stringValue(a, "name");
                if (name != null && !name.isEmpty()) {
                    return name;
                }
                return fieldName == null ? null : SOFT_NAME + fieldName;
            }
        }
        return null;
    }

    /** アノテーションの、文字列で書いた値。無ければ null */
    private static String stringValue(AnnotationExpr a, String key) {
        if (a instanceof SingleMemberAnnotationExpr s && key.equals("value")) {
            return s.getMemberValue() instanceof StringLiteralExpr l ? l.asString() : null;
        }
        if (a instanceof NormalAnnotationExpr n) {
            for (MemberValuePair p : n.getPairs()) {
                if (p.getNameAsString().equals(key)) {
                    Expression v = p.getValue();
                    if (v instanceof ArrayInitializerExpr arr && !arr.getValues().isEmpty()) {
                        v = arr.getValues().get(0);
                    }
                    return v instanceof StringLiteralExpr l ? l.asString() : null;
                }
            }
        }
        return null;
    }

    /** Spring が付ける Bean の名前（java.beans.Introspector.decapitalize と同じ。先頭の 2 文字が大文字ならそのまま） */
    public static String decapitalize(String name) {
        if (name.isEmpty() || name.length() > 1 && Character.isUpperCase(name.charAt(1))
                && Character.isUpperCase(name.charAt(0))) {
            return name;
        }
        return Character.toLowerCase(name.charAt(0)) + name.substring(1);
    }

    /**
     * ラムダを入れたフィールドを書いたところ（task.run()、executor.submit(task)、return task;）から、そのラムダを呼ぶものとする。
     * ラムダを書いたメソッドの中で呼ぶものとする、メソッドの中のラムダと同じ扱い。自分か外側のクラスのフィールドだけを見る
     */
    private void addLambdaFieldReferences(CompilationUnit unit, Map<Node, Integer> ids, Declarations declarations) {
        List<Expression> refs = new ArrayList<>();
        for (NameExpr n : unit.findAll(NameExpr.class)) {
            if (lambdaFieldNames.contains(n.getNameAsString())) {
                refs.add(n);
            }
        }
        for (FieldAccessExpr f : unit.findAll(FieldAccessExpr.class)) {
            if (f.getScope() instanceof ThisExpr && lambdaFieldNames.contains(f.getNameAsString())) {
                refs.add(f);
            }
        }
        Set<String> referenced = new HashSet<>();
        for (Expression ref : refs) {
            String field = ref instanceof NameExpr n ? n.getNameAsString() : ((FieldAccessExpr) ref).getNameAsString();
            if (ref.getParentNode().orElse(null) instanceof com.github.javaparser.ast.expr.AssignExpr a
                    && a.getTarget() == ref) {
                continue;
            }
            Declarations.Found found = declarations.find(ref, field, ref instanceof FieldAccessExpr);
            Integer from = owner(ref, ids);
            if (found == null || !found.field() || from == null) {
                continue;
            }
            String name = FIELD_LAMBDA + field;
            for (String t = methods.get(from).type(); t != null; t = enclosingType(t)) {
                TypeInfo info = types.get(t);
                if (info != null && info.methods.containsKey(name)) {
                    referenced.add(t + "#" + name);
                    if (!info.methods.get(name).contains(from)) {
                        callsByName.computeIfAbsent(name, k -> new ArrayList<>()).add(new Call(from,
                                ref.getBegin().map(p -> p.line).orElse(0), t, name, -1, true, null, null, -1));
                    }
                    break;
                }
            }
        }
        for (Call c : lambdaInitCalls) {
            if (!referenced.contains(c.target() + "#" + c.name())) {
                callsByName.computeIfAbsent(c.name(), k -> new ArrayList<>()).add(c);
            }
        }
    }

    private static Recv receiverOrNull(Expression scope, Node call, Declarations declarations) {
        try {
            return receiver(scope, call, declarations);
        } catch (RuntimeException e) {
            return null;
        }
    }

    private void addCall(List<RawCall> raw, Map<Node, Integer> ids, FileContext ctx, Set<String> projectNames,
                         Node call, Recv receiver, String name, int args) {
        Integer from = owner(call, ids);
        if (from == null || receiver == null) {
            return;
        }
        String owner = methods.get(from).type();
        int line = call.getBegin().map(p -> p.line).orElse(0);
        // 戻り値をつないだ呼び出しは、いちばん左の型で決める（sb.append(a).append(b) の StringBuilder など）
        Recv base = receiver;
        while (base.kind() == Receiver.RETURN || base.kind() == Receiver.MEMBER) {
            base = base.inner();
        }
        if (base.kind() == Receiver.TYPE && !mentionsProjectType(base.name(), projectNames)
                && !isClassTypeVar(owner, base.name()) && !isOwnEnumConstant(owner, base.name())) {
            return;
        }
        // super.m() と、コンストラクターの呼び出しは、子クラスで上書きしたメソッドを呼ばない
        boolean exact = receiver.kind() == Receiver.SUPER || name.equals(CONSTRUCTOR);
        raw.add(new RawCall(from, line, receiver.kind(), receiver.name(), ctx, owner, name, args, exact,
                receiver.field(), receiver));
    }

    /**
     * メソッドの宣言の外で動くコードを、メソッドとして加える。
     *
     * <ul>
     *   <li>フィールドの初期値と初期化ブロック。static でなければ、new するたびに動くので、どのコンストラクターからも
     *       呼ぶものとする（引数の数を問わないコンストラクターにする）。static なら呼び出し元の無いメソッドにする</li>
     *   <li>レコードのコンパクトコンストラクター</li>
     *   <li>enum の定数に書いたメソッド（X { int go() { ... } }）。enum のメソッドとして加える</li>
     * </ul>
     */
    private void addHiddenBodies(TypeDeclaration<?> t, TypeInfo info, String fqn, String simple, Path file,
                                 String relative, Map<Node, Integer> ids) {
        List<Node> bodies = new ArrayList<>();
        for (BodyDeclaration<?> member : t.getMembers()) {
            if (member instanceof FieldDeclaration f && f.getVariables().stream().anyMatch(v -> v.getInitializer()
                    .map(e -> !e.findAll(MethodCallExpr.class).isEmpty() || !e.findAll(ObjectCreationExpr.class).isEmpty()
                            || !e.findAll(MethodReferenceExpr.class).isEmpty())
                    .orElse(false))) {
                bodies.add(f);
            } else if (member instanceof com.github.javaparser.ast.body.InitializerDeclaration
                    || member instanceof com.github.javaparser.ast.body.CompactConstructorDeclaration) {
                bodies.add(member);
            }
        }
        for (Node body : bodies) {
            boolean isStatic = body instanceof FieldDeclaration f ? f.isStatic()
                    : body instanceof com.github.javaparser.ast.body.InitializerDeclaration i && i.isStatic();
            String name = isStatic ? STATIC_INIT : CONSTRUCTOR;
            int params = body instanceof com.github.javaparser.ast.body.CompactConstructorDeclaration
                    && t instanceof RecordDeclaration r ? r.getParameters().size() : 1;
            boolean any = !isStatic && !(body instanceof com.github.javaparser.ast.body.CompactConstructorDeclaration);
            int line = body.getBegin().map(p -> p.line).orElse(0);
            int end = body.getEnd().map(p -> p.line).orElse(line);
            Method m = new Method(methods.size(), fqn, simple, name, params, any, file, relative, line, end, null, false);
            methods.add(m);
            ids.put(body, m.id());
            info.methods.computeIfAbsent(name, k -> new ArrayList<>()).add(m.id());
            methodsByFile.computeIfAbsent(file, k -> new ArrayList<>()).add(m);
        }
        // フィールドに入れたラムダとメソッド参照。中の呼び出しはフィールドを呼んだときに動く
        for (FieldDeclaration f : t.getFields()) {
            for (VariableDeclarator v : f.getVariables()) {
                Expression init = v.getInitializer().orElse(null);
                while (init instanceof EnclosedExpr || init instanceof com.github.javaparser.ast.expr.CastExpr) {
                    init = init instanceof EnclosedExpr en ? en.getInner()
                            : ((com.github.javaparser.ast.expr.CastExpr) init).getExpression();
                }
                if (!(init instanceof LambdaExpr) && !(init instanceof MethodReferenceExpr)) {
                    continue;
                }
                String name = FIELD_LAMBDA + v.getNameAsString();
                int line = v.getBegin().map(p -> p.line).orElse(0);
                int end = v.getEnd().map(p -> p.line).orElse(line);
                Method m = new Method(methods.size(), fqn, simple, name, 0, true, file, relative, line, end, null, false);
                methods.add(m);
                ids.put(v, m.id());
                info.methods.computeIfAbsent(name, k -> new ArrayList<>()).add(m.id());
                methodsByFile.computeIfAbsent(file, k -> new ArrayList<>()).add(m);
                lambdaFieldNames.add(v.getNameAsString());
                // 同じファイルの中でフィールドを書いたところが無ければ、ほかのクラスで動くものとして、フィールドの
                // 初期値（コンストラクターか static の初期化）から呼ぶものとする（addLambdaFieldReferences）
                Integer initBody = ids.get(f);
                if (initBody != null) {
                    lambdaInitCalls.add(new Call(initBody, line, fqn, name, -1, true, null, null, -1));
                }
            }
        }
        if (t instanceof EnumDeclaration e && !e.getEntries().isEmpty()) {
            // enum の定数を作るところ（DO_NOTHING(I18nUtil.getString("..."))）。定数の引数の呼び出しと、定数を作る
            // コンストラクターの呼び出しは、クラスの static の初期化で動く。定数をまとめて 1 つのメソッドにする
            int first = e.getEntries().getFirst().get().getBegin().map(p -> p.line).orElse(0);
            int last = e.getEntries().getLast().get().getEnd().map(p -> p.line).orElse(first);
            Method init = new Method(methods.size(), fqn, simple, STATIC_INIT, 1, false, file, relative, first, last, null,
                    false);
            methods.add(init);
            info.methods.computeIfAbsent(STATIC_INIT, k -> new ArrayList<>()).add(init.id());
            methodsByFile.computeIfAbsent(file, k -> new ArrayList<>()).add(init);
            for (EnumConstantDeclaration c : e.getEntries()) {
                ids.put(c, init.id());
            }
            for (EnumConstantDeclaration c : e.getEntries()) {
                for (BodyDeclaration<?> member : c.getClassBody()) {
                    if (!(member instanceof MethodDeclaration md)) {
                        continue;
                    }
                    int params = md.getParameters().size();
                    boolean varargs = params > 0 && md.getParameter(params - 1).isVarArgs();
                    int line = md.getBegin().map(p -> p.line).orElse(0);
                    int end = md.getEnd().map(p -> p.line).orElse(line);
                    Method m = new Method(methods.size(), fqn, simple, md.getNameAsString(), params, varargs, file,
                            relative, line, end, null, md.isPrivate());
                    methods.add(m);
                    ids.put(md, m.id());
                    nameLines.put(m.id(), md.getName().getBegin().map(p -> p.line).orElse(line));
                    constantBodyMethods.add(m.id());
                    info.methods.computeIfAbsent(md.getNameAsString(), k -> new ArrayList<>()).add(m.id());
                    methodsByFile.computeIfAbsent(file, k -> new ArrayList<>()).add(m);
                }
            }
        }
    }

    /**
     * 呼び出しを書いたメソッド。無名クラスやラムダの中の呼び出しは、それを書いた名前のあるクラスのメソッドにする。
     * フィールドの初期値や初期化ブロックの中の呼び出しは、{@link #addHiddenBodies} で加えたメソッドにする
     */
    private static Integer owner(Node call, Map<Node, Integer> ids) {
        for (Node n = call.getParentNode().orElse(null); n != null; n = n.getParentNode().orElse(null)) {
            Integer id = ids.get(n);
            if (id != null) {
                return id;
            }
        }
        return null;
    }

    /** name が type か、type を囲むクラスの型変数（class Base&lt;S&gt; の S）か */
    private boolean isClassTypeVar(String type, String name) {
        for (String t = type; t != null; t = enclosingType(t)) {
            TypeInfo info = types.get(t);
            if (info != null && info.typeParams.contains(name)) {
                return true;
            }
        }
        return false;
    }

    /** enum の中や入れ子のクラスから、enum の名前を付けずに書いた定数（MINISTER.getName() の MINISTER）か */
    private boolean isOwnEnumConstant(String type, String name) {
        for (String t = type; t != null; t = enclosingType(t)) {
            TypeInfo info = types.get(t);
            if (info != null && info.enumConstants.contains(name)) {
                return true;
            }
        }
        return false;
    }

    private static boolean mentionsProjectType(String name, Set<String> projectNames) {
        for (String part : name.split("\\.")) {
            if (projectNames.contains(part)) {
                return true;
            }
        }
        return false;
    }

    /**
     * メソッドの型変数（&lt;S extends Svc&gt; void f(S s) の S）なら、その上限の型の名前。上限が無ければ空文字
     * （型が分からない）。メソッドの型変数でなければ type のまま返す
     */
    private static String methodTypeVarBound(Node at, String type) {
        if (type.isEmpty() || !Character.isUpperCase(type.charAt(0)) || type.contains(".") || type.contains("<")) {
            return type;
        }
        for (Node n = at; n != null && !(n instanceof TypeDeclaration<?>); n = n.getParentNode().orElse(null)) {
            if (n instanceof CallableDeclaration<?> c) {
                for (com.github.javaparser.ast.type.TypeParameter tp : c.getTypeParameters()) {
                    if (tp.getNameAsString().equals(type)) {
                        return tp.getTypeBound().isEmpty() ? "" : Declarations.typeName(tp.getTypeBound().get(0));
                    }
                }
            }
        }
        return type;
    }

    /** 呼び出しの左側の式から、呼び出し先の型の決め方と名前を返す。分からなければ null。 */
    private static Recv receiver(Expression scope, Node at, Declarations declarations) {
        if (scope == null || scope instanceof ThisExpr t && t.getTypeName().isEmpty()) {
            return new Recv(Receiver.SELF, "", null);
        }
        if (scope instanceof ThisExpr t) {
            return new Recv(Receiver.TYPE, t.getTypeName().get().asString(), null);
        }
        if (scope instanceof SuperExpr) {
            return new Recv(Receiver.SUPER, "", null);
        }
        if (scope instanceof EnclosedExpr e) {
            return receiver(e.getInner(), at, declarations);
        }
        if (scope instanceof com.github.javaparser.ast.expr.ConditionalExpr c) {
            Recv then = receiver(c.getThenExpr(), at, declarations);
            return then != null ? then : receiver(c.getElseExpr(), at, declarations);
        }
        if (scope instanceof com.github.javaparser.ast.expr.ArrayAccessExpr a) {
            String element = declarations.arrayElementTypeName(a);
            return element == null || element.isEmpty() ? null : new Recv(Receiver.TYPE, element, null);
        }
        String name = null;
        if (scope instanceof NameExpr n) {
            name = n.getNameAsString();
        } else if (scope instanceof TypeExpr t && t.getType() instanceof ClassOrInterfaceType c && c.getScope().isEmpty()) {
            name = c.getNameAsString();
        }
        if (name != null) {
            Declarations.Found found = declarations.find(at, name, false);
            if (found != null && !found.field() && found.type().equals(Declarations.VAR_UNKNOWN)) {
                // var t = Top.of(); の t は初期値の式の型
                Expression init = declarations.varInitializer(at, name);
                Recv initialized = init == null ? null : receiver(init, init, declarations);
                if (initialized != null) {
                    return new Recv(Receiver.FIELD, name, name, initialized, 0);
                }
            }
            if (found != null) {
                String declared = methodTypeVarBound(at, found.type());
                String field = found.field() ? name : null;
                return declared.isEmpty() ? null : declared.equals(Declarations.VAR_UNKNOWN)
                        ? new Recv(Receiver.FIELD, name, field) : new Recv(Receiver.TYPE, declared, field);
            }
            // 宣言が無い名前は、大文字で始まればクラスの名前（static メソッドの呼び出し）、そうでなければ親クラスのフィールド
            return Character.isUpperCase(name.charAt(0))
                    ? new Recv(Receiver.TYPE, name, null) : new Recv(Receiver.FIELD, name, name);
        }
        if (scope instanceof FieldAccessExpr f && f.getScope() instanceof ThisExpr) {
            String field = f.getNameAsString();
            String declared = declarations.declaredType(at, field, true);
            if (declared == null || declared.equals(Declarations.VAR_UNKNOWN)) {
                return new Recv(Receiver.FIELD, field, field);
            }
            return declared.isEmpty() ? null : new Recv(Receiver.TYPE, declared, field);
        }
        if (scope instanceof FieldAccessExpr f) {
            // com.example.Util.format() や Outer.Inner.run() のようなクラスの名前
            String text = f.toString();
            String last = f.getNameAsString();
            if (text.matches("[\\w$.]+") && Character.isUpperCase(last.charAt(0)) && !last.matches("[A-Z0-9_]+")) {
                return new Recv(Receiver.TYPE, text, null);
            }
            // ほかのオブジェクトのフィールド（holder.service）と、ほかのクラスの static の定数（Holder.SERVICE）
            Recv inner = receiver(f.getScope(), at, declarations);
            return inner == null ? null : new Recv(Receiver.MEMBER, last, null, inner, 0);
        }
        if (scope instanceof TypeExpr t) {
            String type = Declarations.typeName(t.getType());
            return type.isEmpty() ? null : new Recv(Receiver.TYPE, type, null);
        }
        if (scope instanceof MethodCallExpr mc && declarations.typedArgument(mc) != null) {
            // SpringUtils.getAopProxy(this).find() は、渡した this の型
            return receiver(declarations.typedArgument(mc), at, declarations);
        }
        String value = declarations.valueType(scope);
        if (value == null && scope instanceof MethodCallExpr mc) {
            // List<UserService> services の services.get(0)
            String element = declarations.elementTypeName(mc);
            if (element != null && !element.isEmpty()) {
                return new Recv(Receiver.TYPE, element, null);
            }
        }
        if (value == null && scope instanceof MethodCallExpr mc) {
            // getService().find() や UserDao.getInstance().find()。呼び出しの木を作るときに、メソッドの戻り値の型で決める
            Recv inner = receiver(mc.getScope().orElse(null), at, declarations);
            return inner == null ? null : new Recv(Receiver.RETURN, mc.getNameAsString(), null, inner, mc.getArguments().size());
        }
        return value == null || value.isEmpty() ? null : new Recv(Receiver.TYPE, value, null);
    }
    // ---- 入口 ----

    private static List<ClassOrInterfaceType> concatTypes(List<ClassOrInterfaceType> a, List<ClassOrInterfaceType> b) {
        List<ClassOrInterfaceType> out = new ArrayList<>(a);
        out.addAll(b);
        return out;
    }

    /** クラスに付けた @RequestMapping か JAX-RS の @Path のパス。付けていなければ null */
    private static List<String> classPaths(TypeDeclaration<?> t) {
        for (AnnotationExpr a : t.getAnnotations()) {
            String n = a.getName().getIdentifier();
            if (n.equals("RequestMapping") || n.equals("Path")) {
                List<String> paths = annotationPaths(a);
                return paths.isEmpty() ? List.of("") : paths;
            }
        }
        return null;
    }

    private static boolean hasAnnotation(TypeDeclaration<?> t, String name) {
        return t.getAnnotations().stream().anyMatch(a -> a.getName().getIdentifier().equals(name));
    }

    /** メソッドに付けた @GetMapping などの中身。無ければ null */
    private static HttpMapping httpMapping(CallableDeclaration<?> cd) {
        for (AnnotationExpr a : cd.getAnnotations()) {
            String n = a.getName().getIdentifier();
            if (HTTP_MAPPINGS.contains(n)) {
                String verb = n.equals("RequestMapping") ? requestMethods(a) : n.substring(0, n.length() - "Mapping".length())
                        .toUpperCase(java.util.Locale.ROOT);
                List<String> paths = annotationPaths(a);
                return new HttpMapping(verb, paths.isEmpty() ? List.of("") : paths);
            }
            // JAX-RS の @GET は値を持たない。Retrofit のクライアントの @GET("users") は値を持つので、入口にしない
            if (JAX_RS_VERBS.contains(n) && a.isMarkerAnnotationExpr()) {
                List<String> paths = cd.getAnnotations().stream().filter(p -> p.getName().getIdentifier().equals("Path"))
                        .findFirst().map(CallGraph::annotationPaths).orElse(List.of());
                return new HttpMapping(n, paths.isEmpty() ? List.of("") : paths);
            }
        }
        return null;
    }

    /** API 以外の入口。API の入口は、クラスの継承をたどってから決める（{@link #resolveEntries()}） */
    private static Entry entry(CallableDeclaration<?> cd, boolean servlet, Set<String> supers) {
        for (AnnotationExpr a : cd.getAnnotations()) {
            String n = a.getName().getIdentifier();
            if (n.equals("PostConstruct")) {
                return new Entry(EntryKind.STARTUP, "@PostConstruct");
            }
            if (n.equals("Scheduled")) {
                return new Entry(EntryKind.SCHEDULED, shorten(a.toString()));
            }
            if (LISTENERS.contains(n)) {
                return new Entry(EntryKind.LISTENER, shorten(a.toString()));
            }
            if (TESTS.contains(n)) {
                return new Entry(EntryKind.TEST, "@" + n);
            }
        }
        if (cd instanceof MethodDeclaration m) {
            if (m.isStatic() && m.getNameAsString().equals("main") && m.getParameters().size() == 1
                    && m.getType().isVoidType()) {
                return new Entry(EntryKind.MAIN, "main");
            }
            String verb = SERVLET_METHODS.get(m.getNameAsString());
            if (servlet && verb != null && m.getParameters().size() == 2) {
                return new Entry(EntryKind.HTTP, (verb.isEmpty() ? "" : verb + " ") + "（サーブレット）");
            }
            Entry framework = frameworkEntry(m, supers);
            if (framework != null) {
                return framework;
            }
        }
        return null;
    }

    /**
     * フレームワークが呼び出すメソッド。Spring Boot の起動時の処理、Quartz のジョブ、Spring Batch のステップ。
     * 実装したインターフェースの名前か、引数の型で見分ける
     */
    private static Entry frameworkEntry(MethodDeclaration m, Set<String> supers) {
        String name = m.getNameAsString();
        List<String> params = m.getParameters().stream().map(p -> Declarations.typeName(p.getType())).toList();
        if (name.equals("run") && params.size() == 1) {
            if (supers.contains("CommandLineRunner")) {
                return new Entry(EntryKind.STARTUP, "CommandLineRunner");
            }
            if (supers.contains("ApplicationRunner") || params.get(0).endsWith("ApplicationArguments")) {
                return new Entry(EntryKind.STARTUP, "ApplicationRunner");
            }
        }
        if (name.equals("afterPropertiesSet") && params.isEmpty() && supers.contains("InitializingBean")) {
            return new Entry(EntryKind.STARTUP, "InitializingBean");
        }
        if ((name.equals("execute") || name.equals("executeInternal")) && params.size() == 1
                && params.get(0).endsWith("JobExecutionContext")) {
            return new Entry(EntryKind.SCHEDULED, "Quartz のジョブ");
        }
        if (name.equals("execute") && params.size() == 2 && params.get(0).endsWith("StepContribution")) {
            return new Entry(EntryKind.BATCH, "Tasklet");
        }
        if (params.size() == 1 && (name.equals("process") && supers.contains("ItemProcessor")
                || name.equals("write") && supers.contains("ItemWriter"))
                || params.isEmpty() && name.equals("read") && supers.contains("ItemReader")) {
            return new Entry(EntryKind.BATCH, name.equals("read") ? "ItemReader" : name.equals("process") ? "ItemProcessor"
                    : "ItemWriter");
        }
        return null;
    }

    /** @RequestMapping の method の値（GET や POST）。無ければ空文字 */
    private static String requestMethods(AnnotationExpr a) {
        if (a instanceof NormalAnnotationExpr n) {
            for (MemberValuePair p : n.getPairs()) {
                if (p.getNameAsString().equals("method")) {
                    List<String> verbs = new ArrayList<>();
                    for (String v : values(p.getValue())) {
                        verbs.add(v.substring(v.lastIndexOf('.') + 1));
                    }
                    return String.join("/", verbs);
                }
            }
        }
        return "";
    }

    /** マッピングのアノテーションのパス（value か path）。定数で書いたパスは、式をそのまま返す */
    private static List<String> annotationPaths(AnnotationExpr a) {
        if (a instanceof SingleMemberAnnotationExpr s) {
            return values(s.getMemberValue());
        }
        if (a instanceof NormalAnnotationExpr n) {
            for (MemberValuePair p : n.getPairs()) {
                if (p.getNameAsString().equals("value") || p.getNameAsString().equals("path")) {
                    return values(p.getValue());
                }
            }
        }
        return List.of();
    }

    private static List<String> values(Expression e) {
        List<String> out = new ArrayList<>();
        if (e instanceof ArrayInitializerExpr arr) {
            for (Expression v : arr.getValues()) {
                out.addAll(values(v));
            }
        } else if (e instanceof StringLiteralExpr s) {
            out.add(s.asString());
        } else {
            out.add(e.toString());
        }
        return out;
    }

    static String joinPath(String prefix, String path) {
        String p = prefix.isEmpty() || prefix.startsWith("/") ? prefix : "/" + prefix;
        String q = path.isEmpty() || path.startsWith("/") ? path : "/" + path;
        if (p.endsWith("/") && q.startsWith("/")) {
            p = p.substring(0, p.length() - 1);
        }
        String joined = p + q;
        return joined.isEmpty() ? "/" : joined;
    }

    private static String shorten(String s) {
        String t = s.replaceAll("\\s+", " ").strip();
        return t.length() > MAX_LABEL ? t.substring(0, MAX_LABEL) + "…" : t;
    }

    // ---- 型の名前を解決する ----

    private void resolve(List<RawCall> raw) {
        for (TypeInfo info : types.values()) {
            for (String name : info.superNames) {
                String s = resolveType(name, info.ctx);
                if (s != null) {
                    info.supers.add(s);
                }
            }
            info.superClass = info.superClassName == null ? null : resolveType(info.superClassName, info.ctx);
            for (Map.Entry<String, String> f : info.fieldNames.entrySet()) {
                String t = f.getValue().isEmpty() || f.getValue().equals(Declarations.VAR_UNKNOWN)
                        ? null : resolveType(f.getValue(), info.ctx);
                if (t != null) {
                    info.fields.put(f.getKey(), t);
                }
            }
        }
        for (Map.Entry<String, TypeInfo> e : types.entrySet()) {
            for (String s : e.getValue().supers) {
                subtypes.computeIfAbsent(s, k -> new ArrayList<>()).add(e.getKey());
            }
        }
        resolveStereotypes();
        // XML で登録した Bean。property 要素の ref は、そのプロパティのフィールドの @Qualifier と同じに扱う
        for (XmlBean x : xmlBeans) {
            TypeInfo info = types.get(x.className());
            if (info == null) {
                continue;
            }
            if (!info.bean && !info.abstractType) {
                info.bean = true;
                info.beanName = x.name();
            }
            for (Map.Entry<String, String> p : x.propertyRefs().entrySet()) {
                String field = info.setterFields.getOrDefault(p.getKey(), p.getKey());
                info.fieldQualifiers.put(field, p.getValue());
                info.injectableFields.add(field);
                info.autowiredFields.add(field);
            }
        }
        // @Bean のメソッドで作るクラスも Bean にする
        for (BeanFactory f : beanFactories) {
            for (String name : f.typeNames()) {
                String t = name.isEmpty() ? null : resolveType(name, f.ctx());
                TypeInfo info = t == null ? null : types.get(t);
                if (info != null && !info.abstractType && !info.bean) {
                    info.bean = true;
                    info.beanName = f.beanName();
                    info.primary = f.primary();
                    info.qualifier = f.qualifier();
                }
            }
        }
        for (RawCall r : raw) {
            List<String> targets = targetsOf(r.receiver(), r.owner(), r.ctx(), 0);
            if (r.receiver().kind() == Receiver.SELF && targets.stream().noneMatch(t -> declaresMethod(t, r.method()))) {
                // import static したメソッド（util(core)）。Java と同じく、自分と外側のクラスに同じ名前のメソッドが無いときだけ
                targets = new ArrayList<>(targets);
                targets.addAll(staticImportTypes(r.ctx(), r.method()));
            }
            String field = r.field() != null && injectable(r.owner(), r.field()) ? r.field() : null;
            String qualifier = field == null ? null : fieldValue(r.owner(), field, info -> info.fieldQualifiers);
            // Bean を名前で選ぶときの名前。コンストラクターで受け取るフィールドは、引数の名前
            String beanName = field == null ? null : fieldValue(r.owner(), field, info -> info.fieldAliases);
            String injectedName = beanName != null ? beanName : field;
            for (String t : targets) {
                callsByName.computeIfAbsent(r.method(), k -> new ArrayList<>())
                        .add(new Call(r.from(), r.line(), t, r.method(), r.args(), r.exact(), injectedName, qualifier, -1));
                // new Task() で作った Runnable や Callable は、別のスレッドなどで run() や call() が動く。
                // 作った場所から run() や call() を呼ぶものとする
                if (r.method().equals(CONSTRUCTOR)) {
                    String task = taskMethod(t);
                    if (task != null) {
                        callsByName.computeIfAbsent(task, k -> new ArrayList<>())
                                .add(new Call(r.from(), r.line(), t, task, task.startsWith("doInTransaction") ? 1 : 0, false,
                                        null, null, -1));
                    }
                }
            }
        }
        resolveEvents();
        resolveEntries();
    }

    /**
     * @Component などを付けた、自分で作ったアノテーション（@UseCase など）を付けたクラスも Bean にする。
     * アノテーションに付けたアノテーションをたどる
     */
    private void resolveStereotypes() {
        Set<String> stereotypes = new HashSet<>(BEAN_ANNOTATIONS);
        Set<String> aliased = new HashSet<>();
        boolean grew = true;
        while (grew) {
            grew = false;
            for (TypeInfo info : types.values()) {
                if (info.annotationType && !stereotypes.contains(info.simpleName)
                        && info.annotations.keySet().stream().anyMatch(stereotypes::contains)) {
                    stereotypes.add(info.simpleName);
                    if (info.valueIsAlias) {
                        aliased.add(info.simpleName);
                    }
                    grew = true;
                }
            }
        }
        for (TypeInfo info : types.values()) {
            if (info.bean || info.annotationType) {
                continue;
            }
            for (Map.Entry<String, String> a : info.annotations.entrySet()) {
                if (stereotypes.contains(a.getKey()) && !BEAN_ANNOTATIONS.contains(a.getKey())) {
                    info.bean = true;
                    // value を @AliasFor で @Component の value にしたアノテーションだけ、value を Bean の名前にする
                    info.beanName = aliased.contains(a.getKey()) && !a.getValue().isEmpty()
                            ? a.getValue() : decapitalize(info.simpleName);
                    break;
                }
            }
        }
    }

    /**
     * publishEvent(new OrderCreated(...)) から、OrderCreated（かその親クラス）を受け取るメソッドを呼ぶものとする。
     * イベントの型がフォルダの中に無いときは、つながない
     */
    private void resolveEvents() {
        List<List<String>> listenerTypes = new ArrayList<>();
        for (Listener l : listeners) {
            List<String> resolved = new ArrayList<>();
            for (String n : l.typeNames()) {
                String t = resolveType(n, l.ctx());
                if (t != null) {
                    resolved.add(t);
                }
            }
            listenerTypes.add(resolved);
        }
        for (RawEvent e : rawEvents) {
            String event = resolveType(e.typeName(), e.ctx());
            if (event == null) {
                continue;
            }
            for (int i = 0; i < listeners.size(); i++) {
                for (String t : listenerTypes.get(i)) {
                    if (t.equals(event) || isSubtype(event, t)) {
                        Method m = methods.get(listeners.get(i).method());
                        callsByName.computeIfAbsent(m.name(), k -> new ArrayList<>())
                                .add(new Call(e.from(), e.line(), m.type(), m.name(), m.params(), true, null, null, m.id()));
                        break;
                    }
                }
            }
        }
    }

    /** 型か親の型に、その名前のメソッドがあれば true */
    private boolean declaresMethod(String type, String name) {
        Deque<String> queue = new ArrayDeque<>(List.of(type));
        Set<String> seen = new HashSet<>();
        while (!queue.isEmpty()) {
            String t = queue.poll();
            TypeInfo info = types.get(t);
            if (info == null || !seen.add(t)) {
                continue;
            }
            if (info.methods.containsKey(name)) {
                return true;
            }
            queue.addAll(info.supers);
        }
        return false;
    }

    /** import static w.s.Core.util か import static w.s.Core.* で、その名前のメソッドを持つクラス */
    private List<String> staticImportTypes(FileContext ctx, String name) {
        List<String> out = new ArrayList<>();
        for (String type : ctx.imports().staticTypes(name)) {
            if (types.containsKey(type) && declaresMethod(type, name) && !out.contains(type)) {
                out.add(type);
            }
        }
        return out;
    }

    /** 呼び出しの左側から決めた、呼び出し先の型。depth は、戻り値をつないだ呼び出しをさかのぼった数 */
    private List<String> targetsOf(Recv recv, String owner, FileContext ctx, int depth) {
        List<String> targets = new ArrayList<>();
        switch (recv.kind()) {
            case SELF -> {
                // 入れ子のクラスからは、外側のクラスのメソッドも、クラスの名前を付けずに呼べる
                for (String t = owner; t != null; t = enclosingType(t)) {
                    targets.add(t);
                }
            }
            case SUPER -> targets.addAll(types.get(owner).supers);
            case TYPE -> {
                String t = resolveType(recv.name(), ctx);
                if (t != null) {
                    targets.add(t);
                } else {
                    // クラスの型変数（class Base<S extends Svc> の S service）は、子クラスが書いた型引数か上限の型にする
                    for (String o = owner; o != null; o = enclosingType(o)) {
                        if (types.get(o).typeParams.contains(recv.name())) {
                            targets.addAll(typeVarBindings(o, o, recv.name()));
                            break;
                        }
                    }
                    // enum の中や入れ子のクラスから、enum の名前を付けずに書いた定数（MINISTER.getName()）は、その enum の型
                    for (String o = owner; o != null && targets.isEmpty(); o = enclosingType(o)) {
                        if (types.get(o).enumConstants.contains(recv.name())) {
                            targets.add(o);
                        }
                    }
                    if (targets.isEmpty()) {
                        String inherited = inheritedMemberType(owner, recv.name());
                        if (inherited != null) {
                            targets.add(inherited);
                        }
                    }
                }
            }
            case FIELD -> {
                if (recv.inner() != null) {
                    // var m = holder.mapper(); の m は初期値の式の型。決まらなければ、型の分からないほかの変数と同じ方法で決める
                    targets.addAll(targetsOf(recv.inner(), owner, ctx, depth));
                }
                // 親クラスのフィールドか、入れ子のクラスから使う外側のクラスのフィールド
                for (String o = owner; o != null && targets.isEmpty(); o = enclosingType(o)) {
                    targets.addAll(fieldType(o, recv.name(), 0, o));
                }
                if (targets.isEmpty() && !recv.name().isEmpty()) {
                    // フィールドが無ければ、Java と同じくクラスの名前として読む（JeecgBoot の小文字で始まる oConvertUtils）
                    String type = resolveType(recv.name(), ctx);
                    if (type != null) {
                        targets.add(type);
                    }
                }
                if (targets.isEmpty() && !recv.name().isEmpty()) {
                    // 親クラスがフォルダの外にあって宣言が見えないときは、userService のような名前から型を推定する
                    String t = resolveType(Character.toUpperCase(recv.name().charAt(0)) + recv.name().substring(1), ctx);
                    if (t != null) {
                        targets.add(t);
                    }
                }
            }
            case RETURN -> {
                if (depth < 5) {
                    for (String t : targetsOf(recv.inner(), owner, ctx, depth + 1)) {
                        targets.addAll(returnTypes(t, recv.name(), recv.args()));
                    }
                }
            }
            case MEMBER -> {
                if (depth < 5) {
                    for (String t : targetsOf(recv.inner(), owner, ctx, depth + 1)) {
                        for (String f : fieldType(t, recv.name(), 0, t)) {
                            if (!targets.contains(f)) {
                                targets.add(f);
                            }
                        }
                    }
                    // enum の定数（Kind.X）は、その enum の型
                    if (targets.isEmpty()) {
                        for (String t : targetsOf(recv.inner(), owner, ctx, depth + 1)) {
                            TypeInfo info = types.get(t);
                            if (info != null && info.enumConstants.contains(recv.name()) && !targets.contains(t)) {
                                targets.add(t);
                            }
                        }
                    }
                    // 大文字だけの名前は、入れ子のクラス（Outer.DTO）かもしれない
                    if (targets.isEmpty() && recv.inner().kind() == Receiver.TYPE) {
                        String nested = resolveType(recv.inner().name() + "." + recv.name(), ctx);
                        if (nested != null) {
                            targets.add(nested);
                        }
                    }
                }
            }
            default -> { }
        }
        return targets;
    }

    /** 型（と親クラス）で宣言した、名前と引数の数が合うメソッドの戻り値の型。フォルダの外の型は含めない */
    private List<String> returnTypes(String type, String name, int args) {
        List<String> out = new ArrayList<>();
        Deque<String> queue = new ArrayDeque<>(List.of(type));
        Set<String> seen = new HashSet<>();
        while (!queue.isEmpty()) {
            String t = queue.poll();
            TypeInfo info = types.get(t);
            if (info == null || !seen.add(t)) {
                continue;
            }
            boolean found = false;
            for (int id : info.methods.getOrDefault(name, List.of())) {
                String rt = returnTypeNames.get(id);
                if (rt != null && arityMatches(methods.get(id), args)) {
                    found = true;
                    // 型変数（Base<S> の S getService()）は、type の親クラスに書いた型引数で決める
                    List<String> resolved = new ArrayList<>();
                    if (info.typeParams.contains(rt)) {
                        resolved.addAll(typeVarBindings(type, t, rt));
                    } else if (resolveType(rt, info.ctx) != null) {
                        resolved.add(resolveType(rt, info.ctx));
                    }
                    for (String r : resolved) {
                        if (!out.contains(r)) {
                            out.add(r);
                        }
                    }
                }
            }
            if (!found && info.record && args == 0 && info.fields.containsKey(name)) {
                // レコードの成分は、同じ名前のメソッドで取り出す
                found = true;
                if (!out.contains(info.fields.get(name))) {
                    out.add(info.fields.get(name));
                }
            }
            if (!found) {
                queue.addAll(info.supers);
            }
        }
        return out;
    }

    /** Runnable や Callable を実装したクラスなら、動くメソッドの名前（run か call）。そうでなければ null */
    private String taskMethod(String type) {
        Deque<String> queue = new ArrayDeque<>(List.of(type));
        Set<String> seen = new HashSet<>();
        while (!queue.isEmpty()) {
            TypeInfo info = types.get(queue.poll());
            if (info == null) {
                continue;
            }
            for (String s : info.superNames) {
                String m = TASK_TYPES.get(s.substring(s.lastIndexOf('.') + 1));
                if (m != null) {
                    return m;
                }
            }
            for (String s : info.supers) {
                if (seen.add(s)) {
                    queue.add(s);
                }
            }
        }
        return null;
    }

    /**
     * Spring が Bean を入れるフィールドか。static でなく、初期値を書いていないか @Autowired などを付けたもので、
     * @Autowired などを付けたか、宣言したクラス（その子クラスを含む）が Bean のもの。
     * Bean ではないクラスのフィールドには、プログラムが何を入れるか分からない
     */
    private boolean injectable(String owner, String field) {
        String declaring = fieldOwner(owner, field);
        if (declaring == null) {
            // 親クラスがフォルダの外にあって宣言が見えない
            return beanLike(owner);
        }
        TypeInfo info = types.get(declaring);
        return info.injectableFields.contains(field)
                && (info.autowiredFields.contains(field) || beanLike(declaring));
    }

    /** フィールドを宣言した型。クラス、外側のクラスの順に、それぞれ親クラスまで探す。見つからなければ null */
    private String fieldOwner(String owner, String field) {
        for (String o = owner; o != null; o = enclosingType(o)) {
            Deque<String> queue = new ArrayDeque<>(List.of(o));
            Set<String> seen = new HashSet<>();
            while (!queue.isEmpty()) {
                String t = queue.poll();
                TypeInfo info = types.get(t);
                if (info == null || !seen.add(t)) {
                    continue;
                }
                if (info.fieldNames.containsKey(field)) {
                    return t;
                }
                queue.addAll(info.supers);
            }
        }
        return null;
    }

    /** 型か、その子クラスが Bean か */
    private boolean beanLike(String type) {
        for (String t : concreteSubtypes(type)) {
            if (types.get(t).bean) {
                return true;
            }
        }
        return false;
    }

    /** フィールドについて読んだ値（@Qualifier の名前など）。クラス、外側のクラス、親クラスの順に探す */
    private String fieldValue(String owner, String field, java.util.function.Function<TypeInfo, Map<String, String>> values) {
        for (String o = owner; o != null; o = enclosingType(o)) {
            Deque<String> queue = new ArrayDeque<>(List.of(o));
            Set<String> seen = new HashSet<>();
            while (!queue.isEmpty()) {
                String t = queue.poll();
                TypeInfo info = types.get(t);
                if (info == null || !seen.add(t)) {
                    continue;
                }
                String q = values.apply(info).get(field);
                if (q != null) {
                    return q;
                }
                queue.addAll(info.supers);
            }
        }
        return null;
    }

    /**
     * 継承をたどって入口を決める。
     * <ul>
     *   <li>インターフェースや親クラス（OpenAPI Generator で作った UsersApi など）のメソッドに付けたマッピングを、
     *       上書きしたメソッドの入口にする</li>
     *   <li>API のパスの先頭は、そのメソッドを動かすクラスの @RequestMapping にする。共通のコントローラーの抽象クラスに
     *       書いたマッピングは、それを継承したコントローラーごとのパスにする</li>
     * </ul>
     */
    private void resolveEntries() {
        List<Entry> entries = new ArrayList<>(methods.size());
        for (Method m : methods) {
            Entry e = m.entry();
            HttpMapping mapping = httpMappings.get(m.id());
            if (mapping == null && e == null && !types.get(m.type()).feign) {
                mapping = inheritedMapping(m, m.type(), new HashSet<>());
            }
            if (mapping != null) {
                e = new Entry(EntryKind.HTTP, shorten(httpLabel(m, mapping)));
            } else if (e == null) {
                e = inheritedEntry(m, m.type(), new HashSet<>());
            }
            entries.add(e);
        }
        for (int i = 0; i < methods.size(); i++) {
            if (entries.get(i) != methods.get(i).entry()) {
                methods.set(i, methods.get(i).withEntry(entries.get(i)));
            }
        }
        for (List<Method> list : methodsByFile.values()) {
            list.replaceAll(m -> methods.get(m.id()));
        }
    }

    /** 親クラスやインターフェースの、同じ名前と引数の数のメソッドに付けたマッピング。Feign のクライアントのものは除く */
    private HttpMapping inheritedMapping(Method m, String type, Set<String> seen) {
        TypeInfo info = types.get(type);
        if (info == null || !seen.add(type)) {
            return null;
        }
        for (String s : info.supers) {
            TypeInfo si = types.get(s);
            if (si != null && !si.feign) {
                for (int id : si.methods.getOrDefault(m.name(), List.of())) {
                    HttpMapping mapping = httpMappings.get(id);
                    if (mapping != null && methods.get(id).params() == m.params()) {
                        return mapping;
                    }
                }
            }
            HttpMapping mapping = inheritedMapping(m, s, seen);
            if (mapping != null) {
                return mapping;
            }
        }
        return null;
    }

    /** 「GET /users/{id}」の形の説明。メソッドを動かすクラス（抽象クラスなら、上書きしていない子クラス）ごとのパスを並べる */
    private String httpLabel(Method m, HttpMapping mapping) {
        Set<String> handlers = new java.util.TreeSet<>();
        for (String t : selfAndSubtypes(m)) {
            if (!types.get(t).abstractType) {
                handlers.add(t);
            }
        }
        if (handlers.isEmpty()) {
            handlers.add(m.type());
        }
        Set<String> full = new LinkedHashSet<>();
        for (String h : handlers) {
            for (String prefix : classPrefixes(h)) {
                for (String path : mapping.paths()) {
                    full.add(joinPath(prefix, path));
                }
            }
        }
        return (mapping.verb().isEmpty() ? "" : mapping.verb() + " ") + String.join(", ", full);
    }

    /** クラスの @RequestMapping（JAX-RS では @Path）のパス。クラスに無ければ、親クラスやインターフェースのもの。どこにも無ければ [""] */
    private List<String> classPrefixes(String type) {
        Deque<String> queue = new ArrayDeque<>(List.of(type));
        Set<String> seen = new HashSet<>();
        while (!queue.isEmpty()) {
            String t = queue.poll();
            TypeInfo info = types.get(t);
            if (info == null || !seen.add(t)) {
                continue;
            }
            if (info.prefixes != null) {
                return info.prefixes;
            }
            queue.addAll(info.supers);
        }
        return List.of("");
    }

    private Entry inheritedEntry(Method m, String type, Set<String> seen) {
        TypeInfo info = types.get(type);
        if (info == null || !seen.add(type)) {
            return null;
        }
        for (String s : info.supers) {
            TypeInfo si = types.get(s);
            if (si != null) {
                for (int id : si.methods.getOrDefault(m.name(), List.of())) {
                    Method sm = methods.get(id);
                    if (sm.entry() != null && sm.params() == m.params()) {
                        return sm.entry();
                    }
                }
            }
            Entry e = inheritedEntry(m, s, seen);
            if (e != null) {
                return e;
            }
        }
        return null;
    }

    /** 入れ子のクラスの外側のクラス。入れ子でなければ null */
    private String enclosingType(String type) {
        int dot = type.lastIndexOf('.');
        String outer = dot < 0 ? null : type.substring(0, dot);
        return outer != null && types.containsKey(outer) ? outer : null;
    }

    /**
     * 型か親クラスで宣言したフィールドの型。型変数で宣言したフィールド（Base&lt;S&gt; の S service）は、start の型から
     * たどった親クラスに書いた型引数で決める（{@link #typeVarBindings}）。見つからなければ空
     */
    private List<String> fieldType(String type, String field, int depth, String start) {
        TypeInfo info = types.get(type);
        if (info == null || depth > 10) {
            return List.of();
        }
        String t = info.fields.get(field);
        if (t != null) {
            return List.of(t);
        }
        String declared = info.fieldNames.get(field);
        if (declared != null && info.typeParams.contains(declared)) {
            return typeVarBindings(start, type, declared);
        }
        for (String s : info.supers) {
            List<String> found = fieldType(s, field, depth + 1, start);
            if (!found.isEmpty()) {
                return found;
            }
        }
        return List.of();
    }

    /**
     * declaring の型変数 typeVar の型。start の型から決まればその型にする。start が declaring 自身や、型引数を
     * 決めていない途中のクラスのとき（Base のメソッドの中の service.run()）は、start の子クラスが書いた型引数を
     * すべて集める（ACtl extends Base&lt;ASvc&gt; と BCtl extends Base&lt;BSvc&gt; なら ASvc と BSvc）。
     * 型引数を書いた子クラスが無ければ、型変数の上限の型（S extends Svc の Svc）にする
     */
    private List<String> typeVarBindings(String start, String declaring, String typeVar) {
        String direct = bindTypeVar(start, declaring, typeVar);
        if (direct != null) {
            return List.of(direct);
        }
        List<String> out = new ArrayList<>();
        Deque<String> down = new ArrayDeque<>(subtypes.getOrDefault(start, List.of()));
        Set<String> seen = new HashSet<>();
        while (!down.isEmpty() && seen.size() < 500) {
            String s = down.poll();
            if (!seen.add(s)) {
                continue;
            }
            String b = bindTypeVar(s, declaring, typeVar);
            if (b != null) {
                if (!out.contains(b)) {
                    out.add(b);
                }
            } else {
                down.addAll(subtypes.getOrDefault(s, List.of()));
            }
        }
        if (out.isEmpty()) {
            TypeInfo info = types.get(declaring);
            String upper = info == null ? null : info.typeParamBounds.get(typeVar);
            String resolved = upper == null ? null : resolveType(upper, info.ctx);
            if (resolved != null) {
                out.add(resolved);
            }
        }
        return out;
    }

    /**
     * declaring の型変数 typeVar に、start の型から親クラスをたどって書いた型引数。class Ctl extends Base&lt;UserService&gt;
     * なら、Ctl から見た Base の S は UserService。決まらなければ null
     */
    private String bindTypeVar(String start, String declaring, String typeVar) {
        Deque<Map.Entry<String, Map<String, String>>> queue = new ArrayDeque<>();
        queue.add(Map.entry(start, Map.of()));
        Set<String> seen = new HashSet<>();
        while (!queue.isEmpty()) {
            Map.Entry<String, Map<String, String>> e = queue.poll();
            String t = e.getKey();
            Map<String, String> bound = e.getValue();
            if (t.equals(declaring)) {
                return bound.get(typeVar);
            }
            TypeInfo info = types.get(t);
            if (info == null || !seen.add(t) || seen.size() > 20) {
                continue;
            }
            for (String superName : info.superNames) {
                String s = resolveType(superName, info.ctx);
                TypeInfo si = s == null ? null : types.get(s);
                if (si == null) {
                    continue;
                }
                List<String> args = info.superArgNames.getOrDefault(superName, List.of());
                Map<String, String> next = new HashMap<>();
                for (int i = 0; i < args.size() && i < si.typeParams.size(); i++) {
                    String a = args.get(i);
                    String v = bound.containsKey(a) ? bound.get(a) : a.isEmpty() ? null : resolveType(a, info.ctx);
                    if (v != null) {
                        next.put(si.typeParams.get(i), v);
                    }
                }
                queue.add(Map.entry(s, next));
            }
        }
        return null;
    }

    /** 型の名前を、読み込んだフォルダのクラスのパッケージ付きの名前にする。フォルダの外のクラスなら null */
    private String resolveType(String name, FileContext ctx) {
        int dot = name.indexOf('.');
        if (dot > 0) {
            if (types.containsKey(name)) {
                return name;
            }
            String first = resolveType(name.substring(0, dot), ctx);
            String nested = first == null ? null : first + name.substring(dot);
            return nested != null && types.containsKey(nested) ? nested : null;
        }
        String local = ctx.local().get(name);
        if (local != null) {
            return local;
        }
        return ctx.imports().resolve(name, types::containsKey);
    }

    // ---- 調べる ----

    public Method method(int id) {
        return methods.get(id);
    }

    public int size() {
        return methods.size();
    }

    /** ファイルの line 行を含むメソッドのうち、いちばん内側のもの。無ければ null */
    public Method methodAt(Path file, int line) {
        Method best = null;
        for (Method m : methodsByFile.getOrDefault(file, List.of())) {
            if (m.line() <= line && line <= m.endLine() && (best == null || m.line() >= best.line())) {
                best = m;
            }
        }
        return best;
    }

    /**
     * 名前の定義の候補。kind は method（メソッドやコンストラクター）か type（クラスやインターフェース）。
     * {@link #relatedOf} では super か override。
     * label は「クラス.メソッド」かクラスのパッケージ付きの名前、type はメソッドのクラスのパッケージ付きの名前
     */
    public record Definition(String kind, String label, String type, String name, Path file, String relativePath,
                             int line) {
    }

    /** 1 つの名前から返す候補の上限 */
    private static final int MAX_DEFINITIONS = 50;

    /**
     * file の line 行に書いた name の定義の候補。
     *
     * <ol>
     *   <li>その行（無ければ同じメソッドの中）の name の呼び出しの先が分かれば、そのメソッド。
     *       インターフェースや親クラスのメソッドなら、上書きした子クラスのメソッドも並べる</li>
     *   <li>name がフォルダの中のクラスの名前なら、そのクラスの宣言</li>
     *   <li>どちらも無ければ、name という名前のメソッドすべて</li>
     * </ol>
     */
    public List<Definition> definitionsOf(Path file, int line, String name) {
        Map<String, Definition> out = new LinkedHashMap<>();
        Method from = methodAt(file, line);
        if (from != null) {
            List<Call> calls = callsByName.getOrDefault(name, List.of()).stream()
                    .filter(c -> c.from() == from.id()).toList();
            List<Call> here = calls.stream().filter(c -> c.line() == line).toList();
            for (Call c : here.isEmpty() ? calls : here) {
                if (c.method() >= 0) {
                    addMethod(out, methods.get(c.method()));
                    continue;
                }
                for (Method m : declaredOrInherited(c.target(), name)) {
                    addMethod(out, m);
                    if (!c.exact()) {
                        overridesOf(m).forEach(o -> addMethod(out, o));
                    }
                }
            }
        }
        if (out.isEmpty()) {
            types.entrySet().stream()
                    .filter(e -> name.equals(e.getValue().simpleName) && e.getValue().file != null)
                    .sorted(Map.Entry.comparingByKey())
                    .forEach(e -> out.putIfAbsent("type:" + e.getKey(), new Definition("type", e.getKey(), e.getKey(),
                            name, e.getValue().file, e.getValue().relativePath, e.getValue().line)));
        }
        if (out.isEmpty()) {
            for (Method m : methods) {
                if (m.name().equals(name)) {
                    addMethod(out, m);
                }
            }
        }
        return out.values().stream().limit(MAX_DEFINITIONS).toList();
    }

    private static void addMethod(Map<String, Definition> out, Method m) {
        out.putIfAbsent("method:" + m.id(), definition("method", m));
    }

    /**
     * file の line 行に名前を書いて宣言した、name という名前のメソッドかコンストラクター（name はクラスの名前）。
     * その行が宣言でなければ null
     */
    public Method declarationAt(Path file, int line, String name) {
        for (Method m : methodsByFile.getOrDefault(file, List.of())) {
            String shown = m.name().equals(CONSTRUCTOR)
                    ? m.simpleType().substring(m.simpleType().lastIndexOf('.') + 1) : m.name();
            if (shown.equals(name) && nameLines.getOrDefault(m.id(), -1) == line) {
                return m;
            }
        }
        return null;
    }

    /**
     * 宣言したメソッド m の親と子のメソッド。kind は super（親クラスやインターフェースの、上書きされたメソッド）か
     * override（子クラスの、m を上書きしたメソッド）。どちらも引数の数が同じものだけを並べる。数は打ち切らない
     */
    public List<Definition> relatedOf(Method m) {
        Map<String, Definition> out = new LinkedHashMap<>();
        if (m.name().equals(CONSTRUCTOR) || m.name().equals(STATIC_INIT) || m.privateMethod()) {
            return List.of();
        }
        Deque<String> up = new ArrayDeque<>(supersOf(m.type()));
        Set<String> seen = new HashSet<>();
        while (!up.isEmpty()) {
            String t = up.poll();
            if (!seen.add(t)) {
                continue;
            }
            TypeInfo info = types.get(t);
            if (info == null) {
                continue;
            }
            for (int id : info.methods.getOrDefault(m.name(), List.of())) {
                Method p = methods.get(id);
                if (p.params() == m.params() && !p.privateMethod()) {
                    out.putIfAbsent("super:" + id, definition("super", p));
                }
            }
            up.addAll(info.supers);
        }
        for (Method o : overridesOf(m)) {
            out.putIfAbsent("override:" + o.id(), definition("override", o));
        }
        return List.copyOf(out.values());
    }

    private static Definition definition(String kind, Method m) {
        return new Definition(kind, m.displayName(), m.type(), m.name(), m.file(), m.relativePath(), m.line());
    }

    /** 型 type に宣言した name のメソッド。無ければ、親クラスやインターフェースをさかのぼって最初に見つかったもの */
    private List<Method> declaredOrInherited(String type, String name) {
        Deque<String> up = new ArrayDeque<>(List.of(type));
        Set<String> seen = new HashSet<>();
        while (!up.isEmpty()) {
            String t = up.poll();
            if (!seen.add(t)) {
                continue;
            }
            TypeInfo info = types.get(t);
            if (info == null) {
                continue;
            }
            List<Integer> ids = info.methods.getOrDefault(name, List.of());
            if (!ids.isEmpty()) {
                return ids.stream().map(methods::get).toList();
            }
            up.addAll(info.supers);
        }
        return List.of();
    }

    /** m を上書きした、子クラスのメソッド（引数の数が同じもの） */
    private List<Method> overridesOf(Method m) {
        List<Method> out = new ArrayList<>();
        Deque<String> down = new ArrayDeque<>(subtypes.getOrDefault(m.type(), List.of()));
        Set<String> seen = new HashSet<>();
        while (!down.isEmpty()) {
            String s = down.poll();
            if (!seen.add(s)) {
                continue;
            }
            TypeInfo info = types.get(s);
            if (info != null) {
                for (int id : info.methods.getOrDefault(m.name(), List.of())) {
                    if (methods.get(id).params() == m.params()) {
                        out.add(methods.get(id));
                    }
                }
            }
            down.addAll(subtypes.getOrDefault(s, List.of()));
        }
        return out;
    }

    /** メソッドを呼んでいる場所。インターフェースや親クラスの型の変数からの呼び出しを含む */
    public List<CallSite> callersOf(int id) {
        return callersCache.computeIfAbsent(id, this::findCallers);
    }

    private List<CallSite> findCallers(int id) {
        Method m = methods.get(id);
        Set<String> self = selfAndSubtypes(m);
        // 子クラスのインターフェースも含める。class Item extends Base implements Crud の Crud の変数からの呼び出しは、
        // Item が Base から受け継いだメソッドを呼ぶ
        Set<String> supers = new HashSet<>();
        Deque<String> up = new ArrayDeque<>();
        for (String t : self) {
            up.addAll(supersOf(t));
        }
        while (!up.isEmpty()) {
            String s = up.poll();
            if (supers.add(s)) {
                up.addAll(supersOf(s));
            }
        }
        Map<String, CallSite> out = new LinkedHashMap<>();
        for (Call c : callsByName.getOrDefault(m.name(), List.of())) {
            // 親クラスやインターフェースの型の変数からの呼び出しは、上書きしたメソッドも呼ぶ。super.m() は呼ばない
            boolean reaches = self.contains(c.target()) || !c.exact() && supers.contains(c.target());
            if (!reaches || !arityMatches(m, c.args()) || c.from() == id || c.method() >= 0 && c.method() != id) {
                continue;
            }
            int alternatives = 0;
            if (!c.exact()) {
                // Spring が注入する Bean が分かれば、その Bean のクラスで動くメソッドだけを呼ぶ
                Set<String> runtime = c.field() == null ? null : injected(c.target(), c.field(), c.qualifier());
                if (runtime != null && java.util.Collections.disjoint(runtime, self)) {
                    continue;
                }
                Set<Integer> impls = implementations(runtime != null ? runtime : concreteSubtypes(c.target()), m);
                // 動きうるクラスのどれでも、別のメソッドが動くなら呼ばない（親クラスのメソッドに隠れる default メソッドなど）。
                // 本体の無いメソッドと、動きうるクラスがフォルダの中に無いときは、この判定をしない
                if (!impls.isEmpty() && !impls.contains(id) && !abstractMethods.contains(id)
                        && !constantBodyMethods.contains(id)) {
                    continue;
                }
                alternatives = impls.size();
            }
            String key = c.from() + ":" + c.line();
            CallSite prev = out.get(key);
            if (prev == null || prev.alternatives() < alternatives) {
                out.put(key, new CallSite(c.from(), c.line(), alternatives));
            }
        }
        return List.copyOf(out.values());
    }

    /** 型と、その子クラスのうち、抽象クラスでもインターフェースでもないもの */
    private Set<String> concreteSubtypes(String type) {
        return concreteCache.computeIfAbsent(type, k -> {
            Set<String> out = new HashSet<>();
            Deque<String> down = new ArrayDeque<>(List.of(k));
            Set<String> seen = new HashSet<>();
            while (!down.isEmpty()) {
                String t = down.poll();
                if (!seen.add(t)) {
                    continue;
                }
                TypeInfo info = types.get(t);
                if (info != null && !info.abstractType) {
                    out.add(t);
                }
                down.addAll(subtypes.getOrDefault(t, List.of()));
            }
            return Set.copyOf(out);
        });
    }

    /**
     * フィールドに Spring が注入する Bean のクラス。Spring と同じく、@Qualifier（@Resource の名前）、
     * Bean が 1 つだけ、@Primary、フィールドの名前と Bean の名前の順に選ぶ。
     * 型の Bean が見つからないとき（XML で登録した Bean など）や、@Qualifier の名前の Bean が無いときは null
     */
    private Set<String> injected(String type, String field, String qualifier) {
        Set<String> beans = new java.util.TreeSet<>();
        for (String t : concreteSubtypes(type)) {
            if (types.get(t).bean) {
                beans.add(t);
            }
        }
        if (beans.isEmpty()) {
            return null;
        }
        if (qualifier != null && qualifier.startsWith(SOFT_NAME)) {
            // 名前を書かない @Resource。フィールドの名前の Bean があればそれ、無ければ型で選ぶ
            Set<String> named = beansNamed(beans, qualifier.substring(SOFT_NAME.length()));
            if (!named.isEmpty()) {
                return named;
            }
        } else if (qualifier != null) {
            Set<String> named = beansNamed(beans, qualifier);
            return named.isEmpty() ? null : named;
        }
        if (beans.size() == 1) {
            return beans;
        }
        Set<String> primary = new HashSet<>();
        for (String t : beans) {
            if (types.get(t).primary) {
                primary.add(t);
            }
        }
        if (primary.size() == 1) {
            return primary;
        }
        Set<String> named = beansNamed(beans, field);
        return named.isEmpty() ? beans : named;
    }

    private Set<String> beansNamed(Set<String> beans, String name) {
        Set<String> out = new HashSet<>();
        for (String t : beans) {
            TypeInfo info = types.get(t);
            if (name.equals(info.beanName) || name.equals(info.qualifier)) {
                out.add(t);
            }
        }
        return out;
    }

    /** クラスごとに実際に動く、m と同じ名前と引数の数のメソッド（同じメソッドを受け継ぐクラスは 1 つと数える） */
    private Set<Integer> implementations(Set<String> runtimeTypes, Method m) {
        Set<Integer> impls = new HashSet<>();
        for (String t : runtimeTypes) {
            int impl = implementationOf(t, m.name(), m.params());
            if (impl < 0) {
                continue;
            }
            // 同じ数の引数のオーバーロード（addLineItem(CartItem) と addLineItem(LineItem)）は区別しないので、
            // 動くメソッドを宣言したクラスの、同じ名前と同じ数の引数のメソッドをすべて動くものとする
            TypeInfo info = types.get(methods.get(impl).type());
            for (int id : info == null ? List.of(impl) : info.methods.getOrDefault(m.name(), List.of(impl))) {
                if (methods.get(id).params() == m.params()) {
                    impls.add(id);
                }
            }
        }
        return impls;
    }

    /**
     * クラスで動くメソッド。クラスで宣言していなければ親クラスのもの。Java と同じく、親クラスをたどり終えてから、
     * インターフェースの default メソッドを見る。無ければ -1
     */
    private int implementationOf(String type, String name, int params) {
        return implCache.computeIfAbsent(type + "#" + name + "#" + params, k -> {
            Set<String> chain = new HashSet<>();
            for (String t = type; t != null && chain.add(t); ) {
                TypeInfo info = types.get(t);
                if (info == null) {
                    break;
                }
                for (int id : info.methods.getOrDefault(name, List.of())) {
                    if (methods.get(id).params() == params) {
                        return id;
                    }
                }
                t = info.superClass;
            }
            // インターフェースの default メソッドは、いちばん具体的なもの（ほかの候補のインターフェースが継承していないもの）
            List<Integer> found = new ArrayList<>();
            Deque<String> queue = new ArrayDeque<>(List.of(type));
            Set<String> seen = new HashSet<>();
            while (!queue.isEmpty()) {
                String t = queue.poll();
                TypeInfo info = types.get(t);
                if (info == null || !seen.add(t)) {
                    continue;
                }
                boolean declared = false;
                for (int id : info.methods.getOrDefault(name, List.of())) {
                    if (methods.get(id).params() == params) {
                        found.add(id);
                        declared = true;
                        break;
                    }
                }
                if (!declared) {
                    queue.addAll(info.supers);
                }
            }
            for (int id : found) {
                boolean hidden = false;
                for (int other : found) {
                    if (other != id && isSubtype(methods.get(other).type(), methods.get(id).type())) {
                        hidden = true;
                    }
                }
                if (!hidden) {
                    return id;
                }
            }
            return -1;
        });
    }

    /**
     * 型（mapper インターフェースなど）の method を呼んでいる場所。その型を継承した型の変数からの呼び出しを含む。
     * 引数の数は見ない。型がフォルダの中に無ければ空。
     */
    public List<CallSite> callsTo(String type, String method) {
        // 入れ子のインターフェースの namespace は、MyBatis では Outer$InnerMapper（Class#getName の形）になる
        type = type.replace('$', '.');
        if (!types.containsKey(type)) {
            return List.of();
        }
        Set<String> targets = new HashSet<>();
        Deque<String> down = new ArrayDeque<>(List.of(type));
        while (!down.isEmpty()) {
            String t = down.poll();
            if (targets.add(t)) {
                down.addAll(subtypes.getOrDefault(t, List.of()));
            }
        }
        Set<CallSite> out = new LinkedHashSet<>();
        for (Call c : callsByName.getOrDefault(method, List.of())) {
            if (targets.contains(c.target())) {
                out.add(new CallSite(c.from(), c.line(), 0));
            }
        }
        return List.copyOf(out);
    }

    private static boolean arityMatches(Method m, int args) {
        if (args < 0) {
            return true;
        }
        return m.varargs() ? args >= m.params() - 1 : args == m.params();
    }

    /** クラス自身と、そのメソッドを上書きしていない子クラス。これらの型の変数からの呼び出しは、必ずこのメソッドを呼ぶ */
    private Set<String> selfAndSubtypes(Method m) {
        Set<String> out = new HashSet<>();
        out.add(m.type());
        Deque<String> down = new ArrayDeque<>(subtypes.getOrDefault(m.type(), List.of()));
        Set<String> seen = new HashSet<>();
        while (!down.isEmpty()) {
            String s = down.poll();
            if (!seen.add(s) || overrides(s, m)) {
                continue;
            }
            out.add(s);
            down.addAll(subtypes.getOrDefault(s, List.of()));
        }
        return out;
    }

    /** sub が sup を継承しているか（同じ型は含めない） */
    private boolean isSubtype(String sub, String sup) {
        Deque<String> up = new ArrayDeque<>(supersOf(sub));
        Set<String> seen = new HashSet<>();
        while (!up.isEmpty()) {
            String t = up.poll();
            if (t.equals(sup)) {
                return true;
            }
            if (seen.add(t)) {
                up.addAll(supersOf(t));
            }
        }
        return false;
    }

    private List<String> supersOf(String type) {
        TypeInfo info = types.get(type);
        return info == null ? List.of() : info.supers;
    }

    /**
     * 親クラスやインターフェースで宣言した入れ子のクラスを、子クラスや入れ子のクラスから名前だけで書いたもの
     * （AbstractQueryBlackListHandler を継承したクラスの QueryTable）。Java と同じく、自分と外側のクラスの親を順に探す。無ければ null
     */
    private String inheritedMemberType(String owner, String name) {
        for (String o = owner; o != null; o = enclosingType(o)) {
            Set<String> seen = new HashSet<>();
            Deque<String> up = new ArrayDeque<>(supersOf(o));
            while (!up.isEmpty()) {
                String s = up.poll();
                if (!seen.add(s)) {
                    continue;
                }
                if (types.containsKey(s + "." + name)) {
                    return s + "." + name;
                }
                up.addAll(supersOf(s));
            }
        }
        return null;
    }

    private boolean overrides(String type, Method m) {
        TypeInfo info = types.get(type);
        if (info == null) {
            return false;
        }
        for (int id : info.methods.getOrDefault(m.name(), List.of())) {
            Method o = methods.get(id);
            if (o.params() == m.params()) {
                return true;
            }
        }
        return false;
    }
}
