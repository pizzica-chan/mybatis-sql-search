package mybatissqlsearch.search;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;
import mybatissqlsearch.model.SqlAnalysis;
import mybatissqlsearch.model.SqlAnalysis.Clause;
import mybatissqlsearch.model.SqlAnalysis.Op;
import mybatissqlsearch.model.SqlStatement;
import mybatissqlsearch.model.SqlVariable;

/**
 * 検索の条件。
 *
 * <p>キーワードの検索では、空白で区切った語をそれぞれ探す。"..." で囲むと空白を含む語句になり、
 * 先頭に - を付けた語は、含まない文を探す。記号の前後の空白の有無は区別しない（a.id=b.id で a.id = b.id も見つかる）。
 *
 * <p>「名前:値」の形の語は、構文解析の結果などで絞り込む条件になる（正規表現の検索では使えない）。
 * 条件は検索語の AND / OR の指定にかかわらず、すべて満たす文だけを残す。値には * と ? のワイルドカードが使え、
 * | で区切るといずれかに一致する文を探す（table:users|accounts）。
 * <ul>
 *   <li>table:名前 … テーブルを使う文。select: / insert: / update: / delete: は、そのテーブルを読む・作る・更新する・削除する文</li>
 *   <li>col:列（column:）… 列を参照する文。「テーブル.列」でも書け、「テーブル.*」はテーブルのどれかの列</li>
 *   <li>where: / join: / group: / having: / order: / set: / value: / selcol: … その句に列を書いた文。
 *       cond: は WHERE・JOIN・HAVING のどれか。col@where,join:列 のように句を並べても書ける</li>
 *   <li>source:xml / annotation / provider / java … 文を書いた場所</li>
 *   <li>db:名前 … databaseId。db:none は databaseId の無い文</li>
 *   <li>parse:ok / parse:ng … SQL を構文解析できた文 / できなかった文</li>
 * </ul>
 */
public final class SearchQuery {

    public enum Mode {
        ALL, ANY, REGEX
    }

    /**
     * 絞り込みの条件。
     *
     * @param values   | で区切った値
     * @param patterns 値ごとの、名前全体に一致させる正規表現
     * @param clauses  列の条件で、列を書いた句。空なら句を問わない
     */
    private record Filter(String kind, List<String> values, List<Pattern> patterns, Set<Clause> clauses,
                          boolean negate) {
    }

    /** テーブルの条件の名前。table のほかはテーブルを読む・作る・更新する・削除する文 */
    private static final List<String> TABLE_KINDS = List.of("table", "select", "insert", "update", "delete");
    /** 句を問わない列の条件の名前 */
    private static final List<String> COLUMN_KINDS = List.of("col", "column");
    /** テーブルと列のほかの条件の名前 */
    private static final List<String> OTHER_KINDS = List.of("source", "db", "parse", "called", "file");
    private static final List<String> FILTER_KINDS = java.util.stream.Stream.of(TABLE_KINDS, COLUMN_KINDS, OTHER_KINDS)
            .flatMap(List::stream).toList();

    /**
     * 句を指定する列の条件の名前と、その句。句が 1 つの名前は、その句の正式な名前を先に、別の書き方（groupby など）を
     * あとに並べる。画面の「条件を組み立てる」は句から条件の名前を作るときに最初の名前を使う
     */
    private static final Map<String, Set<Clause>> CLAUSE_KINDS = clauseKinds();

    private static Map<String, Set<Clause>> clauseKinds() {
        Map<String, Set<Clause>> m = new LinkedHashMap<>();
        m.put("selcol", EnumSet.of(Clause.SELECT));
        m.put("join", EnumSet.of(Clause.JOIN));
        m.put("where", EnumSet.of(Clause.WHERE));
        m.put("group", EnumSet.of(Clause.GROUP));
        m.put("having", EnumSet.of(Clause.HAVING));
        m.put("order", EnumSet.of(Clause.ORDER));
        m.put("set", EnumSet.of(Clause.SET));
        m.put("value", EnumSet.of(Clause.VALUE));
        m.put("cond", EnumSet.of(Clause.WHERE, Clause.JOIN, Clause.HAVING));
        m.put("groupby", EnumSet.of(Clause.GROUP));
        m.put("orderby", EnumSet.of(Clause.ORDER));
        return Collections.unmodifiableMap(m);
    }

