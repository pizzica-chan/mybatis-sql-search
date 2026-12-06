package mybatissqlsearch.core;

import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import mybatissqlsearch.javasrc.CallGraph;
import mybatissqlsearch.model.Caller;
import mybatissqlsearch.model.SqlStatement;

/**
 * 文の影響範囲。文を呼び出しているメソッドから、呼び出し元を入口（API やスケジュールなど）までさかのぼる。
 */
public final class Impact {

    /** さかのぼる呼び出しの深さの上限 */
    public static final int MAX_DEPTH = 15;
    /** 1 つの文からたどるメソッドの数の上限 */
    public static final int MAX_METHODS = 3000;
    /** 経路の数の上限 */
    public static final int MAX_ROUTES = 5000;

    /** 経路の上の端の種類 */
    public enum Top {
        /** 入口のメソッド（API、スケジュール、イベント、main、テスト） */
        ENTRY,
        /** 呼び出し元が見つからないメソッド */
        NO_CALLER,
        /** 深さの上限でたどるのをやめたメソッド */
        DEPTH
    }

    /**
     * 文を呼び出している場所。method はその場所を含むメソッドの番号（メソッドの外なら -1）。
     * via は、resultMap のネストした select でこの文を実行する文（コードが呼ぶのはその文）。直接の呼び出しなら空文字。
     * note は、この文を呼ぶとは限らない呼び出しの理由（{@link Caller#NAMESPACE_UNKNOWN}）。確かな呼び出しなら空文字
     */
    public record Start(int method, int line, Path file, String relativePath, String code, String via, String note) {

        public Start(int method, int line, Path file, String relativePath, String code, String via) {
            this(method, line, file, relativePath, code, via, "");
        }
    }

    public record StatementImpact(int idx, List<Start> starts, boolean truncated) {
    }

    /**
     * 文から経路の上の端までの経路。path は上の端のメソッドから、文を呼び出しているメソッドまでの順。
     * via は、path の最後のメソッドが呼ぶ文で、resultMap のネストした select でこの文を実行するもの。直接呼ぶなら空文字。
     * note は、path の最後のメソッドがこの文を呼ぶとは限らないときの理由（{@link Caller#NAMESPACE_UNKNOWN}）。確かなら空文字
     */
    public record Route(int top, Top kind, int idx, List<Integer> path, String via, String note) {
    }

    /**
     * @param methods たどったメソッドの番号
     */
    public record Result(List<StatementImpact> statements, TreeSet<Integer> methods, List<Route> routes,
                         boolean truncated) {
    }

    private Impact() {
    }

    /** 文を呼び出している場所。呼び出し元の検索で見つけた場所に、呼び出しの木で見つけた場所を足す */
    public static List<Start> starts(CallGraph graph, SqlStatement s) {
        List<Start> starts = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (Caller c : s.callers()) {
            CallGraph.Method m = graph.methodAt(c.file(), c.line());
            starts.add(new Start(m == null ? -1 : m.id(), c.line(), c.file(), c.relativePath(), c.code(), c.via(),
                    c.note()));
            seen.add(c.relativePath() + ":" + c.line());
        }
        // 呼び出し元の検索と呼び出しの木は、型の決め方が少し違う（呼び出しの木は static メソッドの呼び出しなども見る）ので、
        // 呼び出しの木で見つけた呼び出しも足す
        for (CallGraph.CallSite c : graph.callsTo(s.namespace(), s.id())) {
            CallGraph.Method m = graph.method(c.from());
            if (seen.add(m.relativePath() + ":" + c.line())) {
                starts.add(new Start(m.id(), c.line(), m.file(), m.relativePath(), "", ""));
            }
        }
        // resultMap のネストした select でこの文を実行する文も、呼び出しの木で見つけた呼び出しを足す
        for (String via : s.runBy()) {
            int dot = via.lastIndexOf('.');
            for (CallGraph.CallSite c : dot < 0 ? List.<CallGraph.CallSite>of()
                    : graph.callsTo(via.substring(0, dot), via.substring(dot + 1))) {
                CallGraph.Method m = graph.method(c.from());
                if (seen.add(m.relativePath() + ":" + c.line())) {
                    starts.add(new Start(m.id(), c.line(), m.file(), m.relativePath(), "", via));
                }
            }
        }
        return starts;
    }

