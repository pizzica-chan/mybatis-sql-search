package mybatissqlsearch.web;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import mybatissqlsearch.javasrc.CallGraph;
import mybatissqlsearch.javasrc.JavaSources;
import mybatissqlsearch.javasrc.VariableTracer;
import mybatissqlsearch.model.LoadResult;

/**
 * 読み込んだ世代ごとの呼び出しの木と、${...} の値をたどる部品。大きなプロジェクトでは作るのに時間がかかるので、
 * はじめて使うときに作り、同じ世代のあいだは作り直さない
 */
final class CallGraphCache {

    /**
     * @param deepSummaries 文の位置から、呼び出し元をさかのぼった ${...} ごとの値（文の一覧の札に出す）
     */
    record Entry(long generation, CallGraph graph, VariableTracer tracer,
                 Map<Integer, List<Map<String, Object>>> deepSummaries) {
    }

    private volatile Entry current;
    private final Object lock = new Object();
    /** 裏で作っている世代 */
    private volatile long building = -1;
    /** 裏で作れなかった世代 */
    private volatile long failed = -1;

    /** その世代の木。まだ作っていなければ、ここで作る */
    Entry get(AppState.Snapshot snap) {
        Entry c = current;
        if (c != null && c.generation() == snap.generation()) {
            return c;
        }
        synchronized (lock) {
            c = current;
            if (c != null && c.generation() == snap.generation()) {
                return c;
            }
            // 前の世代の木は、作り直す前に手放す（大きなプロジェクトでは木が大きい）
            current = null;
            LoadResult r = snap.result();
            long started = System.nanoTime();
            JavaSources sources = new JavaSources(r.root(), r.sourceFiles(), w -> { });
            CallGraph g = CallGraph.build(sources, r.sourceFiles(), r.xmlBeans(), n -> { });
            Log.info("呼び出しの木を作りました: Java のソース " + r.sourceFiles().size() + " ファイル、メソッド " + g.size()
                    + " 個、" + (System.nanoTime() - started) / 1_000_000 + " ミリ秒");
            c = new Entry(snap.generation(), g, new VariableTracer(sources), new ConcurrentHashMap<>());
            current = c;
            return c;
        }
    }

    /** その世代の木を作り終えていれば、その木。まだなら null（作り始めはしない） */
    Entry ready(long generation) {
        Entry c = current;
        return c != null && c.generation() == generation ? c : null;
    }

    /** その世代の木を、裏で作れなかったか */
    boolean failed(long generation) {
        return failed == generation;
    }

    /** 木を、裏で作り始める（作っている途中なら何もしない） */
    void startBuild(AppState.Snapshot snap) {
        synchronized (this) {
            if (building == snap.generation()) {
                return;
            }
            building = snap.generation();
        }
        Thread t = new Thread(() -> {
            try {
                get(snap);
            } catch (RuntimeException | Error e) {
                Log.info("呼び出しの木を作れませんでした: " + e);
                failed = snap.generation();
                building = -1;
            }
        }, "call-graph");
        t.setDaemon(true);
        t.start();
    }
}
