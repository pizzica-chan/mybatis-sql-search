package mybatissqlsearch.javasrc;

import com.github.javaparser.Position;
import com.github.javaparser.ast.Node;
import com.github.javaparser.ast.body.CallableDeclaration;
import com.github.javaparser.ast.body.FieldDeclaration;
import com.github.javaparser.ast.body.InitializerDeclaration;
import com.github.javaparser.ast.body.Parameter;
import com.github.javaparser.ast.body.RecordDeclaration;
import com.github.javaparser.ast.body.TypeDeclaration;
import com.github.javaparser.ast.body.VariableDeclarator;
import com.github.javaparser.ast.expr.AssignExpr;
import com.github.javaparser.ast.expr.CastExpr;
import com.github.javaparser.ast.expr.ClassExpr;
import com.github.javaparser.ast.expr.EnclosedExpr;
import com.github.javaparser.ast.expr.Expression;
import com.github.javaparser.ast.expr.FieldAccessExpr;
import com.github.javaparser.ast.expr.LambdaExpr;
import com.github.javaparser.ast.expr.MethodCallExpr;
import com.github.javaparser.ast.expr.NameExpr;
import com.github.javaparser.ast.expr.ObjectCreationExpr;
import com.github.javaparser.ast.expr.ThisExpr;
import com.github.javaparser.ast.expr.VariableDeclarationExpr;
import com.github.javaparser.ast.nodeTypes.NodeWithParameters;
import com.github.javaparser.ast.stmt.CatchClause;
import com.github.javaparser.ast.stmt.ExpressionStmt;
import com.github.javaparser.ast.stmt.ForEachStmt;
import com.github.javaparser.ast.type.ArrayType;
import com.github.javaparser.ast.type.ClassOrInterfaceType;
import com.github.javaparser.ast.type.Type;
import com.github.javaparser.ast.type.UnknownType;
import com.github.javaparser.ast.type.WildcardType;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 変数・引数・フィールドの宣言から、名前の型を推定する。型を厳密には解決せず、宣言に書いた型の名前を返す。
 * 呼び出し元の検索（{@link CallerFinder}）と、呼び出しの木（{@link CallGraph}）で使う。
 * 1 つのファイルを調べるあいだだけ使い、ファイルが変わったら {@link #clear()} する。
 */
final class Declarations {

    /** 型の名前が分からない宣言を表す（同じ名前の外側の宣言を探さないようにする） */
    static final String UNKNOWN = "";
    /** var で宣言し、初期値から型が分からない変数 */
    static final String VAR_UNKNOWN = "?var";

    /** 見つけた宣言。field はフィールド（レコードの成分を含む）の宣言か */
    record Found(String type, boolean field) {
    }

    private final Map<Node, Map<String, String>> cache = new IdentityHashMap<>();
    /**
     * 宣言の型より、初期値の new で作ったクラスを使うか。UserService s = new UserServiceImpl() の s を
     * UserServiceImpl とする（呼び出しの木で使う。呼び出し元の検索では、mapper の型の宣言を見たいので使わない）
     */
    private final boolean preferCreatedType;

    Declarations() {
        this(false);
    }

    Declarations(boolean preferCreatedType) {
        this.preferCreatedType = preferCreatedType;
    }

    /**
     * 引数に渡したクラスの型を返すメソッド（&lt;T&gt; T mapper(Class&lt;T&gt; type)）の名前と、その引数の位置。
     * プロジェクトのソースから {@link #collectClassTypedMethods} で集めたもの
     */
    private Map<String, Set<Integer>> classTyped = Map.of();

    void classTypedMethods(Map<String, Set<Integer>> methods) {
        classTyped = methods;
    }

    /**
     * 引数に渡した値と同じ型を返すメソッド（&lt;T&gt; T getAopProxy(T invoker)）の「名前/引数の数」と、その引数の位置。
     * プロジェクトのソースから {@link #collectValueTypedMethods} で集めたもの
     */
    private Map<String, Set<Integer>> valueTyped = Map.of();

    void valueTypedMethods(Map<String, Set<Integer>> methods) {
        valueTyped = methods;
    }

    /**
     * 渡した値と同じ型を返すメソッドの呼び出し（SpringUtils.getAopProxy(this)）なら、その値の式。
     * 呼び出しの型は、この式の型にする。当たらなければ null
     */
    Expression typedArgument(MethodCallExpr m) {
        Set<Integer> at = valueTyped.get(m.getNameAsString() + "/" + m.getArguments().size());
        if (at == null) {
            return null;
        }
        for (int i : at) {
            if (i < m.getArguments().size()) {
                return m.getArgument(i);
            }
        }
        return null;
    }

    /** 型変数の宣言、戻り値の型、メソッドの名前、引数の並び（&lt;T&gt; T mapper(Class&lt;T&gt; type)） */
    private static final Pattern CLASS_TYPED = Pattern.compile(
            "<([^<>]*(?:<[^<>]*>[^<>]*)*)>\\s*([A-Za-z_$][\\w$]*)\\s+([A-Za-z_$][\\w$]*)\\s*\\(([^)]*)\\)");

    /**
     * ソースの中の、引数に渡したクラスの型を返すメソッド（&lt;T&gt; T mapper(Class&lt;T&gt; type) のように、戻り値の型が
     * メソッドの型変数で、その型変数の Class を受け取るもの）を、名前と引数の位置にして out に足す。
     * SpringUtils.getBean(UserMapper.class) のようなヘルパーの戻り値の型を、引数のクラスにするのに使う
     */
    static void collectClassTypedMethods(String text, Map<String, Set<Integer>> out) {
        if (!text.contains("Class<")) {
            return;
        }
        Matcher m = CLASS_TYPED.matcher(text);
        while (m.find()) {
            String ret = m.group(2);
            if (!typeParameterNames(m.group(1)).contains(ret)) {
                continue;
            }
            Pattern classOf = Pattern.compile("(?s).*\\bClass\\s*<\\s*(?:\\?\\s+extends\\s+)?" + Pattern.quote(ret)
                    + "\\s*>.*");
            List<String> params = splitTopLevel(m.group(4));
            for (int i = 0; i < params.size(); i++) {
                if (classOf.matcher(params.get(i)).matches()) {
                    out.computeIfAbsent(m.group(3), k -> new HashSet<>()).add(i);
                }
            }
        }
    }

    /**
     * ソースの中の、引数に渡した値と同じ型を返すメソッド（&lt;T&gt; T getAopProxy(T invoker) のように、戻り値の型が
     * メソッドの型変数で、その型変数の値を受け取るもの）を、「名前/引数の数」と引数の位置にして out に足す。
     * RuoYi の SpringUtils.getAopProxy(this).selectDeptList(dept) のように、自分のプロキシを通して自分のメソッドを呼ぶ
     * 書き方の型を決めるのに使う
     */
    static void collectValueTypedMethods(String text, Map<String, Set<Integer>> out) {
        Matcher m = CLASS_TYPED.matcher(text);
        while (m.find()) {
            String ret = m.group(2);
            if (!typeParameterNames(m.group(1)).contains(ret)) {
                continue;
            }
            Pattern valueOf = Pattern.compile("(?s)\\s*(?:(?:final|@[\\w.]+(?:\\([^)]*\\))?)\\s+)*"
                    + Pattern.quote(ret) + "\\s+[A-Za-z_$][\\w$]*\\s*");
            List<String> params = m.group(4).isBlank() ? List.of() : splitTopLevel(m.group(4));
            for (int i = 0; i < params.size(); i++) {
                if (valueOf.matcher(params.get(i)).matches()) {
                    out.computeIfAbsent(m.group(3) + "/" + params.size(), k -> new HashSet<>()).add(i);
                }
            }
        }
    }

    /** 型変数の宣言（T, M extends BaseMapper&lt;T&gt;）の名前 */
    private static Set<String> typeParameterNames(String declared) {
        Set<String> names = new HashSet<>();
        for (String p : splitTopLevel(declared)) {
            Matcher n = Pattern.compile("^(?:@[\\w.]+\\s+)*([A-Za-z_$][\\w$]*)").matcher(p.strip());
            if (n.find()) {
                names.add(n.group(1));
            }
        }
        return names;
    }

    /** 山括弧の外のコンマで分ける */
    private static List<String> splitTopLevel(String text) {
        List<String> out = new ArrayList<>();
        int depth = 0;
        int start = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '<') {
                depth++;
            } else if (c == '>') {
                depth--;
            } else if (c == ',' && depth == 0) {
                out.add(text.substring(start, i));
                start = i + 1;
            }
        }
        if (!text.isBlank()) {
            out.add(text.substring(start));
        }
        return out;
    }

    /** 値の式から分かる型（{@link #typeOfValue}）。プロジェクトで書いた、引数に渡したクラスの型を返すメソッドも見る */
    String valueType(Expression e) {
        while (e instanceof EnclosedExpr en) {
            e = en.getInner();
        }
        if (e instanceof ObjectCreationExpr o && o.getScope().isPresent() && o.getAnonymousClassBody().isEmpty()) {
            return createdType(o);
        }
        return typeOfValue(e, classTyped);
    }

    /**
     * new で作るクラスの型の名前。外側のオブジェクトから内部クラスを作る式（holder.new Inner()）は、
     * 外側の変数の型から Holder.Inner にする（Inner だけでは、ほかのクラスのファイルで型が決まらない）。
     * 外側の型が分からなければ、書いた名前のまま
     */
    String createdType(ObjectCreationExpr o) {
        String t = typeName(o.getType());
        if (o.getScope().isEmpty() || t.isEmpty() || t.contains(".")) {
            return t;
        }
        Expression outer = o.getScope().get();
        while (outer instanceof EnclosedExpr en) {
            outer = en.getInner();
        }
        String outerType = null;
        if (outer instanceof ObjectCreationExpr oc && oc.getAnonymousClassBody().isEmpty()) {
            outerType = createdType(oc);
        } else {
            Found f = outer instanceof NameExpr n ? find(o, n.getNameAsString(), false)
                    : outer instanceof FieldAccessExpr fa && fa.getScope() instanceof ThisExpr
                    ? find(o, fa.getNameAsString(), true) : null;
            outerType = f == null || f.type().isEmpty() || f.type().equals(VAR_UNKNOWN) ? null : f.type();
        }
        return outerType == null || outerType.isEmpty() ? t : outerType.replaceAll("<.*", "") + "." + t;
    }

    void clear() {
        cache.clear();
    }

    /**
     * 名前の宣言を、内側から外側へ探して、その型の名前を返す。宣言が無ければ null、型が分からなければ空文字。
     *
     * @param fieldsOnly this.名前 のときは、フィールドだけを探す
     */
    String declaredType(Node at, String name, boolean fieldsOnly) {
        Found f = find(at, name, fieldsOnly);
        return f == null ? null : f.type();
    }

    /** 名前の宣言を、内側から外側へ探す。無ければ null */
    Found find(Node at, String name, boolean fieldsOnly) {
        Node n = at;
        while (n.getParentNode().isPresent()) {
            n = n.getParentNode().get();
            if (!fieldsOnly) {
                if (n instanceof NodeWithParameters<?> p) {
                    for (int i = 0; i < p.getParameters().size(); i++) {
                        Parameter param = p.getParameter(i);
                        if (param.getNameAsString().equals(name)) {
                            // 型を書かないラムダの引数（m -> と (var m) ->）は、ラムダを渡した所から型を決める
                            if (n instanceof LambdaExpr lambda
                                    && (param.getType() instanceof UnknownType || param.getType().isVarType())) {
                                Type t = lambdaParameterType(lambda, i);
                                return new Found(t == null ? UNKNOWN : typeName(t), false);
                            }
                            return new Found(typeName(param.getType()), false);
                        }
                    }
                }
                if (n instanceof CatchClause c && c.getParameter().getNameAsString().equals(name)) {
                    // catch (A | B e) の e から呼べるのは、A と B に共通の親クラスのメソッドだけなので、A の型にする
                    Type t = c.getParameter().getType();
                    if (t instanceof com.github.javaparser.ast.type.UnionType u && !u.getElements().isEmpty()) {
                        t = u.getElements().get(0);
                    }
                    return new Found(typeName(t), false);
                }
                if (n instanceof CallableDeclaration || n instanceof LambdaExpr || n instanceof InitializerDeclaration) {
                    String t = cache.computeIfAbsent(n, this::locals).get(name);
                    if (t != null) {
                        if (t.equals(VAR_UNKNOWN) && varDepth < 5) {
                            varDepth++;
                            try {
                                String inferred = inferVar(n, name);
                                if (inferred != null) {
                                    t = inferred;
                                }
                            } finally {
                                varDepth--;
                            }
                        }
                        return new Found(t, false);
                    }
                }
            }
            if (n instanceof TypeDeclaration<?> type) {
                String t = cache.computeIfAbsent(n, x -> fields(x, preferCreatedType)).get(name);
                if (t != null) {
                    return new Found(t, true);
                }
            }
        }
        return null;
    }

    /** var の型をたどる深さ（var a = b; var c = a; のようにつないだ変数） */
    private int varDepth;

    /**
     * 初期値の new などから型が分からない var の変数の型。var m = mapper; の m は mapper の宣言の型、
     * for (var m : mappers) の m は mappers の型引数（List&lt;UserMapper&gt; の UserMapper）か配列の要素の型にする。
     * 分からなければ null
     */
    private String inferVar(Node body, String name) {
        for (VariableDeclarator v : body.findAll(VariableDeclarator.class)) {
            if (!v.getNameAsString().equals(name) || !(v.getParentNode().orElse(null) instanceof VariableDeclarationExpr d)) {
                continue;
            }
            if (d.getParentNode().orElse(null) instanceof ForEachStmt fe && fe.getVariable() == d) {
                Type iterable = declaredTypeNode(fe.getIterable());
                if (iterable instanceof ArrayType a) {
                    return typeName(a.getComponentType());
                }
                List<Type> args = typeArguments(iterable);
                return args.size() == 1 ? typeName(args.get(0)) : null;
            }
            Expression init = v.getInitializer().orElse(null);
            while (init instanceof EnclosedExpr en) {
                init = en.getInner();
            }
            if (init instanceof ObjectCreationExpr oc && oc.getScope().isPresent()) {
                String t = createdType(oc);
                return t.isEmpty() ? null : t;
            }
            if (init instanceof MethodCallExpr mc && typedArgument(mc) != null) {
                // var proxy = SpringUtils.getAopProxy(this); は、渡した値の型
                init = typedArgument(mc);
                if (init instanceof ThisExpr t && t.getTypeName().isEmpty()) {
                    return v.findAncestor(TypeDeclaration.class).map(td -> ((TypeDeclaration<?>) td).getNameAsString())
                            .orElse(null);
                }
            }
            Found f = null;
            if (init instanceof NameExpr ne) {
                f = find(v, ne.getNameAsString(), false);
            } else if (init instanceof FieldAccessExpr fa && fa.getScope() instanceof ThisExpr) {
                f = find(v, fa.getNameAsString(), true);
            }
            return f == null || f.type().isEmpty() || f.type().equals(VAR_UNKNOWN) ? null : f.type();
        }
        return null;
    }

    /**
     * 型を書かずに宣言した var の変数の初期値の式（var m = holder.mapper(); の holder.mapper()）。メソッドの戻り値のように、
     * このクラスでは型の決まらない初期値を、呼び出し元の検索、呼び出しの木、${...} の値の読み方が、それぞれの式の
     * 型の決め方で読むために使う。at を含むブロックで at より前に書いた宣言を探す。拡張 for 文（for (var m : mappers)）
     * の変数と、初期値の無いものは null
     */
    Expression varInitializer(Node at, String name) {
        Position here = at.getBegin().orElse(null);
        if (here == null) {
            return null;
        }
        for (Node n = at.getParentNode().orElse(null); n != null && !(n instanceof TypeDeclaration<?>);
             n = n.getParentNode().orElse(null)) {
            if (!(n instanceof CallableDeclaration || n instanceof LambdaExpr || n instanceof InitializerDeclaration)) {
                continue;
            }
            for (VariableDeclarator v : n.findAll(VariableDeclarator.class)) {
                if (!v.getNameAsString().equals(name) || !v.getType().isVarType() || v.getInitializer().isEmpty()
                        || !(v.getParentNode().orElse(null) instanceof VariableDeclarationExpr d)
                        || d.getParentNode().orElse(null) instanceof ForEachStmt
                        // 初期値の中の at（var t = t.next(); の t）からは、その宣言を読まない。こうすると、たどる初期値は
                        // ファイルの前のほうへ移っていくだけになり、たどる処理は終わる
                        || v.isAncestorOf(at) || !v.getBegin().map(p -> p.isBefore(here)).orElse(false)) {
                    continue;
                }
                // 宣言を書いた文を含むブロック（for 文の初期化と try の資源はその文）の中だけで使える
                Node statement = d.getParentNode().orElse(null);
                Node scope = statement instanceof ExpressionStmt ? statement.getParentNode().orElse(null) : statement;
                if (scope != null && scope.isAncestorOf(at)) {
                    return v.getInitializer().get();
                }
            }
        }
        return null;
    }

    private Map<String, String> locals(Node body) {
        Map<String, String> m = new HashMap<>();
        for (VariableDeclarator v : body.findAll(VariableDeclarator.class)) {
            if (v.getParentNode().orElse(null) instanceof VariableDeclarationExpr) {
                String name = v.getNameAsString();
                m.putIfAbsent(name, variableType(v, preferCreatedType && !assigned(body, name), classTyped));
            }
        }
        // パターンの変数（o instanceof UserMapper m、case UserMapper m ->）
        for (com.github.javaparser.ast.expr.TypePatternExpr p
                : body.findAll(com.github.javaparser.ast.expr.TypePatternExpr.class)) {
            m.putIfAbsent(p.getNameAsString(), p.getType().isVarType() ? VAR_UNKNOWN : typeName(p.getType()));
        }
        return m;
    }

    /** 配列の要素（mappers[0]）の型の名前。可変長引数（UserMapper... mappers）の要素も含む。分からなければ null */
    String arrayElementTypeName(com.github.javaparser.ast.expr.ArrayAccessExpr a) {
        Type t = declaredTypeNode(a.getName());
        if (t instanceof ArrayType at) {
            return typeName(at.getComponentType());
        }
        if (t != null && t.getParentNode().orElse(null) instanceof Parameter p && p.isVarArgs()) {
            return typeName(t);
        }
        return null;
    }

    /** body の中に、名前への代入（x = ... か this.x = ...）があるか */
    private static boolean assigned(Node body, String name) {
        for (AssignExpr a : body.findAll(AssignExpr.class)) {
            Expression target = a.getTarget();
            if (target instanceof NameExpr n && n.getNameAsString().equals(name)
                    || target instanceof FieldAccessExpr f && f.getNameAsString().equals(name)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 型を書かないラムダの引数の型。notifiers.forEach(n -> ...) の n を、List&lt;Notifier&gt; の Notifier とする。
     * 要素の型が分かるのは、型引数を 1 つ書いた変数（List や Set、Optional など）と、それに stream() や filter(...) を
     * つないだ式、Map の型の変数の forEach((k, v) -> ...) と values()、keySet()。
     * Consumer&lt;UserMapper&gt; c = m -> ... のように関数型の変数に入れるラムダと、同じクラスのメソッドの関数型の引数に渡す
     * ラムダは、その型引数から決める。分からなければ null
     */
    private Type lambdaParameterType(LambdaExpr lambda, int index) {
        Node parent = lambda.getParentNode().orElse(null);
        if (parent instanceof VariableDeclarator v && v.getInitializer().orElse(null) == lambda) {
            return functionalParameter(v.getType(), index);
        }
        if (!(parent instanceof MethodCallExpr call) || !call.getArguments().contains(lambda)) {
            return null;
        }
        if (call.getScope().isEmpty() || call.getScope().get() instanceof ThisExpr) {
            Type own = ownMethodLambdaParameter(call, lambda, index);
            return own != null ? own : classArgument(call, lambda);
        }
        Expression scope = call.getScope().get();
        if (call.getNameAsString().equals("forEach") && lambda.getParameters().size() == 2) {
            List<Type> args = typeArguments(declaredTypeNode(scope));
            return args.size() == 2 ? args.get(index) : null;
        }
        if (ELEMENT_METHODS.contains(call.getNameAsString())) {
            return elementType(scope);
        }
        return classArgument(call, lambda);
    }

    /**
     * ほかのクラスのメソッドに、型の .class とラムダを渡す呼び出し（executor.run(UserMapper.class, m -> ...)）の、
     * ラムダの引数の型。引数が 1 つのラムダで、.class の引数が 1 つだけのときに、その型とする。それ以外は null
     */
    private static Type classArgument(MethodCallExpr call, LambdaExpr lambda) {
        if (lambda.getParameters().size() != 1) {
            return null;
        }
        Type found = null;
        for (Expression a : call.getArguments()) {
            if (a instanceof ClassExpr c) {
                if (found != null) {
                    return null;
                }
                found = c.getType();
            }
        }
        return found;
    }

    /** 引数の型を型引数の順に並べる関数型。UnaryOperator と BinaryOperator は型引数が 1 つで、引数はどれもその型 */
    private static final Set<String> FUNCTIONAL_TYPES = Set.of("Consumer", "Function", "Predicate", "ToIntFunction",
            "ToLongFunction", "ToDoubleFunction", "BiConsumer", "BiFunction", "BiPredicate", "ToIntBiFunction",
            "ToLongBiFunction", "ToDoubleBiFunction");
    private static final Set<String> OPERATOR_TYPES = Set.of("UnaryOperator", "BinaryOperator");

    /** 関数型の index 番目の引数の型。関数型でなければ null */
    private static Type functionalParameter(Type t, int index) {
        if (!(t instanceof ClassOrInterfaceType c)) {
            return null;
        }
        List<Type> args = typeArguments(t);
        if (OPERATOR_TYPES.contains(c.getNameAsString())) {
            return args.size() == 1 ? args.get(0) : null;
        }
        return FUNCTIONAL_TYPES.contains(c.getNameAsString()) && index < args.size() ? args.get(index) : null;
    }

    /**
     * 同じクラスか外側のクラスのメソッドに渡すラムダの引数の型。メソッドの引数の関数型の型引数から決める。
     * 型引数がメソッドの型変数 T なら、Class&lt;T&gt; の引数に渡した UserMapper.class から決める
     */
    private static Type ownMethodLambdaParameter(MethodCallExpr call, LambdaExpr lambda, int index) {
        int pos = call.getArguments().indexOf(lambda);
        for (Node n = call; n != null; n = n.getParentNode().orElse(null)) {
            if (!(n instanceof TypeDeclaration<?> t)) {
                continue;
            }
            for (var md : t.getMethodsByName(call.getNameAsString())) {
                if (md.getParameters().size() != call.getArguments().size()) {
                    continue;
                }
                Type param = functionalParameter(md.getParameter(pos).getType(), index);
                if (param == null) {
                    return null;
                }
                if (param instanceof ClassOrInterfaceType c && c.getScope().isEmpty() && c.getTypeArguments().isEmpty()
                        && md.getTypeParameters().stream().anyMatch(tp -> tp.getNameAsString().equals(c.getNameAsString()))) {
                    for (int i = 0; i < md.getParameters().size(); i++) {
                        Type pt = md.getParameter(i).getType();
                        if (pt instanceof ClassOrInterfaceType ct && ct.getNameAsString().equals("Class")
                                && typeArguments(pt).size() == 1
                                && typeArguments(pt).get(0).asString().equals(c.getNameAsString())
                                && call.getArgument(i) instanceof ClassExpr ce) {
                            return ce.getType();
                        }
                    }
                    return null;
                }
                return param;
            }
        }
        return null;
    }

    /** 要素を 1 つずつ受け取るラムダを渡すメソッド */
    private static final Set<String> ELEMENT_METHODS = Set.of("forEach", "forEachOrdered", "removeIf", "filter",
            "map", "flatMap", "peek", "anyMatch", "allMatch", "noneMatch", "ifPresent", "ifPresentOrElse", "sorted",
            "max", "min", "takeWhile", "dropWhile", "mapToInt", "mapToLong", "mapToDouble");
    /** 要素の型を変えないメソッド */
    private static final Set<String> SAME_ELEMENT = Set.of("stream", "parallelStream", "filter", "sorted",
            "distinct", "peek", "limit", "skip", "takeWhile", "dropWhile", "unmodifiableList");

    /** 式の要素の型。分からなければ null */
    private Type elementType(Expression e) {
        if (e instanceof EnclosedExpr en) {
            return elementType(en.getInner());
        }
        if (e instanceof MethodCallExpr m && m.getScope().isPresent()) {
            String name = m.getNameAsString();
            if (SAME_ELEMENT.contains(name)) {
                return elementType(m.getScope().get());
            }
            if (name.equals("values") || name.equals("keySet")) {
                List<Type> args = typeArguments(declaredTypeNode(m.getScope().get()));
                return args.size() == 2 ? args.get(name.equals("keySet") ? 0 : 1) : null;
            }
            return null;
        }
        List<Type> args = typeArguments(declaredTypeNode(e));
        return args.size() == 1 ? args.get(0) : null;
    }

    /** 入れ物から要素を 1 つ取り出すメソッド（list.get(0)、optional.orElseThrow()、provider.getObject() など） */
    private static final Set<String> ELEMENT_GETTERS = Set.of("get", "getFirst", "getLast", "getObject",
            "getIfAvailable", "getIfUnique", "orElse", "orElseGet", "orElseThrow", "next", "peek", "poll", "pop",
            "element", "first", "last", "getOrDefault");

    /**
     * 入れ物の変数から要素を取り出す式の型。List&lt;UserMapper&gt; mappers の mappers.get(0) を UserMapper とする。
     * Map の get と getOrDefault は値の型にする。分からなければ null
     */
    String elementTypeName(MethodCallExpr m) {
        if (m.getScope().isEmpty() || !ELEMENT_GETTERS.contains(m.getNameAsString())) {
            return null;
        }
        List<Type> args = typeArguments(declaredTypeNode(m.getScope().get()));
        String name = m.getNameAsString();
        if (args.size() == 1 && !name.equals("getOrDefault")) {
            return typeName(args.get(0));
        }
        if (args.size() == 2 && (name.equals("get") || name.equals("getOrDefault"))) {
            return typeName(args.get(1));
        }
        return null;
    }

    /** 型引数。? extends X は X にする */
    private static List<Type> typeArguments(Type t) {
        if (!(t instanceof ClassOrInterfaceType c) || c.getTypeArguments().isEmpty()) {
            return List.of();
        }
        List<Type> out = new ArrayList<>();
        for (Type a : c.getTypeArguments().get()) {
            out.add(a instanceof WildcardType w && w.getExtendedType().isPresent() ? w.getExtendedType().get() : a);
        }
        return out;
    }

    /** 名前（x か this.x）を宣言した型（型引数を含む）。分からなければ null */
    private Type declaredTypeNode(Expression e) {
        String name;
        boolean fieldsOnly;
        if (e instanceof NameExpr n) {
            name = n.getNameAsString();
            fieldsOnly = false;
        } else if (e instanceof FieldAccessExpr f && f.getScope() instanceof ThisExpr) {
            name = f.getNameAsString();
            fieldsOnly = true;
        } else {
            return null;
        }
        Node n = e;
        while (n.getParentNode().isPresent()) {
            n = n.getParentNode().get();
            if (!fieldsOnly) {
                if (n instanceof NodeWithParameters<?> p) {
                    for (Parameter param : p.getParameters()) {
                        if (param.getNameAsString().equals(name)) {
                            return param.getType() instanceof UnknownType || param.getType().isVarType()
                                    ? null : param.getType();
                        }
                    }
                }
                if (n instanceof CallableDeclaration || n instanceof LambdaExpr || n instanceof InitializerDeclaration) {
                    for (VariableDeclarator v : n.findAll(VariableDeclarator.class)) {
                        if (v.getNameAsString().equals(name)
                                && v.getParentNode().orElse(null) instanceof VariableDeclarationExpr) {
                            return v.getType().isVarType() ? null : v.getType();
                        }
                    }
                }
            }
            if (n instanceof TypeDeclaration<?> type) {
                Optional<FieldDeclaration> f = type.getFieldByName(name);
                if (f.isPresent()) {
                    for (VariableDeclarator v : f.get().getVariables()) {
                        if (v.getNameAsString().equals(name)) {
                            return v.getType();
                        }
                    }
                }
            }
        }
        return null;
    }

    /** 型のフィールド（レコードの成分を含む）の名前と、その型の名前。 */
    static Map<String, String> fields(Node node) {
        return fields(node, false);
    }

    static Map<String, String> fields(Node node, boolean preferCreatedType) {
        Map<String, String> m = new HashMap<>();
        TypeDeclaration<?> type = (TypeDeclaration<?>) node;
        for (FieldDeclaration f : type.getFields()) {
            for (VariableDeclarator v : f.getVariables()) {
                // 初期値の new のクラスを使うのは、final か、private でクラスの中で代入しないフィールドだけ
                boolean fixed = f.isFinal() || f.isPrivate() && !assigned(type, v.getNameAsString());
                m.putIfAbsent(v.getNameAsString(), variableType(v, preferCreatedType && fixed, Map.of()));
            }
        }
        if (type instanceof RecordDeclaration r) {
            for (Parameter p : r.getParameters()) {
                m.putIfAbsent(p.getNameAsString(), typeName(p.getType()));
            }
        }
        return m;
    }

    private static String variableType(VariableDeclarator v, boolean preferCreatedType,
                                       Map<String, Set<Integer>> classTyped) {
        // holder.new Inner() の型は外側の変数の型から決めるので、ここでは決めない（var は inferVar で、型を書いた
        // 変数は書いた型にする）
        boolean innerOfObject = v.getInitializer().orElse(null) instanceof ObjectCreationExpr created
                && created.getScope().isPresent();
        if (v.getType().isVarType()) {
            String t = innerOfObject ? null : v.getInitializer().map(e -> typeOfValue(e, classTyped)).orElse(null);
            return t == null ? VAR_UNKNOWN : t;
        }
        if (preferCreatedType && !innerOfObject && v.getInitializer().orElse(null) instanceof ObjectCreationExpr o
                && o.getAnonymousClassBody().isEmpty()) {
            String created = typeName(o.getType());
            if (!created.isEmpty()) {
                return created;
            }
        }
        return typeName(v.getType());
    }

    /**
     * 値の式から分かる型。getMapper(UserMapper.class)、Spring の getBean(UserMapper.class)、(UserMapper) x、
     * new UserService()。分からなければ null。
     */
    static String typeOfValue(Expression e) {
        return typeOfValue(e, Map.of());
    }

    /** @param classTyped 引数に渡したクラスの型を返すメソッドの名前と、その引数の位置 */
    static String typeOfValue(Expression e, Map<String, Set<Integer>> classTyped) {
        if (e instanceof MethodCallExpr m
                && (m.getNameAsString().equals("getMapper") || m.getNameAsString().equals("getBean"))) {
            for (int i = m.getArguments().size() - 1; i >= 0; i--) {
                if (m.getArgument(i) instanceof ClassExpr c) {
                    return typeName(c.getType());
                }
            }
        }
        if (e instanceof MethodCallExpr m && classTyped.containsKey(m.getNameAsString())) {
            for (int i : classTyped.get(m.getNameAsString())) {
                if (i < m.getArguments().size() && m.getArgument(i) instanceof ClassExpr c) {
                    return typeName(c.getType());
                }
            }
        }
        if (e instanceof CastExpr c) {
            return typeName(c.getType());
        }
        if (e instanceof ObjectCreationExpr o && o.getAnonymousClassBody().isEmpty()) {
            return typeName(o.getType());
        }
        if (e instanceof EnclosedExpr en) {
            return typeOfValue(en.getInner(), classTyped);
        }
        return null;
    }

    /** 型の名前（単純名か、パッケージ付きの名前）。クラスやインターフェースの型でなければ空文字。 */
    static String typeName(Type type) {
        if (type instanceof ClassOrInterfaceType c) {
            return c.getNameWithScope();
        }
        return UNKNOWN;
    }
}
