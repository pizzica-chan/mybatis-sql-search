package mybatissqlsearch.web;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import mybatissqlsearch.core.Impact;
import mybatissqlsearch.javasrc.CallGraph;
import mybatissqlsearch.javasrc.JavaSources;
import mybatissqlsearch.model.LoadResult;
import mybatissqlsearch.model.SqlStatement;
import mybatissqlsearch.model.SqlVariable;

/** 呼び出しの木（呼び出しの流れのビュー、メソッド）と ${...} の値を、画面に返す JSON の形にする */
final class GraphJson {

    private GraphJson() {
    }

    /** 文の一覧に出す、${...} ごとの値。値の決まらない呼び出し元があれば open を true にする */
    static List<Map<String, Object>> variablesSummary(List<SqlVariable> vars) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (SqlVariable v : vars) {
            Set<String> values = new LinkedHashSet<>();
            boolean open = v.sites().isEmpty();
            boolean trace = false;
            for (SqlVariable.Site site : v.sites()) {
                if (site.kind() == SqlVariable.Kind.CONSTANT) {
                    values.addAll(site.values());
                } else {
                    open = true;
                    trace |= site.kind() == SqlVariable.Kind.PARAMETER;
                }
            }
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("name", v.name());
            m.put("values", List.copyOf(values));
            m.put("open", open);
            if (trace) {
                // 呼び出し元をさかのぼると、値が分かるかもしれない
                m.put("trace", true);
            }
            out.add(m);
        }
        return out;
    }

    static Map<String, Object> variableJson(SqlVariable v) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("name", v.name());
        m.put("param", v.param());
        m.put("note", v.note());
        m.put("sites", v.sites().stream().map(GraphJson::siteJson).toList());
        return m;
    }

    static Map<String, Object> siteJson(SqlVariable.Site s) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("path", s.relativePath().replace('\\', '/'));
        m.put("line", s.line());
        m.put("method", s.method());
        m.put("expr", s.expr());
        m.put("kind", s.kind().name());
        m.put("values", s.values());
        m.put("detail", s.detail());
        if (!s.originPath().isEmpty()) {
            m.put("originPath", s.originPath().replace('\\', '/'));
            m.put("originLine", s.originLine());
        }
        return m;
    }

    /** 呼び出しの流れのビューで、1 つのメソッドについて表示するコードの行数の上限。超えたら呼び出しの行の前後だけにする */
    private static final int MAX_FLOW_LINES = 300;
    /** 呼び出しの流れのビューで、1 つのメソッドについて返す呼び出し元の数の上限 */
    private static final int MAX_FLOW_CALLERS = 100;

    /**
     * 呼び出しの流れの 1 段。method が null なら（フィールドの初期値の中の呼び出しなど）、line の前後の行だけを返す。
     * callee は line の行で呼んでいるメソッドや文の名前で、画面で色を付けるのに使う
     */
    static Map<String, Object> flowNode(CallGraph g, Path file, String relativePath, int line,
                                                CallGraph.Method method, String callee) {
        Map<String, Object> node = new LinkedHashMap<>();
        node.put("path", relativePath.replace('\\', '/'));
        node.put("line", line);
        node.put("callee", callee);
        int from = method == null ? Math.max(1, line - 5) : method.line();
        int to = method == null ? line + 5 : method.endLine();
        if (to - from + 1 > MAX_FLOW_LINES) {
            from = Math.max(from, line - MAX_FLOW_LINES / 2);
            to = Math.min(to, from + MAX_FLOW_LINES - 1);
        }
        try {
            if (Files.size(file) > WebServer.MAX_FILE_BYTES) {
                node.put("error", "ファイルが大きすぎるので表示しません。");
            } else {
                String[] lines = JavaSources.decode(Files.readAllBytes(file)).replace("\r\n", "\n").replace('\r', '\n')
                        .split("\n", -1);
                to = Math.min(to, lines.length);
                from = Math.max(1, Math.min(from, to));
                node.put("start", from);
                node.put("text", String.join("\n", java.util.Arrays.asList(lines).subList(from - 1, to)));
            }
        } catch (IOException e) {
            node.put("error", "ファイルを読み込めません: " + e.getMessage());
        }
        if (method == null) {
            return node;
        }
        Map<String, Object> mm = methodJson(method);
        mm.put("endLine", method.endLine());
        node.put("method", mm);
        node.put("clipped", from > method.line() || to < method.endLine());
        List<Map<String, Object>> callers = new ArrayList<>();
        List<CallGraph.CallSite> sites = g.callersOf(method.id());
        for (CallGraph.CallSite cs : sites.subList(0, Math.min(sites.size(), MAX_FLOW_CALLERS))) {
            Map<String, Object> c = new LinkedHashMap<>();
            c.put("method", methodJson(g.method(cs.from())));
            c.put("line", cs.line());
            if (cs.alternatives() >= 2) {
                c.put("alternatives", cs.alternatives());
            }
            callers.add(c);
        }
        node.put("callers", callers);
        node.put("callerCount", sites.size());
        return node;
    }

    /** さかのぼった呼び出しで渡している値。alternatives は CallGraph.CallSite と同じ */
    record UpSite(SqlVariable.Site site, int alternatives) {
    }

    /**
     * file の line 行を含むメソッドの引数 param に、呼び出し元が渡している値。
     * メソッドか引数が見つからなければ null、呼び出し元が見つからなければ空
     */
    static List<UpSite> upstream(CallGraphCache.Entry c, Path file, int line, String param) {
        CallGraph.Method method = file == null ? null : c.graph().methodAt(file, line);
        if (method == null) {
            return null;
        }
        List<UpSite> out = new ArrayList<>();
        synchronized (c.tracer()) {
            int index = c.tracer().paramIndex(file, line, method.line(), param);
            if (index < 0) {
                return null;
            }
            String simpleType = method.simpleType().substring(method.simpleType().lastIndexOf('.') + 1);
            for (CallGraph.CallSite cs : c.graph().callersOf(method.id())) {
                CallGraph.Method from = c.graph().method(cs.from());
                List<SqlVariable.Site> found = c.tracer().argumentsAt(from.file(), cs.line(), from.displayName(),
                        method.name(), method.name().equals(CallGraph.CONSTRUCTOR), simpleType, method.params(),
                        method.varargs(), index);
                if (found.isEmpty()) {
                    found = List.of(new SqlVariable.Site(from.relativePath(), cs.line(), from.displayName(), "",
                            SqlVariable.Kind.UNKNOWN, List.of(), "呼び出しの式を読み取れないので、値をたどれません。", "", 0));
                }
                for (SqlVariable.Site site : found) {
                    out.add(new UpSite(site, cs.alternatives()));
                }
            }
        }
        return out;
    }

    /** 一覧の札のために、呼び出し元をさかのぼる段数と、1 つの変数でたどる呼び出しの数の上限 */
    private static final int MAX_TRACE_DEPTH = 6;
    private static final int MAX_TRACE_SITES = 300;

    /**
     * 呼び出し元の検索では見つからず、呼び出しの木で見つけた呼び出し（2 つは型の決め方が少し違う）
     */
    static List<Map<String, Object>> graphOnlyCallers(CallGraphCache.Entry c, SqlStatement s) {
        List<Impact.Start> starts = Impact.starts(c.graph(), s);
        List<Map<String, Object>> out = new ArrayList<>();
        Map<Path, String[]> files = new HashMap<>();
        // 呼び出し元の検索で見つけた呼び出しは、starts の先頭に同じ順で入っている
        for (Impact.Start st : starts.subList(Math.min(s.callers().size(), starts.size()), starts.size())) {
            CallGraph.Method m = c.graph().method(st.method());
            String[] lines = files.computeIfAbsent(st.file(), GraphJson::readLines);
            Map<String, Object> cm = new LinkedHashMap<>();
            cm.put("relativePath", st.relativePath());
            cm.put("line", st.line());
            cm.put("method", m.displayName());
            cm.put("code", st.line() >= 1 && st.line() <= lines.length ? lines[st.line() - 1].strip() : "");
            if (!st.via().isEmpty()) {
                cm.put("via", st.via());
            }
            cm.put("methodId", m.id());
            out.add(cm);
        }
        return out;
    }

    /** ファイルの行。大きすぎるファイルと読めないファイルは空 */
    private static String[] readLines(Path file) {
        try {
            if (Files.size(file) > WebServer.MAX_FILE_BYTES) {
                return new String[0];
            }
            return JavaSources.decode(Files.readAllBytes(file)).split("\r\n|\r|\n", -1);
        } catch (IOException e) {
            return new String[0];
        }
    }

    /** さかのぼった値も含めた、${...} ごとの値 */
    static List<Map<String, Object>> deepSummary(CallGraphCache.Entry c, LoadResult r, List<SqlVariable> vars) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (SqlVariable v : vars) {
            Set<String> values = new LinkedHashSet<>();
            Set<String> upValues = new LinkedHashSet<>();
            boolean open = v.sites().isEmpty();
            record Item(SqlVariable.Site site, int depth) {
            }
            java.util.ArrayDeque<Item> queue = new java.util.ArrayDeque<>();
            v.sites().forEach(s -> queue.add(new Item(s, 0)));
            Set<String> seen = new HashSet<>();
            int count = 0;
            while (!queue.isEmpty()) {
                Item item = queue.poll();
                SqlVariable.Site s = item.site();
                if (s.kind() == SqlVariable.Kind.CONSTANT) {
                    values.addAll(s.values());
                    if (item.depth() > 0) {
                        upValues.addAll(s.values());
                    }
                    continue;
                }
                if (s.kind() == SqlVariable.Kind.UNKNOWN) {
                    open = true;
                    continue;
                }
                String key = s.relativePath() + ":" + s.line() + ":" + s.detail();
                if (!seen.add(key)) {
                    continue;
                }
                if (item.depth() >= MAX_TRACE_DEPTH || count >= MAX_TRACE_SITES) {
                    open = true;
                    continue;
                }
                Path file = r.root().resolve(s.relativePath());
                List<UpSite> up = upstream(c, file, s.line(), s.detail());
                if (up == null || up.isEmpty()) {
                    // 呼び出し元が見つからない（API の入口など）。値は外から渡される
                    open = true;
                    continue;
                }
                for (UpSite u : up) {
                    count++;
                    queue.add(new Item(u.site(), item.depth() + 1));
                }
            }
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("name", v.name());
            m.put("values", List.copyOf(values));
            m.put("upValues", List.copyOf(upValues));
            m.put("open", open);
            m.put("deep", true);
            out.add(m);
        }
        return out;
    }

    static Map<String, Object> methodJson(CallGraph.Method m) {
        Map<String, Object> mm = new LinkedHashMap<>();
        mm.put("id", m.id());
        mm.put("name", m.displayName());
        mm.put("type", m.type());
        mm.put("file", m.relativePath());
        mm.put("line", m.line());
        if (m.privateMethod()) {
            mm.put("private", true);
        }
        if (m.entry() != null) {
            Map<String, Object> e = new LinkedHashMap<>();
            e.put("kind", m.entry().kind().name());
            e.put("kindLabel", m.entry().kind().label());
            e.put("label", m.entry().label());
            mm.put("entry", e);
        }
        return mm;
    }
}
