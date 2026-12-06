package mybatissqlsearch.core;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * SQL からテーブル名を推定する。FROM / JOIN / INTO / UPDATE / DROP TABLE / TRUNCATE の直後の名前を拾うだけの簡易な処理なので、
 * サブクエリの中や、方言による特殊な書き方では、拾い漏れや誤りがある。
 */
public final class TableExtractor {

    private static final String PART = "(?:\\$\\{[^}]+\\}|\"[^\"]+\"|\\[[^\\]]+\\]|`[^`]+`|[\\p{L}_][\\p{L}\\p{N}_$#]*)";
    private static final String NAME = PART + "(?:\\." + PART + ")*";
    private static final Pattern KEYWORD = Pattern.compile(
            "(?i)(?<![\\p{L}\\p{N}_])(FROM|JOIN|INTO|UPDATE)\\s+(" + NAME + ")");
    private static final Pattern FROM_LIST_END = Pattern.compile(
            "(?i)(?<![\\p{L}\\p{N}_])(WHERE|GROUP|ORDER|HAVING|UNION|INTERSECT|EXCEPT|MINUS|LIMIT|OFFSET|FETCH"
                    + "|JOIN|INNER|LEFT|RIGHT|FULL|CROSS|NATURAL|ON|USING|WINDOW|FOR|CONNECT|START|SET|VALUES"
                    + "|RETURNING)(?![\\p{L}\\p{N}_])|[();]");
    private static final Pattern LEADING_NAME = Pattern.compile("^\\s*(" + NAME + ")");
    private static final Set<String> NOT_TABLES = Set.of(
            "SELECT", "WITH", "LATERAL", "TABLE", "ONLY", "UNNEST", "DUAL", "OUTFILE", "DUMPFILE");

    private TableExtractor() {
    }

    public static String extract(String sql) {
        sql = maskCommentsAndStrings(sql);
        Map<String, String> found = new LinkedHashMap<>();
        Matcher m = KEYWORD.matcher(sql);
        while (m.find()) {
            if (notTableUpdate(sql, m)) {
                continue;
            }
            add(found, m.group(2));
            if (m.group(1).equalsIgnoreCase("FROM")) {
                // FROM a, b のようにカンマで並べたテーブルを拾う
                String rest = sql.substring(m.end());
                Matcher end = FROM_LIST_END.matcher(rest);
                String list = end.find() ? rest.substring(0, end.start()) : rest;
                String[] items = list.split(",");
                for (int i = 1; i < items.length; i++) {
                    Matcher n = LEADING_NAME.matcher(items[i]);
                    if (n.find()) {
                        add(found, n.group(1));
                    }
                }
            }
        }
        for (String name : droppedTables(sql)) {
            add(found, name);
        }
        return String.join(", ", found.values());
    }

    /**
     * テーブルの名前（大文字にしたもの）ごとに、直前の語から推定した書き込みの操作。INTO の直後は「C」（MERGE INTO は「CU」）、
     * UPDATE の直後は「U」、DELETE FROM の直後は「D」。書き込まないテーブルは含まない
     */
    public static Map<String, String> writeTargets(String sql) {
        sql = maskCommentsAndStrings(sql);
        Map<String, String> out = new LinkedHashMap<>();
        Matcher m = KEYWORD.matcher(sql);
        while (m.find()) {
            if (notTableUpdate(sql, m) || NOT_TABLES.contains(m.group(2).toUpperCase(Locale.ROOT))) {
                continue;
            }
            String keyword = m.group(1).toUpperCase(Locale.ROOT);
            String before = lastWord(sql, m.start());
            String op = switch (keyword) {
                case "INTO" -> before.equals("MERGE") ? "CU" : "C";
                case "UPDATE" -> "U";
                case "FROM" -> before.equals("DELETE") ? "D" : null;
                default -> null;
            };
            if (op != null) {
                out.merge(m.group(2).toUpperCase(Locale.ROOT), op, (a, b) -> a.contains(b) ? a : a + b);
            }
        }
        for (String name : droppedTables(sql)) {
            out.merge(name.toUpperCase(Locale.ROOT), "D", (a, b) -> a.contains(b) ? a : a + b);
        }
        return out;
    }

    /** WITH で付けた名前（大文字にしたもの）。WITH a AS (...), b (x, y) AS (...) の a と b */
    public static Set<String> withNames(String sql) {
        sql = maskCommentsAndStrings(sql);
        Set<String> out = new java.util.HashSet<>();
        Matcher m = WITH_NAME.matcher(sql);
        while (m.find()) {
            out.add(m.group(1).toUpperCase(Locale.ROOT));
        }
        return out;
    }

