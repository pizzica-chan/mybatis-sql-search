package mybatissqlsearch.sql;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import mybatissqlsearch.core.TableExtractor;
import mybatissqlsearch.model.SqlAnalysis;
import mybatissqlsearch.model.SqlAnalysis.Clause;
import mybatissqlsearch.model.SqlAnalysis.Op;
import net.sf.jsqlparser.parser.CCJSqlParserUtil;
import net.sf.jsqlparser.schema.Column;
import net.sf.jsqlparser.schema.Table;
import net.sf.jsqlparser.statement.Statement;
import net.sf.jsqlparser.statement.Statements;
import net.sf.jsqlparser.statement.delete.Delete;
import net.sf.jsqlparser.statement.insert.Insert;
import net.sf.jsqlparser.statement.merge.Merge;
import net.sf.jsqlparser.statement.select.ParenthesedSelect;
import net.sf.jsqlparser.statement.select.PlainSelect;
import net.sf.jsqlparser.statement.select.Select;
import net.sf.jsqlparser.statement.select.SetOperationList;
import net.sf.jsqlparser.statement.truncate.Truncate;
import net.sf.jsqlparser.statement.update.Update;
import net.sf.jsqlparser.statement.update.UpdateSet;
import net.sf.jsqlparser.statement.upsert.Upsert;
import net.sf.jsqlparser.util.TablesNamesFinder;

/**
 * 展開した SQL を JSqlParser で構文解析し、テーブル・列・テーブルに対する操作（CRUD）・列を書いた句を取り出す。
 *
 * <p>MySQL Query Visualizer と同じく、パーサーに渡す前に、パーサーが読めない書き方を置き換える。
 * <ul>
 *   <li>#{...} は、値を入れる位置なので ? にする</li>
 *   <li>${...} は、テーブル名や列名の位置に書くことが多いので、仮の名前（__MBV1__ など）にする。
 *       取り出した名前は元の ${...} に戻す。仮の名前で解析できなければ、${...} を取り除いてもう一度解析する
 *       （ORDER BY a ${dir} のように、キーワードの位置に書いたとき）</li>
 * </ul>
 * 構文解析できないときは、FROM などの直後の名前からテーブルを推定する。
 */
public final class SqlAnalyzer {

    private static final Pattern HASH_PARAM = Pattern.compile("#\\{[^}]*\\}");
    private static final Pattern DOLLAR_PARAM = Pattern.compile("\\$\\{[^}]*\\}");
    private static final Pattern PLACEHOLDER = Pattern.compile("__MBV(\\d+)__");
    private static final Set<String> PSEUDO_COLUMNS = Set.of(
            "SYSDATE", "SYSTIMESTAMP", "CURRENT_DATE", "CURRENT_TIME", "CURRENT_TIMESTAMP", "LOCALTIME",
            "LOCALTIMESTAMP", "ROWNUM", "ROWID", "LEVEL", "NULL", "TRUE", "FALSE", "USER", "CURRENT_USER",
            "SESSION_USER", "SYSTEM_USER", "NEXTVAL", "CURRVAL", "DUAL");
    private static final ExecutorService EXECUTOR = Executors.newFixedThreadPool(
            Math.max(2, Runtime.getRuntime().availableProcessors()), r -> {
                Thread t = new Thread(r, "sql-parser");
                t.setDaemon(true);
                return t;
            });

    static {
        Logger.getLogger("net.sf.jsqlparser").setLevel(Level.OFF);
    }

    private SqlAnalyzer() {
    }

