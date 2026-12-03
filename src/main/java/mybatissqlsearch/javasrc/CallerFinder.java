package mybatissqlsearch.javasrc;

import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.ImportDeclaration;
import com.github.javaparser.ast.Node;
import com.github.javaparser.ast.body.CallableDeclaration;
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration;
import com.github.javaparser.ast.body.FieldDeclaration;
import com.github.javaparser.ast.body.InitializerDeclaration;
import com.github.javaparser.ast.body.Parameter;
import com.github.javaparser.ast.body.RecordDeclaration;
import com.github.javaparser.ast.body.TypeDeclaration;
import com.github.javaparser.ast.body.VariableDeclarator;
import com.github.javaparser.ast.expr.CastExpr;
import com.github.javaparser.ast.expr.ClassExpr;
import com.github.javaparser.ast.expr.EnclosedExpr;
import com.github.javaparser.ast.expr.Expression;
import com.github.javaparser.ast.expr.FieldAccessExpr;
import com.github.javaparser.ast.expr.LambdaExpr;
import com.github.javaparser.ast.expr.MethodCallExpr;
import com.github.javaparser.ast.expr.MethodReferenceExpr;
import com.github.javaparser.ast.expr.NameExpr;
import com.github.javaparser.ast.expr.StringLiteralExpr;
import com.github.javaparser.ast.expr.ThisExpr;
import com.github.javaparser.ast.expr.TypeExpr;
import com.github.javaparser.ast.expr.VariableDeclarationExpr;
import com.github.javaparser.ast.nodeTypes.NodeWithParameters;
import com.github.javaparser.ast.stmt.CatchClause;
import com.github.javaparser.ast.type.ClassOrInterfaceType;
import com.github.javaparser.ast.type.Type;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.IntConsumer;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import mybatissqlsearch.model.Caller;

/**
 * 文を呼び出している Java のコードを探す。型を厳密には解決せず、宣言の型の名前と import から推定する。
 * 見つけるのは次の 2 つの書き方。
 * <ul>
 *   <li>mapper インターフェースの型の変数・フィールド・引数からのメソッド呼び出しとメソッド参照
 *       （userMapper.findById(id)、session.getMapper(UserMapper.class).findById(id)、userMapper::findById）</li>
 *   <li>SqlSession のメソッドに文の id を文字列で渡す呼び出し（session.selectList("com.example.UserMapper.findAll")）</li>
 * </ul>
 */
public final class CallerFinder {

    private static final Set<String> SESSION_METHODS = Set.of(
            "selectOne", "selectList", "selectMap", "selectCursor", "select", "insert", "update", "delete");
    private static final int MAX_CODE = 200;

    private final JavaSources sources;
    /** namespace の最後の部分（mapper インターフェースの単純名）から namespace へ */
    private final Map<String, Set<String>> namespacesBySimple = new HashMap<>();
    /** namespace から、その mapper の文の id へ */
    private final Map<String, Set<String>> idsByNamespace = new HashMap<>();
    /**
     * mapper インターフェースを継承したインターフェースから、継承元の namespace へ。MyBatis は継承したメソッドの文を
     * 継承したインターフェースの namespace でも登録するので、userMapper.findById() で BaseMapper の findById が動く
     */
    private final Map<String, Set<String>> superOf = new HashMap<>();
    private Pattern mapperNames;

    /** 型の名前が分からない宣言を表す（同じ名前の外側の宣言を探さないようにする） */
    private static final String UNKNOWN = "";
    /** var で宣言し、初期値から型が分からない変数。userMapper のような名前から型を推定する */
    private static final String VAR_UNKNOWN = "?var";

    private final Map<Node, Map<String, String>> declarations = new IdentityHashMap<>();

    /**
     * @param fullIds 文の namespace と id（namespace.id の形の組）。namespace が空の文は対象にしない
     */
    public CallerFinder(JavaSources sources, Collection<String[]> fullIds) {
        this.sources = sources;
        for (String[] nsAndId : fullIds) {
            String ns = nsAndId[0];
            if (ns == null || ns.isEmpty()) {
                continue;
            }
            idsByNamespace.computeIfAbsent(ns, k -> new LinkedHashSet<>()).add(nsAndId[1]);
            namespacesBySimple.computeIfAbsent(ns.substring(ns.lastIndexOf('.') + 1), k -> new LinkedHashSet<>())
                    .add(ns);
        }
        this.mapperNames = namesPattern();
    }

    private Pattern namesPattern() {
        return namespacesBySimple.isEmpty() ? null : Pattern.compile("\\b(?:"
                + namespacesBySimple.keySet().stream().map(Pattern::quote).collect(Collectors.joining("|")) + ")\\b");
    }

