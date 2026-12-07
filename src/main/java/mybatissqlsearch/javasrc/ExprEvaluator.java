package mybatissqlsearch.javasrc;

import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.Node;
import com.github.javaparser.ast.body.BodyDeclaration;
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration;
import com.github.javaparser.ast.body.EnumConstantDeclaration;
import com.github.javaparser.ast.body.EnumDeclaration;
import com.github.javaparser.ast.body.FieldDeclaration;
import com.github.javaparser.ast.body.MethodDeclaration;
import com.github.javaparser.ast.body.TypeDeclaration;
import com.github.javaparser.ast.body.VariableDeclarator;
import com.github.javaparser.ast.expr.ArrayCreationExpr;
import com.github.javaparser.ast.expr.ArrayInitializerExpr;
import com.github.javaparser.ast.expr.AssignExpr;
import com.github.javaparser.ast.expr.BinaryExpr;
import com.github.javaparser.ast.expr.BooleanLiteralExpr;
import com.github.javaparser.ast.expr.CastExpr;
import com.github.javaparser.ast.expr.CharLiteralExpr;
import com.github.javaparser.ast.expr.ClassExpr;
import com.github.javaparser.ast.expr.ConditionalExpr;
import com.github.javaparser.ast.expr.EnclosedExpr;
import com.github.javaparser.ast.expr.Expression;
import com.github.javaparser.ast.expr.FieldAccessExpr;
import com.github.javaparser.ast.expr.LiteralStringValueExpr;
import com.github.javaparser.ast.expr.MethodCallExpr;
import com.github.javaparser.ast.expr.NameExpr;
import com.github.javaparser.ast.expr.NullLiteralExpr;
import com.github.javaparser.ast.expr.ObjectCreationExpr;
import com.github.javaparser.ast.expr.StringLiteralExpr;
import com.github.javaparser.ast.expr.SuperExpr;
import com.github.javaparser.ast.expr.TextBlockLiteralExpr;
import com.github.javaparser.ast.expr.ThisExpr;
import com.github.javaparser.ast.nodeTypes.NodeWithSimpleName;
import com.github.javaparser.ast.expr.SwitchExpr;
import com.github.javaparser.ast.stmt.ExpressionStmt;
import com.github.javaparser.ast.stmt.ReturnStmt;
import com.github.javaparser.ast.stmt.SwitchEntry;
import com.github.javaparser.ast.stmt.YieldStmt;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Java の式を、文字列の値として評価する。アノテーションの SQL と、Provider のメソッドが組み立てる SQL に使う。
 *
 * <p>評価できるのは、文字列リテラル、テキストブロック、+ による連結、配列（MyBatis と同じく空白でつなぐ）、定数、
 * ローカル変数（+= や StringBuilder#append の積み重ねを含む）、String.format / String.join、同じクラスのメソッドの戻り値、
 * enum の定数の name() と final のフィールド（Sort.NAME.column、Sort.NAME.getColumn()）。
 * 値が分からない部分（メソッドの引数など）は ${式} の形で残す。
 */
final class ExprEvaluator {

    private static final int MAX_DEPTH = 40;
    private static final Set<String> SAME_VALUE_METHODS = Set.of("toString", "trim", "strip", "intern", "stripLeading",
            "stripTrailing");
    private static final Set<String> APPEND_METHODS = Set.of("append", "add");

    /**
     * 評価する場所。method はメソッドの中のローカル変数を探すときに使う（無ければ null）。
     * receiver は this の実際のクラス（Provider に指定したクラスなど）。親クラスのメソッドを評価しているときも、
     * this.table() や table() は Java と同じく receiver のクラスから探す（子クラスで上書きしたメソッドを使う）。
     * null なら type と同じ。
     */
    record Ctx(CompilationUnit unit, TypeDeclaration<?> type, MethodDeclaration method,
               JavaSources.TypeLocation receiver) {
        Ctx(CompilationUnit unit, TypeDeclaration<?> type, MethodDeclaration method) {
            this(unit, type, method, null);
        }

        Ctx withMethod(MethodDeclaration m) {
            return new Ctx(unit, type, m, receiver);
        }
    }

    /**
     * owner に書いたメソッド md を、呼び出し m から評価する場所。型の名前で呼ぶ static メソッドは、その型を this にする。
     * this のメソッドとして呼んだものは、呼んだ側の this のクラスを引き継ぐ
     */
    Ctx calleeCtx(MethodCallExpr m, Ctx ctx, JavaSources.TypeLocation owner, MethodDeclaration md) {
        if (!callsOwnMethod(m)) {
            return new Ctx(owner.unit(), owner.type(), md);
        }
        JavaSources.TypeLocation self = ctx.receiver();
        if (self == null && ctx.type() != null) {
            self = sources.locate(ctx.unit(), ctx.type()).orElse(null);
        }
        return new Ctx(owner.unit(), owner.type(), md, self);
    }

    private final JavaSources sources;
    private final Map<String, String> overrides = new HashMap<>();
    private final Set<Node> visiting = Collections.newSetFromMap(new IdentityHashMap<>());
    private int depth;
    private boolean guessed;
    /** 条件演算子か switch 式で、ほかの値を捨てて 1 つの値を使ったか */
    private boolean branched;

    ExprEvaluator(JavaSources sources) {
        this.sources = sources;
    }