    /**
     * @param variants 構文解析する SQL（choose の分岐ごと）
     * @param fallback 構文解析できなかったときに、テーブルを推定する SQL
     * @param type     文の種類（SELECT など）。推定するときに、最初のテーブルの操作を決める
     */
    public static SqlAnalysis analyze(List<String> variants, String fallback, String type) {
        Map<String, Set<Op>> tables = new LinkedHashMap<>();
        Map<String, Set<Clause>> columns = new LinkedHashMap<>();
        String firstError = null;
        int parsed = 0;
        int failed = 0;
        for (String sql : variants) {
            if (sql.isBlank()) {
                continue;
            }
            // 途中で失敗した文の結果を混ぜないように、文ごとに集めてから足す
            Map<String, Set<Op>> t = new LinkedHashMap<>();
            Map<String, Set<Clause>> c = new LinkedHashMap<>();
            try {
                collect(parse(sql), t, c);
                t.forEach((k, v) -> tables.computeIfAbsent(k, x -> EnumSet.noneOf(Op.class)).addAll(v));
                c.forEach((k, v) -> columns.computeIfAbsent(k, x -> EnumSet.noneOf(Clause.class)).addAll(v));
                parsed++;
            } catch (Exception | StackOverflowError e) {
                // 入れ子の深い SQL では、構文解析の再帰が深くなりすぎることがある
                failed++;
                if (firstError == null) {
                    firstError = errorMessage(e);
                }
            }
        }
        if (parsed > 0) {
            tables.keySet().removeIf(SqlAnalyzer::isDummyTable);
            return new SqlAnalysis(true, false, failed > 0 ? firstError : "", parsed + failed, failed,
                    orderByAppearance(tables, fallback), columns);
        }
        Map<String, Set<Op>> guessed = new LinkedHashMap<>();
        boolean first = true;
        for (String name : TableExtractor.extract(fallback).split(",\\s*")) {
            if (name.isEmpty() || isDummyTable(name)) {
                continue;
            }
            Op op = Op.R;
            if (first) {
                op = switch (type) {
                    case "INSERT" -> Op.C;
                    case "UPDATE" -> Op.U;
                    case "DELETE" -> Op.D;
                    default -> Op.R;
                };
            }
            guessed.computeIfAbsent(name, k -> EnumSet.noneOf(Op.class)).add(op);
            first = false;
        }
        // SQL が空なら、推定もしていない（heuristic を false にする）
        return new SqlAnalysis(false, failed > 0, firstError == null ? "SQL が空です" : firstError,
                failed, failed, guessed, Map.of());
    }

    /** 置き換えた SQL と、仮の名前から元の ${...} への対応。 */
    private record Prepared(String sql, Map<String, String> placeholders) {
    }

    private static Parsed parse(String sql) throws Exception {
        Prepared withNames = prepare(sql, true);
        try {
            return new Parsed(parseStatements(withNames.sql()), withNames.placeholders());
        } catch (Exception first) {
            if (!DOLLAR_PARAM.matcher(sql).find()) {
                throw first;
            }
            // ORDER BY ${column} ${direction} のように並んだときは、2 つ目からを取り除く
            Prepared firstOnly = dropFollowingPlaceholders(withNames);
            if (!firstOnly.sql().equals(withNames.sql())) {
                try {
                    return new Parsed(parseStatements(firstOnly.sql()), firstOnly.placeholders());
                } catch (Exception ignored) {
                    // 次の方法を試す
                }
            }
            Prepared removed = prepare(sql, false);
            try {
                return new Parsed(parseStatements(removed.sql()), removed.placeholders());
            } catch (Exception ignored) {
                throw first;
            }
        }
    }

    /** Oracle の DUAL や DB2 の SYSIBM.SYSDUMMY1 は、FROM を書くためだけの表なので、テーブルに数えない。 */
    private static boolean isDummyTable(String name) {
        String k = key(name);
        return k.equals("dual") || k.equals("sys.dual") || k.equals("sysibm.sysdummy1");
    }

    private static final Pattern FOLLOWING_PLACEHOLDER = Pattern.compile("(__MBV\\d+__)(\\s+__MBV\\d+__)+");

    private static Prepared dropFollowingPlaceholders(Prepared p) {
        return new Prepared(FOLLOWING_PLACEHOLDER.matcher(p.sql()).replaceAll("$1"), p.placeholders());
    }

