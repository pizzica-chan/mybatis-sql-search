package mybatissqlsearch.core;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * SQL からテーブル名を推定する。FROM / JOIN / INTO / UPDATE の直後の名前を拾うだけの簡易な処理なので、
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
            "SELECT", "WITH", "LATERAL", "TABLE", "ONLY", "UNNEST", "DUAL");

    private TableExtractor() {
    }

    public static String extract(String sql) {
        Map<String, String> found = new LinkedHashMap<>();
        Matcher m = KEYWORD.matcher(sql);
        while (m.find()) {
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
        return String.join(", ", found.values());
    }

    private static void add(Map<String, String> found, String name) {
        String key = name.toUpperCase(Locale.ROOT);
        if (!NOT_TABLES.contains(key)) {
            found.putIfAbsent(key, name);
        }
    }
}