    /** 前回呼んでから、値の分からない部分があったかを返し、記録を消す。 */
    boolean takeGuessed() {
        boolean g = guessed;
        guessed = false;
        return g;
    }

    /** 前回呼んでから、条件演算子か switch 式でほかの値を捨てたかを返し、記録を消す。 */
    boolean takeBranched() {
        boolean b = branched;
        branched = false;
        return b;
    }

    String eval(Expression e, Ctx ctx) {
        if (depth >= MAX_DEPTH) {
            return unknown(e);
        }
        depth++;
        try {
            return evalInner(e, ctx);
        } finally {
            depth--;
        }
    }

    private String evalInner(Expression e, Ctx ctx) {
        if (e instanceof StringLiteralExpr s) {
            return s.asString();
        }
        if (e instanceof TextBlockLiteralExpr t) {
            return t.asString();
        }
        if (e instanceof CharLiteralExpr c) {
            return String.valueOf(c.asChar());
        }
        if (e instanceof LiteralStringValueExpr l) {
            return l.getValue();
        }
        if (e instanceof BooleanLiteralExpr b) {
            return String.valueOf(b.getValue());
        }
        if (e instanceof NullLiteralExpr) {
            return "null";
        }
        if (e instanceof EnclosedExpr en) {
            return eval(en.getInner(), ctx);
        }
        if (e instanceof CastExpr c) {
            return eval(c.getExpression(), ctx);
        }
        if (e instanceof BinaryExpr b && b.getOperator() == BinaryExpr.Operator.PLUS) {
            return eval(b.getLeft(), ctx) + eval(b.getRight(), ctx);
        }
        if (e instanceof ConditionalExpr c) {
            // 実行時の条件は分からないので、条件が成り立つ側を使う
            guessed = true;
            branched = true;
            return eval(c.getThenExpr(), ctx);
        }
        if (e instanceof SwitchExpr s) {
            // どの case になるかは分からないので、条件演算子と同じく最初の case の値を使う
            Expression first = firstSwitchValue(s);
            if (first == null) {
                return unknown(e);
            }
            guessed = true;
            branched = true;
            return eval(first, ctx);
        }
        if (e instanceof ArrayInitializerExpr a) {
            return joinAll(a.getValues(), ctx);
        }
        if (e instanceof ArrayCreationExpr ac && ac.getInitializer().isPresent()) {
            return joinAll(ac.getInitializer().get().getValues(), ctx);
        }
        if (e instanceof NameExpr n) {
            return evalName(n.getNameAsString(), e, ctx);
        }
        if (e instanceof FieldAccessExpr f) {
            return evalFieldAccess(f, ctx);
        }
        if (e instanceof MethodCallExpr m) {
            return evalCall(m, ctx);
        }
        if (e instanceof ObjectCreationExpr o) {
            return evalCreation(o, ctx);
        }
        return unknown(e);
    }

    /** switch 式の最初の case の値（case 1 -> "a" の "a" か、ブロックの yield の値）。無ければ null */
    private static Expression firstSwitchValue(SwitchExpr s) {
        for (SwitchEntry entry : s.getEntries()) {
            if (entry.getType() == SwitchEntry.Type.EXPRESSION && !entry.getStatements().isEmpty()
                    && entry.getStatement(0) instanceof ExpressionStmt es) {
                return es.getExpression();
            }
            Optional<YieldStmt> yield = entry.getStatements().stream()
                    .flatMap(st -> st.findAll(YieldStmt.class).stream()).findFirst();
            if (yield.isPresent()) {
                return yield.get().getExpression();
            }
        }
        return null;
    }

    /** MyBatis はアノテーションの配列を空白 1 つでつなぐ。 */
    private String joinAll(List<Expression> values, Ctx ctx) {
        List<String> parts = new ArrayList<>();
        for (Expression v : values) {
            parts.add(eval(v, ctx));
        }
        return String.join(" ", parts);
    }

    private String evalName(String name, Expression e, Ctx ctx) {
        if (overrides.containsKey(name)) {
            return overrides.get(name);
        }
        if (ctx.method() != null) {
            Optional<VariableDeclarator> local = findLocal(name, ctx.method());
            if (local.isPresent()) {
                return localValue(local.get(), ctx);
            }
            boolean isParameter = ctx.method().getParameters().stream()
                    .anyMatch(p -> p.getNameAsString().equals(name));
            if (isParameter) {
                return unknown(e);
            }
        }
        Optional<String> field = fieldValue(name, ctx.type(), ctx.unit());
        if (field.isPresent()) {
            return field.get();
        }
        Optional<String> imported = staticImportValue(name, ctx.unit());
        return imported.orElseGet(() -> unknown(e));
    }

    private String evalFieldAccess(FieldAccessExpr f, Ctx ctx) {
        String scope = f.getScope().toString();
        if (f.getScope() instanceof ThisExpr) {
            return fieldValue(f.getNameAsString(), ctx.type(), ctx.unit()).orElseGet(() -> unknown(f));
        }
        Optional<JavaSources.TypeLocation> type = resolveType(scope, ctx);
        if (type.isPresent()) {
            Optional<String> v = fieldValue(f.getNameAsString(), type.get().type(), type.get().unit());
            if (v.isPresent()) {
                return v.get();
            }
        }
        return enumMemberValue(f.getScope(), f.getNameAsString(), false, ctx).orElseGet(() -> unknown(f));
    }

