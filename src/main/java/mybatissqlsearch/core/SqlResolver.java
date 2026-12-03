package mybatissqlsearch.core;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import mybatissqlsearch.xml.XNode;

/**
 * mapper の文（XML の要素か、アノテーションの &lt;script&gt;）を SQL の文字列に展開する。
 *
 * <p>実行時のパラメータは分からないので、表示と検索に使う SQL は、動的 SQL（if / choose / foreach など）の
 * すべての分岐を残して展開する。構文解析に使う SQL は、choose の分岐ごとに 1 つずつ作る
 * （すべての分岐をつなげると、ORDER BY が 2 回続くような、文法に合わない SQL になるため）。
 *
 * <p>${...} は、MyBatis と同じく、mybatis-config.xml の properties の値と、include の property の値で置き換える。
 */
public final class SqlResolver {

    /** 参照できる sql 要素。 */
    public record Fragment(String namespace, XNode node, String databaseId, String location) {
    }

    private static final Pattern VARIABLE = Pattern.compile("\\$\\{([^}]+)\\}");
    private static final List<String> WHERE_PREFIXES = List.of(
            "AND ", "OR ", "AND\n", "OR\n", "AND\r", "OR\r", "AND\t", "OR\t");
    /** 構文解析に使う SQL の数の上限。choose の分岐の数がこれより多くても、ここまでで打ち切る。 */
    private static final int MAX_VARIANTS = 6;

    private final Map<String, List<Fragment>> fragments;
    private final Map<String, String> configVariables;
    private final boolean defaultValueEnabled;
    private final Consumer<String> warn;

    /**
     * @param fragments       「namespace.id」ごとの sql 要素（databaseId 違いで複数ある）
     * @param configVariables mybatis-config.xml の properties の値
     * @param warn            警告を受け取る
     */
    public SqlResolver(Map<String, List<Fragment>> fragments, Map<String, String> configVariables,
                       Consumer<String> warn) {
        this.fragments = fragments;
        this.configVariables = configVariables;
        this.defaultValueEnabled = "true".equalsIgnoreCase(
                configVariables.get("org.apache.ibatis.parsing.PropertyParser.enable-default-value"));
        this.warn = warn;
    }

    /**
     * 展開の結果。
     *
     * @param annotated 条件をコメントで残した SQL
     * @param plain     条件のコメントを除いた SQL
     * @param variants  構文解析に使う SQL。choose の分岐ごとに 1 つ
     */
    public record Resolved(String annotated, String plain, List<String> variants) {
    }

    public Resolved resolve(String namespace, XNode statement, String location, String databaseId) {
        return resolve(namespace, statement, location, databaseId, false);
    }

    /**
     * @param script アノテーションの &lt;script&gt; なら true。MyBatis は &lt;script&gt; を DTD で検証しないので、
     *               choose の外の when と otherwise を受け付ける（mapper XML では DTD の検証で読み込みエラーになる）
     */
    public Resolved resolve(String namespace, XNode statement, String location, String databaseId, boolean script) {
        String annotated = new Renderer(namespace, location, databaseId, true, -1, true, script)
                .renderChildren(statement, configVariables);
        String plain = new Renderer(namespace, location, databaseId, false, -1, false, script)
                .renderChildren(statement, configVariables);
        List<String> variants = new ArrayList<>();
        Renderer first = new Renderer(namespace, location, databaseId, false, 0, false, script);
        variants.add(SqlText.format(first.renderChildren(statement, configVariables)));
        int count = Math.min(first.maxBranches, MAX_VARIANTS);
        for (int b = 1; b < count; b++) {
            Renderer r = new Renderer(namespace, location, databaseId, false, b, false, script);
            variants.add(SqlText.format(r.renderChildren(statement, configVariables)));
        }
        return new Resolved(SqlText.format(annotated), SqlText.format(plain), variants);
    }

    /** アノテーションに書いた、&lt;script&gt; でない SQL の ${...} を置き換える。 */
    public String substituteConfig(String text) {
        return substitute(text, configVariables);
    }

