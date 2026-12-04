package mybatissqlsearch.javasrc;

import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.ImportDeclaration;
import com.github.javaparser.ast.Node;
import com.github.javaparser.ast.body.CallableDeclaration;
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration;
import com.github.javaparser.ast.body.MethodDeclaration;
import com.github.javaparser.ast.body.TypeDeclaration;
import com.github.javaparser.ast.expr.EnclosedExpr;
import com.github.javaparser.ast.expr.Expression;
import com.github.javaparser.ast.expr.FieldAccessExpr;
import com.github.javaparser.ast.expr.MethodCallExpr;
import com.github.javaparser.ast.expr.MethodReferenceExpr;
import com.github.javaparser.ast.expr.NameExpr;
import com.github.javaparser.ast.expr.StringLiteralExpr;
import com.github.javaparser.ast.expr.ThisExpr;
import com.github.javaparser.ast.expr.TypeExpr;
import com.github.javaparser.ast.type.ClassOrInterfaceType;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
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
 *       （userMapper.findById(id)、session.getMapper(UserMapper.class).findById(id)、userMapper::findById）。
 *       同じクラスのメソッドが返す mapper（getUserMapper().findById(id)）も含める</li>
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
    /** すべての文の id。呼び出したメソッドの名前がこれに無ければ、mapper の呼び出しではない */
    private final Set<String> allIds = new HashSet<>();

    private static final String VAR_UNKNOWN = Declarations.VAR_UNKNOWN;

    private final Declarations declarations = new Declarations();

    /** 調べたクラス。親クラスで宣言した mapper のフィールドを、子クラスから使う呼び出しを見つけるのに使う */
    private record ClassInfo(String pkg, List<String> imports, String superName, Map<String, String> mapperFields) {
    }

    /** 宣言の見つからない名前からの呼び出し。すべてのファイルを調べたあとで、親クラスのフィールドから型を決める */
    private record Pending(Caller caller, List<String> classes, String field, String method, Set<String> guessed) {
    }

    private final Map<String, ClassInfo> classes = new HashMap<>();
    private final Map<String, Set<String>> classesBySimple = new HashMap<>();
    private final List<Pending> pending = new ArrayList<>();
    /** いま調べているファイル（Pending の呼び出し元を作るのに使う） */
    private Path currentFile;
    private String[] currentLines;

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
            allIds.add(nsAndId[1]);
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
        // mapper の名前が出てこないが、親クラスのフィールドの mapper を使うかもしれないファイル
        List<Path> subclassCandidates = new ArrayList<>();
        for (Path file : javaFiles) {
            count++;
            if (count % 50 == 0 || count == javaFiles.size()) {
                progress.accept(count);
            }
            String text = sources.textOnce(file);
            // mapper の名前が出てこないファイルは解析しない（namespace を文字列で書いた呼び出しも、名前を含む）
            if (!mapperNames.matcher(text).find()) {
                if (text.contains("extends")) {
                    subclassCandidates.add(file);
                }
                continue;
            }
            scan(out, file, text);
        }
        scanSubclasses(out, subclassCandidates);
        resolvePending(out);
        // あとで決めた呼び出しも、ファイルと行の順に並べる
        for (List<Caller> list : out.values()) {
            list.sort(java.util.Comparator.comparing(Caller::relativePath).thenComparingInt(Caller::line));
        }
        return out;
    }

    private void scan(Map<String, List<Caller>> out, Path file, String text) {
        Optional<CompilationUnit> unit;
        try {
            unit = sources.parseOnce(file);
        } catch (RuntimeException | StackOverflowError e) {
            return;
        }
        if (unit.isEmpty()) {
            return;
        }
        currentFile = file;
        currentLines = text.split("\\r\\n|\\n|\\r", -1);
        declarations.clear();
        try {
            recordClasses(unit.get());
        } catch (RuntimeException e) {
            // クラスの情報が取れなくても、呼び出しは調べる
        }
        for (MethodCallExpr call : unit.get().findAll(MethodCallExpr.class)) {
            try {
                for (String fullId : targets(unit.get(), call)) {
                    addCaller(out, fullId, callerAt(call));
                }
            } catch (RuntimeException e) {
                // 1 つの呼び出しで失敗しても、ほかの呼び出しは調べる
            }
        }
        // メソッド参照（ids.stream().map(userMapper::findById) や UserMapper::findById）
        for (MethodReferenceExpr ref : unit.get().findAll(MethodReferenceExpr.class)) {
            try {
                for (String fullId : mapperTargets(unit.get(), ref.getScope(), ref.getIdentifier(), ref)) {
                    addCaller(out, fullId, callerAt(ref));
                }
            } catch (RuntimeException e) {
                // 1 つの参照で失敗しても、ほかの参照は調べる
            }
        }
    }

    /** ファイルのクラスの、親クラスの名前と、mapper の型のフィールドを記録する */
    private void recordClasses(CompilationUnit unit) {
        String pkg = unit.getPackageDeclaration().map(p -> p.getNameAsString()).orElse("");
        List<String> imports = new ArrayList<>();
        for (ImportDeclaration imp : unit.getImports()) {
            if (!imp.isStatic()) {
                imports.add(imp.getNameAsString() + (imp.isAsterisk() ? ".*" : ""));
            }
        }
        for (TypeDeclaration<?> t : unit.findAll(TypeDeclaration.class)) {
            Optional<String> fqn = t.getFullyQualifiedName();
            if (fqn.isEmpty()) {
                continue;
            }
            String superName = t instanceof ClassOrInterfaceDeclaration c && !c.isInterface()
                    && c.getExtendedTypes().isNonEmpty() ? c.getExtendedTypes(0).getNameWithScope() : null;
            Map<String, String> fields = new HashMap<>();
            for (Map.Entry<String, String> f : Declarations.fields(t).entrySet()) {
                if (!f.getValue().isEmpty() && !f.getValue().equals(VAR_UNKNOWN)) {
                    Set<String> ns = namespaces(unit, f.getValue());
                    if (!ns.isEmpty()) {
                        fields.put(f.getKey(), ns.iterator().next());
                    }
                }
            }
            classes.putIfAbsent(fqn.get(), new ClassInfo(pkg, List.copyOf(imports), superName, fields));
            classesBySimple.computeIfAbsent(t.getNameAsString(), k -> new LinkedHashSet<>()).add(fqn.get());
        }
    }

    /**
     * mapper の名前が出てこない子クラスのファイルも調べる。親クラスで宣言した mapper のフィールドを使う呼び出しは、
     * 子クラスのファイルに mapper の名前が出てこない。子クラスの子クラスもたどれるように、見つからなくなるまで繰り返す
     */
    private void scanSubclasses(Map<String, List<Caller>> out, List<Path> candidates) {
        Set<Path> done = new HashSet<>();
        for (int round = 0; round < 5; round++) {
            Set<String> names = new LinkedHashSet<>();
            for (Map.Entry<String, ClassInfo> e : classes.entrySet()) {
                if (hasMapperFields(e.getKey(), 0)) {
                    names.add(e.getKey().substring(e.getKey().lastIndexOf('.') + 1));
                }
            }
            if (names.isEmpty()) {
                return;
            }
            Pattern extendsName = Pattern.compile("\\bextends\\s+(?:[\\w$]+\\.)*(?:"
                    + names.stream().map(Pattern::quote).collect(Collectors.joining("|")) + ")\\b");
            boolean found = false;
            for (Path file : candidates) {
                if (done.contains(file)) {
                    continue;
                }
                String text = sources.textOnce(file);
                if (extendsName.matcher(text).find()) {
                    done.add(file);
                    found = true;
                    scan(out, file, text);
                }
            }
            if (!found) {
                return;
            }
        }
    }

    private boolean hasMapperFields(String type, int depth) {
        ClassInfo info = classes.get(type);
        if (info == null || depth > 10) {
            return false;
        }
        return !info.mapperFields().isEmpty() || hasMapperFields(superOf(info), depth + 1);
    }

    /** 親クラスのパッケージ付きの名前。調べたクラスに無ければ null */
    private String superOf(ClassInfo info) {
        if (info.superName() == null) {
            return null;
        }
        String name = info.superName();
        if (classes.containsKey(name)) {
            return name;
        }
        String simple = name.substring(name.lastIndexOf('.') + 1);
        Set<String> candidates = classesBySimple.getOrDefault(simple, Set.of());
        for (String imp : info.imports()) {
            if (imp.endsWith("." + simple) && candidates.contains(imp)) {
                return imp;
            }
            if (imp.endsWith(".*") && candidates.contains(imp.substring(0, imp.length() - 1) + simple)) {
                return imp.substring(0, imp.length() - 1) + simple;
            }
        }
        String same = info.pkg().isEmpty() ? simple : info.pkg() + "." + simple;
        if (candidates.contains(same)) {
            return same;
        }
        return candidates.size() == 1 ? candidates.iterator().next() : null;
    }

    /** クラスか親クラスで宣言した、mapper の型のフィールドの namespace。無ければ null */
    private String inheritedField(String type, String field, int depth) {
        ClassInfo info = classes.get(type);
        if (info == null || depth > 10) {
            return null;
        }
        String ns = info.mapperFields().get(field);
        return ns != null ? ns : inheritedField(superOf(info), field, depth + 1);
    }

    /** 宣言の見つからない名前からの呼び出しを、親クラスのフィールドの型で決める。決まらなければ名前から推定した型にする */
    private void resolvePending(Map<String, List<Caller>> out) {
        for (Pending p : pending) {
            Set<String> namespaces = p.guessed();
            for (String type : p.classes()) {
                String ns = inheritedField(type, p.field(), 0);
                if (ns != null) {
                    namespaces = Set.of(ns);
                    break;
                }
            }
            for (String ns : namespaces) {
                for (String fullId : statementsOf(ns, p.method(), 0)) {
                    addCaller(out, fullId, p.caller());
                }
            }
        }
        pending.clear();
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
        if (!allIds.contains(method)) {
            return Set.of();
        }
        // 宣言の見つからない名前は、親クラスのフィールドかもしれないので、すべてのファイルを調べてから決める
        String undeclared = undeclaredName(scope, at);
        if (undeclared != null) {
            String guess = guessFromName(undeclared);
            pending.add(new Pending(callerAt(at), enclosingClasses(at), undeclared, method,
                    guess == null ? Set.of() : namespaces(unit, guess)));
            return Set.of();
        }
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
                String declared = declarations.declaredType(at, name, false);
                if (declared != null && !declared.equals(VAR_UNKNOWN)) {
                    return declared;
                }
                if (declared == null && namespacesBySimple.containsKey(name)) {
                    return name;
                }
                return guessFromName(name);
            }
            return Declarations.typeName(t.getType());
        }
        if (scope instanceof NameExpr n) {
            String declared = declarations.declaredType(at, n.getNameAsString(), false);
            if (declared != null && !declared.equals(VAR_UNKNOWN)) {
                return declared;
            }
            // 親クラスで宣言したフィールドは見えないので、userMapper のような名前から型を推定する
            return guessFromName(n.getNameAsString());
        }
        if (scope instanceof FieldAccessExpr f && f.getScope() instanceof ThisExpr) {
            String declared = declarations.declaredType(at, f.getNameAsString(), true);
            return declared != null && !declared.equals(VAR_UNKNOWN) ? declared : guessFromName(f.getNameAsString());
        }
        String value = Declarations.typeOfValue(scope);
        // getMapper(UserMapper.class) は、同じクラスに <T> T getMapper(Class<T>) を書いていても引数の型にする
        if (value == null && scope instanceof MethodCallExpr m
                && (m.getScope().isEmpty() || m.getScope().get() instanceof ThisExpr)) {
            return ownReturnType(m, at);
        }
        return value;
    }

    /** getUserMapper().findById(id) の getUserMapper() のように、同じクラスか外側のクラスで宣言したメソッドの戻り値の型 */
    private static String ownReturnType(MethodCallExpr call, Node at) {
        for (Node n = at; n != null; n = n.getParentNode().orElse(null)) {
            if (n instanceof TypeDeclaration<?> t) {
                for (MethodDeclaration md : t.getMethodsByName(call.getNameAsString())) {
                    if (md.getParameters().size() == call.getArguments().size()) {
                        String type = Declarations.typeName(md.getType());
                        return type.isEmpty() ? null : type;
                    }
                }
            }
        }
        return null;
    }

    /** 変数・引数・フィールドの宣言が見つからない名前。宣言があれば null */
    private String undeclaredName(Expression scope, Node at) {
        if (scope instanceof EnclosedExpr e) {
            return undeclaredName(e.getInner(), at);
        }
        if (scope instanceof NameExpr n) {
            return declarations.declaredType(at, n.getNameAsString(), false) == null ? n.getNameAsString() : null;
        }
        if (scope instanceof FieldAccessExpr f && f.getScope() instanceof ThisExpr t && t.getTypeName().isEmpty()) {
            return declarations.declaredType(at, f.getNameAsString(), true) == null ? f.getNameAsString() : null;
        }
        if (scope instanceof TypeExpr t && t.getType() instanceof ClassOrInterfaceType c && c.getScope().isEmpty()) {
            String name = c.getNameAsString();
            return declarations.declaredType(at, name, false) == null && !namespacesBySimple.containsKey(name)
                    ? name : null;
        }
        return null;
    }

    /** 呼び出しを書いたクラスと、その外側のクラス（パッケージ付きの名前）。内側から順に */
    private static List<String> enclosingClasses(Node at) {
        List<String> out = new ArrayList<>();
        for (Node n = at; n != null; n = n.getParentNode().orElse(null)) {
            if (n instanceof TypeDeclaration<?> t) {
                t.getFullyQualifiedName().ifPresent(out::add);
            }
        }
        return out;
    }

    private String guessFromName(String name) {
        if (name.isEmpty()) {
            return null;
        }
        String upper = Character.toUpperCase(name.charAt(0)) + name.substring(1);
        return namespacesBySimple.containsKey(upper) ? upper : null;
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

    /** いま調べているファイルの、呼び出しの場所 */
    private Caller callerAt(Node call) {
        int line = call.getBegin().map(p -> p.line).orElse(0);
        String code = line >= 1 && line <= currentLines.length ? currentLines[line - 1].strip() : "";
        if (code.length() > MAX_CODE) {
            code = code.substring(0, MAX_CODE) + "…";
        }
        return new Caller(currentFile, sources.relative(currentFile), line, enclosingName(call), code);
    }

    private static void addCaller(Map<String, List<Caller>> out, String fullId, Caller caller) {
        List<Caller> list = out.computeIfAbsent(fullId, k -> new ArrayList<>());
        for (Caller c : list) {
            if (c.file().equals(caller.file()) && c.line() == caller.line()) {
                return;
            }
        }
        list.add(caller);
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
