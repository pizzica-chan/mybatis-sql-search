package mybatissqlsearch.javasrc;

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
import com.github.javaparser.ast.type.ClassOrInterfaceType;
import com.github.javaparser.ast.type.Type;
import com.github.javaparser.ast.type.UnknownType;
import com.github.javaparser.ast.type.WildcardType;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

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
                            if (n instanceof LambdaExpr lambda && param.getType() instanceof UnknownType) {
                                Type t = lambdaParameterType(lambda, i);
                                return new Found(t == null ? UNKNOWN : typeName(t), false);
                            }
                            return new Found(typeName(param.getType()), false);
                        }
                    }
                }
                if (n instanceof CatchClause c && c.getParameter().getNameAsString().equals(name)) {
                    return new Found(UNKNOWN, false);
                }
                if (n instanceof CallableDeclaration || n instanceof LambdaExpr || n instanceof InitializerDeclaration) {
                    String t = cache.computeIfAbsent(n, this::locals).get(name);
                    if (t != null) {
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

    private Map<String, String> locals(Node body) {
        Map<String, String> m = new HashMap<>();
        for (VariableDeclarator v : body.findAll(VariableDeclarator.class)) {
            if (v.getParentNode().orElse(null) instanceof VariableDeclarationExpr) {
                String name = v.getNameAsString();
                m.putIfAbsent(name, variableType(v, preferCreatedType && !assigned(body, name)));
            }
        }
        return m;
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
     * つないだ式、Map の型の変数の forEach((k, v) -> ...) と values()、keySet()。分からなければ null
     */
    private Type lambdaParameterType(LambdaExpr lambda, int index) {
        if (!(lambda.getParentNode().orElse(null) instanceof MethodCallExpr call)
                || !call.getArguments().contains(lambda) || call.getScope().isEmpty()) {
            return null;
        }
        Expression scope = call.getScope().get();
        if (call.getNameAsString().equals("forEach") && lambda.getParameters().size() == 2) {
            List<Type> args = typeArguments(declaredTypeNode(scope));
            return args.size() == 2 ? args.get(index) : null;
        }
        return ELEMENT_METHODS.contains(call.getNameAsString()) ? elementType(scope) : null;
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
                            return param.getType() instanceof UnknownType ? null : param.getType();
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
                m.putIfAbsent(v.getNameAsString(), variableType(v, preferCreatedType && fixed));
            }
        }
        if (type instanceof RecordDeclaration r) {
            for (Parameter p : r.getParameters()) {
                m.putIfAbsent(p.getNameAsString(), typeName(p.getType()));
            }
        }
        return m;
    }

    private static String variableType(VariableDeclarator v, boolean preferCreatedType) {
        if (v.getType().isVarType()) {
            String t = v.getInitializer().map(Declarations::typeOfValue).orElse(null);
            return t == null ? VAR_UNKNOWN : t;
        }
        if (preferCreatedType && v.getInitializer().orElse(null) instanceof ObjectCreationExpr o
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
        if (e instanceof ObjectCreationExpr o && o.getAnonymousClassBody().isEmpty()) {
            return typeName(o.getType());
        }
        if (e instanceof EnclosedExpr en) {
            return typeOfValue(en.getInner());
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