    /**
     * Sort.NAME.column、Sort.NAME.getColumn()、Sort.NAME.name() のような、enum の定数のフィールドとメソッドの値。
     * scope が enum の定数でないときと、値を書いた式が見つからないときは空
     */
    private Optional<String> enumMemberValue(Expression scope, String member, boolean method, Ctx ctx) {
        if (scope instanceof NameExpr n && ctx.method() != null) {
            // Sort sort = Sort.NAME; sort.column のような、enum の定数を入れたローカル変数（var も同じ）。
            // 値を 1 つに決めるので、あとで別の値を入れる変数は読まない
            Optional<VariableDeclarator> local = findLocal(n.getNameAsString(), ctx.method());
            if (local.isEmpty() || local.get().getInitializer().isEmpty()
                    || !ctx.method().findAll(Node.class, x -> isMutationOf(x, n.getNameAsString())).isEmpty()
                    || !visiting.add(local.get())) {
                return Optional.empty();
            }
            try {
                return enumMemberValue(local.get().getInitializer().get(), member, method, ctx);
            } finally {
                visiting.remove(local.get());
            }
        }
        if (!(scope instanceof FieldAccessExpr f)) {
            return Optional.empty();
        }
        Optional<JavaSources.TypeLocation> type = resolveType(f.getScope().toString(), ctx);
        if (type.isEmpty() || !(type.get().type() instanceof EnumDeclaration en)) {
            return Optional.empty();
        }
        Optional<EnumConstantDeclaration> c = en.getEntries().stream()
                .filter(x -> x.getNameAsString().equals(f.getNameAsString())).findFirst();
        if (c.isEmpty()) {
            return Optional.empty();
        }
        if (method && member.equals("name")) {
            return Optional.of(c.get().getNameAsString());
        }
        String field = method ? EnumFields.getterField(en, List.of(c.get()), member) : member;
        if (field == null) {
            return Optional.empty();
        }
        Expression e = EnumFields.value(en, c.get(), field).expr();
        if (e == null || !visiting.add(e)) {
            return Optional.empty();
        }
        try {
            return Optional.of(eval(e, new Ctx(type.get().unit(), en, null)));
        } finally {
            visiting.remove(e);
        }
    }

    private String evalCall(MethodCallExpr m, Ctx ctx) {
        String name = m.getNameAsString();
        Optional<Expression> scope = m.getScope();
        List<Expression> args = m.getArguments();

        // new SQL().SELECT(...).FROM(...).toString() のような SQL ビルダー
        if (SqlBuilderRenderer.METHODS.contains(name) || name.equals("toString")) {
            Expression root = rootOf(m);
            if (root instanceof ObjectCreationExpr) {
                Optional<String> built = SqlBuilderRenderer.render(m, this, ctx);
                if (built.isPresent()) {
                    return built.get();
                }
            }
        }
        // UserMapper.class.getName() は、mapper の namespace を組み立てるのによく使う
        if (scope.isPresent() && scope.get() instanceof ClassExpr ce && args.isEmpty() && CLASS_NAMES.contains(name)) {
            Optional<JavaSources.TypeLocation> type = resolveType(ce.getType().asString(), ctx);
            if (type.isPresent()) {
                return className(type.get(), name);
            }
            return unknown(m);
        }
        if (scope.isPresent()) {
            Expression root = rootOf(m);
            if (root instanceof NameExpr rootName && ctx.method() != null
                    && (APPEND_METHODS.contains(name) || name.equals("insert") || SAME_VALUE_METHODS.contains(name))) {
                Optional<VariableDeclarator> local = findLocal(rootName.getNameAsString(), ctx.method());
                if (local.isPresent()) {
                    return localValue(local.get(), ctx);
                }
            }
            String s = scope.get().toString();
            if (s.equals("String") || s.equals("java.lang.String")) {
                switch (name) {
                    case "format":
                        if (!args.isEmpty()) {
                            return format(eval(args.get(0), ctx), args.subList(1, args.size()), ctx);
                        }
                        break;
                    case "join":
                        if (args.size() == 2) {
                            Optional<List<String>> literal = literalList(args.get(1), ctx);
                            if (literal.isPresent()) {
                                return String.join(eval(args.get(0), ctx), literal.get());
                            }
                        }
                        if (args.size() == 2 && args.get(1) instanceof NameExpr listName && ctx.method() != null) {
                            Optional<VariableDeclarator> list = findLocal(listName.getNameAsString(), ctx.method());
                            if (list.isPresent()) {
                                return String.join(eval(args.get(0), ctx), localList(list.get(), ctx));
                            }
                        }
                        if (args.size() >= 2 && !(args.size() == 2 && looksLikeCollection(args.get(1)))) {
                            List<String> parts = new ArrayList<>();
                            for (Expression a : args.subList(1, args.size())) {
                                parts.add(eval(a, ctx));
                            }
                            return String.join(eval(args.get(0), ctx), parts);
                        }
                        break;
                    case "valueOf":
                        if (args.size() == 1) {
                            return eval(args.get(0), ctx);
                        }
                        break;
                    default:
                        break;
                }
                return unknown(m);
            }
            if (SAME_VALUE_METHODS.contains(name) && args.isEmpty()) {
                return eval(scope.get(), ctx);
            }
            if (name.equals("toUpperCase") && args.size() <= 1) {
                return eval(scope.get(), ctx).toUpperCase(Locale.ROOT);
            }
            if (name.equals("toLowerCase") && args.size() <= 1) {
                return eval(scope.get(), ctx).toLowerCase(Locale.ROOT);
            }
            if (name.equals("concat") && args.size() == 1) {
                return eval(scope.get(), ctx) + eval(args.get(0), ctx);
            }
            if (name.equals("formatted")) {
                return format(eval(scope.get(), ctx), args, ctx);
            }
            // new StringBuilder().append("a").append("b") のように、変数に入れずにつなげた append
            if (name.equals("append") && args.size() == 1) {
                return eval(scope.get(), ctx) + eval(args.get(0), ctx);
            }
            if (args.isEmpty()) {
                Optional<String> v = enumMemberValue(scope.get(), name, true, ctx);
                if (v.isPresent()) {
                    return v.get();
                }
            }
        }
        // SQL の一部を組み立てる補助のメソッド。同じクラスと外側のクラス、親クラス、static import したメソッドと、
        // SqlUtils.where(...) のように型の名前で呼ぶ、ほかのクラスの static メソッドを読む
        List<JavaSources.TypeLocation> owners = methodOwners(m, ctx);
        for (JavaSources.TypeLocation owner : owners) {
            for (MethodDeclaration md : owner.type().getMethodsByName(name)) {
                boolean byTypeName = scope.isPresent() && !(scope.get() instanceof ThisExpr)
                        && !(scope.get() instanceof SuperExpr);
                if (md.getParameters().size() != args.size() || md.getBody().isEmpty() || byTypeName && !md.isStatic()) {
                    continue;
                }
                // build("users") のように渡した値を、呼ばれたメソッドの引数の値にする
                Map<String, String> bound = new HashMap<>();
                for (int i = 0; i < args.size(); i++) {
                    bound.put(md.getParameter(i).getNameAsString(), eval(args.get(i), ctx));
                }
                Map<String, String> saved = new HashMap<>(overrides);
                overrides.clear();
                overrides.putAll(bound);
                try {
                    return evalMethod(md, calleeCtx(m, ctx, owner, md));
                } finally {
                    overrides.clear();
                    overrides.putAll(saved);
                }
            }
        }
        return unknown(m);
    }

