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
import net.sf.jsqlparser.statement.create.table.CreateTable;
import net.sf.jsqlparser.statement.drop.Drop;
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
        Set<String> routines = new LinkedHashSet<>();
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
            Set<String> r = new LinkedHashSet<>();
            try {
                collect(parse(sql), t, c, r);
                t.forEach((k, v) -> tables.computeIfAbsent(k, x -> EnumSet.noneOf(Op.class)).addAll(v));
                c.forEach((k, v) -> columns.computeIfAbsent(k, x -> EnumSet.noneOf(Clause.class)).addAll(v));
                routines.addAll(r);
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
                    orderByAppearance(tables, fallback), columns, List.copyOf(routines));
        }
        Map<String, Set<Op>> guessed = new LinkedHashMap<>();
        // INSERT INTO a、UPDATE a、DELETE FROM a、MERGE INTO a のように、名前の直前の語で書き込みを推定する。
        // INSERT ALL INTO a ... INTO b ... の b や、WITH d AS (DELETE FROM a ...) INSERT INTO b ... の a も書き込み先にする
        Map<String, String> writes = TableExtractor.writeTargets(fallback);
        Set<String> withNames = TableExtractor.withNames(fallback);
        boolean first = true;
        for (String name : TableExtractor.extract(fallback).split(",\\s*")) {
            String upper = name.toUpperCase(Locale.ROOT);
            if (name.isEmpty() || isDummyTable(name) || withNames.contains(upper)) {
                continue;
            }
            Set<Op> ops = guessed.computeIfAbsent(name, k -> EnumSet.noneOf(Op.class));
            String w = writes.get(upper);
            if (w != null) {
                w.chars().forEach(ch -> ops.add(Op.valueOf(String.valueOf((char) ch))));
                if (w.equals("C") && UPSERT.matcher(fallback).find() && writes.size() == 1) {
                    ops.add(Op.U);
                }
            } else if (first && writes.isEmpty()) {
                // 書き込み先を語から決められないとき（SQL Server の INTO を省いた INSERT t ... など）は、最初のテーブルにする
                ops.add(switch (type) {
                    case "INSERT" -> Op.C;
                    case "UPDATE" -> Op.U;
                    case "DELETE" -> Op.D;
                    default -> Op.R;
                });
            } else {
                ops.add(Op.R);
            }
            first = false;
        }
        // SQL が空なら、推定もしていない（heuristic を false にする）
        return new SqlAnalysis(false, failed > 0, firstError == null ? "SQL が空です" : firstError,
                failed, failed, guessed, Map.of());
    }

    /** 構文解析できない INSERT のうち、行があれば更新するもの（MySQL と PostgreSQL の書き方） */
    private static final java.util.regex.Pattern UPSERT = java.util.regex.Pattern.compile(
            "(?i)\\bON\\s+DUPLICATE\\s+KEY\\s+UPDATE\\b|\\bDO\\s+UPDATE\\b");

    /** 置き換えた SQL と、仮の名前から元の ${...} への対応。 */
    private record Prepared(String sql, Map<String, String> placeholders) {
    }

    /**
     * 構文解析で読めない、テーブルと列の取り出しには関係しない句。SQL Server の OUTPUT inserted.id（INTO @t を含む）と、
     * MySQL の LOCK IN SHARE MODE
     */
    private static final Pattern UNSUPPORTED_CLAUSES = Pattern.compile(
            "(?i)\\bOUTPUT\\s+(?:INSERTED|DELETED)\\b.*?(?=\\bVALUES\\b|\\bSELECT\\b|\\bWHERE\\b|\\bFROM\\b|\\bDEFAULT\\s+VALUES\\b|$)"
                    + "|\\bLOCK\\s+IN\\s+SHARE\\s+MODE\\b", Pattern.DOTALL);

    /** FROM に書く組み込みの関数のうち、ほかのテーブルを読まないもの（配列や JSON、連番を行にする） */
    private static final Set<String> BUILT_IN_TABLE_FUNCTIONS = Set.of("unnest", "generate_series", "json_table",
            "xmltable", "string_split", "openjson", "json_each", "jsonb_each", "json_array_elements",
            "jsonb_array_elements", "regexp_split_to_table", "json_to_recordset", "jsonb_to_recordset");

    private static final Pattern JDBC_CALL = Pattern.compile(
            "(?is)\\s*\\{\\s*(?:\\?\\s*=\\s*)?call\\s+(.*?)\\s*}\\s*;?\\s*");

    private static Parsed parse(String sql) throws Exception {
        // <select>${sql}</select> のように、SQL の全体を ${...} で受け取る文
        if (DOLLAR_PARAM.matcher(sql).replaceAll("").isBlank()) {
            throw new IllegalArgumentException("SQL の全体が値の分からない ${...} なので、構文解析できません");
        }
        // statementType="CALLABLE" の文で書く JDBC のエスケープ（{call p(?)}、{? = call f(?)}）は、CALL 文として読む
        Matcher call = JDBC_CALL.matcher(sql);
        if (call.matches()) {
            sql = "CALL " + call.group(1);
        }
        try {
            return parseOnce(sql);
        } catch (Exception e) {
            String cleaned = UNSUPPORTED_CLAUSES.matcher(sql).replaceAll(" ");
            if (cleaned.equals(sql)) {
                throw e;
            }
            try {
                return parseOnce(cleaned);
            } catch (Exception ignored) {
                throw e;
            }
        }
    }

    private static Parsed parseOnce(String sql) throws Exception {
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
            // MyBatis Generator の ${criterion.condition} #{criterion.value} のように、${...} に「列と演算子」を入れて
            // すぐあとに値を書いたときは、仮の名前のあとに = を補う
            Prepared asCondition = new Prepared(
                    CONDITION_PLACEHOLDER.matcher(firstOnly.sql()).replaceAll("$1 = "), firstOnly.placeholders());
            if (!asCondition.sql().equals(firstOnly.sql())) {
                try {
                    return new Parsed(parseStatements(asCondition.sql()), asCondition.placeholders());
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

    private static final Pattern CONDITION_PLACEHOLDER = Pattern.compile("(__MBV\\d+__)\\s*(?=\\?)");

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
        Statements statements;
        try {
            statements = CCJSqlParserUtil.parseStatements(sql, EXECUTOR, p -> p.withTimeOut(5000));
        } catch (Exception e) {
            // SQL Server の [dbo].[Users] のような角かっこの名前。PostgreSQL の配列（a[1]）と区別できないので、
            // 角かっこを名前として読む指定は、ふつうに読めなかったときだけ付ける
            if (sql.indexOf('[') < 0) {
                throw e;
            }
            try {
                statements = CCJSqlParserUtil.parseStatements(sql, EXECUTOR,
                        p -> p.withTimeOut(5000).withSquareBracketQuotation(true));
            } catch (Exception ignored) {
                throw e;
            }
        }
        if (statements == null || statements.isEmpty()) {
            throw new IllegalArgumentException("SQL として読める文がありません");
        }
        return statements;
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

    private static void collect(Parsed parsed, Map<String, Set<Op>> tables, Map<String, Set<Clause>> columns,
                                Set<String> routines) {
        for (Statement st : parsed.statements()) {
            if (st instanceof net.sf.jsqlparser.statement.execute.Execute e && e.getName() != null) {
                routines.add(e.getName());
            }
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
            routines.addAll(c.functions);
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
                // MySQL の ON DUPLICATE KEY UPDATE と PostgreSQL の ON CONFLICT ... DO UPDATE は、行があれば更新する
                if (ins.isUseDuplicate() || ins.getConflictAction() != null && ins.getConflictAction()
                        .getConflictActionType() == net.sf.jsqlparser.statement.insert.ConflictActionType.DO_UPDATE) {
                    addOp(writes, ins.getTable(), Op.U, aliases);
                }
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
                // WHEN MATCHED THEN UPDATE（Oracle の DELETE WHERE を含む）、WHEN MATCHED THEN DELETE、WHEN NOT MATCHED THEN INSERT
                List<net.sf.jsqlparser.statement.merge.MergeOperation> ops = merge.getOperations();
                if (ops == null || ops.isEmpty()) {
                    addOp(writes, merge.getTable(), Op.U, aliases);
                    addOp(writes, merge.getTable(), Op.C, aliases);
                } else {
                    for (var op : ops) {
                        if (op instanceof net.sf.jsqlparser.statement.merge.MergeUpdate u) {
                            addOp(writes, merge.getTable(), Op.U, aliases);
                            if (u.getDeleteWhereCondition() != null) {
                                addOp(writes, merge.getTable(), Op.D, aliases);
                            }
                        } else if (op instanceof net.sf.jsqlparser.statement.merge.MergeInsert) {
                            addOp(writes, merge.getTable(), Op.C, aliases);
                        } else if (op instanceof net.sf.jsqlparser.statement.merge.MergeDelete) {
                            addOp(writes, merge.getTable(), Op.D, aliases);
                        }
                    }
                }
            } else if (st instanceof Upsert upsert) {
                addOp(writes, upsert.getTable(), Op.C, aliases);
                addOp(writes, upsert.getTable(), Op.U, aliases);
            } else if (st instanceof Truncate tr) {
                addOp(writes, tr.getTable(), Op.D, aliases);
            } else if (st instanceof CreateTable ct) {
                // CREATE TABLE a AS SELECT ...（一時テーブルを作る SQL）
                addOp(writes, ct.getTable(), Op.C, aliases);
            } else if (st instanceof Drop drop && drop.getName() != null) {
                String dropType = drop.getType() == null ? "" : drop.getType().toUpperCase(Locale.ROOT);
                if (dropType.endsWith("TABLE") || dropType.endsWith("VIEW")) {
                    addOp(writes, drop.getName(), Op.D, aliases);
                } else {
                    // DROP INDEX や DROP SEQUENCE の名前は、テーブルではない
                    names = new LinkedHashSet<>(names);
                    names.remove(drop.getName().getFullyQualifiedName());
                }
            } else if (st instanceof PlainSelect ps && ps.getIntoTables() != null) {
                // SQL Server と PostgreSQL の SELECT ... INTO new_table FROM ... は、テーブルを作って行を入れる。
                // @ids や :id のような変数に入れる INTO は除く
                for (Table t : ps.getIntoTables()) {
                    String n = t.getFullyQualifiedName();
                    if (n != null && !n.startsWith("@") && !n.startsWith(":")) {
                        addOp(writes, t, Op.C, aliases);
                    }
                }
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
        if (t instanceof StackOverflowError) {
            return "SQL の入れ子が深すぎて、構文解析できません";
        }
        // 構文解析のライブラリの不具合で起きる例外。Java の内部のエラー文は、SQL のどこが悪いかの手がかりにならない
        if (t instanceof ClassCastException || t instanceof NullPointerException
                || t instanceof IndexOutOfBoundsException) {
            return "構文解析のライブラリ（JSqlParser）が、この書き方を読めませんでした（" + t.getClass().getSimpleName() + "）";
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
        /** FROM と JOIN に書いた関数（TABLE(f(?))、FROM f(?)）の名前。ほかのテーブルを読まない組み込みの関数は除く */
        final List<String> functions = new ArrayList<>();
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
        public <S> Void visit(net.sf.jsqlparser.statement.select.TableFunction function, S context) {
            net.sf.jsqlparser.expression.Function f = function.getFunction();
            // Oracle の TABLE(f(?)) は、中の関数の名前にする
            if (f != null && "TABLE".equalsIgnoreCase(f.getName()) && f.getParameters() != null
                    && f.getParameters().size() == 1
                    && f.getParameters().get(0) instanceof net.sf.jsqlparser.expression.Function inner) {
                f = inner;
            }
            if (f != null && f.getName() != null && !BUILT_IN_TABLE_FUNCTIONS.contains(
                    f.getName().toLowerCase(Locale.ROOT))) {
                functions.add(f.getName());
            }
            return super.visit(function, context);
        }

        @Override
        public <S> Void visit(Column column, S context) {
            columnRefs.add(column);
            return super.visit(column, context);
        }

        @Override
        public <S> Void visit(net.sf.jsqlparser.expression.AnalyticExpression a, S context) {
            super.visit(a, context);
            for (net.sf.jsqlparser.expression.Expression e : ColumnUsages.windowExpressions(a)) {
                e.accept(this, context);
            }
            return null;
        }

        @Override
        public <S> Void visit(net.sf.jsqlparser.expression.Function f, S context) {
            super.visit(f, context);
            for (net.sf.jsqlparser.expression.Expression e : ColumnUsages.functionExpressions(f)) {
                e.accept(this, context);
            }
            return null;
        }

        @Override
        public <S> Void visit(net.sf.jsqlparser.expression.MySQLGroupConcat g, S context) {
            super.visit(g, context);
            for (net.sf.jsqlparser.expression.Expression e : ColumnUsages.groupConcatExpressions(g)) {
                e.accept(this, context);
            }
            return null;
        }
    }
}