    private final class Renderer {
        private final String statementNamespace;
        private final String location;
        private final String databaseId;
        private final boolean annotate;
        /** -1 ならすべての分岐を残す。0 以上なら、choose でその番号の分岐だけを使う。 */
        private final int branch;
        private final boolean reportWarnings;
        private final boolean script;
        private final Deque<String> includeStack = new ArrayDeque<>();
        private final Deque<String> namespaceStack = new ArrayDeque<>();
        private int maxBranches = 1;

        Renderer(String namespace, String location, String databaseId, boolean annotate, int branch,
                 boolean reportWarnings, boolean script) {
            this.statementNamespace = namespace == null ? "" : namespace;
            this.location = location;
            this.databaseId = databaseId == null ? "" : databaseId;
            this.annotate = annotate;
            this.branch = branch;
            this.reportWarnings = reportWarnings;
            this.script = script;
            this.namespaceStack.push(this.statementNamespace);
        }

        String renderChildren(XNode parent, Map<String, String> vars) {
            StringBuilder sb = new StringBuilder();
            for (XNode child : parent.children()) {
                append(sb, renderNode(child, vars));
            }
            return sb.toString();
        }

        private String renderNode(XNode node, Map<String, String> vars) {
            if (node.isText()) {
                return substitute(node.text(), vars);
            }
            switch (node.name()) {
                case "include":
                    return renderInclude(node, vars);
                case "if":
                    return wrap("IF " + attr(node, "test"), renderChildren(node, vars), "END IF");
                case "choose":
                    return renderChoose(node, vars);
                case "where":
                    return trim(renderChildren(node, vars), "WHERE", WHERE_PREFIXES, null, List.of());
                case "set":
                    // MyBatis の SetSqlNode は、先頭と末尾のどちらのカンマも取り除く
                    return trim(renderChildren(node, vars), "SET", List.of(","), null, List.of(","));
                case "trim":
                    return trim(renderChildren(node, vars),
                            node.attr("prefix"), splitOverrides(node.attr("prefixOverrides")),
                            node.attr("suffix"), splitOverrides(node.attr("suffixOverrides")));
                case "foreach":
                    return renderForeach(node, vars);
                case "bind":
                    return annotate
                            ? comment("BIND " + attr(node, "name") + " = " + attr(node, "value"))
                            : "";
                case "selectKey":
                    return renderSelectKey(node, vars);
                case "property":
                    return "";
                case "when":
                case "otherwise":
                    // <script> では choose の外でも受け付ける（when は if と同じ、otherwise は中身をそのまま使う）。
                    // mapper XML では DTD の検証で読み込みエラーになる
                    if (reportWarnings && !script) {
                        warn.accept(location + ": choose の外の <" + node.name() + "> は mapper XML では使えません"
                                + "（実行するとエラーになります）");
                    }
                    return node.name().equals("when")
                            ? wrap("IF " + attr(node, "test"), renderChildren(node, vars), "END IF")
                            : renderChildren(node, vars);
                default:
                    // MyBatis は知らない要素があると読み込みに失敗する（mapper XML は DTD の検証で、
                    // <script> は「Unknown element <b> in SQL statement.」で）
                    if (reportWarnings) {
                        warn.accept(location + ": <" + node.name() + "> は MyBatis の SQL の中では使えない要素です"
                                + "（実行するとエラーになります）。ここでは中の文字だけを使いました");
                    }
                    return renderChildren(node, vars);
            }
        }