    /**
     * 画面に渡す、絞り込みの条件の名前の一覧。画面は検索欄の語が条件かどうかを、この一覧で見分ける。
     * clauseKinds の値は {@link Clause} の名前
     */
    public static Map<String, Object> syntax() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("tableKinds", TABLE_KINDS);
        m.put("columnKinds", COLUMN_KINDS);
        m.put("otherKinds", OTHER_KINDS);
        Map<String, List<String>> clauses = new LinkedHashMap<>();
        CLAUSE_KINDS.forEach((kind, set) -> clauses.put(kind, set.stream().map(Enum::name).toList()));
        m.put("clauseKinds", clauses);
        return m;
    }

    /**
     * @param mode          AND / OR / 正規表現
     * @param caseSensitive 大文字と小文字を区別する
     * @param wholeWord     語の一部には一致させない
     * @param includeIds    namespace・id・ファイル名も検索の対象にする
     * @param types         対象にする文の種類（SELECT など）
     */
    public record Options(Mode mode, boolean caseSensitive, boolean wholeWord, boolean includeIds, Set<String> types) {
    }

    private final Options options;
    private final List<Pattern> includes;
    private final List<Pattern> excludes;
    private final List<Filter> filters;
    /** 絞り込みの条件のテーブル名・列名。詳細の表示で色を付ける。 */
    private final List<Pattern> filterHighlights;

    private SearchQuery(Options options, List<Pattern> includes, List<Pattern> excludes, List<Filter> filters,
                        List<Pattern> filterHighlights) {
        this.options = options;
        this.includes = includes;
        this.excludes = excludes;
        this.filters = filters;
        this.filterHighlights = filterHighlights;
    }

    /** @throws PatternSyntaxException 正規表現として正しくないとき */
    public static SearchQuery compile(String query, Options options) {
        int flags = options.caseSensitive() ? 0 : Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE;
        List<Pattern> includes = new ArrayList<>();
        List<Pattern> excludes = new ArrayList<>();
        List<Filter> filters = new ArrayList<>();
        List<Pattern> highlights = new ArrayList<>();
        String q = query == null ? "" : query.trim();
        if (!q.isEmpty()) {
            if (options.mode() == Mode.REGEX) {
                String regex = options.wholeWord() ? "(?<![\\p{L}\\p{N}_])(?:" + q + ")(?![\\p{L}\\p{N}_])" : q;
                includes.add(Pattern.compile(regex, flags));
            } else {
                for (String term : tokenize(q)) {
                    boolean exclude = term.startsWith("-") && term.length() > 1;
                    String t = exclude ? term.substring(1) : term;
                    Filter filter = parseFilter(t, exclude);
                    if (filter != null) {
                        filters.add(filter);
                        if (!exclude && isNameFilter(filter.kind())) {
                            for (String v : filter.values()) {
                                Pattern h = nameHighlight(filter.kind(), v);
                                if (h != null) {
                                    highlights.add(h);
                                }
                            }
                        }
                        continue;
                    }
                    if (t.startsWith("\"") && t.endsWith("\"") && t.length() >= 2) {
                        t = t.substring(1, t.length() - 1);
                    }
                    if (t.isBlank()) {
                        continue;
                    }
                    Pattern p = Pattern.compile(termToRegex(t.trim(), options.wholeWord()), flags);
                    (exclude ? excludes : includes).add(p);
                }
            }
        }
        return new SearchQuery(options, includes, excludes, filters, highlights);
    }

    private static Filter parseFilter(String term, boolean negate) {
        int colon = term.indexOf(':');
        if (colon <= 0 || colon == term.length() - 1) {
            return null;
        }
        String kind = term.substring(0, colon).toLowerCase(Locale.ROOT);
        Set<Clause> clauses = EnumSet.noneOf(Clause.class);
        int at = kind.indexOf('@');
        if (at >= 0) {
            // col@where,join:列
            String base = kind.substring(0, at);
            if (!COLUMN_KINDS.contains(base)) {
                return null;
            }
            for (String c : kind.substring(at + 1).split(",")) {
                Set<Clause> set = CLAUSE_KINDS.get(c.trim());
                if (set == null) {
                    return null;
                }
                clauses.addAll(set);
            }
            kind = "col";
        } else if (CLAUSE_KINDS.containsKey(kind)) {
            clauses.addAll(CLAUSE_KINDS.get(kind));
            kind = "col";
        } else if (!FILTER_KINDS.contains(kind)) {
            return null;
        }
        String value = term.substring(colon + 1);
        if (value.length() >= 2 && value.startsWith("\"") && value.endsWith("\"")) {
            value = value.substring(1, value.length() - 1);
        }
        if (kind.equals("column")) {
            kind = "col";
        }
        List<String> values = new ArrayList<>();
        List<Pattern> patterns = new ArrayList<>();
        for (String v : value.split("\\|")) {
            if (!v.isBlank()) {
                values.add(v.trim());
                patterns.add(globToPattern(kind.equals("file") ? filePath(v.trim()) : normalizeName(v.trim())));
            }
        }
        if (values.isEmpty()) {
            return null;
        }
        return new Filter(kind, values, patterns, clauses, negate);
    }

    private static boolean isNameFilter(String kind) {
        return !OTHER_KINDS.contains(kind);
    }

    /** テーブル名・列名の * と ? を正規表現にする。大文字と小文字は区別しない。 */
    private static Pattern globToPattern(String glob) {
        StringBuilder sb = new StringBuilder();
        for (char c : glob.toCharArray()) {
            if (c == '*') {
                sb.append(".*");
            } else if (c == '?') {
                sb.append('.');
            } else {
                sb.append(Pattern.quote(String.valueOf(c)));
            }
        }
        return Pattern.compile(sb.toString(), Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    }

    /**
     * SQL の中のテーブル名・列名に色を付ける正規表現（「テーブル.列」は列の部分）。
     * 列の部分がワイルドカードだけ（users.*）ならテーブルの部分に色を付ける。
     * 色を付ける名前がワイルドカードだけ（table:* など）なら、すべての語に色が付くので null を返す。
     */
    private static Pattern nameHighlight(String kind, String value) {
        String v = value;
        int dot = kind.equals("col") ? SqlAnalysis.columnDot(v) : -1;
        if (dot >= 0) {
            v = wildcardOnly(v.substring(dot + 1)) ? v.substring(0, dot) : v.substring(dot + 1);
        }
        if (wildcardOnly(v)) {
            return null;
        }
        StringBuilder sb = new StringBuilder("(?<![\\p{L}\\p{N}_$])");
        for (char c : v.toCharArray()) {
            if (c == '*') {
                sb.append("[\\p{L}\\p{N}_$]*");
            } else if (c == '?') {
                sb.append("[\\p{L}\\p{N}_$]");
            } else {
                sb.append(Pattern.quote(String.valueOf(c)));
            }
        }
        sb.append("(?![\\p{L}\\p{N}_$])");
        return Pattern.compile(sb.toString(), Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    }

    /** * と ? だけでできていて、* を含む（どんな名前にも一致する）か。 */
    private static boolean wildcardOnly(String name) {
        return name.indexOf('*') >= 0 && name.chars().allMatch(c -> c == '*' || c == '?');
    }

    /** ファイルの条件で比べるパス。区切りを / にそろえ、大文字と小文字を区別しない。 */
    static String filePath(String path) {
        return path.replace('\\', '/').toLowerCase(Locale.ROOT);
    }

    /** テーブル名を比べる形にする。引用符を外して小文字にする。 */
    public static String normalizeName(String name) {
        return name == null ? "" : name.replace("`", "").replace("\"", "").replace("[", "").replace("]", "")
                .toLowerCase(Locale.ROOT);
    }

    /**
     * SQL の分からない文（ライブラリが作る文など）が、それらのテーブルを使うとき、この検索に一致しうるか。
     * テーブルの条件（table: や update:）と、テーブルを付けた列の条件（where:users.email）だけを見て、
     * どれかの条件にどのテーブルも一致しなければ false。テーブルを決める条件が無い検索では true
     */
    public boolean mayUseTables(java.util.Collection<String> tables) {
        List<String> names = tables.stream().map(SearchQuery::normalizeName).toList();
        for (Filter f : filters) {
            if (f.negate()) {
                continue;
            }
            switch (f.kind()) {
                case "table", "select", "insert", "update", "delete" -> {
                    if (names.stream().noneMatch(t -> anyNameMatches(f, t))) {
                        return false;
                    }
                }
                case "col" -> {
                    boolean may = false;
                    for (String value : f.values()) {
                        String v = normalizeName(value);
                        int dot = SqlAnalysis.columnDot(v);
                        if (dot < 0) {
                            may = true;
                            break;
                        }
                        Pattern p = globToPattern(v.substring(0, dot));
                        if (names.stream().anyMatch(t -> nameMatches(p, t))) {
                            may = true;
                            break;
                        }
                    }
                    if (!may) {
                        return false;
                    }
                }
                default -> {
                    // source: や called: などは SQL の分からない文には決められないので見ない
                }
            }
        }
        return true;
    }

    public boolean matches(SqlStatement s) {
        return options.types().contains(s.type()) && matchesIgnoringType(s);
    }

    /** 種類の絞り込みを除いた条件で一致するか。種類ごとの件数を数えるのに使う。 */
    public boolean matchesIgnoringType(SqlStatement s) {
        return matchesIgnoringType(s, false);
    }

    /**
     * テーブルと列の条件（table:、update:、col: など。否定の条件は除く）を除いて一致するか。
     * 中で使うテーブルの分からない文（ストアドプロシージャを呼ぶ文）が、この検索に一致しうるかを決めるのに使う
     */
    public boolean matchesIgnoringTables(SqlStatement s) {
        return options.types().contains(s.type()) && matchesIgnoringType(s, true);
    }

    private static boolean isTableFilter(Filter f) {
        return !f.negate() && (TABLE_KINDS.contains(f.kind()) || f.kind().equals("col"));
    }

    private boolean matchesIgnoringType(SqlStatement s, boolean ignoreTables) {
        for (Filter f : filters) {
            if (ignoreTables && isTableFilter(f)) {
                continue;
            }
            if (filterMatches(f, s) == f.negate()) {
                return false;
            }
        }
        String target = s.searchText();
        if (options.includeIds()) {
            target = target + "\n" + s.fullId() + "\n" + s.relativePath();
        }
        for (Pattern p : excludes) {
            if (p.matcher(target).find()) {
                return false;
            }
        }
        if (includes.isEmpty()) {
            return true;
        }
        if (options.mode() == Mode.ANY) {
            for (Pattern p : includes) {
                if (p.matcher(target).find()) {
                    return true;
                }
            }
            return false;
        }
        for (Pattern p : includes) {
            if (!p.matcher(target).find()) {
                return false;
            }
        }
        return true;
    }

    private static boolean filterMatches(Filter f, SqlStatement s) {
        SqlAnalysis a = s.analysis();
        switch (f.kind()) {
            case "table", "select", "insert", "update", "delete" -> {
                Op op = switch (f.kind()) {
                    case "select" -> Op.R;
                    case "insert" -> Op.C;
                    case "update" -> Op.U;
                    case "delete" -> Op.D;
                    default -> null;
                };
                for (Map.Entry<String, Set<Op>> e : a.tables().entrySet()) {
                    if (op != null && !SqlAnalysis.effectiveOps(e.getValue()).contains(op)) {
                        continue;
                    }
                    for (String name : withVariableValues(e.getKey(), s)) {
                        if (anyNameMatches(f, normalizeName(name))) {
                            return true;
                        }
                    }
                }
                return false;
            }
            case "col" -> {
                for (Map.Entry<String, Set<Clause>> e : a.columns().entrySet()) {
                    if ((f.clauses().isEmpty() || !Collections.disjoint(f.clauses(), e.getValue()))
                            && anyColumnMatches(f, normalizeName(e.getKey()))) {
                        return true;
                    }
                }
                return false;
            }
            case "source" -> {
                for (String value : f.values()) {
                    String v = value.toLowerCase(Locale.ROOT);
                    boolean hit = switch (v) {
                        case "xml" -> s.source() == SqlStatement.Source.XML;
                        case "annotation", "anno" -> s.source() == SqlStatement.Source.ANNOTATION;
                        case "provider" -> s.source() == SqlStatement.Source.PROVIDER;
                        case "java" -> s.source() != SqlStatement.Source.XML;
                        default -> false;
                    };
                    if (hit) {
                        return true;
                    }
                }
                return false;
            }
            case "db" -> {
                for (int i = 0; i < f.values().size(); i++) {
                    boolean hit = f.values().get(i).equalsIgnoreCase("none")
                            ? s.databaseId().isEmpty()
                            : f.patterns().get(i).matcher(normalizeName(s.databaseId())).matches();
                    if (hit) {
                        return true;
                    }
                }
                return false;
            }
            case "parse" -> {
                for (String value : f.values()) {
                    String v = value.toLowerCase(Locale.ROOT);
                    if (v.equals("ok") ? a.parsed() : v.equals("ng") && !a.parsed()) {
                        return true;
                    }
                }
                return false;
            }
            case "file" -> {
                String path = filePath(s.relativePath());
                for (int i = 0; i < f.values().size(); i++) {
                    String v = filePath(f.values().get(i));
                    if (path.equals(v) || path.startsWith(v.endsWith("/") ? v : v + "/")
                            || f.patterns().get(i).matcher(path).matches()) {
                        return true;
                    }
                }
                return false;
            }
            case "called" -> {
                for (String value : f.values()) {
                    String v = value.toLowerCase(Locale.ROOT);
                    if (v.equals("yes") ? !s.callers().isEmpty() : v.equals("no") && s.callers().isEmpty()) {
                        return true;
                    }
                }
                return false;
            }
            default -> {
                return false;
            }
        }
    }

    /**
     * テーブルの名前と、名前に残った ${...} に呼び出し元が渡す値（${...} の値をたどった結果で、値の決まるもの）を
     * 入れた名前。FROM ${table} の ${table} に "sales" を渡す呼び出し元があれば、sales でも探せるようにする
     */
    public static List<String> withVariableValues(String table, SqlStatement s) {
        List<String> names = new ArrayList<>(List.of(table));
        if (!table.contains("${") || s.variables().isEmpty()) {
            return names;
        }
        for (SqlVariable v : s.variables()) {
            String placeholder = "${" + v.name() + "}";
            Set<String> values = new LinkedHashSet<>();
            for (SqlVariable.Site site : v.sites()) {
                if (site.kind() == SqlVariable.Kind.CONSTANT) {
                    values.addAll(site.values());
                }
            }
            if (values.isEmpty()) {
                continue;
            }
            List<String> next = new ArrayList<>();
            for (String name : names) {
                if (!name.contains(placeholder)) {
                    next.add(name);
                    continue;
                }
                for (String value : values) {
                    if (next.size() < 200) {
                        next.add(name.replace(placeholder, value));
                    }
                }
            }
            names = next;
        }
        if (!names.contains(table)) {
            names.add(0, table);
        }
        return names;
    }

    private static boolean anyNameMatches(Filter f, String normalized) {
        for (Pattern p : f.patterns()) {
            if (nameMatches(p, normalized)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 列（「テーブル.列」の形）が条件の値のどれかに一致するか。値にテーブルを書かなければ列の名前だけを比べる。
     * 値にテーブルを書いたときは、schema.table の table の部分だけでも一致させる。
     * 値のテーブルがワイルドカードを含まない名前なら、そのテーブルの「*」（SELECT * など）にも一致させる。
     * テーブルを書かない値やワイルドカードのテーブルでは「*」に一致させない（* を使う文がすべて一致してしまうため）。
     */
    private static boolean anyColumnMatches(Filter f, String column) {
        int dot = SqlAnalysis.columnDot(column);
        String table = dot < 0 ? "" : column.substring(0, dot);
        String name = column.substring(dot + 1);
        for (String value : f.values()) {
            String v = normalizeName(value);
            int vdot = SqlAnalysis.columnDot(v);
            if (vdot < 0) {
                if (globToPattern(v).matcher(name).matches()) {
                    return true;
                }
                continue;
            }
            String vtable = v.substring(0, vdot);
            if (!nameMatches(globToPattern(vtable), table)) {
                continue;
            }
            if (globToPattern(v.substring(vdot + 1)).matcher(name).matches()
                    || name.equals("*") && vtable.indexOf('*') < 0 && vtable.indexOf('?') < 0) {
                return true;
            }
        }
        return false;
    }

    /** schema.table の形のテーブル名は、table の部分だけでも一致させる。 */
    private static boolean nameMatches(Pattern p, String normalized) {
        if (p.matcher(normalized).matches()) {
            return true;
        }
        int dot = SqlAnalysis.columnDot(normalized);
        return dot >= 0 && p.matcher(normalized.substring(dot + 1)).matches();
    }

    /** 詳細の表示で色を付ける語の正規表現。 */
    public List<Pattern> highlightPatterns() {
        List<Pattern> all = new ArrayList<>(includes);
        all.addAll(filterHighlights);
        return all;
    }

    /**
     * 文字列の中で検索語に一致する範囲を、開始位置の順に、重なりをまとめて返す。
     * 各要素は {開始, 終了}（終了の位置は含まない）。
     */
    public List<int[]> findRanges(String text) {
        List<int[]> ranges = new ArrayList<>();
        for (Pattern p : highlightPatterns()) {
            Matcher m = p.matcher(text);
            while (m.find()) {
                if (m.end() > m.start()) {
                    ranges.add(new int[] {m.start(), m.end()});
                }
            }
        }
        ranges.sort((a, b) -> a[0] != b[0] ? Integer.compare(a[0], b[0]) : Integer.compare(a[1], b[1]));
        List<int[]> merged = new ArrayList<>();
        for (int[] r : ranges) {
            int[] last = merged.isEmpty() ? null : merged.get(merged.size() - 1);
            if (last != null && r[0] <= last[1]) {
                last[1] = Math.max(last[1], r[1]);
            } else {
                merged.add(new int[] {r[0], r[1]});
            }
        }
        return merged;
    }

    /** 一覧に出す抜き出し。最初の一致の前後を切り出し、その中の一致の範囲を付ける。 */
    public record Snippet(String text, List<int[]> ranges) {
    }

    public Snippet snippet(String text, int before, int after) {
        List<int[]> all = findRanges(text);
        int start = 0;
        int end = Math.min(text.length(), before + after);
        if (!all.isEmpty()) {
            start = Math.max(0, all.get(0)[0] - before);
            end = Math.min(text.length(), all.get(0)[1] + after);
        }
        String prefix = start > 0 ? "…" : "";
        String suffix = end < text.length() ? "…" : "";
        List<int[]> ranges = new ArrayList<>();
        for (int[] r : all) {
            if (r[0] >= start && r[1] <= end) {
                ranges.add(new int[] {r[0] - start + prefix.length(), r[1] - start + prefix.length()});
            }
        }
        return new Snippet(prefix + text.substring(start, end) + suffix, ranges);
    }

    /** 空白で区切る。"..." の中の空白では区切らない。 */
    static List<String> tokenize(String query) {
        List<String> terms = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        boolean quoted = false;
        for (int i = 0; i < query.length(); i++) {
            char c = query.charAt(i);
            if (c == '"') {
                quoted = !quoted;
                current.append(c);
            } else if (Character.isWhitespace(c) && !quoted) {
                if (current.length() > 0) {
                    terms.add(current.toString());
                    current.setLength(0);
                }
            } else {
                current.append(c);
            }
        }
        if (quoted) {
            // 閉じていない "（入力の途中）は、無いものとして探す。"order なら order を探す
            int open = current.lastIndexOf("\"");
            current.deleteCharAt(open);
        }
        if (current.length() > 0) {
            terms.add(current.toString());
        }
        return terms;
    }

    /**
     * 語を正規表現にする。語と語の間の空白は 1 つ以上の空白に、記号の前後は 0 個以上の空白に一致させる。
     */
    static String termToRegex(String term, boolean wholeWord) {
        List<String> tokens = new ArrayList<>();
        List<Boolean> spaceBefore = new ArrayList<>();
        int i = 0;
        boolean pendingSpace = false;
        while (i < term.length()) {
            char c = term.charAt(i);
            if (Character.isWhitespace(c)) {
                pendingSpace = true;
                i++;
                continue;
            }
            int start = i;
            if (isWordChar(c)) {
                while (i < term.length() && isWordChar(term.charAt(i))) {
                    i++;
                }
            } else {
                i++;
            }
            tokens.add(term.substring(start, i));
            spaceBefore.add(pendingSpace);
            pendingSpace = false;
        }
        StringBuilder sb = new StringBuilder();
        if (wholeWord && !tokens.isEmpty() && isWordChar(tokens.get(0).charAt(0))) {
            sb.append("(?<![\\p{L}\\p{N}_])");
        }
        for (int t = 0; t < tokens.size(); t++) {
            String token = tokens.get(t);
            if (t > 0) {
                boolean bothWords = isWordChar(tokens.get(t - 1).charAt(0)) && isWordChar(token.charAt(0));
                sb.append(bothWords && spaceBefore.get(t) ? "\\s+" : "\\s*");
            }
            sb.append(Pattern.quote(token));
        }
        if (wholeWord && !tokens.isEmpty()) {
            String last = tokens.get(tokens.size() - 1);
            if (isWordChar(last.charAt(last.length() - 1))) {
                sb.append("(?![\\p{L}\\p{N}_])");
            }
        }
        return sb.toString();
    }

    private static boolean isWordChar(char c) {
        return Character.isLetterOrDigit(c) || c == '_';
    }
}
