package mybatissqlsearch.javasrc;

import com.github.javaparser.ast.Node;
import com.github.javaparser.ast.body.MethodDeclaration;
import com.github.javaparser.ast.body.VariableDeclarator;
import com.github.javaparser.ast.expr.Expression;
import com.github.javaparser.ast.expr.MethodCallExpr;
import com.github.javaparser.ast.expr.NameExpr;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * MyBatis の SQL ビルダー（org.apache.ibatis.jdbc.SQL と、古い SqlBuilder / SelectBuilder）の呼び出しを、
 * ソースに書いた順に集めて、MyBatis と同じ形の SQL にする。
 *
 * <p>if の中で呼んだ WHERE なども、すべて含める（mapper XML の if をすべて残すのと同じ考え方）。
 */
final class SqlBuilderRenderer {

    private static final Set<String> MAIN = Set.of("SELECT", "SELECT_DISTINCT", "INSERT_INTO", "UPDATE", "DELETE_FROM");
    static final Set<String> METHODS = Set.of(
            "SELECT", "SELECT_DISTINCT", "FROM", "JOIN", "INNER_JOIN", "LEFT_OUTER_JOIN", "RIGHT_OUTER_JOIN",
            "OUTER_JOIN", "WHERE", "OR", "AND", "GROUP_BY", "HAVING", "ORDER_BY", "LIMIT", "OFFSET",
            "FETCH_FIRST_ROWS_ONLY", "OFFSET_ROWS", "INSERT_INTO", "VALUES", "INTO_COLUMNS", "INTO_VALUES",
            "ADD_ROW", "UPDATE", "SET", "DELETE_FROM");
    private static final String AND = ") \nAND (";
    private static final String OR = ") \nOR (";

    private SqlBuilderRenderer() {
    }

    /**
     * SQL ビルダーの呼び出しと、その引数を評価する場所。bound は、補助のメソッドの引数に渡した値
     * （null なら、評価している今の値をそのまま使う）。
     */
    private record Step(MethodCallExpr call, ExprEvaluator.Ctx ctx, Map<String, String> bound) {
    }

    /** ノードの中の SQL ビルダーの呼び出しを SQL にする。SELECT などの呼び出しが無ければ空を返す。 */
    static Optional<String> render(Node scope, ExprEvaluator evaluator, ExprEvaluator.Ctx ctx) {
        List<Step> steps = steps(scope, ctx, null, evaluator, 0);
        if (steps.stream().noneMatch(s -> MAIN.contains(s.call().getNameAsString()))) {
            return Optional.empty();
        }
        Builder b = new Builder();
        for (Step step : steps) {
            List<String> args = new ArrayList<>();
            for (Expression a : step.call().getArguments()) {
                args.add(evaluator.evalBound(a, step.ctx(), step.bound()));
            }
            b.add(step.call().getNameAsString(), args);
        }
        return Optional.of(b.sql());
    }