    /** idxs の文の影響範囲を調べる */
    public static Result analyze(CallGraph graph, List<SqlStatement> all, List<Integer> idxs) {
        List<StatementImpact> statements = new ArrayList<>();
        TreeSet<Integer> reached = new TreeSet<>();
        List<Route> routes = new ArrayList<>();
        boolean truncated = false;
        for (int idx : idxs) {
            SqlStatement s = all.get(idx);
            List<Start> starts = starts(graph, s);
            // 文に近いメソッドから順にたどる。child は、そのメソッドが呼んでいる、文に近い側のメソッド（文を直接呼ぶなら -1）
            Map<Integer, Integer> child = new HashMap<>();
            Map<Integer, Integer> depth = new HashMap<>();
            Deque<Integer> queue = new ArrayDeque<>();
            // 文を呼ぶメソッドから、ネストした select でこの文を実行する文。直接呼ぶ場所があるメソッドは空文字
            Map<Integer, String> viaOf = new HashMap<>();
            // 文を呼ぶメソッドから、この文を呼ぶとは限らない理由。確かに呼ぶ場所があるメソッドは空文字
            Map<Integer, String> noteOf = new HashMap<>();
            for (Start st : starts) {
                if (st.method() >= 0 && (st.via().isEmpty() || !viaOf.containsKey(st.method()))) {
                    viaOf.put(st.method(), st.via());
                }
                if (st.method() >= 0 && (st.note().isEmpty() || !noteOf.containsKey(st.method()))) {
                    noteOf.put(st.method(), st.note());
                }
            }
            for (Start st : starts) {
                if (st.method() >= 0 && !child.containsKey(st.method())) {
                    child.put(st.method(), -1);
                    depth.put(st.method(), 1);
                    queue.add(st.method());
                }
            }
            boolean cut = false;
            while (!queue.isEmpty()) {
                int m = queue.poll();
                reached.add(m);
                List<CallGraph.CallSite> callers = graph.callersOf(m);
                CallGraph.Method method = graph.method(m);
                boolean deepest = depth.get(m) >= MAX_DEPTH;
                Top top = method.entry() != null ? Top.ENTRY : callers.isEmpty() ? Top.NO_CALLER
                        : deepest ? Top.DEPTH : null;
                if (top != null) {
                    if (routes.size() < MAX_ROUTES) {
                        List<Integer> path = path(m, child);
                        int last = path.get(path.size() - 1);
                        routes.add(new Route(m, top, idx, path, viaOf.getOrDefault(last, ""),
                                noteOf.getOrDefault(last, "")));
                    } else {
                        cut = true;
                    }
                }
                // 入口のメソッドも、さらに呼び出し元があればたどる。深さの上限に来たら、入口でもそこでやめる
                if (deepest) {
                    cut |= !callers.isEmpty();
                    continue;
                }
                for (CallGraph.CallSite c : callers) {
                    if (child.containsKey(c.from())) {
                        continue;
                    }
                    if (child.size() >= MAX_METHODS) {
                        cut = true;
                        break;
                    }
                    child.put(c.from(), m);
                    depth.put(c.from(), depth.get(m) + 1);
                    queue.add(c.from());
                }
            }
            truncated |= cut;
            statements.add(new StatementImpact(idx, starts, cut));
        }
        routes.sort(Comparator.comparing((Route r) -> sortKey(graph, r)).thenComparingInt(Route::idx));
        return new Result(statements, reached, routes, truncated);
    }

    private static List<Integer> path(int top, Map<Integer, Integer> child) {
        List<Integer> path = new ArrayList<>();
        for (int m = top; m >= 0; m = child.get(m)) {
            path.add(m);
        }
        return path;
    }

    /** 入口の種類の順、入口の説明の順に並べる */
    private static String sortKey(CallGraph graph, Route r) {
        CallGraph.Method m = graph.method(r.top());
        int kind = m.entry() != null ? m.entry().kind().ordinal() : CallGraph.EntryKind.values().length + r.kind().ordinal();
        String label = m.entry() != null ? m.entry().label() : "";
        return String.format("%02d", kind) + "\u0000" + label + "\u0000" + m.displayName();
    }
}
