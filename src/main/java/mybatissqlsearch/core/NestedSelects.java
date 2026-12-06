package mybatissqlsearch.core;

import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import mybatissqlsearch.model.Caller;
import mybatissqlsearch.model.SqlStatement;
import mybatissqlsearch.xml.XNode;

/**
 * resultMap のネストした select。{@code <association property="orders" select="findOrders"/>} のように書くと、
 * resultMap を使う文を実行したときに、select に書いた文も実行する。
 * そこで、resultMap を使う文の呼び出し元を、select に書いた文の呼び出し元にも数える。
 */
final class NestedSelects {

    /** mapper XML の 1 ファイル */
    record Xml(Path file, String relativePath, String namespace, XNode root, String[] lines) {
    }

    /** 文 from を実行すると、文 to も実行する。relativePath と line は select を書いた場所 */
    private record Link(String from, String to, String relativePath, int line) {
    }

    /** resultMap の中の select と、ほかの resultMap（extends や resultMap 属性）への参照 */
    private record MapInfo(List<Link> selects, List<String> refs) {
    }

    /** アノテーションは、import せずに完全な名前（@org.apache.ibatis.annotations.ResultMap）でも書ける */
    private static final String PKG = "(?:org\\.apache\\.ibatis\\.annotations\\.)?";
    private static final Pattern RESULT_MAP_ANNOTATION = Pattern.compile("@" + PKG + "ResultMap\\s*\\(([^)]*)\\)");
    private static final Pattern ONE_MANY_SELECT = Pattern.compile(
            "@" + PKG + "(?:One|Many|Arg)\\s*\\([^)]*?select\\s*=\\s*\"([^\"]+)\"");
    private static final Pattern ONE_MANY_RESULT_MAP = Pattern.compile(
            "@" + PKG + "(?:One|Many|Arg)\\s*\\([^)]*?resultMap\\s*=\\s*\"([^\"]+)\"");
    /** @Results(id = "...") で名前を付けた resultMap。ほかのメソッドの @ResultMap からも使える。id は value のあとにも書ける */
    private static final Pattern RESULTS = Pattern.compile("@" + PKG + "Results\\s*\\(");
    private static final Pattern RESULTS_ID = Pattern.compile("(?<![\\w.])id\\s*=\\s*\"([^\"]+)\"");
    private static final Pattern STRING = Pattern.compile("\"([^\"]+)\"");
    /** resultMap の中で select や resultMap を書ける要素 */
    private static final Set<String> NESTING = Set.of("association", "collection", "case", "arg", "idArg");

    private NestedSelects() {
    }

    /**
     * 足した結果。
     *
     * @param callers 文の完全な id から、Java のコードの呼び出し元
     * @param runBy   文の完全な id から、ネストした select でその文を実行する文の完全な id（それを実行する文も含む）
     */
    record Result(Map<String, List<Caller>> callers, Map<String, List<String>> runBy) {
    }