    private static final Set<String> CLASS_NAMES = Set.of("getName", "getCanonicalName", "getTypeName", "getSimpleName");

    /**
     * Class の名前のメソッドの値。getName と getTypeName はクラスの中のクラスを $ でつなぎ（com.example.Outer$Inner）、
     * getCanonicalName は . でつなぐ
     */
    private static String className(JavaSources.TypeLocation loc, String method) {
        if (method.equals("getSimpleName")) {
            return loc.type().getNameAsString();
        }
        List<String> names = new ArrayList<>();
        Node n = loc.type();
        while (n != null) {
            if (n instanceof TypeDeclaration<?> td) {
                names.add(0, td.getNameAsString());
            }
            n = n.getParentNode().orElse(null);
        }
        String pkg = loc.unit().getPackageDeclaration().map(p -> p.getNameAsString() + ".").orElse("");
        return pkg + String.join(method.equals("getCanonicalName") ? "." : "$", names);
    }

    /** bound が null でなければ、その値を引数の値にして評価する */
    String evalBound(Expression e, Ctx ctx, Map<String, String> bound) {
        if (bound == null) {
            return eval(e, ctx);
        }
        Map<String, String> saved = new HashMap<>(overrides);
        overrides.clear();
        overrides.putAll(bound);
        try {
            return eval(e, ctx);
        } finally {
            overrides.clear();
            overrides.putAll(saved);
        }
    }

    /** this.f() や f() のように、自分のメソッドとして呼んでいれば true（型の名前で呼ぶものは static だけを読む） */
    boolean callsOwnMethod(MethodCallExpr m) {
        return m.getScope().isEmpty() || m.getScope().get() instanceof ThisExpr || m.getScope().get() instanceof SuperExpr;
    }