    private static final Pattern WITH_NAME = Pattern.compile(
            "(?i)(?:(?<![\\p{L}\\p{N}_])WITH(?:\\s+RECURSIVE)?|,)\\s*(" + PART + ")\\s*(?:\\([^()]*\\)\\s*)?AS\\s*"
                    + "(?:NOT\\s+)?(?:MATERIALIZED\\s*)?\\(");

    /**
     * テーブルの名前が続かない UPDATE。SELECT ... FOR UPDATE NOWAIT、MySQL の ON DUPLICATE KEY UPDATE、
     * PostgreSQL の ON CONFLICT ... DO UPDATE SET
     */
    private static boolean notTableUpdate(String sql, Matcher m) {
        if (!m.group(1).equalsIgnoreCase("UPDATE")) {
            return false;
        }
        return Set.of("FOR", "KEY", "DO").contains(lastWord(sql, m.start()));
    }

    /**
     * end より前にある最後の語を、大文字にして返す。間にあるコメント（DELETE のあとのヒント句 /*+ INDEX(t) &#42;/ など）は飛ばす。
     * is_delete のような名前の一部は、DELETE と見なさない
     */
    private static String lastWord(String sql, int end) {
        String s = sql.substring(0, end).stripTrailing();
        while (s.endsWith("*/") && s.lastIndexOf("/*") >= 0) {
            s = s.substring(0, s.lastIndexOf("/*")).stripTrailing();
        }
        int i = s.length();
        while (i > 0 && (Character.isLetterOrDigit(s.charAt(i - 1)) || s.charAt(i - 1) == '_' || s.charAt(i - 1) == '$')) {
            i--;
        }
        return s.substring(i).toUpperCase(Locale.ROOT);
    }

    /** DROP TABLE a, b と TRUNCATE TABLE a で消すテーブル */
    private static List<String> droppedTables(String sql) {
        List<String> out = new ArrayList<>();
        Matcher m = DROP_LIST.matcher(sql);
        while (m.find()) {
            Matcher n = NAME_PATTERN.matcher(m.group(1));
            while (n.find()) {
                out.add(n.group());
            }
        }
        return out;
    }

    private static final Pattern NAME_PATTERN = Pattern.compile(NAME);
    private static final Pattern DROP_LIST = Pattern.compile(
            "(?i)(?<![\\p{L}\\p{N}_])(?:DROP\\s+(?:TEMPORARY\\s+)?TABLE(?:\\s+IF\\s+EXISTS)?|TRUNCATE(?:\\s+TABLE)?)\\s+("
                    + NAME + "(?:\\s*,\\s*" + NAME + ")*)");

    /**
     * コメント（-- と /* *&#47;）と文字列（'...'）を、同じ長さの空白にする。'FROM x' のような文字列や、
     * コメントにした古い SQL の名前をテーブルと見なさないため。引用符で囲んだ名前（"..."、`...`、[...]）はそのまま残す
     */
    static String maskCommentsAndStrings(String sql) {
        StringBuilder sb = new StringBuilder(sql);
        int n = sql.length();
        int i = 0;
        while (i < n) {
            char c = sql.charAt(i);
            int end;
            if (c == '\'') {
                end = i + 1;
                while (end < n && !(sql.charAt(end) == '\'' && (end + 1 >= n || sql.charAt(end + 1) != '\''))) {
                    end += sql.charAt(end) == '\'' ? 2 : 1;
                }
                end = Math.min(n, end + 1);
            } else if (c == '-' && i + 1 < n && sql.charAt(i + 1) == '-') {
                end = sql.indexOf('\n', i);
                end = end < 0 ? n : end;
            } else if (c == '/' && i + 1 < n && sql.charAt(i + 1) == '*') {
                end = sql.indexOf("*/", i + 2);
                end = end < 0 ? n : end + 2;
            } else if (c == '"' || c == '`' || c == '[') {
                int close = sql.indexOf(c == '[' ? ']' : c, i + 1);
                i = close < 0 ? n : close + 1;
                continue;
            } else {
                i++;
                continue;
            }
            for (int k = i; k < end; k++) {
                if (sb.charAt(k) != '\n' && sb.charAt(k) != '\r') {
                    sb.setCharAt(k, ' ');
                }
            }
            i = end;
        }
        return sb.toString();
    }

    private static void add(Map<String, String> found, String name) {
        String key = name.toUpperCase(Locale.ROOT);
        if (!NOT_TABLES.contains(key)) {
            found.putIfAbsent(key, name);
        }
    }
}