        private String renderInclude(XNode node, Map<String, String> vars) {
            String refid = substitute(attr(node, "refid"), vars);
            Fragment fragment = findFragment(refid, namespaceStack.peek());
            if (fragment == null) {
                if (reportWarnings) {
                    warn.accept(location + ": include の参照先が見つかりません: refid=\"" + refid + "\"");
                }
                return comment("include が見つかりません: " + refid);
            }
            String key = qualify(fragment.namespace(), fragment.node().attr("id"));
            String expected = mybatisKey(refid);
            if (reportWarnings && !key.equals(expected)) {
                warn.accept(location + ": include の refid=\"" + refid + "\" は、MyBatis では「" + expected
                        + "」として探すので見つからず、実行するとエラーになります。ここでは「" + key + "」を使いました");
            }
            if (includeStack.contains(key)) {
                if (reportWarnings) {
                    warn.accept(location + ": include が循環しています: " + key);
                }
                return comment("include が循環しています: " + key);
            }
            Map<String, String> newVars = new HashMap<>(vars);
            for (XNode property : node.childElements("property")) {
                String name = property.attr("name");
                if (name != null) {
                    newVars.put(name, substitute(attr(property, "value"), vars));
                }
            }
            includeStack.push(key);
            namespaceStack.push(fragment.namespace() == null ? "" : fragment.namespace());
            try {
                String body = SqlText.continueIndent(renderChildren(fragment.node(), newVars));
                String head = "INCLUDE " + key
                        + (fragment.databaseId().isEmpty() ? "" : " databaseId=" + fragment.databaseId());
                return wrap(head, body, "END INCLUDE");
            } finally {
                namespaceStack.pop();
                includeStack.pop();
            }
        }

        /**
         * MyBatis が探す名前（{@link #mybatisKey}）で探す。MyBatis は、入れ子の include でも、文のある mapper の
         * namespace を使う。見つからなければ、SQL を表示できるように、文の namespace を付けた名前と、参照元の
         * sql 要素の namespace を付けた名前でも探す（呼び出し元が、MyBatis では見つからないことを警告する）。
         * 同じ id の sql 要素が databaseId 違いで複数あれば、文の databaseId と同じもの、databaseId の無いもの、
         * の順に選ぶ。
         */
        private Fragment findFragment(String refid, String currentNamespace) {
            List<String> candidates = new ArrayList<>();
            candidates.add(mybatisKey(refid));
            candidates.add(qualify(statementNamespace, refid));
            candidates.add(qualify(currentNamespace, refid));
            for (String c : candidates) {
                List<Fragment> list = fragments.get(c);
                if (list == null || list.isEmpty()) {
                    continue;
                }
                for (Fragment f : list) {
                    if (!databaseId.isEmpty() && databaseId.equals(f.databaseId())) {
                        return f;
                    }
                }
                for (Fragment f : list) {
                    if (f.databaseId().isEmpty()) {
                        return f;
                    }
                }
                return list.get(0);
            }
            return null;
        }

        /** MyBatis（MapperBuilderAssistant#applyCurrentNamespace）が探す名前。. を含む refid はそのまま使う。 */
        private String mybatisKey(String refid) {
            return refid.contains(".") ? refid : qualify(statementNamespace, refid);
        }

        private String renderChoose(XNode node, Map<String, String> vars) {
            List<XNode> branches = new ArrayList<>();
            for (XNode child : node.children()) {
                if (!child.isText() && (child.name().equals("when") || child.name().equals("otherwise"))) {
                    branches.add(child);
                }
            }
            maxBranches = Math.max(maxBranches, branches.size());
            if (branch >= 0) {
                if (branches.isEmpty()) {
                    return "";
                }
                return renderChildren(branches.get(Math.min(branch, branches.size() - 1)), vars);
            }
            StringBuilder sb = new StringBuilder();
            if (annotate) {
                append(sb, comment("CHOOSE"));
            }
            for (XNode child : branches) {
                if (annotate) {
                    append(sb, child.name().equals("when") ? comment("WHEN " + attr(child, "test")) : comment("OTHERWISE"));
                }
                append(sb, renderChildren(child, vars));
            }
            if (annotate) {
                append(sb, comment("END CHOOSE"));
            }
            return sb.toString();
        }

        private String renderForeach(XNode node, Map<String, String> vars) {
            StringBuilder head = new StringBuilder("FOREACH");
            for (String key : List.of("collection", "item", "index", "separator", "nullable")) {
                String value = node.attr(key);
                if (value != null) {
                    head.append(' ').append(key).append("=\"").append(value).append('"');
                }
            }
            String body = nullToEmpty(node.attr("open")) + renderChildren(node, vars)
                    + nullToEmpty(node.attr("close"));
            return wrap(head.toString(), body, "END FOREACH");
        }