    /** 呼び出したメソッドを探す型を、探す順に並べる */
    List<JavaSources.TypeLocation> methodOwners(MethodCallExpr m, Ctx ctx) {
        List<JavaSources.TypeLocation> out = new ArrayList<>();
        Optional<Expression> scope = m.getScope();
        if (scope.isPresent() && !(scope.get() instanceof ThisExpr) && !(scope.get() instanceof SuperExpr)) {
            // 型の名前（SqlUtils、com.example.SqlUtils、Outer.Inner）で呼ぶ static メソッドだけを読む。変数は除く。
            // 変数でない名前は小文字で始まってもクラスの名前（JeecgBoot の oConvertUtils）かもしれない
            String text = scope.get().toString();
            boolean typeName = scope.get() instanceof NameExpr n ? !isVariable(n.getNameAsString(), ctx)
                    : scope.get() instanceof FieldAccessExpr && Character.isUpperCase(text.charAt(text.lastIndexOf('.') + 1));
            if (typeName) {
                resolveType(text, ctx).ifPresent(t -> addWithParents(t, out));
            }
            return out;
        }
        if (scope.isPresent() && scope.get() instanceof SuperExpr) {
            // super.f() は、メソッドを書いたクラスの親クラスから探す
            if (ctx.type() instanceof ClassOrInterfaceDeclaration c && !c.getExtendedTypes().isEmpty()) {
                resolveType(c.getExtendedTypes(0).getNameWithScope(), ctx).ifPresent(t -> addWithParents(t, out));
            }
            return out;
        }
        // this のクラス（子クラスで上書きしたメソッド）から探し、次にメソッドを書いたクラスと外側のクラスを探す
        if (ctx.receiver() != null) {
            addWithParents(ctx.receiver(), out);
        }
        if (ctx.type() != null) {
            TypeDeclaration<?> t = ctx.type();
            while (t != null) {
                Optional<JavaSources.TypeLocation> loc = sources.locate(ctx.unit(), t);
                if (loc.isPresent()) {
                    addWithParents(loc.get(), out);
                } else {
                    out.add(new JavaSources.TypeLocation(null, ctx.unit(), t));
                }
                t = t.getParentNode().filter(TypeDeclaration.class::isInstance)
                        .map(n -> (TypeDeclaration<?>) n).orElse(null);
            }
        }
        if (scope.isEmpty() && ctx.unit() != null) {
            for (String typeName : Imports.of(ctx.unit()).staticTypes(m.getNameAsString())) {
                resolveType(typeName, new Ctx(ctx.unit(), null, null)).ifPresent(t -> addWithParents(t, out));
            }
        }
        return out;
    }

    private boolean isVariable(String name, Ctx ctx) {
        if (overrides.containsKey(name)) {
            return true;
        }
        if (ctx.method() != null && (findLocal(name, ctx.method()).isPresent() || ctx.method().getParameters().stream()
                .anyMatch(p -> p.getNameAsString().equals(name)))) {
            return true;
        }
        for (TypeDeclaration<?> t = ctx.type(); t != null; t = t.getParentNode().filter(TypeDeclaration.class::isInstance)
                .map(n -> (TypeDeclaration<?>) n).orElse(null)) {
            if (t.getFieldByName(name).isPresent()) {
                return true;
            }
        }
        return false;
    }

    /** 型と、その親クラス（extends）をたどって足す */
    private void addWithParents(JavaSources.TypeLocation start, List<JavaSources.TypeLocation> out) {
        JavaSources.TypeLocation t = start;
        for (int i = 0; t != null && i < 10; i++) {
            final TypeDeclaration<?> type = t.type();
            if (out.stream().anyMatch(o -> o.type() == type)) {
                return;
            }
            out.add(t);
            JavaSources.TypeLocation next = null;
            if (type instanceof ClassOrInterfaceDeclaration c && !c.getExtendedTypes().isEmpty()) {
                next = resolveType(c.getExtendedTypes(0).getNameWithScope(), new Ctx(t.unit(), type, null))
                        .orElse(null);
            }
            t = next;
        }
    }

    private static boolean looksLikeCollection(Expression e) {
        return !(e instanceof StringLiteralExpr || e instanceof TextBlockLiteralExpr || e instanceof BinaryExpr);
    }

    private String format(String pattern, List<Expression> args, Ctx ctx) {
        StringBuilder sb = new StringBuilder();
        int argIndex = 0;
        for (int i = 0; i < pattern.length(); i++) {
            char c = pattern.charAt(i);
            if (c == '%' && i + 1 < pattern.length()) {
                char next = pattern.charAt(i + 1);
                if (next == '%') {
                    sb.append('%');
                    i++;
                    continue;
                }
                if (next == 'n') {
                    sb.append('\n');
                    i++;
                    continue;
                }
                if ("sdS".indexOf(next) >= 0 && argIndex < args.size()) {
                    sb.append(eval(args.get(argIndex++), ctx));
                    i++;
                    continue;
                }
            }
            sb.append(c);
        }
        return sb.toString();
    }

    private String evalCreation(ObjectCreationExpr o, Ctx ctx) {
        String type = o.getType().getNameAsString();
        if (o.getAnonymousClassBody().isPresent()) {
            Optional<String> built = SqlBuilderRenderer.render(o, this, ctx);
            if (built.isPresent()) {
                return built.get();
            }
        }
        if (type.equals("StringBuilder") || type.equals("StringBuffer") || type.equals("String")) {
            if (o.getArguments().size() == 1) {
                Expression a = o.getArguments().get(0);
                // new StringBuilder(256) は容量の指定
                if (a instanceof LiteralStringValueExpr && !(a instanceof StringLiteralExpr
                        || a instanceof TextBlockLiteralExpr || a instanceof CharLiteralExpr)) {
                    return "";
                }
                return eval(a, ctx);
            }
            return "";
        }
        if (type.equals("SQL")) {
            return "";
        }
        return unknown(o);
    }

    /** メソッドが返す文字列。SQL ビルダーを使っていればその SQL、無ければ最後の return の値。 */
    String evalMethod(MethodDeclaration md, Ctx ctx) {
        if (!visiting.add(md)) {
            guessed = true;
            return "${" + md.getNameAsString() + "()}";
        }
        try {
            if (md.getBody().isEmpty()) {
                return "";
            }
            Optional<String> built = SqlBuilderRenderer.render(md.getBody().get(), this, ctx);
            if (built.isPresent()) {
                return built.get();
            }
            List<ReturnStmt> returns = md.getBody().get().findAll(ReturnStmt.class,
                    r -> r.findAncestor(MethodDeclaration.class).orElse(null) == md
                            && r.getExpression().isPresent());
            if (returns.isEmpty()) {
                return "";
            }
            if (returns.size() > 1) {
                guessed = true;
            }
            return eval(returns.get(returns.size() - 1).getExpression().get(), ctx);
        } finally {
            visiting.remove(md);
        }
    }