    /**
     * mapper インターフェースを継承したインターフェースを探す。継承の継承もたどれるように、見つからなくなるまで繰り返す。
     */
    private void findSubInterfaces(List<Path> javaFiles) {
        List<Path> candidates = new ArrayList<>();
        for (Path file : javaFiles) {
            String text = sources.textOnce(file);
            if (text.contains("interface") && text.contains("extends")) {
                candidates.add(file);
            }
        }
        for (int round = 0; round < 5 && !candidates.isEmpty(); round++) {
            boolean found = false;
            for (Path file : candidates) {
                if (!mapperNames.matcher(sources.textOnce(file)).find()) {
                    continue;
                }
                Optional<CompilationUnit> unit;
                try {
                    unit = sources.parseOnce(file);
                } catch (RuntimeException | StackOverflowError e) {
                    continue;
                }
                if (unit.isEmpty()) {
                    continue;
                }
                String pkg = unit.get().getPackageDeclaration().map(d -> d.getNameAsString()).orElse("");
                for (ClassOrInterfaceDeclaration type : unit.get().findAll(ClassOrInterfaceDeclaration.class,
                        ClassOrInterfaceDeclaration::isInterface)) {
                    String name = type.getFullyQualifiedName().orElse(pkg.isEmpty()
                            ? type.getNameAsString() : pkg + "." + type.getNameAsString());
                    for (ClassOrInterfaceType ext : type.getExtendedTypes()) {
                        for (String base : namespaces(unit.get(), ext.getNameWithScope())) {
                            if (!base.equals(name) && superOf.computeIfAbsent(name, k -> new LinkedHashSet<>()).add(base)) {
                                found = true;
                                namespacesBySimple.computeIfAbsent(type.getNameAsString(), k -> new LinkedHashSet<>())
                                        .add(name);
                            }
                        }
                    }
                }
            }
            if (!found) {
                break;
            }
            mapperNames = namesPattern();
        }
    }

    /** namespace の mapper の、method の名前の文。その mapper に無ければ、継承元の文。 */
    private Set<String> statementsOf(String namespace, String method, int depth) {
        if (idsByNamespace.getOrDefault(namespace, Set.of()).contains(method)) {
            return Set.of(namespace + "." + method);
        }
        Set<String> result = new LinkedHashSet<>();
        if (depth < 10) {
            for (String base : superOf.getOrDefault(namespace, Set.of())) {
                result.addAll(statementsOf(base, method, depth + 1));
            }
        }
        return result;
    }

    /** ファイルを調べて、「namespace.id」ごとに呼び出し元を返す。 */
    public Map<String, List<Caller>> find(List<Path> javaFiles, IntConsumer progress) {
        Map<String, List<Caller>> out = new LinkedHashMap<>();
        if (mapperNames == null) {
            return out;
        }
        findSubInterfaces(javaFiles);
        int count = 0;
        for (Path file : javaFiles) {
            count++;
            if (count % 50 == 0 || count == javaFiles.size()) {
                progress.accept(count);
            }
            String text = sources.textOnce(file);
            // mapper の名前が出てこないファイルは解析しない（namespace を文字列で書いた呼び出しも、名前を含む）
            if (!mapperNames.matcher(text).find()) {
                continue;
            }
            Optional<CompilationUnit> unit;
            try {
                unit = sources.parseOnce(file);
            } catch (RuntimeException | StackOverflowError e) {
                continue;
            }
            if (unit.isEmpty()) {
                continue;
            }
            String[] lines = text.split("\\r\\n|\\n|\\r", -1);
            declarations.clear();
            for (MethodCallExpr call : unit.get().findAll(MethodCallExpr.class)) {
                try {
                    for (String fullId : targets(unit.get(), call)) {
                        addCaller(out, fullId, file, lines, call);
                    }
                } catch (RuntimeException e) {
                    // 1 つの呼び出しで失敗しても、ほかの呼び出しは調べる
                }
            }
            // メソッド参照（ids.stream().map(userMapper::findById) や UserMapper::findById）
            for (MethodReferenceExpr ref : unit.get().findAll(MethodReferenceExpr.class)) {
                try {
                    for (String fullId : mapperTargets(unit.get(), ref.getScope(), ref.getIdentifier(), ref)) {
                        addCaller(out, fullId, file, lines, ref);
                    }
                } catch (RuntimeException e) {
                    // 1 つの参照で失敗しても、ほかの参照は調べる
                }
            }
        }
        return out;
    }