    /**
     * SQL ビルダーの呼び出しを、書いた順に並べる。ビルダーを引数に渡したメソッド
     * （{@code addConditions(sql, p)} のような、共通の条件を足すメソッド）と、ビルダーを返すメソッド
     * （{@code SqlParts.base("users").WHERE(...)} の {@code base}）の中の呼び出しも、呼んだ位置に入れる。
     * メソッドは同じクラスと外側のクラス、親クラス、static import したもの、型の名前で呼ぶ static メソッドから探す。
     */
    private static List<Step> steps(Node scope, ExprEvaluator.Ctx ctx, Map<String, String> bound,
                                    ExprEvaluator evaluator, int depth) {
        List<MethodCallExpr> calls = new ArrayList<>(scope.findAll(MethodCallExpr.class,
                m -> METHODS.contains(m.getNameAsString())));
        // 副問い合わせを別の new SQL() で組み立てた呼び出しは、それを渡した引数を評価するときに組み立てるので、ここでは除く
        List<MethodCallExpr> all = List.copyOf(calls);
        calls.removeIf(m -> insideBuilderArgument(m, scope) || assignedToVariableUsedInArgument(m, all));
        List<Map.Entry<Long, List<Step>>> items = new ArrayList<>();
        for (MethodCallExpr m : calls) {
            items.add(Map.entry(position(m), List.of(new Step(m, ctx, bound))));
        }
        if (depth < 3) {
            for (MethodCallExpr call : scope.findAll(MethodCallExpr.class, m -> !METHODS.contains(m.getNameAsString())
                    && !m.getNameAsString().equals("toString"))) {
                if (insideBuilderArgument(call, scope) || assignedToVariableUsedInArgument(call, all)) {
                    continue;
                }
                MethodDeclaration found = null;
                ExprEvaluator.Ctx calleeCtx = null;
                for (JavaSources.TypeLocation owner : evaluator.methodOwners(call, ctx)) {
                    for (MethodDeclaration md : owner.type().getMethodsByName(call.getNameAsString())) {
                        if (md != ctx.method() && md.getBody().isPresent()
                                && md.getParameters().size() == call.getArguments().size()
                                && (passesBuilder(md, call) || isBuilderType(md.getType().asString()))
                                && (md.isStatic() || evaluator.callsOwnMethod(call))) {
                            found = md;
                            calleeCtx = evaluator.calleeCtx(call, ctx, owner, md);
                            break;
                        }
                    }
                    if (found != null) {
                        break;
                    }
                }
                if (found == null) {
                    continue;
                }
                // base("users") のように渡した値を、呼ばれたメソッドの引数の値にする
                Map<String, String> calleeBound = new HashMap<>();
                for (int i = 0; i < call.getArguments().size(); i++) {
                    calleeBound.put(found.getParameter(i).getNameAsString(),
                            evaluator.evalBound(call.getArgument(i), ctx, bound));
                }
                List<Step> inner = steps(found.getBody().get(), calleeCtx, calleeBound, evaluator, depth + 1);
                if (!inner.isEmpty()) {
                    items.add(Map.entry(position(call), inner));
                }
            }
        }
        // a().b() のようにつなげた呼び出しも、メソッド名の位置で並べれば書いた順になる
        items.sort(Map.Entry.comparingByKey());
        List<Step> steps = new ArrayList<>();
        for (Map.Entry<Long, List<Step>> item : items) {
            steps.addAll(item.getValue());
        }
        return steps;
    }

    private static long position(MethodCallExpr m) {
        return m.getName().getBegin().map(p -> p.line * 100000L + p.column).orElse(0L);
    }

    /** 呼び出しが、SQL ビルダーの変数を、型が SQL の引数に渡していれば true。 */
    private static boolean passesBuilder(MethodDeclaration md, MethodCallExpr call) {
        if (md.getParameters().size() != call.getArguments().size()) {
            return false;
        }
        for (int i = 0; i < call.getArguments().size(); i++) {
            if (call.getArgument(i) instanceof NameExpr && isBuilderType(md.getParameter(i).getType().asString())) {
                return true;
            }
        }
        return false;
    }

    private static boolean isBuilderType(String type) {
        String t = type.replaceAll("<.*", "");
        return t.equals("SQL") || t.endsWith(".SQL");
    }

    /** 別の SQL ビルダーの呼び出しの引数の中にある呼び出しなら true。 */
    private static boolean insideBuilderArgument(Node call, Node scope) {
        Node child = call;
        Optional<Node> parent = call.getParentNode();
        while (parent.isPresent() && child != scope) {
            if (parent.get() instanceof MethodCallExpr p && METHODS.contains(p.getNameAsString())
                    && isArgument(p, child)) {
                return true;
            }
            child = parent.get();
            parent = child.getParentNode();
        }
        return false;
    }

    private static boolean isArgument(MethodCallExpr call, Node node) {
        for (Expression a : call.getArguments()) {
            if (a == node) {
                return true;
            }
        }
        return false;
    }