    /**
     * 呼び出し元の一覧に、ネストした select で文を実行する文の呼び出し元を足す。
     *
     * @param callers  文の完全な id から、Java のコードの呼び出し元
     * @param warnings select に書いた文が見つからないときの警告を足す
     */
    static Result addCallers(List<Xml> mappers, List<ResolvedStatement> statements,
                                                Map<String, List<Caller>> callers, List<String> warnings) {
        Map<String, MapInfo> maps = new HashMap<>();
        Map<String, List<String>> usedMaps = new HashMap<>();
        for (Xml x : mappers) {
            for (XNode child : x.root().children()) {
                if (child.isText()) {
                    continue;
                }
                String id = child.attr("id");
                if (id == null) {
                    continue;
                }
                String full = qualify(x.namespace(), id.trim());
                if (child.name().equals("resultMap")) {
                    MapInfo info = new MapInfo(new ArrayList<>(), new ArrayList<>());
                    if (child.attr("extends") != null) {
                        info.refs().add(qualify(x.namespace(), child.attr("extends").trim()));
                    }
                    collect(child, x, full, info);
                    maps.put(full, info);
                } else if (child.name().equals("select") && child.attr("resultMap") != null) {
                    usedMaps.computeIfAbsent(full, k -> new ArrayList<>()).addAll(split(x.namespace(), child.attr("resultMap")));
                }
            }
        }
        // アノテーションの文。@ResultMap("...") と、@One(select = "...") や @Many(select = "...")
        Map<String, List<Link>> direct = new HashMap<>();
        for (ResolvedStatement r : statements) {
            if (r.source() == SqlStatement.Source.XML || r.raw() == null) {
                continue;
            }
            String full = qualify(r.namespace(), r.id());
            Matcher m = RESULT_MAP_ANNOTATION.matcher(r.raw());
            while (m.find()) {
                Matcher s = STRING.matcher(m.group(1));
                while (s.find()) {
                    usedMaps.computeIfAbsent(full, k -> new ArrayList<>()).addAll(split(r.namespace(), s.group(1)));
                }
            }
            Matcher one = ONE_MANY_SELECT.matcher(r.raw());
            List<Link> own = new ArrayList<>();
            while (one.find()) {
                own.add(new Link(full, qualify(r.namespace(), one.group(1).trim()), r.relativePath(), r.startLine()));
            }
            // @One(resultMap = "...") や @Many(resultMap = "...") で使う resultMap
            Matcher nested = ONE_MANY_RESULT_MAP.matcher(r.raw());
            List<String> refs = new ArrayList<>();
            while (nested.find()) {
                refs.addAll(split(r.namespace(), nested.group(1)));
            }
            if (own.isEmpty() && refs.isEmpty()) {
                continue;
            }
            direct.computeIfAbsent(full, k -> new ArrayList<>()).addAll(own);
            usedMaps.computeIfAbsent(full, k -> new ArrayList<>()).addAll(refs);
            Matcher results = RESULTS.matcher(r.raw());
            if (results.find()) {
                Matcher named = RESULTS_ID.matcher(r.raw());
                if (named.find(results.end())) {
                    maps.putIfAbsent(qualify(r.namespace(), named.group(1).trim()), new MapInfo(own, refs));
                }
            }
        }
        Set<String> known = new HashSet<>();
        for (ResolvedStatement r : statements) {
            known.add(qualify(r.namespace(), r.id()));
        }
        // 文から、実行する文へのつながり。to の文から見て、from の文の一覧
        Map<String, List<Link>> runBy = new HashMap<>();
        Set<String> warned = new HashSet<>();
        Set<String> statementIds = new TreeSet<>(usedMaps.keySet());
        statementIds.addAll(direct.keySet());
        for (String from : statementIds) {
            List<Link> links = new ArrayList<>(direct.getOrDefault(from, List.of()));
            Deque<String> queue = new ArrayDeque<>(usedMaps.getOrDefault(from, List.of()));
            Set<String> seen = new HashSet<>();
            while (!queue.isEmpty()) {
                String map = queue.poll();
                MapInfo info = maps.get(map);
                if (info == null || !seen.add(map)) {
                    continue;
                }
                links.addAll(info.selects());
                queue.addAll(info.refs());
            }
            for (Link l : links) {
                if (!known.contains(l.to())) {
                    if (warned.add(l.relativePath() + ":" + l.line())) {
                        warnings.add(l.relativePath() + ":" + l.line() + ": resultMap の select に書いた文が見つかりません: "
                                + l.to());
                    }
                    continue;
                }
                runBy.computeIfAbsent(l.to(), k -> new ArrayList<>()).add(new Link(from, l.to(), l.relativePath(), l.line()));
            }
        }
        if (runBy.isEmpty()) {
            return new Result(callers, Map.of());
        }
        Map<String, List<Caller>> out = new LinkedHashMap<>(callers);
        Map<String, List<String>> runners = new HashMap<>();
        for (String to : runBy.keySet()) {
            List<Caller> list = new ArrayList<>(callers.getOrDefault(to, List.of()));
            List<Caller> added = new ArrayList<>();
            Set<String> where = new HashSet<>();
            for (Caller c : list) {
                where.add(c.relativePath() + ":" + c.line());
            }
            // 文を実行する文をさかのぼり、その文を呼ぶ Java のコードを足す（文 C が文 A を、文 A がこの文を実行する形を含む）
            Deque<String> queue = new ArrayDeque<>();
            Set<String> seen = new HashSet<>(List.of(to));
            for (Link l : runBy.get(to)) {
                queue.add(l.from());
            }
            while (!queue.isEmpty()) {
                String from = queue.poll();
                if (!seen.add(from)) {
                    continue;
                }
                runners.computeIfAbsent(to, k -> new ArrayList<>()).add(from);
                for (Caller c : callers.getOrDefault(from, List.of())) {
                    if (where.add(c.relativePath() + ":" + c.line())) {
                        added.add(new Caller(c.file(), c.relativePath(), c.line(), c.method(), c.code(), from, c.note()));
                    }
                }
                for (Link l : runBy.getOrDefault(from, List.of())) {
                    queue.add(l.from());
                }
            }
            // 足した呼び出し元は、直接の呼び出し元のあとに、ファイルと行の順に並べる
            added.sort(Comparator.comparing(Caller::relativePath).thenComparingInt(Caller::line));
            list.addAll(added);
            out.put(to, List.copyOf(list));
        }
        return new Result(out, runners);
    }

    /**
     * resultMap の中の association、collection、discriminator の case、constructor の arg と idArg をたどって、
     * select と resultMap 属性を集める
     */
    private static void collect(XNode node, Xml x, String map, MapInfo info) {
        for (XNode c : node.children()) {
            if (c.isText()) {
                continue;
            }
            if (NESTING.contains(c.name())) {
                if (c.attr("select") != null && !c.attr("select").isBlank()) {
                    info.selects().add(new Link(map, qualify(x.namespace(), c.attr("select").trim()),
                            x.relativePath(), c.startLine()));
                }
                if (c.attr("resultMap") != null && !c.attr("resultMap").isBlank()) {
                    info.refs().addAll(split(x.namespace(), c.attr("resultMap")));
                }
            }
            collect(c, x, map, info);
        }
    }

    /** resultMap="a,b" のように、カンマで区切って書いた名前 */
    private static List<String> split(String namespace, String names) {
        List<String> out = new ArrayList<>();
        for (String n : names.split(",")) {
            if (!n.isBlank()) {
                out.add(qualify(namespace, n.trim()));
            }
        }
        return out;
    }

    /** 名前に「.」が無ければ、namespace を付ける（MyBatis と同じ） */
    private static String qualify(String namespace, String name) {
        return name.contains(".") || namespace == null || namespace.isEmpty() ? name : namespace + "." + name;
    }
}