    /** テーブルを、SQL の中に最初に出てくる順に並べる（構文解析の結果の順は、書いた順と違うことがある）。 */
    private static Map<String, Set<Op>> orderByAppearance(Map<String, Set<Op>> tables, String sql) {
        if (tables.size() < 2) {
            return tables;
        }
        String lower = sql.toLowerCase(Locale.ROOT);
        List<Map.Entry<String, Set<Op>>> entries = new ArrayList<>(tables.entrySet());
        Map<String, Integer> pos = new HashMap<>();
        for (Map.Entry<String, Set<Op>> e : entries) {
            pos.put(e.getKey(), firstWordIndex(lower, key(e.getKey())));
        }
        entries.sort(java.util.Comparator.comparingInt(e -> pos.get(e.getKey())));
        Map<String, Set<Op>> ordered = new LinkedHashMap<>();
        for (Map.Entry<String, Set<Op>> e : entries) {
            ordered.put(e.getKey(), e.getValue());
        }
        return ordered;
    }

    private static int firstWordIndex(String text, String word) {
        int from = 0;
        while (!word.isEmpty()) {
            int i = text.indexOf(word, from);
            if (i < 0) {
                break;
            }
            boolean startOk = i == 0 || !isNameChar(text.charAt(i - 1));
            int end = i + word.length();
            boolean endOk = end >= text.length() || !isNameChar(text.charAt(end));
            if (startOk && endOk) {
                return i;
            }
            from = i + 1;
        }
        return Integer.MAX_VALUE;
    }

    private static boolean isNameChar(char c) {
        return Character.isLetterOrDigit(c) || c == '_' || c == '$';
    }

    private record Parsed(Statements statements, Map<String, String> placeholders) {
    }

    private static Statements parseStatements(String sql) throws Exception {
        return CCJSqlParserUtil.parseStatements(sql, EXECUTOR, p -> p.withTimeOut(5000));
    }

    static Prepared prepare(String sql, boolean keepDollarAsName) {
        String s = HASH_PARAM.matcher(sql).replaceAll("?");
        Map<String, String> map = new HashMap<>();
        Matcher m = DOLLAR_PARAM.matcher(s);
        StringBuilder sb = new StringBuilder();
        int n = 0;
        while (m.find()) {
            String replacement = "";
            if (keepDollarAsName) {
                n++;
                replacement = "__MBV" + n + "__";
                map.put(replacement, m.group());
            }
            m.appendReplacement(sb, Matcher.quoteReplacement(replacement));
        }
        m.appendTail(sb);
        return new Prepared(sb.toString(), map);
    }