        private String renderSelectKey(XNode node, Map<String, String> vars) {
            if (!annotate) {
                return "";
            }
            String inner = new Renderer(statementNamespace, location, databaseId, false, -1, false, script)
                    .renderChildren(node, vars);
            StringBuilder head = new StringBuilder("SELECTKEY");
            for (String key : List.of("order", "keyProperty", "keyColumn", "resultType", "statementType")) {
                if (node.attr(key) != null) {
                    head.append(' ').append(key).append('=').append(node.attr(key));
                }
            }
            return comment(head + ": " + SqlText.collapse(inner));
        }

        private String trim(String body, String prefix, List<String> prefixOverrides,
                            String suffix, List<String> suffixOverrides) {
            if (body.trim().isEmpty()) {
                return "";
            }
            String result = body;
            int start = SqlText.firstCodeIndex(result);
            if (start >= 0) {
                String upper = result.substring(start).toUpperCase(Locale.ROOT);
                for (String o : prefixOverrides) {
                    if (upper.startsWith(o)) {
                        result = result.substring(0, start) + result.substring(start + o.trim().length());
                        break;
                    }
                }
            }
            int end = SqlText.lastCodeIndex(result);
            if (end >= 0) {
                String upper = result.substring(0, end + 1).toUpperCase(Locale.ROOT);
                for (String o : suffixOverrides) {
                    String t = o.trim();
                    if (upper.endsWith(o) || (!t.isEmpty() && upper.endsWith(t))) {
                        int len = upper.endsWith(o) ? o.length() : t.length();
                        result = result.substring(0, end + 1 - len) + result.substring(end + 1);
                        break;
                    }
                }
            }
            StringBuilder sb = new StringBuilder();
            if (prefix != null && !prefix.isEmpty()) {
                sb.append(' ').append(prefix).append(' ');
            }
            sb.append(result);
            if (suffix != null && !suffix.isEmpty()) {
                sb.append(' ').append(suffix).append(' ');
            }
            return sb.toString();
        }

        private String wrap(String head, String body, String tail) {
            if (!annotate) {
                return body;
            }
            StringBuilder sb = new StringBuilder();
            append(sb, comment(head));
            append(sb, body);
            append(sb, comment(tail));
            return sb.toString();
        }

        private String comment(String text) {
            return "/*" + text.replace("*/", "* /").replaceAll("\\s+", " ") + "*/";
        }
    }

    /** MyBatis と同じく、断片の間に空白を入れて、語がつながらないようにする。 */
    static void append(StringBuilder sb, String piece) {
        if (piece == null || piece.isEmpty()) {
            return;
        }
        if (sb.length() > 0 && !Character.isWhitespace(sb.charAt(sb.length() - 1))
                && !Character.isWhitespace(piece.charAt(0))) {
            sb.append(' ');
        }
        sb.append(piece);
    }

    private static String qualify(String namespace, String id) {
        return namespace == null || namespace.isEmpty() ? id : namespace + "." + id;
    }

    private static List<String> splitOverrides(String value) {
        List<String> list = new ArrayList<>();
        if (value == null) {
            return list;
        }
        for (String s : value.split("\\|")) {
            if (!s.isEmpty()) {
                list.add(s.toUpperCase(Locale.ROOT));
            }
        }
        return list;
    }

    /** ${名前} を置き換える。値の無い名前はそのまま残す（MyBatis の PropertyParser と同じ）。 */
    private String substitute(String text, Map<String, String> vars) {
        if (text == null) {
            return "";
        }
        if (vars.isEmpty() || !text.contains("${")) {
            return text;
        }
        Matcher m = VARIABLE.matcher(text);
        StringBuilder sb = new StringBuilder();
        while (m.find()) {
            String key = m.group(1).trim();
            String value = vars.get(key);
            if (value == null && defaultValueEnabled) {
                int colon = key.indexOf(':');
                if (colon > 0) {
                    value = vars.getOrDefault(key.substring(0, colon), key.substring(colon + 1));
                }
            }
            m.appendReplacement(sb, Matcher.quoteReplacement(value != null ? value : m.group()));
        }
        m.appendTail(sb);
        return sb.toString();
    }

    private static String attr(XNode node, String key) {
        return nullToEmpty(node.attr(key));
    }

    private static String nullToEmpty(String s) {
        return s == null ? "" : s;
    }
}