    /**
     * new StringJoiner(区切り, 前, 後) で作った変数の値。そのあとの add の値を、書いた順に区切りでつなげる。
     * StringJoiner でなければ空。
     */
    private Optional<String> joinerValue(VariableDeclarator v, Ctx ctx) {
        if (v.getInitializer().isEmpty() || !(v.getInitializer().get() instanceof ObjectCreationExpr o)
                || !o.getType().getNameAsString().equals("StringJoiner") || o.getArguments().isEmpty()) {
            return Optional.empty();
        }
        String delimiter = eval(o.getArgument(0), ctx);
        String prefix = o.getArguments().size() == 3 ? eval(o.getArgument(1), ctx) : "";
        String suffix = o.getArguments().size() == 3 ? eval(o.getArgument(2), ctx) : "";
        String name = v.getNameAsString();
        long declared = position(v);
        List<MethodCallExpr> adds = new ArrayList<>(ctx.method().findAll(MethodCallExpr.class,
                m -> m.getNameAsString().equals("add") && m.getArguments().size() == 1 && m.getScope().isPresent()
                        && m.getScope().get() instanceof NameExpr n && n.getNameAsString().equals(name)
                        && position(m) > declared));
        adds.sort(Comparator.comparingLong(ExprEvaluator::position));
        List<String> parts = new ArrayList<>();
        for (MethodCallExpr add : adds) {
            parts.add(eval(add.getArgument(0), ctx));
        }
        return Optional.of(prefix + String.join(delimiter, parts) + suffix);
    }

    /**
     * ローカル変数の値。初期値に、そのあとの += と append を書いた順に足していく。
     * if の中の += も足すので、すべての条件が成り立ったときの値になる。
     */
    private String localValue(VariableDeclarator v, Ctx ctx) {
        if (!visiting.add(v)) {
            guessed = true;
            return "${" + v.getNameAsString() + "}";
        }
        String name = v.getNameAsString();
        String previous = overrides.get(name);
        try {
            Optional<String> joined = joinerValue(v, ctx);
            if (joined.isPresent()) {
                return joined.get();
            }
            String value = v.getInitializer().map(init -> eval(init, ctx)).orElse("");
            long declared = position(v);
            List<Node> mutations = new ArrayList<>();
            for (Node n : ctx.method().findAll(Node.class, n -> isMutationOf(n, name))) {
                if (position(n) > declared) {
                    mutations.add(n);
                }
            }
            mutations.sort(Comparator.comparingLong(ExprEvaluator::position));
            for (Node n : mutations) {
                overrides.put(name, value);
                try {
                    if (n instanceof AssignExpr a) {
                        String rhs = eval(a.getValue(), ctx);
                        value = a.getOperator() == AssignExpr.Operator.PLUS ? value + rhs : rhs;
                    } else if (n instanceof MethodCallExpr m) {
                        if (m.getNameAsString().equals("insert") && m.getArguments().size() == 2) {
                            value = eval(m.getArguments().get(1), ctx) + value;
                        } else if (!m.getArguments().isEmpty()) {
                            // append(文字列, 開始, 終了) の文字列は先頭、list.add(位置, 値) の値は末尾の引数
                            int at = m.getNameAsString().equals("append") ? 0 : m.getArguments().size() - 1;
                            String piece = eval(m.getArguments().get(at), ctx);
                            value = m.getNameAsString().equals("add") && !value.isEmpty() ? value + " " + piece
                                    : value + piece;
                        }
                    }
                } finally {
                    overrides.remove(name);
                }
            }
            return value;
        } finally {
            if (previous != null) {
                overrides.put(name, previous);
            }
            visiting.remove(v);
        }
    }

    /** List に add した値を、書いた順に集める（String.join(" AND ", conditions) のような組み立てに使う）。 */
    private List<String> localList(VariableDeclarator v, Ctx ctx) {
        List<String> items = new ArrayList<>();
        if (!visiting.add(v)) {
            guessed = true;
            return items;
        }
        try {
            v.getInitializer().flatMap(init -> literalList(init, ctx)).ifPresent(items::addAll);
            long declared = position(v);
            List<MethodCallExpr> adds = new ArrayList<>(ctx.method().findAll(MethodCallExpr.class,
                    m -> m.getNameAsString().equals("add") && isMutationOf(m, v.getNameAsString())
                            && position(m) > declared && !m.getArguments().isEmpty()));
            adds.sort(Comparator.comparingLong(ExprEvaluator::position));
            for (MethodCallExpr m : adds) {
                items.add(eval(m.getArguments().get(m.getArguments().size() - 1), ctx));
            }
            return items;
        } finally {
            visiting.remove(v);
        }
    }