    private static void collect(Parsed parsed, Map<String, Set<Op>> tables, Map<String, Set<Clause>> columns) {
        for (Statement st : parsed.statements()) {
            Collector c = new Collector();
            Set<String> names;
            try {
                names = c.getTables(st);
            } catch (UnsupportedOperationException e) {
                // TablesNamesFinder が扱わない文（DDL の一部など）は、見つかったテーブルだけを使う
                names = new LinkedHashSet<>();
                for (Table t : c.tableRefs) {
                    names.add(t.getFullyQualifiedName());
                }
            }
            Map<String, String> aliases = new HashMap<>();
            Map<String, Integer> occurrences = new HashMap<>();
            for (Table t : c.tableRefs) {
                String name = t.getFullyQualifiedName();
                occurrences.merge(key(name), 1, Integer::sum);
                aliases.putIfAbsent(key(name), name);
                aliases.putIfAbsent(key(t.getName()), name);
                if (t.getAlias() != null && t.getAlias().getName() != null) {
                    aliases.put(key(t.getAlias().getName()), name);
                }
            }

            Map<String, Set<Op>> writes = new LinkedHashMap<>();
            if (st instanceof Insert ins) {
                addOp(writes, ins.getTable(), Op.C, aliases);
            } else if (st instanceof Update upd) {
                addOp(writes, upd.getTable(), Op.U, aliases);
                // MySQL の複数テーブルの UPDATE では、SET の列に付けた表の名前で、書き換える表が決まる
                if (upd.getUpdateSets() != null) {
                    for (UpdateSet set : upd.getUpdateSets()) {
                        for (Column col : set.getColumns()) {
                            if (col.getTable() != null && col.getTable().getName() != null) {
                                addOp(writes, col.getTable(), Op.U, aliases);
                            }
                        }
                    }
                }
            } else if (st instanceof Delete del) {
                if (del.getTables() != null && !del.getTables().isEmpty()) {
                    for (Table t : del.getTables()) {
                        addOp(writes, t, Op.D, aliases);
                    }
                } else {
                    addOp(writes, del.getTable(), Op.D, aliases);
                }
            } else if (st instanceof Merge merge) {
                addOp(writes, merge.getTable(), Op.U, aliases);
                addOp(writes, merge.getTable(), Op.C, aliases);
            } else if (st instanceof Upsert upsert) {
                addOp(writes, upsert.getTable(), Op.C, aliases);
                addOp(writes, upsert.getTable(), Op.U, aliases);
            } else if (st instanceof Truncate tr) {
                addOp(writes, tr.getTable(), Op.D, aliases);
            }

            for (String name : names) {
                String display = restore(name, parsed.placeholders());
                Set<Op> ops = tables.computeIfAbsent(display, k -> EnumSet.noneOf(Op.class));
                Set<Op> w = writes.get(key(name));
                if (w == null) {
                    ops.add(Op.R);
                } else {
                    ops.addAll(w);
                    // 書き込む表を、副問い合わせなどで読んでもいるとき
                    if (occurrences.getOrDefault(key(name), 0) > 1) {
                        ops.add(Op.R);
                    }
                }
            }
            for (Map.Entry<String, Set<Op>> e : writes.entrySet()) {
                // getTables に出ない書き込み先（別名で書いた DELETE の対象など）
                String display = restore(aliases.getOrDefault(e.getKey(), e.getKey()), parsed.placeholders());
                boolean known = false;
                for (String t : tables.keySet()) {
                    if (key(t).equals(key(display))) {
                        known = true;
                        break;
                    }
                }
                if (!known) {
                    tables.computeIfAbsent(display, k -> EnumSet.noneOf(Op.class)).addAll(e.getValue());
                }
            }

            List<String> realTables = new ArrayList<>(names);
            ColumnUsages usages = ColumnUsages.of(st, c.selects, c.existsSelects);
            Set<Column> allColumns = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
            List<Column> ordered = new ArrayList<>();
            for (Column col : c.columnRefs) {
                if (allColumns.add(col)) {
                    ordered.add(col);
                }
            }
            for (Column col : usages.found()) {
                if (allColumns.add(col)) {
                    ordered.add(col);
                }
            }
            for (Column col : ordered) {
                String colName = col.getColumnName();
                if (colName == null || colName.isEmpty() || colName.equals("?") || usages.isSelectAlias(col)
                        || PSEUDO_COLUMNS.contains(colName.toUpperCase(Locale.ROOT))) {
                    continue;
                }
                // 副問い合わせの別名や WITH の名前の列は、中の SELECT でたどった先の列として、この列の句を記録する
                for (Column base : bases(col, usages)) {
                    String baseName = base.getColumnName();
                    String table = usages.table(base);
                    if (table == null) {
                        if (base.getTable() != null && base.getTable().getName() != null) {
                            String q = base.getTable().getFullyQualifiedName();
                            table = aliases.getOrDefault(key(q), aliases.getOrDefault(key(base.getTable().getName()), q));
                        } else if (realTables.size() == 1) {
                            table = realTables.get(0);
                        } else {
                            table = "?";
                        }
                    }
                    if (baseName.equals("*")
                            && (isDummyTable(table) || !isTable(tables, restore(table, parsed.placeholders())))) {
                        // DUAL や、テーブルが決まらない * は、テーブルの列ではない
                        continue;
                    }
                    String name = restore(table, parsed.placeholders()) + "." + restore(baseName, parsed.placeholders());
                    columns.computeIfAbsent(name, k -> EnumSet.noneOf(Clause.class)).addAll(usages.clauses(col));
                }
            }
        }
    }