    /**
     * {@code String sub = new SQL().SELECT(...).toString();} のように変数に入れたビルダーの呼び出しで、
     * その変数をほかのビルダーの呼び出しの引数に使っていれば true。
     */
    private static boolean assignedToVariableUsedInArgument(MethodCallExpr call, List<MethodCallExpr> all) {
        Optional<VariableDeclarator> variable = call.findAncestor(VariableDeclarator.class);
        if (variable.isEmpty() || variable.get().getInitializer().isEmpty()) {
            return false;
        }
        String name = variable.get().getNameAsString();
        for (MethodCallExpr other : all) {
            if (other == call || other.findAncestor(VariableDeclarator.class).orElse(null) == variable.get()) {
                continue;
            }
            for (Expression a : other.getArguments()) {
                if (a.findFirst(NameExpr.class, n -> n.getNameAsString().equals(name)).isPresent()) {
                    return true;
                }
            }
        }
        return false;
    }

    private static final class Builder {
        String type;
        boolean distinct;
        final List<String> select = new ArrayList<>();
        final List<String> tables = new ArrayList<>();
        final List<String> join = new ArrayList<>();
        final List<String> innerJoin = new ArrayList<>();
        final List<String> outerJoin = new ArrayList<>();
        final List<String> leftOuterJoin = new ArrayList<>();
        final List<String> rightOuterJoin = new ArrayList<>();
        final List<String> where = new ArrayList<>();
        final List<String> having = new ArrayList<>();
        final List<String> groupBy = new ArrayList<>();
        final List<String> orderBy = new ArrayList<>();
        final List<String> sets = new ArrayList<>();
        final List<String> columns = new ArrayList<>();
        final List<List<String>> values = new ArrayList<>(List.of(new ArrayList<>()));
        List<String> lastList = where;
        String limit;
        String offset;
        String fetchFirst;
        String offsetRows;

        void add(String name, List<String> args) {
            switch (name) {
                case "SELECT" -> {
                    typeIfAbsent("SELECT");
                    select.addAll(args);
                }
                case "SELECT_DISTINCT" -> {
                    typeIfAbsent("SELECT");
                    distinct = true;
                    select.addAll(args);
                }
                case "FROM" -> tables.addAll(args);
                case "JOIN" -> join.addAll(args);
                case "INNER_JOIN" -> innerJoin.addAll(args);
                case "LEFT_OUTER_JOIN" -> leftOuterJoin.addAll(args);
                case "RIGHT_OUTER_JOIN" -> rightOuterJoin.addAll(args);
                case "OUTER_JOIN" -> outerJoin.addAll(args);
                case "WHERE" -> {
                    where.addAll(args);
                    lastList = where;
                }
                case "HAVING" -> {
                    having.addAll(args);
                    lastList = having;
                }
                case "OR" -> lastList.add(OR);
                case "AND" -> lastList.add(AND);
                case "GROUP_BY" -> groupBy.addAll(args);
                case "ORDER_BY" -> orderBy.addAll(args);
                case "LIMIT" -> limit = first(args);
                case "OFFSET" -> offset = first(args);
                case "FETCH_FIRST_ROWS_ONLY" -> fetchFirst = first(args);
                case "OFFSET_ROWS" -> offsetRows = first(args);
                case "INSERT_INTO" -> {
                    typeIfAbsent("INSERT");
                    tables.addAll(args);
                }
                case "VALUES" -> {
                    if (args.size() >= 2) {
                        columns.add(args.get(0));
                        values.get(values.size() - 1).add(args.get(1));
                    }
                }
                case "INTO_COLUMNS" -> columns.addAll(args);
                case "INTO_VALUES" -> values.get(values.size() - 1).addAll(args);
                case "ADD_ROW" -> values.add(new ArrayList<>());
                case "UPDATE" -> {
                    typeIfAbsent("UPDATE");
                    tables.addAll(args);
                }
                case "SET" -> sets.addAll(args);
                case "DELETE_FROM" -> {
                    typeIfAbsent("DELETE");
                    tables.addAll(args);
                }
                default -> {
                    // ほかのメソッドは SQL に影響しない
                }
            }
        }