    /**
     * 要素を並べて書いたコレクションや配列の値。List.of("a", "b")、Arrays.asList(...)、Set.of(...)、
     * {"a", "b"}、new String[] {...}、new ArrayList<>(List.of(...)) を読む。
     */
    private Optional<List<String>> literalList(Expression e, Ctx ctx) {
        List<Expression> values = null;
        if (e instanceof ArrayInitializerExpr a) {
            values = a.getValues();
        } else if (e instanceof ArrayCreationExpr ac && ac.getInitializer().isPresent()) {
            values = ac.getInitializer().get().getValues();
        } else if (e instanceof MethodCallExpr m && m.getScope().isPresent()) {
            String scope = m.getScope().get().toString().replaceFirst("^java\\.util\\.", "");
            boolean factory = (m.getNameAsString().equals("of") && Set.of("List", "Set", "Stream").contains(scope))
                    || (m.getNameAsString().equals("asList") && scope.equals("Arrays"));
            if (factory) {
                values = m.getArguments();
            }
        } else if (e instanceof ObjectCreationExpr o && o.getArguments().size() == 1
                && o.getAnonymousClassBody().isEmpty()) {
            return literalList(o.getArguments().get(0), ctx);
        }
        if (values == null) {
            return Optional.empty();
        }
        List<String> items = new ArrayList<>();
        for (Expression v : values) {
            items.add(eval(v, ctx));
        }
        return Optional.of(items);
    }

    private static boolean isMutationOf(Node n, String name) {
        if (n instanceof AssignExpr a) {
            return a.getTarget() instanceof NameExpr t && t.getNameAsString().equals(name)
                    && (a.getOperator() == AssignExpr.Operator.PLUS || a.getOperator() == AssignExpr.Operator.ASSIGN);
        }
        if (n instanceof MethodCallExpr m) {
            String method = m.getNameAsString();
            if (!(APPEND_METHODS.contains(method) || method.equals("insert"))) {
                return false;
            }
            Expression root = rootOf(m);
            return root instanceof NameExpr r && r.getNameAsString().equals(name) && m.getScope().isPresent();
        }
        return false;
    }

    /** a.b().c() の a。 */
    private static Expression rootOf(MethodCallExpr m) {
        Expression e = m;
        while (e instanceof MethodCallExpr mc && mc.getScope().isPresent()) {
            e = mc.getScope().get();
        }
        while (e instanceof EnclosedExpr en) {
            e = en.getInner();
        }
        return e;
    }

    private static long position(Node n) {
        Node target = n instanceof MethodCallExpr m ? m.getName() : n;
        return target.getBegin().map(p -> p.line * 100000L + p.column).orElse(0L);
    }

    private static Optional<VariableDeclarator> findLocal(String name, MethodDeclaration method) {
        return method.findAll(VariableDeclarator.class, v -> v.getNameAsString().equals(name)
                && v.findAncestor(FieldDeclaration.class).isEmpty()).stream().findFirst();
    }

    /** 型（と、その外側の型、親の型）の定数の値。 */
    private Optional<String> fieldValue(String name, TypeDeclaration<?> type, CompilationUnit unit) {
        TypeDeclaration<?> t = type;
        while (t != null) {
            Optional<String> v = ownFieldValue(name, t, unit);
            if (v.isPresent()) {
                return v;
            }
            if (t instanceof ClassOrInterfaceDeclaration c) {
                for (var parent : concat(c.getExtendedTypes(), c.getImplementedTypes())) {
                    Optional<JavaSources.TypeLocation> p = resolveType(parent.getNameWithScope(),
                            new Ctx(unit, t, null));
                    if (p.isPresent() && p.get().type() != t) {
                        Optional<String> pv = ownFieldValueGuarded(name, p.get());
                        if (pv.isPresent()) {
                            return pv;
                        }
                    }
                }
            }
            t = t.getParentNode().filter(TypeDeclaration.class::isInstance)
                    .map(n -> (TypeDeclaration<?>) n).orElse(null);
        }
        return Optional.empty();
    }

    private Optional<String> ownFieldValueGuarded(String name, JavaSources.TypeLocation loc) {
        if (!visiting.add(loc.type())) {
            return Optional.empty();
        }
        try {
            return fieldValue(name, loc.type(), loc.unit());
        } finally {
            visiting.remove(loc.type());
        }
    }

    private Optional<String> ownFieldValue(String name, TypeDeclaration<?> type, CompilationUnit unit) {
        for (BodyDeclaration<?> member : type.getMembers()) {
            if (member instanceof FieldDeclaration fd) {
                for (VariableDeclarator v : fd.getVariables()) {
                    if (v.getNameAsString().equals(name) && v.getInitializer().isPresent()) {
                        if (!visiting.add(v)) {
                            return Optional.empty();
                        }
                        try {
                            return Optional.of(eval(v.getInitializer().get(), new Ctx(unit, type, null)));
                        } finally {
                            visiting.remove(v);
                        }
                    }
                }
            }
        }
        return Optional.empty();
    }

    private Optional<String> staticImportValue(String name, CompilationUnit unit) {
        for (String typeName : Imports.of(unit).staticTypes(name)) {
            Optional<JavaSources.TypeLocation> t = resolveType(typeName, new Ctx(unit, null, null));
            if (t.isPresent()) {
                Optional<String> v = ownFieldValueGuarded(name, t.get());
                if (v.isPresent()) {
                    return v;
                }
            }
        }
        return Optional.empty();
    }