    /** 呼び出しが呼ぶ文（namespace.id）。 */
    private Set<String> targets(CompilationUnit unit, MethodCallExpr call) {
        Set<String> result = new LinkedHashSet<>();
        String method = call.getNameAsString();
        if (SESSION_METHODS.contains(method) && !call.getArguments().isEmpty()
                && call.getArgument(0) instanceof StringLiteralExpr s) {
            String id = s.asString();
            int dot = id.lastIndexOf('.');
            if (dot > 0) {
                result.addAll(statementsOf(id.substring(0, dot), id.substring(dot + 1), 0));
            }
        }
        if (call.getScope().isPresent()) {
            result.addAll(mapperTargets(unit, call.getScope().get(), method, call));
        }
        return result;
    }

    /** scope の式の型が mapper なら、method の名前の文（namespace.id）。 */
    private Set<String> mapperTargets(CompilationUnit unit, Expression scope, String method, Node at) {
        String type = typeOf(scope, at);
        if (type == null || type.isEmpty()) {
            return Set.of();
        }
        Set<String> result = new LinkedHashSet<>();
        for (String ns : namespaces(unit, type)) {
            result.addAll(statementsOf(ns, method, 0));
        }
        return result;
    }

    /** 式の型の名前（単純名か、パッケージ付きの名前）。分からなければ null。 */
    private String typeOf(Expression scope, Node at) {
        if (scope instanceof EnclosedExpr e) {
            return typeOf(e.getInner(), at);
        }
        if (scope instanceof TypeExpr t) {
            // itemMapper::findById の itemMapper も、構文の上では型の名前として読まれるので、まず変数として探す
            if (t.getType() instanceof ClassOrInterfaceType c && c.getScope().isEmpty()) {
                String name = c.getNameAsString();
                String declared = declaredType(at, name, false);
                if (declared != null && !declared.equals(VAR_UNKNOWN)) {
                    return declared;
                }
                if (declared == null && namespacesBySimple.containsKey(name)) {
                    return name;
                }
                return guessFromName(name);
            }
            return typeName(t.getType());
        }
        if (scope instanceof NameExpr n) {
            String declared = declaredType(at, n.getNameAsString(), false);
            if (declared != null && !declared.equals(VAR_UNKNOWN)) {
                return declared;
            }
            // 親クラスで宣言したフィールドは見えないので、userMapper のような名前から型を推定する
            return guessFromName(n.getNameAsString());
        }
        if (scope instanceof FieldAccessExpr f && f.getScope() instanceof ThisExpr) {
            String declared = declaredType(at, f.getNameAsString(), true);
            return declared != null && !declared.equals(VAR_UNKNOWN) ? declared : guessFromName(f.getNameAsString());
        }
        return typeOfValue(scope);
    }

    /** 値の式から分かる型。getMapper(UserMapper.class)、Spring の getBean(UserMapper.class)、(UserMapper) x。 */
    private static String typeOfValue(Expression e) {
        if (e instanceof MethodCallExpr m
                && (m.getNameAsString().equals("getMapper") || m.getNameAsString().equals("getBean"))) {
            for (int i = m.getArguments().size() - 1; i >= 0; i--) {
                if (m.getArgument(i) instanceof ClassExpr c) {
                    return typeName(c.getType());
                }
            }
        }
        if (e instanceof CastExpr c) {
            return typeName(c.getType());
        }
        if (e instanceof EnclosedExpr en) {
            return typeOfValue(en.getInner());
        }
        return null;
    }

    private String guessFromName(String name) {
        if (name.isEmpty()) {
            return null;
        }
        String upper = Character.toUpperCase(name.charAt(0)) + name.substring(1);
        return namespacesBySimple.containsKey(upper) ? upper : null;
    }

    private static String typeName(Type type) {
        if (type instanceof ClassOrInterfaceType c) {
            return c.getNameWithScope();
        }
        return UNKNOWN;
    }

