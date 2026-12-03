package mybatissqlsearch.javasrc;

import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.ImportDeclaration;
import com.github.javaparser.ast.Node;
import com.github.javaparser.ast.body.CallableDeclaration;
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
import com.github.javaparser.ast.expr.NameExpr;
import com.github.javaparser.ast.expr.StringLiteralExpr;
import com.github.javaparser.ast.expr.ThisExpr;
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
 *   <li>mapper インターフェースの型の変数・フィールド・引数からのメソッド呼び出し
 *       （userMapper.findById(id)、session.getMapper(UserMapper.class).findById(id)）</li>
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
    private final Pattern mapperNames;

    /** 型の名前が分からない宣言を表す（同じ名前の外側の宣言を探さないようにする） */
    private static final String UNKNOWN = "";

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
        this.mapperNames = namespacesBySimple.isEmpty() ? null : Pattern.compile("\\b(?:"
                + namespacesBySimple.keySet().stream().map(Pattern::quote).collect(Collectors.joining("|")) + ")\\b");
    }

    /** ファイルを調べて、「namespace.id」ごとに呼び出し元を返す。 */
    public Map<String, List<Caller>> find(List<Path> javaFiles, IntConsumer progress) {
        Map<String, List<Caller>> out = new LinkedHashMap<>();
        if (mapperNames == null) {
            return out;
        }
        int count = 0;
        for (Path file : javaFiles) {
            count++;
            if (count % 50 == 0 || count == javaFiles.size()) {
                progress.accept(count);
            }
            String text = sources.text(file);
            // mapper の名前が出てこないファイルは解析しない（namespace を文字列で書いた呼び出しも、名前を含む）
            if (!mapperNames.matcher(text).find()) {
                continue;
            }
            Optional<CompilationUnit> unit;
            try {
                unit = sources.parse(file);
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
            if (dot > 0 && idsByNamespace.getOrDefault(id.substring(0, dot), Set.of()).contains(id.substring(dot + 1))) {
                result.add(id);
            }
        }
        if (call.getScope().isEmpty()) {
            return result;
        }
        String type = typeOf(call.getScope().get(), call);
        if (type == null || type.isEmpty()) {
            return result;
        }
        for (String ns : namespaces(unit, type)) {
            if (idsByNamespace.getOrDefault(ns, Set.of()).contains(method)) {
                result.add(ns + "." + method);
            }
        }
        return result;
    }

    /** 式の型の名前（単純名か、パッケージ付きの名前）。分からなければ null。 */
    private String typeOf(Expression scope, Node at) {
        if (scope instanceof EnclosedExpr e) {
            return typeOf(e.getInner(), at);
        }
        if (scope instanceof NameExpr n) {
            String declared = declaredType(at, n.getNameAsString(), false);
            if (declared != null) {
                return declared;
            }
            // 親クラスで宣言したフィールドは見えないので、userMapper のような名前から型を推定する
            return guessFromName(n.getNameAsString());
        }
        if (scope instanceof FieldAccessExpr f && f.getScope() instanceof ThisExpr) {
            String declared = declaredType(at, f.getNameAsString(), true);
            return declared != null ? declared : guessFromName(f.getNameAsString());
        }
        return typeOfValue(scope);
    }

    /** 値の式から分かる型。getMapper(UserMapper.class) と (UserMapper) x。 */
    private static String typeOfValue(Expression e) {
        if (e instanceof MethodCallExpr m && m.getNameAsString().equals("getMapper") && !m.getArguments().isEmpty()
                && m.getArgument(0) instanceof ClassExpr c) {
            return typeName(c.getType());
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
            return t == null ? UNKNOWN : t;
        }
        return typeName(v.getType());
    }

    /** 型の名前を、import とパッケージから namespace に結び付ける。 */
    private Set<String> namespaces(CompilationUnit unit, String type) {
        if (type.contains(".")) {
            return idsByNamespace.containsKey(type) ? Set.of(type) : Set.of();
        }
        Set<String> candidates = namespacesBySimple.getOrDefault(type, Set.of());
        if (candidates.size() <= 1) {
            return candidates;
        }
        Set<String> chosen = new LinkedHashSet<>();
        String pkg = unit.getPackageDeclaration().map(p -> p.getNameAsString()).orElse("");
        for (ImportDeclaration imp : unit.getImports()) {
            if (imp.isStatic()) {
                continue;
            }
            String name = imp.isAsterisk() ? imp.getNameAsString() + "." + type : imp.getNameAsString();
            if (candidates.contains(name) && (imp.isAsterisk() || name.endsWith("." + type))) {
                chosen.add(name);
            }
        }
        String samePackage = pkg.isEmpty() ? type : pkg + "." + type;
        if (chosen.isEmpty() && candidates.contains(samePackage)) {
            chosen.add(samePackage);
        }
        return chosen.isEmpty() ? candidates : chosen;
    }

    private void addCaller(Map<String, List<Caller>> out, String fullId, Path file, String[] lines,
                           MethodCallExpr call) {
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