    /**
     * 型の名前（単純名、完全な名前、Outer.Inner の形）から型を探す。
     * まず同じファイルの中を探し、無ければフォルダの中の、ファイル名が一致する Java のソースを探す。
     */
    Optional<JavaSources.TypeLocation> resolveType(String dottedName, Ctx ctx) {
        String[] parts = dottedName.split("\\.");
        String last = parts[parts.length - 1];
        if (ctx.unit() != null) {
            for (TypeDeclaration<?> t : ctx.unit().findAll(TypeDeclaration.class)) {
                if (t.getNameAsString().equals(last)) {
                    return sources.locate(ctx.unit(), t);
                }
            }
        }
        String pkg = ctx.unit() == null ? "" : ctx.unit().getPackageDeclaration()
                .map(p -> p.getNameAsString()).orElse("");
        if (parts.length >= 2) {
            String candidatePackage = String.join(".", java.util.Arrays.copyOf(parts, parts.length - 1));
            Optional<JavaSources.TypeLocation> direct = sources.findType(last, candidatePackage);
            if (direct.isPresent()) {
                return direct;
            }
            // Outer.Inner: 外側の型のファイルの中を探す
            for (int i = parts.length - 2; i >= 0; i--) {
                Optional<JavaSources.TypeLocation> outer = sources.findType(parts[i], pkg);
                if (outer.isPresent()) {
                    for (TypeDeclaration<?> t : outer.get().unit().findAll(TypeDeclaration.class)) {
                        if (t.getNameAsString().equals(last)) {
                            return sources.locate(outer.get().unit(), t);
                        }
                    }
                }
            }
            return Optional.empty();
        }
        // 名指しの import、同じパッケージ、* の import の順に、その単純名のファイルがあるパッケージを優先する
        Imports imports = ctx.unit() == null ? Imports.NONE : Imports.of(ctx.unit());
        String resolved = imports.resolve(last, n -> sources.hasTypeFile(packageOf(n), last));
        String single = imports.single(last);
        String preferPackage = resolved != null ? packageOf(resolved) : single != null ? packageOf(single) : pkg;
        Optional<JavaSources.TypeLocation> found = sources.findType(last, preferPackage);
        return found.isPresent() ? found : inheritedMemberType(last, ctx);
    }

    /** 親クラスの入れ子のクラスを探している途中か。親クラスの名前を解決する処理から、もう一度探し始めないようにする */
    private boolean findingInherited;

    /**
     * 親クラスやインターフェースで宣言した入れ子のクラスを、子クラスや入れ子のクラスから名前だけで書いたもの
     * （BaseDao を継承したクラスの Cols.NAME の Cols）。Java と同じく、書いたクラスと外側のクラスの親を順に探す
     */
    private Optional<JavaSources.TypeLocation> inheritedMemberType(String name, Ctx ctx) {
        if (findingInherited || ctx.unit() == null || ctx.type() == null) {
            return Optional.empty();
        }
        findingInherited = true;
        try {
            for (Node n = ctx.type(); n != null; n = n.getParentNode().orElse(null)) {
                if (!(n instanceof ClassOrInterfaceDeclaration c)) {
                    continue;
                }
                Deque<JavaSources.TypeLocation> up = new ArrayDeque<>();
                List<TypeDeclaration<?>> seen = new ArrayList<>();
                addSupers(new JavaSources.TypeLocation(null, ctx.unit(), c), up);
                for (int i = 0; !up.isEmpty() && i < 50; i++) {
                    JavaSources.TypeLocation s = up.poll();
                    if (seen.stream().anyMatch(t -> t == s.type())) {
                        continue;
                    }
                    seen.add(s.type());
                    for (var member : s.type().getMembers()) {
                        if (member instanceof TypeDeclaration<?> t && t.getNameAsString().equals(name)) {
                            return sources.locate(s.unit(), t);
                        }
                    }
                    addSupers(s, up);
                }
            }
            return Optional.empty();
        } finally {
            findingInherited = false;
        }
    }

    /** クラスが extends と implements に書いた型を、見つかったものだけ足す */
    private void addSupers(JavaSources.TypeLocation t, Deque<JavaSources.TypeLocation> out) {
        if (!(t.type() instanceof ClassOrInterfaceDeclaration c)) {
            return;
        }
        List<com.github.javaparser.ast.type.ClassOrInterfaceType> supers = new ArrayList<>(c.getExtendedTypes());
        supers.addAll(c.getImplementedTypes());
        for (var s : supers) {
            resolveType(s.getNameWithScope(), new Ctx(t.unit(), c, null)).ifPresent(out::add);
        }
    }

    private static String packageOf(String typeName) {
        int dot = typeName.lastIndexOf('.');
        return dot < 0 ? "" : typeName.substring(0, dot);
    }

    private static <T> List<T> concat(List<? extends T> a, List<? extends T> b) {
        List<T> list = new ArrayList<>(a);
        list.addAll(b);
        return list;
    }

    /** 値の分からない式は ${式} の形で残す。構文解析では、${...} を名前の位置の値として扱う。 */
    private String unknown(Node e) {
        guessed = true;
        String text = e.toString().replaceAll("\\s+", " ").replace("}", "").replace("{", "");
        if (e instanceof NodeWithSimpleName<?> named && text.length() > 60) {
            text = named.getNameAsString();
        }
        if (text.length() > 60) {
            text = text.substring(0, 60);
        }
        return "${" + text + "}";
    }
}