    /**
     * 名前の宣言を、内側から外側へ探して、その型の名前を返す。宣言が無ければ null、型が分からなければ空文字。
     *
     * @param fieldsOnly this.名前 のときは、フィールドだけを探す
     */
    private String declaredType(Node at, String name, boolean fieldsOnly) {
        Node n = at;
        while (n.getParentNode().isPresent()) {
            n = n.getParentNode().get();
            if (!fieldsOnly) {
                if (n instanceof NodeWithParameters<?> p) {
                    for (Parameter param : p.getParameters()) {
                        if (param.getNameAsString().equals(name)) {
                            return typeName(param.getType());
                        }
                    }
                }
                if (n instanceof CatchClause c && c.getParameter().getNameAsString().equals(name)) {
                    return UNKNOWN;
                }
                if (n instanceof CallableDeclaration || n instanceof LambdaExpr || n instanceof InitializerDeclaration) {
                    String t = declarations.computeIfAbsent(n, CallerFinder::locals).get(name);
                    if (t != null) {
                        return t;
                    }
                }
            }
            if (n instanceof TypeDeclaration<?> type) {
                String t = declarations.computeIfAbsent(n, CallerFinder::fields).get(name);
                if (t != null) {
                    return t;
                }
            }
        }
        return null;
    }

    private static Map<String, String> locals(Node body) {
        Map<String, String> m = new HashMap<>();
        for (VariableDeclarator v : body.findAll(VariableDeclarator.class)) {
            if (v.getParentNode().orElse(null) instanceof VariableDeclarationExpr) {
                m.putIfAbsent(v.getNameAsString(), variableType(v));
            }
        }
        return m;
    }

    private static Map<String, String> fields(Node node) {
        Map<String, String> m = new HashMap<>();
        TypeDeclaration<?> type = (TypeDeclaration<?>) node;
        for (FieldDeclaration f : type.getFields()) {
            for (VariableDeclarator v : f.getVariables()) {
                m.putIfAbsent(v.getNameAsString(), variableType(v));
            }
        }
        if (type instanceof RecordDeclaration r) {
            for (Parameter p : r.getParameters()) {
                m.putIfAbsent(p.getNameAsString(), typeName(p.getType()));
            }
        }
        return m;
    }

    private static String variableType(VariableDeclarator v) {
        if (v.getType().isVarType()) {
            String t = v.getInitializer().map(CallerFinder::typeOfValue).orElse(null);
            return t == null ? VAR_UNKNOWN : t;
        }
        return typeName(v.getType());
    }

    /** 型の名前を、import とパッケージから namespace に結び付ける。 */
    private Set<String> namespaces(CompilationUnit unit, String type) {
        if (type.contains(".")) {
            return idsByNamespace.containsKey(type) || superOf.containsKey(type) ? Set.of(type) : Set.of();
        }
        Set<String> candidates = namespacesBySimple.getOrDefault(type, Set.of());
        if (candidates.isEmpty()) {
            return candidates;
        }
        Set<String> chosen = new LinkedHashSet<>();
        // 同じ単純名のほかのクラス（MapStruct の UserMapper など）を import していれば、mapper ではない
        boolean importsOther = false;
        for (ImportDeclaration imp : unit.getImports()) {
            if (imp.isStatic()) {
                continue;
            }
            if (imp.isAsterisk()) {
                String name = imp.getNameAsString() + "." + type;
                if (candidates.contains(name)) {
                    chosen.add(name);
                }
            } else if (imp.getNameAsString().endsWith("." + type)) {
                if (candidates.contains(imp.getNameAsString())) {
                    chosen.add(imp.getNameAsString());
                } else {
                    importsOther = true;
                }
            }
        }
        if (!chosen.isEmpty()) {
            return chosen;
        }
        if (importsOther) {
            return Set.of();
        }
        String pkg = unit.getPackageDeclaration().map(p -> p.getNameAsString()).orElse("");
        String samePackage = pkg.isEmpty() ? type : pkg + "." + type;
        return candidates.contains(samePackage) ? Set.of(samePackage) : candidates;
    }

    private void addCaller(Map<String, List<Caller>> out, String fullId, Path file, String[] lines, Node call) {
        int line = call.getBegin().map(p -> p.line).orElse(0);
        List<Caller> list = out.computeIfAbsent(fullId, k -> new ArrayList<>());
        for (Caller c : list) {
            if (c.file().equals(file) && c.line() == line) {
                return;
            }
        }
        String code = line >= 1 && line <= lines.length ? lines[line - 1].strip() : "";
        if (code.length() > MAX_CODE) {
            code = code.substring(0, MAX_CODE) + "…";
        }
        list.add(new Caller(file, sources.relative(file), line, enclosingName(call), code));
    }

    /** 呼び出しを書いた場所の名前。「クラス.メソッド」の形。 */
    private static String enclosingName(Node node) {
        String type = node.findAncestor(TypeDeclaration.class).map(t -> t.getNameAsString()).orElse("");
        String method = node.findAncestor(CallableDeclaration.class).map(c -> c.getNameAsString()).orElse("");
        if (method.isEmpty()) {
            return type;
        }
        return type.isEmpty() ? method : type + "." + method;
    }
}