        private void typeIfAbsent(String t) {
            if (type == null) {
                type = t;
            }
        }

        private static String first(List<String> args) {
            return args.isEmpty() ? "" : args.get(0);
        }

        String sql() {
            StringBuilder sb = new StringBuilder();
            switch (type == null ? "SELECT" : type) {
                case "INSERT" -> {
                    clause(sb, "INSERT INTO", tables, "", "", "");
                    clause(sb, "", columns, "(", ")", ", ");
                    for (int i = 0; i < values.size(); i++) {
                        if (!values.get(i).isEmpty()) {
                            clause(sb, i > 0 ? "," : "VALUES", values.get(i), "(", ")", ", ");
                        }
                    }
                }
                case "UPDATE" -> {
                    clause(sb, "UPDATE", tables, "", "", "");
                    joins(sb);
                    clause(sb, "SET", sets, "", "", ", ");
                    clause(sb, "WHERE", where, "(", ")", " AND ");
                    limits(sb);
                }
                case "DELETE" -> {
                    clause(sb, "DELETE FROM", tables, "", "", "");
                    clause(sb, "WHERE", where, "(", ")", " AND ");
                    limits(sb);
                }
                default -> {
                    clause(sb, distinct ? "SELECT DISTINCT" : "SELECT", select, "", "", ", ");
                    clause(sb, "FROM", tables, "", "", ", ");
                    joins(sb);
                    clause(sb, "WHERE", where, "(", ")", " AND ");
                    clause(sb, "GROUP BY", groupBy, "", "", ", ");
                    clause(sb, "HAVING", having, "(", ")", " AND ");
                    clause(sb, "ORDER BY", orderBy, "", "", ", ");
                    limits(sb);
                }
            }
            return sb.toString();
        }

        private void joins(StringBuilder sb) {
            clause(sb, "JOIN", join, "", "", "\nJOIN ");
            clause(sb, "INNER JOIN", innerJoin, "", "", "\nINNER JOIN ");
            clause(sb, "OUTER JOIN", outerJoin, "", "", "\nOUTER JOIN ");
            clause(sb, "LEFT OUTER JOIN", leftOuterJoin, "", "", "\nLEFT OUTER JOIN ");
            clause(sb, "RIGHT OUTER JOIN", rightOuterJoin, "", "", "\nRIGHT OUTER JOIN ");
        }

        private void limits(StringBuilder sb) {
            if (limit != null) {
                line(sb, "LIMIT " + limit);
            }
            if (offset != null) {
                line(sb, "OFFSET " + offset);
            }
            if (offsetRows != null) {
                line(sb, "OFFSET " + offsetRows + " ROWS");
            }
            if (fetchFirst != null) {
                line(sb, "FETCH FIRST " + fetchFirst + " ROWS ONLY");
            }
        }

        private static void line(StringBuilder sb, String text) {
            if (sb.length() > 0) {
                sb.append('\n');
            }
            sb.append(text);
        }

        /** MyBatis の AbstractSQL.SQLStatement#sqlClause と同じ組み立て方。 */
        private static void clause(StringBuilder sb, String keyword, List<String> parts, String open, String close,
                                   String conjunction) {
            if (parts.isEmpty()) {
                return;
            }
            if (sb.length() > 0) {
                sb.append('\n');
            }
            sb.append(keyword).append(' ').append(open);
            String last = "________";
            for (int i = 0; i < parts.size(); i++) {
                String part = parts.get(i);
                if (i > 0 && !part.equals(AND) && !part.equals(OR) && !last.equals(AND) && !last.equals(OR)) {
                    sb.append(conjunction);
                }
                sb.append(part);
                last = part;
            }
            sb.append(close);
        }
    }
}