    /**
     * 列が副問い合わせの別名や WITH の名前の列なら、中の SELECT でたどった先の列（さらに先があればその先）。
     * 計算した値の列なら空。そのほかの列は、その列だけ。
     */
    private static List<Column> bases(Column col, ColumnUsages usages) {
        List<Column> out = new ArrayList<>();
        Set<Column> seen = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        java.util.ArrayDeque<Column> todo = new java.util.ArrayDeque<>(List.of(col));
        while (!todo.isEmpty()) {
            Column c = todo.poll();
            if (!seen.add(c)) {
                continue;
            }
            List<Column> next = usages.targets(c);
            if (next == null) {
                if (c.getColumnName() != null && !c.getColumnName().isEmpty()) {
                    out.add(c);
                }
            } else {
                todo.addAll(next);
            }
        }
        return out;
    }

    /** 文が使うテーブルに、その名前のテーブルがあるか。 */
    private static boolean isTable(Map<String, Set<Op>> tables, String name) {
        for (String t : tables.keySet()) {
            if (key(t).equals(key(name))) {
                return true;
            }
        }
        return false;
    }

    private static void addOp(Map<String, Set<Op>> writes, Table t, Op op, Map<String, String> aliases) {
        if (t == null || t.getName() == null) {
            return;
        }
        String q = t.getFullyQualifiedName();
        String name = aliases.getOrDefault(key(q), aliases.getOrDefault(key(t.getName()), q));
        writes.computeIfAbsent(key(name), k -> EnumSet.noneOf(Op.class)).add(op);
    }

    private static String key(String name) {
        return name == null ? "" : name.replace("`", "").replace("\"", "").replace("[", "").replace("]", "")
                .toLowerCase(Locale.ROOT);
    }

    private static String restore(String name, Map<String, String> placeholders) {
        if (placeholders.isEmpty() || !name.contains("__MBV")) {
            return name;
        }
        Matcher m = PLACEHOLDER.matcher(name);
        StringBuilder sb = new StringBuilder();
        while (m.find()) {
            m.appendReplacement(sb, Matcher.quoteReplacement(placeholders.getOrDefault(m.group(), m.group())));
        }
        m.appendTail(sb);
        return sb.toString();
    }

    private static String errorMessage(Throwable e) {
        Throwable t = e;
        while (t.getCause() != null && t.getCause() != t) {
            t = t.getCause();
        }
        String msg = t.getMessage() == null ? t.getClass().getSimpleName() : t.getMessage();
        msg = msg.strip();
        int nl = msg.indexOf('\n');
        if (nl > 0) {
            msg = msg.substring(0, nl).strip();
        }
        if (msg.length() > 300) {
            msg = msg.substring(0, 300) + "…";
        }
        return msg;
    }

    /** テーブルと列の出現を集める。 */
    private static final class Collector extends TablesNamesFinder<Void> {
        final List<Table> tableRefs = new ArrayList<>();
        final List<Column> columnRefs = new ArrayList<>();
        /** SELECT（副問い合わせを含む）を、外側から内側の順に集める。 */
        final List<Select> selects = new ArrayList<>();
        /** EXISTS (SELECT * ...) の SELECT。この * は列を読まない */
        final Set<Select> existsSelects = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());

        @Override
        public <S> Void visit(net.sf.jsqlparser.expression.operators.relational.ExistsExpression exists, S context) {
            if (exists.getRightExpression() instanceof ParenthesedSelect p) {
                addExists(p.getSelect());
            }
            return super.visit(exists, context);
        }

        private void addExists(Select s) {
            existsSelects.add(s);
            if (s instanceof SetOperationList list && list.getSelects() != null) {
                list.getSelects().forEach(this::addExists);
            } else if (s instanceof ParenthesedSelect p) {
                addExists(p.getSelect());
            }
        }

        @Override
        public <S> Void visit(PlainSelect plainSelect, S context) {
            selects.add(plainSelect);
            return super.visit(plainSelect, context);
        }

        @Override
        public <S> Void visit(SetOperationList list, S context) {
            selects.add(list);
            return super.visit(list, context);
        }

        @Override
        public <S> Void visit(ParenthesedSelect select, S context) {
            selects.add(select);
            return super.visit(select, context);
        }

        @Override
        public <S> Void visit(Table table, S context) {
            tableRefs.add(table);
            return super.visit(table, context);
        }

        @Override
        public <S> Void visit(Column column, S context) {
            columnRefs.add(column);
            return super.visit(column, context);
        }
    }
}
