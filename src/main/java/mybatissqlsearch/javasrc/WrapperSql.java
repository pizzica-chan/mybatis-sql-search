package mybatissqlsearch.javasrc;

import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.Node;
import com.github.javaparser.ast.expr.BinaryExpr;
import com.github.javaparser.ast.expr.EnclosedExpr;
import com.github.javaparser.ast.expr.Expression;
import com.github.javaparser.ast.expr.MethodCallExpr;
import com.github.javaparser.ast.expr.StringLiteralExpr;
import com.github.javaparser.ast.expr.TextBlockLiteralExpr;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * MyBatis-Plus の Wrapper に書いた SQL（inSql の副問い合わせ、apply や exists の SQL）から、from と join の後ろの
 * テーブルを取り出す。MyBatis-Plus の文は、エンティティのテーブルのほかに、これらのテーブルも使うことがある
 */
final class WrapperSql {

    /** Wrapper の、条件の値に副問い合わせの SQL を書くメソッド（inSql("id", "select ...")）。SQL は最後の引数 */
    private static final Set<String> SUBQUERY_METHODS = Set.of("inSql", "notInSql", "eqSql", "gtSql", "geSql",
            "ltSql", "leSql");
    /** Wrapper の、SQL の断片をそのまま足すメソッド */
    private static final Set<String> SQL_METHODS = Set.of("exists", "notExists", "apply", "last", "first", "having",
            "setSql");

    private WrapperSql() {
    }

    /**
     * ファイルの中の Wrapper に書いた SQL の、from と join の後ろのテーブルを tables に足す。
     * テーブルの分からない SQL があれば、最初のものの行を返す（無ければ null）。変数に入れた SQL を inSql などに渡したときと、
     * 「"select id from " + table」のようにテーブル名を足して組み立てたときは、テーブルが分からない
     */
    static Integer collect(CompilationUnit unit, Set<String> tables) {
        Integer unknown = null;
        for (MethodCallExpr call : unit.findAll(MethodCallExpr.class)) {
            String name = call.getNameAsString();
            boolean subquery = SUBQUERY_METHODS.contains(name);
            if (!subquery && !SQL_METHODS.contains(name) || call.getArguments().isEmpty()) {
                continue;
            }
            StringBuilder sql = new StringBuilder();
            boolean anyLiteral = false;
            for (Expression arg : call.getArguments()) {
                anyLiteral |= appendSql(arg, sql);
                sql.append(' ');
            }
            boolean known = sqlTables(sql.toString(), tables);
            if (subquery && !appendSql(call.getArguments().getLast().get(), new StringBuilder())) {
                // inSql("id", sql) の SQL を変数で渡した
                known = false;
            } else if (!anyLiteral && (name.equals("exists") || name.equals("notExists"))
                    && call.getScope().map(Node::toString).orElse("").contains("rapper")) {
                // wrapper.exists(sql)。Files.exists(path) のようなほかの exists は除く
                known = false;
            }
            if (!known && unknown == null) {
                unknown = call.getBegin().map(p -> p.line).orElse(0);
            }
        }
        return unknown;
    }

    /** 文字列のリテラルと、その + でつないだ式の文字列を足す。リテラルでない部分は \0 にする。リテラルがあれば true */
    private static boolean appendSql(Expression e, StringBuilder sb) {
        if (e instanceof StringLiteralExpr s) {
            sb.append(s.asString());
            return true;
        }
        if (e instanceof TextBlockLiteralExpr t) {
            sb.append(t.asString());
            return true;
        }
        if (e instanceof EnclosedExpr en) {
            return appendSql(en.getInner(), sb);
        }
        if (e instanceof BinaryExpr b && b.getOperator() == BinaryExpr.Operator.PLUS) {
            boolean left = appendSql(b.getLeft(), sb);
            boolean right = appendSql(b.getRight(), sb);
            return left || right;
        }
        sb.append('\0');
        return false;
    }

    private static final Pattern FROM_JOIN = Pattern.compile("(?<![\\p{L}\\p{N}_$])(from|join)(?![\\p{L}\\p{N}_$])",
            Pattern.CASE_INSENSITIVE);
    private static final String IDENT = "[`\"\\[]?[\\p{L}_][\\p{L}\\p{N}_$]*[`\"\\]]?";
    private static final Pattern TABLE = Pattern.compile("\\s*(" + IDENT + "(?:\\." + IDENT + ")?)");
    private static final Pattern ALIAS = Pattern.compile("\\s+(?:as\\s+)?([\\p{L}_][\\p{L}\\p{N}_$]*)",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern COMMA = Pattern.compile("\\s*,");
    private static final Pattern SUBQUERY = Pattern.compile("\\s*\\(");
    /** テーブル名の後ろに続いても、別名ではない語 */
    private static final Set<String> NOT_ALIAS = Set.of("where", "join", "left", "right", "inner", "outer", "cross",
            "full", "natural", "on", "using", "group", "order", "having", "limit", "offset", "union", "except",
            "intersect", "minus", "for", "lock", "window", "fetch", "set", "values", "select", "straight_join");

    /**
     * SQL の断片の from と join の後ろのテーブル名（from a, b の b も）を小文字で集める。from (select ...) は中の SQL で集める。
     * from や join の後ろがテーブル名でない（${table}、#{...}、組み立てた部分）ときは false
     */
    static boolean sqlTables(String sql, Set<String> tables) {
        boolean known = true;
        Matcher m = FROM_JOIN.matcher(sql);
        int pos = 0;
        while (pos < sql.length() && m.find(pos)) {
            boolean from = m.group(1).equalsIgnoreCase("from");
            int i = m.end();
            pos = i;
            while (true) {
                if (SUBQUERY.matcher(sql).region(i, sql.length()).lookingAt()) {
                    break;
                }
                Matcher t = TABLE.matcher(sql).region(i, sql.length());
                if (!t.lookingAt()) {
                    known = false;
                    break;
                }
                tables.add(t.group(1).replaceAll("[`\"\\[\\]]", "").toLowerCase(Locale.ROOT));
                i = t.end();
                pos = i;
                if (!from) {
                    break;
                }
                Matcher alias = ALIAS.matcher(sql).region(i, sql.length());
                if (alias.lookingAt() && !NOT_ALIAS.contains(alias.group(1).toLowerCase(Locale.ROOT))) {
                    i = alias.end();
                }
                Matcher comma = COMMA.matcher(sql).region(i, sql.length());
                if (!comma.lookingAt()) {
                    break;
                }
                i = comma.end();
            }
        }
        return known;
    }
}
