package mybatissqlsearch.web;

import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import mybatissqlsearch.core.MapperScanner;
import mybatissqlsearch.model.LoadResult;

/**
 * 読み込んだ結果と、読み込みの進み具合を持つ。
 *
 * <p>読み込みは 1 本のスレッドで行い、終わったら結果を丸ごと差し替える。
 * 差し替えるたびに世代の番号を増やし、画面は古い世代の番号で文を指定していないかを確かめられる。
 */
final class AppState {

    /** 読み込んだ結果。generation は読み込むたびに 1 ずつ増える。 */
    record Snapshot(LoadResult result, long generation, LocalDateTime loadedAt) {
    }

    private final ExecutorService loader = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "mapper-loader");
        t.setDaemon(true);
        return t;
    });

    private volatile Snapshot snapshot;
    private volatile boolean loading;
    private volatile String progress = "";
    private volatile String loadingFolder;
    private volatile String error;
    private long nextGeneration = 1;

    Snapshot snapshot() {
        return snapshot;
    }

    boolean loading() {
        return loading;
    }

    String progress() {
        return progress;
    }

    String loadingFolder() {
        return loadingFolder;
    }

    String error() {
        return error;
    }

    /** 読み込みを始める。すでに読み込み中なら何もせず false を返す。 */
    synchronized boolean startLoad(Path root, Runnable onSuccess) {
        return startLoad(root, true, onSuccess);
    }

    /** @param traceVariables SQL に残った ${...} の値を、呼び出し元からたどるか */
    synchronized boolean startLoad(Path root, boolean traceVariables, Runnable onSuccess) {
        if (loading) {
            return false;
        }
        loading = true;
        error = null;
        progress = "読み込みを始めています";
        loadingFolder = root.toString();
        loader.execute(() -> {
            try {
                LoadResult result = MapperScanner.load(root, p -> progress = p, traceVariables);
                synchronized (AppState.this) {
                    snapshot = new Snapshot(result, nextGeneration++, LocalDateTime.now());
                }
                onSuccess.run();
            } catch (Throwable e) {
                error = "読み込みに失敗しました: " + e;
                Log.error("読み込みに失敗しました: " + root, e);
            } finally {
                loading = false;
                progress = "";
            }
        });
        return true;
    }
}
