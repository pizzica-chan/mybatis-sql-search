package mybatissqlsearch.web;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.awt.Desktop;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.BindException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;
import mybatissqlsearch.core.Impact;
import mybatissqlsearch.javasrc.CallGraph;
import mybatissqlsearch.javasrc.VariableTracer;
import mybatissqlsearch.javasrc.JavaSources;
import mybatissqlsearch.model.Caller;
import mybatissqlsearch.model.LoadResult;
import mybatissqlsearch.model.SqlAnalysis;
import mybatissqlsearch.model.SqlStatement;
import mybatissqlsearch.model.SqlVariable;
import mybatissqlsearch.search.SearchQuery;

/**
 * 画面（HTML）と API を返す HTTP サーバー。
 *
 * <p>ほかの PC から接続できないように 127.0.0.1 だけで待ち受ける。さらに、同じ PC で開いたほかのサイトから
 * API を呼ばれないように、次の 2 つを確かめる。
 * <ul>
 *   <li>Host ヘッダーが 127.0.0.1 か localhost で、このサーバーのポートであること（DNS リバインディングを防ぐ）</li>
 *   <li>API の要求に、起動ごとに作る合言葉（X-Token ヘッダー）が付いていること。合言葉は画面の HTML に埋め込む。
 *       ほかのサイトは、別のオリジンの HTML を読めず、独自のヘッダーも付けられないので、合言葉を送れない</li>
 * </ul>
 */
final class WebServer {

    static final String APP_ID = "mybatis-sql-search";
    private static final int MAX_HITS = 1000;
    private static final int MAX_TABLE_ROWS = 2000;
    private static final Set<String> ALL_TYPES = Set.of("SELECT", "INSERT", "UPDATE", "DELETE");
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private final HttpServer server;
    private final int port;
    private final String token;
    private final AppState state;
    private final Settings settings;
    private final Runnable onShutdown;

    private WebServer(HttpServer server, AppState state, Settings settings, Runnable onShutdown) {
        this.server = server;
        this.port = server.getAddress().getPort();
        byte[] bytes = new byte[24];
        new SecureRandom().nextBytes(bytes);
        this.token = HexFormat.of().formatHex(bytes);
        this.state = state;
        this.settings = settings;
        this.onShutdown = onShutdown;
    }

    /** preferredPort で待ち受ける。使われていれば、空いているポートを OS に選ばせる。 */
    static WebServer start(int preferredPort, AppState state, Settings settings, Runnable onShutdown)
            throws IOException {
        InetAddress loopback = InetAddress.getLoopbackAddress();
        HttpServer http;
        try {
            http = HttpServer.create(new InetSocketAddress(loopback, preferredPort), 0);
        } catch (BindException e) {
            http = HttpServer.create(new InetSocketAddress(loopback, 0), 0);
        }
        WebServer ws = new WebServer(http, state, settings, onShutdown);
        http.createContext("/", ws::handle);
        http.setExecutor(Executors.newFixedThreadPool(4, r -> {
            Thread t = new Thread(r, "http");
            t.setDaemon(true);
            return t;
        }));
        http.start();
        return ws;
    }

    int port() {
        return port;
    }

    void stop() {
        server.stop(0);
    }

    // ---- 要求の振り分け ----

    private void handle(HttpExchange ex) throws IOException {
        try {
            if (!hostAllowed(ex)) {
                sendText(ex, 403, "text/plain", "Forbidden");
                return;
            }
            String path = ex.getRequestURI().getPath();
            String method = ex.getRequestMethod();
            if (method.equals("GET") && (path.equals("/") || path.equals("/index.html"))) {
                String html = resource("index.html").replace("__TOKEN__", token);
                sendText(ex, 200, "text/html; charset=utf-8", html);
                return;
            }
            if (method.equals("GET") && (path.equals("/app.js") || path.equals("/app.css")
                    || path.equals("/favicon.svg"))) {
                String name = path.substring(1);
                String type = name.endsWith(".js") ? "text/javascript; charset=utf-8"
                        : name.endsWith(".css") ? "text/css; charset=utf-8" : "image/svg+xml";
                sendText(ex, 200, type, resource(name));
                return;
            }
            if (path.equals("/api/ping")) {
                // pid は、stop.bat がアプリの終わりを待つのに使う
                sendJson(ex, 200, Map.of("app", APP_ID, "pid", ProcessHandle.current().pid()));
                return;
            }
            if (!path.startsWith("/api/")) {
                sendText(ex, 404, "text/plain", "Not Found");
                return;
            }
            if (!tokenValid(ex) || !originAllowed(ex)) {
                sendJson(ex, 403, Map.of("error", "この画面は、アプリが開いたタブから操作してください。"));
                return;
            }
            Map<String, String> params = params(ex);
            boolean post = method.equals("POST");
            switch (path) {
                case "/api/state" -> sendJson(ex, 200, stateJson());
                case "/api/search" -> sendJson(ex, 200, search(params));
                case "/api/tables" -> sendJson(ex, 200, tables(params, MAX_TABLE_ROWS));
                case "/api/columns" -> sendJson(ex, 200, columns(params, MAX_TABLE_ROWS));
                case "/api/schema" -> sendJson(ex, 200, schema());
                case "/api/files" -> sendJson(ex, 200, files(params));
                case "/api/file" -> file(ex, params);
                case "/api/source" -> source(ex, params);
                case "/api/definition" -> definition(ex, params);
                case "/api/impact" -> impact(ex, params);
                case "/api/trace" -> trace(ex, params);
                case "/api/flow" -> flow(ex, params);
                case "/api/callers" -> graphCallers(ex, params);
                case "/api/varvalues" -> variableValues(ex, params);
                case "/api/statement" -> statement(ex, params);
                case "/api/warnings" -> warnings(ex);
                case "/api/export" -> export(ex, params);
                case "/api/load" -> requirePost(ex, post, () -> load(ex, params));
                case "/api/choose-folder" -> requirePost(ex, post, () -> chooseFolder(ex, params));
                case "/api/open" -> requirePost(ex, post, () -> open(ex, params));
                case "/api/reveal" -> requirePost(ex, post, () -> reveal(ex, params));
                case "/api/settings" -> requirePost(ex, post, () -> saveSettings(ex, params));
                case "/api/shutdown" -> requirePost(ex, post, () -> shutdown(ex));
                default -> sendJson(ex, 404, Map.of("error", "Not Found"));
            }
        } catch (Exception e) {
            Log.error("要求の処理に失敗しました: " + ex.getRequestURI(), e);
            try {
                sendJson(ex, 500, Map.of("error", "アプリの中でエラーが起きました: " + e));
            } catch (IOException ignored) {
                // 応答を返せないときは何もしない
            }
        } finally {
            ex.close();
        }
    }

    private interface IoAction {
        void run() throws Exception;
    }

    private static void requirePost(HttpExchange ex, boolean post, IoAction action) throws Exception {
        if (!post) {
            sendJson(ex, 405, Map.of("error", "POST で送ってください。"));
            return;
        }
        action.run();
    }

    private boolean hostAllowed(HttpExchange ex) {
        String host = ex.getRequestHeaders().getFirst("Host");
        return host != null && (host.equals("127.0.0.1:" + port) || host.equalsIgnoreCase("localhost:" + port));
    }

    private boolean tokenValid(HttpExchange ex) {
        String given = ex.getRequestHeaders().getFirst("X-Token");
        return given != null && MessageDigest.isEqual(
                given.getBytes(StandardCharsets.UTF_8), token.getBytes(StandardCharsets.UTF_8));
    }

    private boolean originAllowed(HttpExchange ex) {
        String origin = ex.getRequestHeaders().getFirst("Origin");
        return origin == null || origin.equals("http://127.0.0.1:" + port)
                || origin.equalsIgnoreCase("http://localhost:" + port);
    }

    // ---- API ----

    private Map<String, Object> stateJson() {
        Map<String, Object> m = new LinkedHashMap<>();
        AppState.Snapshot snap = state.snapshot();
        m.put("loading", state.loading());
        m.put("progress", state.progress());
        m.put("loadingFolder", state.loadingFolder());
        m.put("error", state.error());
        if (snap != null) {
            LoadResult r = snap.result();
            m.put("generation", snap.generation());
            m.put("root", r.root().toString());
            m.put("statements", r.statements().size());
            m.put("mapperFiles", r.mapperFiles());
            m.put("javaFiles", r.javaFiles());
            long unparsed = r.statements().stream().filter(s -> !s.analysis().parsed()).count();
            m.put("unparsed", unparsed);
            m.put("warnings", r.warnings().size());
            // 読めていない呼び出しと条件。CRUD 表、列の使われ方、影響範囲の上に、結果に入っていないものがあることを出す
            m.put("unresolvedCalls", r.unresolvedCalls().stream().mapToInt(u -> u.callers().size()).sum());
            m.put("exampleClasses", r.exampleClasses());
            m.put("kotlinFiles", r.kotlinFiles());
            m.put("libraries", r.libraries());
            m.put("unreadableFiles", r.unreadableFiles());
            m.put("loadedAt", snap.loadedAt().format(TIME));
        }
        m.put("recentFolders", settings.recentFolders());
        m.put("editorCommand", settings.editorCommand());
        m.put("traceVariables", settings.traceVariables());
        return m;
    }

    private void load(HttpExchange ex, Map<String, String> params) throws IOException {
        String folder = cleanPath(params.getOrDefault("folder", ""));
        if (folder.isEmpty()) {
            sendJson(ex, 400, Map.of("error", "フォルダを指定してください。"));
            return;
        }
        Path root;
        try {
            root = Paths.get(folder).toAbsolutePath().normalize();
        } catch (InvalidPathException e) {
            sendJson(ex, 400, Map.of("error", "フォルダのパスが正しくありません: " + folder));
            return;
        }
        if (!Files.isDirectory(root)) {
            sendJson(ex, 400, Map.of("error", (Files.exists(root)
                    ? "ファイルが指定されています。フォルダを指定してください: " : "フォルダが見つかりません: ") + root));
            return;
        }
        if (!state.startLoad(root, settings.traceVariables(), () -> settings.addRecentFolder(root.toString()))) {
            sendJson(ex, 409, Map.of("error", "前の読み込みがまだ終わっていません。終わってから、もう一度読み込んでください。"));
            return;
        }
        sendJson(ex, 200, stateJson());
    }

    /** エクスプローラーの「パスのコピー」で付く前後の " を取り除く。 */
    static String cleanPath(String s) {
        String t = s.trim();
        if (t.length() >= 2 && t.startsWith("\"") && t.endsWith("\"")) {
            t = t.substring(1, t.length() - 1).trim();
        }
        return t;
    }

    private void chooseFolder(HttpExchange ex, Map<String, String> params) throws Exception {
        String chosen = FolderChooser.choose(cleanPath(params.getOrDefault("current", "")));
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("folder", chosen);
        sendJson(ex, 200, m);
    }

    private Map<String, Object> search(Map<String, String> params) {
        Map<String, Object> m = new LinkedHashMap<>();
        AppState.Snapshot snap = state.snapshot();
        if (snap == null) {
            m.put("generation", 0);
            m.put("total", 0);
            m.put("hits", List.of());
            return m;
        }
        SearchQuery query;
        try {
            query = query(params);
        } catch (PatternSyntaxException e) {
            m.put("generation", snap.generation());
            m.put("error", "正規表現が正しくありません: " + e.getDescription());
            return m;
        }
        m.put("gaps", gaps(snap.result(), query));
        Map<String, Integer> typeCounts = new LinkedHashMap<>();
        for (String t : List.of("SELECT", "INSERT", "UPDATE", "DELETE")) {
            typeCounts.put(t, 0);
        }
        List<SqlStatement> list = snap.result().statements();
        List<Integer> matched = new ArrayList<>();
        for (int i = 0; i < list.size(); i++) {
            SqlStatement s = list.get(i);
            if (!query.matchesIgnoringType(s)) {
                continue;
            }
            typeCounts.merge(s.type(), 1, Integer::sum);
            if (query.matches(s)) {
                matched.add(i);
            }
        }
        // limit=0 なら件数だけを返す（条件を組み立てる画面で、当てはまる文の数を表示するのに使う）
        int limit = MAX_HITS;
        try {
            limit = Math.max(0, Math.min(MAX_HITS, Integer.parseInt(params.getOrDefault("limit", "" + MAX_HITS))));
        } catch (NumberFormatException e) {
            // 数でなければ上限まで返す
        }
        // 上限で切る前に並べ替える。画面で並べ替えると、返した上限の件数の中だけが並ぶ
        if (limit > 0) {
            sortMatches(matched, list, params.getOrDefault("sort", "file"));
        }
        int total = matched.size();
        List<Map<String, Object>> hits = new ArrayList<>();
        for (int i : matched) {
            SqlStatement s = list.get(i);
            if (hits.size() >= limit) {
                break;
            }
            SearchQuery.Snippet snippet = query.snippet(s.searchText(), 40, 100);
            Map<String, Object> h = new LinkedHashMap<>();
            h.put("idx", i);
            h.put("type", s.type());
            h.put("namespace", s.namespace());
            h.put("id", s.id());
            h.put("source", s.source().name());
            h.put("sourceLabel", s.source().label());
            h.put("databaseId", s.databaseId());
            h.put("parsed", s.analysis().parsed());
            h.put("heuristic", s.analysis().heuristic());
            h.put("tables", tablesJson(s.analysis()));
            h.put("file", s.relativePath());
            h.put("line", s.startLine());
            h.put("snippet", snippet.text());
            h.put("ranges", snippet.ranges());
            if (!s.variables().isEmpty()) {
                h.put("vars", variablesSummary(s.variables()));
            }
            hits.add(h);
        }
        m.put("generation", snap.generation());
        m.put("total", total);
        m.put("all", list.size());
        m.put("typeCounts", typeCounts);
        m.put("truncated", total > hits.size());
        m.put("hits", hits);
        return m;
    }

    private static final List<String> TYPE_ORDER = List.of("SELECT", "INSERT", "UPDATE", "DELETE");

    /** 一致した文の番号を、sort の指定（file / id / type）の順に並べ替える。どれも同じ順位ならファイルの順にする。 */
    private static void sortMatches(List<Integer> matched, List<SqlStatement> list, String sort) {
        Comparator<Integer> order = switch (sort) {
            case "id" -> Comparator.comparing((Integer i) -> list.get(i).fullId(), WebServer::compareNatural);
            case "type" -> Comparator.comparingInt((Integer i) -> TYPE_ORDER.indexOf(list.get(i).type()));
            default -> null;
        };
        if (order != null) {
            matched.sort(order.thenComparingInt(i -> i));
        }
    }

    /** 大文字と小文字を区別せず、続いた数字は数として比べる（find2 を find10 より前にする）。 */
    static int compareNatural(String a, String b) {
        int i = 0;
        int j = 0;
        while (i < a.length() && j < b.length()) {
            char x = a.charAt(i);
            char y = b.charAt(j);
            if (Character.isDigit(x) && Character.isDigit(y)) {
                int si = i;
                int sj = j;
                while (i < a.length() && Character.isDigit(a.charAt(i))) {
                    i++;
                }
                while (j < b.length() && Character.isDigit(b.charAt(j))) {
                    j++;
                }
                // 先頭の 0 を除いた桁数で比べ、同じなら文字で比べる（桁数の多い数でもあふれない）
                String nx = a.substring(si, i).replaceFirst("^0+(?=.)", "");
                String ny = b.substring(sj, j).replaceFirst("^0+(?=.)", "");
                int c = nx.length() != ny.length() ? Integer.compare(nx.length(), ny.length()) : nx.compareTo(ny);
                if (c != 0) {
                    return c;
                }
                continue;
            }
            int c = Character.compare(Character.toLowerCase(x), Character.toLowerCase(y));
            if (c != 0) {
                return c;
            }
            i++;
            j++;
        }
        return Integer.compare(a.length() - i, b.length() - j);
    }

    private void statement(HttpExchange ex, Map<String, String> params) throws IOException {
        SqlStatement s = statementOf(ex, params);
        if (s == null) {
            return;
        }
        SearchQuery query;
        try {
            query = query(params);
        } catch (PatternSyntaxException e) {
            query = SearchQuery.compile("", options(params));
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("type", s.type());
        m.put("namespace", s.namespace());
        m.put("id", s.id());
        m.put("fullId", s.fullId());
        m.put("file", s.file().toString());
        m.put("relativePath", s.relativePath());
        m.put("startLine", s.startLine());
        m.put("endLine", s.endLine());
        m.put("source", s.source().name());
        m.put("sourceLabel", s.source().label());
        m.put("databaseId", s.databaseId());
        m.put("notes", s.notes());
        List<Map<String, Object>> callers = new ArrayList<>();
        for (Caller c : s.callers()) {
            Map<String, Object> cm = new LinkedHashMap<>();
            cm.put("relativePath", c.relativePath());
            cm.put("line", c.line());
            cm.put("method", c.method());
            cm.put("code", c.code());
            if (!c.via().isEmpty()) {
                cm.put("via", c.via());
            }
            if (!c.note().isEmpty()) {
                cm.put("note", c.note());
            }
            callers.add(cm);
        }
        // 呼び出しの木で見つけた呼び出しも足す（影響範囲や呼び出しの流れと同じ数にする）。
        // 木ができていなければ、画面が /api/callers で、できたあとに取り直す
        List<Map<String, Object>> more = graphCallers(state.snapshot(), parseLong(params.get("gen"), -1), s);
        if (more == null) {
            m.put("callersPending", true);
        } else {
            callers.addAll(more);
        }
        m.put("callers", callers);
        m.put("variables", s.variables().stream().map(WebServer::variableJson).toList());
        SqlAnalysis a = s.analysis();
        Map<String, Object> analysis = new LinkedHashMap<>();
        analysis.put("parsed", a.parsed());
        analysis.put("heuristic", a.heuristic());
        analysis.put("error", a.error());
        analysis.put("variants", a.variants());
        analysis.put("failed", a.failed());
        analysis.put("tables", tablesJson(a));
        List<Map<String, Object>> cols = new ArrayList<>();
        for (Map.Entry<String, Set<SqlAnalysis.Clause>> e : a.columns().entrySet()) {
            Map<String, Object> c = new LinkedHashMap<>();
            c.put("name", e.getKey());
            c.put("clauses", e.getValue().stream().map(Enum::name).toList());
            cols.add(c);
        }
        analysis.put("columns", cols);
        m.put("analysis", analysis);
        m.put("annotated", textWithRanges(s.annotatedSql(), query));
        m.put("plain", textWithRanges(s.plainSql(), query));
        m.put("raw", textWithRanges(s.rawSource(), query));
        m.put("rawLang", s.source() == SqlStatement.Source.XML ? "xml" : "java");
        sendJson(ex, 200, m);
    }

    /**
     * 検索に一致した文が、列ごとに、どの句でその列を使っているかを、文の数で数えた表。
     * 種類の絞り込みは使わず、検索語と絞り込みの条件だけで数える。
     * table を渡すと、そのテーブルの列だけにする（schema.table の table の部分だけでも一致させる）。
     */
    private Map<String, Object> columns(Map<String, String> params, int limit) {
        Map<String, Object> m = new LinkedHashMap<>();
        AppState.Snapshot snap = state.snapshot();
        if (snap == null) {
            m.put("generation", 0);
            m.put("rows", List.of());
            return m;
        }
        SearchQuery query;
        try {
            query = query(params);
        } catch (PatternSyntaxException e) {
            m.put("generation", snap.generation());
            m.put("error", "正規表現が正しくありません: " + e.getDescription());
            return m;
        }
        m.put("gaps", gaps(snap.result(), query));
        String table = SearchQuery.normalizeName(params.getOrDefault("table", "").trim());
        SqlAnalysis.Clause[] clauses = SqlAnalysis.Clause.values();
        Map<String, String> display = new LinkedHashMap<>();
        Map<String, int[]> counts = new LinkedHashMap<>();
        int statements = 0;
        int unparsed = 0;
        for (SqlStatement s : snap.result().statements()) {
            if (!query.matches(s)) {
                continue;
            }
            statements++;
            if (!s.analysis().parsed()) {
                unparsed++;
            }
            for (Map.Entry<String, Set<SqlAnalysis.Clause>> e : s.analysis().columns().entrySet()) {
                String key = SearchQuery.normalizeName(e.getKey());
                if (!table.isEmpty() && !tableOf(key).equals(table) && !tableOf(key).endsWith("." + table)) {
                    continue;
                }
                display.putIfAbsent(key, e.getKey());
                int[] c = counts.computeIfAbsent(key, k -> new int[clauses.length + 1]);
                for (SqlAnalysis.Clause cl : e.getValue()) {
                    c[cl.ordinal()]++;
                }
                c[clauses.length]++;
            }
        }
        List<Map<String, Object>> rows = new ArrayList<>();
        counts.entrySet().stream()
                .sorted((x, y) -> {
                    int tx = x.getValue()[clauses.length];
                    int ty = y.getValue()[clauses.length];
                    return tx != ty ? Integer.compare(ty, tx) : x.getKey().compareTo(y.getKey());
                })
                .limit(limit)
                .forEach(e -> {
                    Map<String, Object> row = new LinkedHashMap<>();
                    int[] c = e.getValue();
                    row.put("name", display.get(e.getKey()));
                    for (SqlAnalysis.Clause cl : clauses) {
                        row.put(cl.name().toLowerCase(Locale.ROOT), c[cl.ordinal()]);
                    }
                    row.put("total", c[clauses.length]);
                    rows.add(row);
                });
        m.put("generation", snap.generation());
        m.put("statements", statements);
        m.put("unparsed", unparsed);
        m.put("columnCount", counts.size());
        m.put("truncated", counts.size() > rows.size());
        m.put("rows", rows);
        return m;
    }

    private static String tableOf(String column) {
        int dot = column.lastIndexOf('.');
        return dot < 0 ? "" : column.substring(0, dot);
    }

    /** 読み込んだすべての文に出てくるテーブルと、テーブルごとの列。条件を組み立てる画面の候補に使う。 */
    private Map<String, Object> schema() {
        Map<String, Object> m = new LinkedHashMap<>();
        AppState.Snapshot snap = state.snapshot();
        if (snap == null) {
            m.put("generation", 0);
            m.put("tables", List.of());
            return m;
        }
        Map<String, String> display = new java.util.TreeMap<>();
        Map<String, Set<String>> columns = new LinkedHashMap<>();
        for (SqlStatement s : snap.result().statements()) {
            for (String table : s.analysis().tables().keySet()) {
                // FROM ${table} の ${table} に呼び出し元が渡す値も、テーブルの候補にする
                for (String t : SearchQuery.withVariableValues(table, s)) {
                    display.putIfAbsent(SearchQuery.normalizeName(t), t);
                }
            }
            for (String c : s.analysis().columns().keySet()) {
                int dot = c.lastIndexOf('.');
                String t = SearchQuery.normalizeName(c.substring(0, dot));
                if (t.equals("?")) {
                    continue;
                }
                display.putIfAbsent(t, c.substring(0, dot));
                if (c.endsWith(".*")) {
                    // SELECT * などの「*」は列の候補に出さない
                    continue;
                }
                columns.computeIfAbsent(t, k -> new java.util.TreeSet<>(String.CASE_INSENSITIVE_ORDER))
                        .add(c.substring(dot + 1));
            }
        }
        List<Map<String, Object>> tables = new ArrayList<>();
        for (Map.Entry<String, String> e : display.entrySet()) {
            Map<String, Object> t = new LinkedHashMap<>();
            t.put("name", e.getValue());
            t.put("columns", new ArrayList<>(columns.getOrDefault(e.getKey(), Set.of())));
            tables.add(t);
        }
        m.put("generation", snap.generation());
        m.put("tables", tables);
        return m;
    }

    private static List<Map<String, Object>> tablesJson(SqlAnalysis a) {
        List<Map<String, Object>> list = new ArrayList<>();
        for (Map.Entry<String, Set<SqlAnalysis.Op>> e : a.tables().entrySet()) {
            Map<String, Object> t = new LinkedHashMap<>();
            t.put("name", e.getKey());
            t.put("ops", SqlAnalysis.opsLabel(e.getValue()));
            list.add(t);
        }
        return list;
    }

    /**
     * 検索に一致した文が、テーブルごとに、どの操作（C / R / U / D）を何件しているかの表。
     * 種類の絞り込みは使わず、検索語と絞り込みの条件だけで数える。
     */
    private Map<String, Object> tables(Map<String, String> params, int limit) {
        Map<String, Object> m = new LinkedHashMap<>();
        AppState.Snapshot snap = state.snapshot();
        if (snap == null) {
            m.put("generation", 0);
            m.put("rows", List.of());
            return m;
        }
        SearchQuery query;
        try {
            query = query(params);
        } catch (PatternSyntaxException e) {
            m.put("generation", snap.generation());
            m.put("error", "正規表現が正しくありません: " + e.getDescription());
            return m;
        }
        m.put("gaps", gaps(snap.result(), query));
        Map<String, String> display = new LinkedHashMap<>();
        Map<String, int[]> counts = new LinkedHashMap<>();
        int statements = 0;
        int unparsed = 0;
        for (SqlStatement s : snap.result().statements()) {
            if (!query.matches(s)) {
                continue;
            }
            statements++;
            if (!s.analysis().parsed()) {
                unparsed++;
            }
            for (Map.Entry<String, Set<SqlAnalysis.Op>> e : s.analysis().tables().entrySet()) {
                // FROM ${table} の文は、${table} の行と、呼び出し元が渡す値（sales など）の行の両方に数える
                for (String name : SearchQuery.withVariableValues(e.getKey(), s)) {
                    String key = SearchQuery.normalizeName(name);
                    display.putIfAbsent(key, name);
                    int[] c = counts.computeIfAbsent(key, k -> new int[5]);
                    for (SqlAnalysis.Op op : SqlAnalysis.effectiveOps(e.getValue())) {
                        c[op.ordinal()]++;
                    }
                    c[4]++;
                }
            }
        }
        List<Map<String, Object>> rows = new ArrayList<>();
        counts.entrySet().stream()
                .sorted((x, y) -> y.getValue()[4] != x.getValue()[4]
                        ? Integer.compare(y.getValue()[4], x.getValue()[4]) : x.getKey().compareTo(y.getKey()))
                .limit(limit)
                .forEach(e -> {
                    Map<String, Object> row = new LinkedHashMap<>();
                    int[] c = e.getValue();
                    row.put("name", display.get(e.getKey()));
                    row.put("c", c[0]);
                    row.put("r", c[1]);
                    row.put("u", c[2]);
                    row.put("d", c[3]);
                    row.put("total", c[4]);
                    rows.add(row);
                });
        m.put("generation", snap.generation());
        m.put("statements", statements);
        m.put("unparsed", unparsed);
        m.put("tableCount", counts.size());
        m.put("truncated", counts.size() > rows.size());
        m.put("rows", rows);
        return m;
    }

    /**
     * 読み込みで読んだファイルの一覧。ファイルごとに、文の数（文の無いファイルは 0）と、検索に一致した文の数を返す。
     * 左端のファイルの一覧に使う。
     */
    private Map<String, Object> files(Map<String, String> params) {
        Map<String, Object> m = new LinkedHashMap<>();
        AppState.Snapshot snap = state.snapshot();
        if (snap == null) {
            m.put("generation", 0);
            m.put("files", List.of());
            return m;
        }
        SearchQuery query;
        try {
            query = query(params);
        } catch (PatternSyntaxException e) {
            query = null;
        }
        Map<String, int[]> counts = new java.util.TreeMap<>(WebServer::compareNatural);
        // 文の無いファイルも、文の数を 0 にして並べる
        Path root = snap.result().root();
        for (Path f : snap.result().allFiles()) {
            counts.put(root.relativize(f).toString(), new int[2]);
        }
        for (SqlStatement s : snap.result().statements()) {
            int[] c = counts.computeIfAbsent(s.relativePath(), k -> new int[2]);
            c[0]++;
            if (query == null || query.matches(s)) {
                c[1]++;
            }
        }
        List<Map<String, Object>> files = new ArrayList<>();
        for (Map.Entry<String, int[]> e : counts.entrySet()) {
            Map<String, Object> f = new LinkedHashMap<>();
            f.put("path", e.getKey().replace('\\', '/'));
            f.put("total", e.getValue()[0]);
            f.put("hits", e.getValue()[1]);
            files.add(f);
        }
        m.put("generation", snap.generation());
        m.put("files", files);
        return m;
    }

    /** 表示するファイルの大きさの上限 */
    private static final int MAX_FILE_BYTES = 4 * 1024 * 1024;

    /** 文のあるファイルの中身と、そのファイルの文の行の範囲。読み込んだ文のファイルだけを返す。 */
    private void file(HttpExchange ex, Map<String, String> params) throws IOException {
        AppState.Snapshot snap = state.snapshot();
        long gen = parseLong(params.get("gen"), -1);
        if (snap == null || gen != snap.generation()) {
            sendJson(ex, 409, Map.of("error", "stale"));
            return;
        }
        String path = params.getOrDefault("path", "").replace('\\', '/');
        SearchQuery query;
        try {
            query = query(params);
        } catch (PatternSyntaxException e) {
            query = SearchQuery.compile("", options(params));
        }
        List<SqlStatement> list = snap.result().statements();
        List<Map<String, Object>> statements = new ArrayList<>();
        Path file = null;
        for (int i = 0; i < list.size(); i++) {
            SqlStatement s = list.get(i);
            if (!s.relativePath().replace('\\', '/').equals(path)) {
                continue;
            }
            file = s.file();
            Map<String, Object> st = new LinkedHashMap<>();
            st.put("idx", i);
            st.put("type", s.type());
            st.put("id", s.id());
            st.put("source", s.source().name());
            st.put("startLine", s.startLine());
            st.put("endLine", s.endLine());
            st.put("match", query.matches(s));
            statements.add(st);
        }
        if (file == null) {
            sendJson(ex, 404, Map.of("error", "ファイルが見つかりません: " + path));
            return;
        }
        byte[] bytes;
        try {
            if (Files.size(file) > MAX_FILE_BYTES) {
                sendJson(ex, 413, Map.of("error", "ファイルが大きすぎるので表示しません（"
                        + (MAX_FILE_BYTES / 1024 / 1024) + " MB まで）: " + path));
                return;
            }
            bytes = Files.readAllBytes(file);
        } catch (IOException e) {
            sendJson(ex, 500, Map.of("error", "ファイルを読み込めません: " + e.getMessage()));
            return;
        }
        boolean xml = path.toLowerCase(java.util.Locale.ROOT).endsWith(".xml");
        String text = xml ? mybatissqlsearch.core.MapperScanner.decode(bytes)
                : mybatissqlsearch.javasrc.JavaSources.decode(bytes);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("path", path);
        m.put("file", file.toString());
        m.put("lang", xml ? "xml" : "java");
        m.put("content", textWithRanges(text.replace("\r\n", "\n").replace('\r', '\n'), query));
        m.put("statements", statements);
        sendJson(ex, 200, m);
    }

    // ---- 影響範囲 ----

    /** 影響範囲を調べる文の数の上限 */
    private static final int MAX_IMPACT_STATEMENTS = 500;

    private record GraphCache(long generation, CallGraph graph, VariableTracer tracer,
                              Map<Integer, List<Map<String, Object>>> deepSummaries) {
    }

    private volatile GraphCache graphCache;
    private final Object graphLock = new Object();

    /** 呼び出しの木。読み込んだ世代ごとに、はじめて使うときに作る */
    private CallGraph callGraph(AppState.Snapshot snap) {
        return graphCache(snap).graph();
    }

    private GraphCache graphCache(AppState.Snapshot snap) {
        GraphCache c = graphCache;
        if (c != null && c.generation() == snap.generation()) {
            return c;
        }
        synchronized (graphLock) {
            c = graphCache;
            if (c != null && c.generation() == snap.generation()) {
                return c;
            }
            // 前の世代の木は、作り直す前に手放す（大きなプロジェクトでは木が大きい）
            graphCache = null;
            LoadResult r = snap.result();
            long started = System.nanoTime();
            JavaSources sources = new JavaSources(r.root(), r.sourceFiles(), w -> { });
            CallGraph g = CallGraph.build(sources, r.sourceFiles(), r.xmlBeans(), n -> { });
            Log.info("呼び出しの木を作りました: Java のソース " + r.sourceFiles().size() + " ファイル、メソッド " + g.size()
                    + " 個、" + (System.nanoTime() - started) / 1_000_000 + " ミリ秒");
            c = new GraphCache(snap.generation(), g, new VariableTracer(sources), new ConcurrentHashMap<>());
            graphCache = c;
            return c;
        }
    }

    /** 文の一覧に出す、${...} ごとの値。値の決まらない呼び出し元があれば open を true にする */
    private static List<Map<String, Object>> variablesSummary(List<SqlVariable> vars) {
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

    private static Map<String, Object> variableJson(SqlVariable v) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("name", v.name());
        m.put("param", v.param());
        m.put("note", v.note());
        m.put("sites", v.sites().stream().map(WebServer::siteJson).toList());
        return m;
    }

    private static Map<String, Object> siteJson(SqlVariable.Site s) {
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

    /**
     * 呼び出し元のメソッドが引数で受け取った値を、1 段さかのぼる。path の line 行を含むメソッドの、引数 param に
     * 値を渡している呼び出しごとに、渡している値を返す
     */
    private void trace(HttpExchange ex, Map<String, String> params) throws IOException {
        AppState.Snapshot snap = state.snapshot();
        long gen = parseLong(params.get("gen"), -1);
        if (snap == null || gen != snap.generation()) {
            sendJson(ex, 409, Map.of("error", "stale"));
            return;
        }
        String param = params.getOrDefault("param", "");
        if (!IDENTIFIER.matcher(param).matches()) {
            sendJson(ex, 400, Map.of("error", "引数の名前が正しくありません: " + param));
            return;
        }
        Path file = readableFile(snap.result(), params.get("path"));
        int line = (int) parseLong(params.get("line"), 0);
        GraphCache c = graphCache(snap);
        CallGraph.Method method = file == null ? null : c.graph().methodAt(file, line);
        if (method == null) {
            sendJson(ex, 404, Map.of("error", "引数を受け取るメソッドが見つかりません。"));
            return;
        }
        List<UpSite> up = upstream(c, file, line, param);
        if (up == null) {
            sendJson(ex, 404, Map.of("error", method.displayName() + " に引数 " + param + " が見つかりません。"));
            return;
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("method", methodJson(method));
        List<Map<String, Object>> sites = new ArrayList<>();
        for (UpSite u : up) {
            Map<String, Object> sm = siteJson(u.site());
            if (u.alternatives() >= 2) {
                sm.put("alternatives", u.alternatives());
            }
            sites.add(sm);
        }
        m.put("sites", sites);
        sendJson(ex, 200, m);
    }

    /** 呼び出しの流れのビューで、1 つのメソッドについて表示するコードの行数の上限。超えたら呼び出しの行の前後だけにする */
    private static final int MAX_FLOW_LINES = 300;
    /** 呼び出しの流れのビューで、1 つのメソッドについて返す呼び出し元の数の上限 */
    private static final int MAX_FLOW_CALLERS = 100;

    /**
     * 呼び出しの流れのビューの 1 段。idx を渡すと、文を呼び出しているメソッドごとの段を返す。
     * method と line を渡すと、そのメソッドの段（line はそのメソッドの中で、画面で 1 つ上の段に表示するメソッドを呼んでいる行）を返す。
     * 段には、メソッドのコードと、そのメソッドの呼び出し元を入れる
     */
    private void flow(HttpExchange ex, Map<String, String> params) throws IOException {
        AppState.Snapshot snap = state.snapshot();
        long gen = parseLong(params.get("gen"), -1);
        if (snap == null || gen != snap.generation()) {
            sendJson(ex, 409, Map.of("error", "stale"));
            return;
        }
        CallGraph g = callGraph(snap);
        if (params.containsKey("method")) {
            int id = (int) parseLong(params.get("method"), -1);
            if (id < 0 || id >= g.size()) {
                sendJson(ex, 404, Map.of("error", "メソッドが見つかりません。"));
                return;
            }
            CallGraph.Method m = g.method(id);
            int line = (int) parseLong(params.get("line"), m.line());
            sendJson(ex, 200, flowNode(g, m.file(), m.relativePath(), line, m, params.getOrDefault("callee", "")));
            return;
        }
        List<SqlStatement> list = snap.result().statements();
        int idx = (int) parseLong(params.get("idx"), -1);
        if (idx < 0 || idx >= list.size()) {
            sendJson(ex, 404, Map.of("error", "文が見つかりません。"));
            return;
        }
        SqlStatement s = list.get(idx);
        List<Map<String, Object>> starts = new ArrayList<>();
        // 影響範囲と同じく、呼び出しの木で見つけた呼び出しも入れる
        for (Impact.Start st : Impact.starts(g, s)) {
            // resultMap のネストした select で動く文は、コードが呼ぶのは via の文
            String called = st.via().isEmpty() ? s.id() : st.via().substring(st.via().lastIndexOf('.') + 1);
            Map<String, Object> node = flowNode(g, st.file(), st.relativePath(), st.line(),
                    st.method() < 0 ? null : g.method(st.method()), called);
            if (!st.via().isEmpty()) {
                node.put("via", st.via());
            }
            if (!st.note().isEmpty()) {
                node.put("note", st.note());
            }
            starts.add(node);
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("statement", s.fullId());
        m.put("starts", starts);
        sendJson(ex, 200, m);
    }

    /**
     * 呼び出しの流れの 1 段。method が null なら（フィールドの初期値の中の呼び出しなど）、line の前後の行だけを返す。
     * callee は line の行で呼んでいるメソッドや文の名前で、画面で色を付けるのに使う
     */
    private static Map<String, Object> flowNode(CallGraph g, Path file, String relativePath, int line,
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
            if (Files.size(file) > MAX_FILE_BYTES) {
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
    private record UpSite(SqlVariable.Site site, int alternatives) {
    }

    /**
     * file の line 行を含むメソッドの引数 param に、呼び出し元が渡している値。
     * メソッドか引数が見つからなければ null、呼び出し元が見つからなければ空
     */
    private static List<UpSite> upstream(GraphCache c, Path file, int line, String param) {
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
     * 文の一覧の札に出す、${...} ごとの値。引数をそのまま渡している呼び出し元は、呼び出しの木で
     * 呼び出し元をさかのぼり、そこで渡している値も含める。呼び出しの木ができていなければ、作り始めて
     * pending を返す。
     */
    private void variableValues(HttpExchange ex, Map<String, String> params) throws IOException {
        AppState.Snapshot snap = state.snapshot();
        long gen = parseLong(params.get("gen"), -1);
        if (snap == null || gen != snap.generation()) {
            sendJson(ex, 409, Map.of("error", "stale"));
            return;
        }
        // 設定で ${...} の値をたどらないようにしたら、呼び出しの木を作らない（大きなプロジェクトでは重い）
        if (!settings.traceVariables()) {
            sendJson(ex, 200, Map.of("pending", false, "off", true, "vars", Map.of()));
            return;
        }
        GraphCache c = graphCache;
        if (c == null || c.generation() != snap.generation()) {
            if (graphFailed == snap.generation()) {
                // 作れなかった木を、一覧を開き直すたびに作り直さない（影響範囲の画面からは作り直せる）
                sendJson(ex, 200, Map.of("pending", false, "failed", true, "vars", Map.of()));
                return;
            }
            startGraphBuild(snap);
            sendJson(ex, 200, Map.of("pending", true));
            return;
        }
        List<SqlStatement> list = snap.result().statements();
        Map<String, Object> vars = new LinkedHashMap<>();
        for (String part : params.getOrDefault("idxs", "").split(",")) {
            int idx = (int) parseLong(part.strip(), -1);
            if (idx < 0 || idx >= list.size() || vars.containsKey(String.valueOf(idx))) {
                continue;
            }
            vars.put(String.valueOf(idx), c.deepSummaries().computeIfAbsent(idx,
                    i -> deepSummary(c, snap.result(), list.get(i).variables())));
        }
        sendJson(ex, 200, Map.of("pending", false, "vars", vars));
    }

    /** 文の詳細に足す、呼び出しの木で見つけた呼び出し。木ができていなければ pending を返す */
    private void graphCallers(HttpExchange ex, Map<String, String> params) throws IOException {
        SqlStatement s = statementOf(ex, params);
        if (s == null) {
            return;
        }
        List<Map<String, Object>> more = graphCallers(state.snapshot(), parseLong(params.get("gen"), -1), s);
        sendJson(ex, 200, more == null ? Map.of("pending", true) : Map.of("pending", false, "callers", more));
    }

    /**
     * 呼び出し元の検索では見つからず、呼び出しの木で見つけた呼び出し（2 つは型の決め方が少し違う）。
     * 木ができていなければ null を返し、作れるなら裏で作り始める。設定で ${...} の値をたどらないようにしていて
     * 木をまだ作っていないときと、木を作れなかったときは、空のリストを返す
     */
    private List<Map<String, Object>> graphCallers(AppState.Snapshot snap, long gen, SqlStatement s) {
        if (snap == null || snap.generation() != gen) {
            return List.of();
        }
        GraphCache c = graphCache;
        if (c == null || c.generation() != gen) {
            if (!settings.traceVariables() || graphFailed == gen) {
                return List.of();
            }
            startGraphBuild(snap);
            return null;
        }
        List<Impact.Start> starts = Impact.starts(c.graph(), s);
        List<Map<String, Object>> out = new ArrayList<>();
        Map<Path, String[]> files = new HashMap<>();
        // 呼び出し元の検索で見つけた呼び出しは、starts の先頭に同じ順で入っている
        for (Impact.Start st : starts.subList(Math.min(s.callers().size(), starts.size()), starts.size())) {
            CallGraph.Method m = c.graph().method(st.method());
            String[] lines = files.computeIfAbsent(st.file(), WebServer::readLines);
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
            if (Files.size(file) > MAX_FILE_BYTES) {
                return new String[0];
            }
            return JavaSources.decode(Files.readAllBytes(file)).split("\r\n|\r|\n", -1);
        } catch (IOException e) {
            return new String[0];
        }
    }

    private volatile long graphBuilding = -1;
    /** 裏で呼び出しの木を作れなかった世代 */
    private volatile long graphFailed = -1;

    /** 呼び出しの木を、裏で作り始める（作っている途中なら何もしない） */
    private void startGraphBuild(AppState.Snapshot snap) {
        synchronized (this) {
            if (graphBuilding == snap.generation()) {
                return;
            }
            graphBuilding = snap.generation();
        }
        Thread t = new Thread(() -> {
            try {
                graphCache(snap);
            } catch (RuntimeException | Error e) {
                Log.info("呼び出しの木を作れませんでした: " + e);
                graphFailed = snap.generation();
                graphBuilding = -1;
            }
        }, "call-graph");
        t.setDaemon(true);
        t.start();
    }

    /** さかのぼった値も含めた、${...} ごとの値 */
    private static List<Map<String, Object>> deepSummary(GraphCache c, LoadResult r, List<SqlVariable> vars) {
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

    /** 影響範囲を調べる文。検索に一致した文を、ファイルの順に上限まで */
    private static List<Integer> impactStatements(List<SqlStatement> list, SearchQuery query) {
        List<Integer> idxs = new ArrayList<>();
        for (int i = 0; i < list.size(); i++) {
            if (query.matches(list.get(i))) {
                idxs.add(i);
            }
        }
        return idxs;
    }

    /** 検索に一致した文の影響範囲。文を呼び出しているメソッドから、呼び出し元を入口までさかのぼる */
    private void impact(HttpExchange ex, Map<String, String> params) throws IOException {
        AppState.Snapshot snap = state.snapshot();
        long gen = parseLong(params.get("gen"), -1);
        if (snap == null || gen != snap.generation()) {
            sendJson(ex, 409, Map.of("error", "stale"));
            return;
        }
        SearchQuery query;
        try {
            query = query(params);
        } catch (PatternSyntaxException e) {
            sendJson(ex, 400, Map.of("error", "正規表現が正しくありません: " + e.getDescription()));
            return;
        }
        List<SqlStatement> list = snap.result().statements();
        List<Integer> idxs = impactStatements(list, query);
        int total = idxs.size();
        if (idxs.size() > MAX_IMPACT_STATEMENTS) {
            idxs = idxs.subList(0, MAX_IMPACT_STATEMENTS);
        }
        CallGraph g = callGraph(snap);
        Impact.Result r = Impact.analyze(g, list, idxs);

        Map<String, Object> m = new LinkedHashMap<>();
        m.put("generation", snap.generation());
        m.put("statementCount", total);
        m.put("statementsTruncated", total > idxs.size());
        m.put("truncated", r.truncated());
        m.put("maxDepth", Impact.MAX_DEPTH);
        m.put("maxMethods", Impact.MAX_METHODS);
        m.put("maxRoutes", Impact.MAX_ROUTES);
        List<Map<String, Object>> statements = new ArrayList<>();
        for (Impact.StatementImpact si : r.statements()) {
            SqlStatement s = list.get(si.idx());
            Map<String, Object> sm = new LinkedHashMap<>();
            sm.put("idx", si.idx());
            sm.put("type", s.type());
            sm.put("fullId", s.fullId());
            sm.put("file", s.relativePath());
            sm.put("line", s.startLine());
            List<Map<String, Object>> callers = new ArrayList<>();
            for (Impact.Start st : si.starts()) {
                Map<String, Object> c = new LinkedHashMap<>();
                c.put("method", st.method());
                c.put("line", st.line());
                c.put("file", st.relativePath());
                c.put("code", st.code());
                if (!st.via().isEmpty()) {
                    c.put("via", st.via());
                }
                if (!st.note().isEmpty()) {
                    c.put("note", st.note());
                }
                callers.add(c);
            }
            sm.put("callers", callers);
            sm.put("truncated", si.truncated());
            statements.add(sm);
        }
        m.put("statements", statements);
        Map<String, Object> methods = new LinkedHashMap<>();
        for (int id : r.methods()) {
            Map<String, Object> mm = methodJson(g.method(id));
            List<Map<String, Object>> callers = new ArrayList<>();
            for (CallGraph.CallSite c : g.callersOf(id)) {
                callers.add(Map.of("method", c.from(), "line", c.line(), "alternatives", c.alternatives()));
            }
            mm.put("callers", callers);
            methods.put(String.valueOf(id), mm);
        }
        // 経路の上の端のメソッドのうち、たどったメソッドに入っていないもの（呼び出し元の情報は要らない）
        for (Impact.Route route : r.routes()) {
            for (int id : route.path()) {
                methods.computeIfAbsent(String.valueOf(id), k -> methodJson(g.method(id)));
            }
        }
        m.put("methods", methods);
        Map<Integer, Map<String, Object>> tops = new LinkedHashMap<>();
        for (Impact.Route route : r.routes()) {
            Map<String, Object> t = tops.computeIfAbsent(route.top(), k -> {
                Map<String, Object> tm = new LinkedHashMap<>();
                tm.put("method", route.top());
                tm.put("kind", route.kind().name());
                tm.put("routes", new ArrayList<Map<String, Object>>());
                return tm;
            });
            @SuppressWarnings("unchecked")
            List<Map<String, Object>> routes = (List<Map<String, Object>>) t.get("routes");
            Map<String, Object> rm = new LinkedHashMap<>();
            rm.put("idx", route.idx());
            rm.put("path", route.path());
            if (!route.via().isEmpty()) {
                rm.put("via", route.via());
            }
            if (!route.note().isEmpty()) {
                rm.put("note", route.note());
            }
            routes.add(rm);
        }
        m.put("tops", new ArrayList<>(tops.values()));
        m.put("gaps", gaps(snap.result(), query));
        sendJson(ex, 200, m);
    }

    private static Map<String, Object> methodJson(CallGraph.Method m) {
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

    /** 影響範囲の CSV に書く「文から呼び出し元へ」の行の数の上限 */
    static final int MAX_IMPACT_TREE_ROWS = 100_000;

    /**
     * 影響範囲の CSV。前半は入口から文までの経路ごとに 1 行（区分「入口からの経路」）。
     * 後半は文から呼び出し元をさかのぼった木の節ごとに 1 行（区分「文から呼び出し元へ」）
     */
    private String impactCsv(AppState.Snapshot snap, SearchQuery query) {
        List<SqlStatement> list = snap.result().statements();
        List<Integer> idxs = impactStatements(list, query);
        if (idxs.size() > MAX_IMPACT_STATEMENTS) {
            idxs = idxs.subList(0, MAX_IMPACT_STATEMENTS);
        }
        CallGraph g = callGraph(snap);
        return impactCsvText(g, list, Impact.analyze(g, list, idxs));
    }

    /** 影響範囲の CSV の中身 */
    static String impactCsvText(CallGraph g, List<SqlStatement> list, Impact.Result r) {
        StringBuilder sb = new StringBuilder("﻿");
        csvRow(sb, List.of("区分", "文の種類", "文", "文のファイル", "文の行", "段", "メソッド", "メソッドのファイル", "行",
                "入口の種類", "入口", "印", "呼び出しの経路"));
        Set<Integer> withRoute = new HashSet<>();
        for (Impact.Route route : r.routes()) {
            CallGraph.Method top = g.method(route.top());
            SqlStatement s = list.get(route.idx());
            withRoute.add(route.idx());
            String kind = switch (route.kind()) {
                case ENTRY -> top.entry().kind().label();
                case NO_CALLER -> top.privateMethod() ? "呼び出し元が見つからない（private）" : "呼び出し元が見つからない";
                case DEPTH -> "深さの上限（" + Impact.MAX_DEPTH + "）";
            };
            csvRow(sb, List.of(IMPACT_ROUTE, s.type(), s.fullId(), s.relativePath(), Integer.toString(s.startLine()), "",
                    top.displayName(), top.relativePath(), Integer.toString(top.line()), kind,
                    top.entry() == null ? "" : top.entry().label(), route.note(),
                    routeText(g, route.path(), route.via(), s.fullId(), route.note())));
        }
        // 経路が無い文。呼び出し元はあっても、メソッドの外からの呼び出しだけのときや、上限でたどるのをやめたときは分けて書く
        for (Impact.StatementImpact si : r.statements()) {
            if (!withRoute.contains(si.idx())) {
                SqlStatement s = list.get(si.idx());
                csvRow(sb, List.of(IMPACT_ROUTE, s.type(), s.fullId(), s.relativePath(), Integer.toString(s.startLine()), "",
                        "", "", "", si.starts().isEmpty() ? "呼び出し元が見つからない文" : "入口までたどれなかった文", "", "",
                        s.fullId()));
            }
        }
        ImpactTree tree = new ImpactTree(g, r.methods(), sb);
        for (Impact.StatementImpact si : r.statements()) {
            if (!tree.write(list.get(si.idx()), si.starts())) {
                csvRow(sb, List.of(IMPACT_TREE, "", "", "", "", "", "", "", "", "", "", "",
                        "行が多いので、" + String.format("%,d", MAX_IMPACT_TREE_ROWS) + " 行で打ち切りました。"));
                break;
            }
        }
        return sb.toString();
    }

    private static final String IMPACT_ROUTE = "入口からの経路";
    private static final String IMPACT_TREE = "文から呼び出し元へ";

    /**
     * 影響範囲の CSV の「文から呼び出し元へ」の行。画面の木と同じく、文を呼び出しているメソッドから 1 段ずつ呼び出し元をたどる。
     * 1 つの文の木で 2 回目に出てきたメソッドは、行は書くが、その呼び出し元は書かない（同じ枝をくり返し書かない）
     */
    private static final class ImpactTree {
        private final CallGraph g;
        private final Set<Integer> reached;
        private final StringBuilder sb;
        private int rows;

        ImpactTree(CallGraph g, Set<Integer> reached, StringBuilder sb) {
            this.g = g;
            this.reached = reached;
            this.sb = sb;
        }

        /** 文の木を書く。行の数の上限に来たら false */
        boolean write(SqlStatement s, List<Impact.Start> starts) {
            Set<Integer> done = new HashSet<>();
            for (Impact.Start st : starts) {
                if (st.method() < 0) {
                    if (!row(s, 1, "（メソッドの外）", st.relativePath(), st.line(), null, st.note(), st.via(),
                            st.note(), List.of())) {
                        return false;
                    }
                } else if (!node(s, st.method(), st.line(), 0, st.via(), st.note(), new ArrayList<>(), done)) {
                    return false;
                }
            }
            return true;
        }

        /** path は、このメソッドが呼んでいる側の、文に近いメソッドまで（文に近い順） */
        /** note は、文を呼ぶメソッド（1 段目）がこの文を呼ぶとは限らない理由。2 段目からは、1 段目の note */
        private boolean node(SqlStatement s, int id, int line, int alternatives, String via, String note,
                             List<Integer> path, Set<Integer> done) {
            CallGraph.Method m = g.method(id);
            List<CallGraph.CallSite> callers = g.callersOf(id);
            List<String> marks = new ArrayList<>();
            if (path.isEmpty() && !note.isEmpty()) {
                marks.add(note);
            }
            if (alternatives >= 2) {
                marks.add("実装 " + alternatives + " 個");
            }
            boolean expand = false;
            if (path.contains(id)) {
                marks.add("くり返し");
            } else if (!reached.contains(id)) {
                marks.add("上限に来たので、たどっていない");
            } else if (callers.isEmpty()) {
                if (m.entry() == null) {
                    if (m.privateMethod()) {
                        marks.add("private");
                    }
                    marks.add("呼び出し元なし");
                }
            } else if (!done.add(id)) {
                marks.add("呼び出し元は上と同じ");
            } else {
                expand = true;
            }
            List<Integer> chain = new ArrayList<>(path);
            chain.add(id);
            if (!row(s, chain.size(), m.displayName(), m.relativePath(), line, m.entry(), String.join("、", marks), via,
                    note, chain)) {
                return false;
            }
            if (expand) {
                for (CallGraph.CallSite c : callers) {
                    if (!node(s, c.from(), c.line(), c.alternatives(), via, note, chain, done)) {
                        return false;
                    }
                }
            }
            return true;
        }

        private boolean row(SqlStatement s, int depth, String name, String file, int line, CallGraph.Entry entry,
                            String marks, String via, String note, List<Integer> chain) {
            if (rows >= MAX_IMPACT_TREE_ROWS) {
                return false;
            }
            rows++;
            List<Integer> route = new ArrayList<>(chain);
            java.util.Collections.reverse(route);
            String text = route.isEmpty()
                    ? name + (note.isEmpty() ? " → " : " →（" + note + "） ") + (via.isEmpty() ? "" : via + "（resultMap） → ")
                    + s.fullId()
                    : routeText(g, route, via, s.fullId(), note);
            csvRow(sb, List.of(IMPACT_TREE, s.type(), s.fullId(), s.relativePath(), Integer.toString(s.startLine()),
                    Integer.toString(depth), name, file, Integer.toString(line), entry == null ? "" : entry.kind().label(),
                    entry == null ? "" : entry.label(), marks, text));
            return true;
        }
    }

    /**
     * 「A → B → 文」の形の経路。実装が複数あって、実際にその先のメソッドを呼ぶとは限らない呼び出しは
     * 「→（実装 2 個）」と書く。via（resultMap のネストした select でこの文を実行する文）があれば、
     * 「A → B → via（resultMap） → 文」と書く。note は、経路の最後のメソッドが文を呼ぶとは限らない理由で、最後の矢印に
     * 「→（namespace 不明）」のように添える
     */
    static String routeText(CallGraph g, List<Integer> path, String via, String statement, String note) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < path.size(); i++) {
            if (i > 0) {
                int alternatives = 0;
                for (CallGraph.CallSite c : g.callersOf(path.get(i))) {
                    if (c.from() == path.get(i - 1)) {
                        alternatives = Math.max(alternatives, c.alternatives());
                    }
                }
                sb.append(alternatives >= 2 ? " →（実装 " + alternatives + " 個） " : " → ");
            }
            sb.append(g.method(path.get(i)).displayName());
        }
        String arrow = note.isEmpty() ? " → " : " →（" + note + "） ";
        if (!via.isEmpty()) {
            sb.append(arrow).append(via).append("（resultMap）");
            arrow = " → ";
        }
        return sb.append(arrow).append(statement).toString();
    }

    private static Map<String, Object> textWithRanges(String text, SearchQuery query) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("text", text);
        m.put("ranges", query.findRanges(text));
        return m;
    }

    /** idx と gen で指定された文を返す。読み込み直して世代が変わっていたら 409 を返して null を返す。 */
    private SqlStatement statementOf(HttpExchange ex, Map<String, String> params) throws IOException {
        AppState.Snapshot snap = state.snapshot();
        long gen = parseLong(params.get("gen"), -1);
        int idx = (int) parseLong(params.get("idx"), -1);
        if (snap == null || gen != snap.generation()) {
            sendJson(ex, 409, Map.of("error", "stale"));
            return null;
        }
        List<SqlStatement> list = snap.result().statements();
        if (idx < 0 || idx >= list.size()) {
            sendJson(ex, 404, Map.of("error", "文が見つかりません。"));
            return null;
        }
        return list.get(idx);
    }

    private void warnings(HttpExchange ex) throws IOException {
        AppState.Snapshot snap = state.snapshot();
        sendJson(ex, 200, Map.of("warnings", snap == null ? List.of() : snap.result().warnings()));
    }

    private void open(HttpExchange ex, Map<String, String> params) throws IOException {
        SourceTarget t = sourceTarget(ex, params);
        if (t != null) {
            openInEditor(ex, t.file(), t.line());
        }
    }

    /** 1 つの名前から返す文の候補の上限 */
    private static final int MAX_DEFINITION_STATEMENTS = 50;

    /** 語の形。Java の識別子に使える文字だけ */
    private static final Pattern IDENTIFIER = Pattern.compile("[\\p{L}\\p{N}_$]+");

    /**
     * 読み込んだフォルダの中で、画面に表示してよいファイル（読み込みで読んだ XML、Java のソース、properties と、文を書いたファイル）。
     * path は読み込んだフォルダからの相対パス（区切りは / でも \ でもよい）。無ければ null
     */
    private static Path readableFile(LoadResult r, String path) {
        if (path == null || path.isBlank()) {
            return null;
        }
        String want = path.replace('\\', '/');
        for (Path f : r.allFiles()) {
            if (r.root().relativize(f).toString().replace('\\', '/').equals(want)) {
                return f;
            }
        }
        for (SqlStatement s : r.statements()) {
            if (s.relativePath().replace('\\', '/').equals(want)) {
                return s.file();
            }
        }
        return null;
    }

    /**
     * ソースの path の atLine 行に書いた name の定義の候補を返す。
     * メソッドやクラスの宣言に加えて、mapper のメソッドなら、そのメソッドの文を返す
     */
    private void definition(HttpExchange ex, Map<String, String> params) throws IOException {
        AppState.Snapshot snap = state.snapshot();
        long gen = parseLong(params.get("gen"), -1);
        if (snap == null || gen != snap.generation()) {
            sendJson(ex, 409, Map.of("error", "stale"));
            return;
        }
        String name = params.getOrDefault("name", "");
        if (!IDENTIFIER.matcher(name).matches()) {
            sendJson(ex, 400, Map.of("error", "名前が正しくありません: " + name));
            return;
        }
        LoadResult r = snap.result();
        Path file = readableFile(r, params.get("path"));
        int line = (int) parseLong(params.get("atLine"), 0);
        List<CallGraph.Definition> defs = callGraph(snap).definitionsOf(file, line, name);
        List<Map<String, Object>> out = new ArrayList<>();
        Set<Integer> statementIdxs = new LinkedHashSet<>();
        List<SqlStatement> list = r.statements();
        for (CallGraph.Definition d : defs) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("kind", d.kind());
            m.put("label", d.label());
            m.put("path", d.relativePath().replace('\\', '/'));
            m.put("line", d.line());
            out.add(m);
            if (d.kind().equals("method")) {
                for (int i = 0; i < list.size(); i++) {
                    SqlStatement s = list.get(i);
                    if (d.type().equals(s.namespace()) && d.name().equals(s.id())) {
                        statementIdxs.add(i);
                    }
                }
            }
        }
        // ソースから定義が見つからない名前（XML の id など）は、同じ id の文を候補にする
        if (defs.isEmpty()) {
            for (int i = 0; i < list.size() && statementIdxs.size() < MAX_DEFINITION_STATEMENTS; i++) {
                if (name.equals(list.get(i).id())) {
                    statementIdxs.add(i);
                }
            }
        }
        for (int i : statementIdxs) {
            SqlStatement s = list.get(i);
            String ns = s.namespace() == null ? "" : s.namespace();
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("kind", "statement");
            m.put("idx", i);
            m.put("label", ns.substring(ns.lastIndexOf('.') + 1) + "." + s.id() + "（" + s.type() + "）");
            m.put("path", s.relativePath().replace('\\', '/'));
            m.put("line", s.startLine());
            out.add(m);
        }
        sendJson(ex, 200, Map.of("name", name, "definitions", out));
    }

    /** 開くファイルと行。relativePath は読み込んだフォルダからのパス */
    private record SourceTarget(Path file, String relativePath, int line) {
    }

    /**
     * 開くファイルと行を、パラメーターから決める。決められなければ、エラーを返して null。
     *
     * <ul>
     *   <li>method: 影響範囲に出したメソッド。line を渡すと、宣言の行の代わりにその行。
     *       開けるのは、呼び出しの木を作った世代のメソッドのファイルだけ</li>
     *   <li>idx と caller: 文の、その番号の呼び出し元</li>
     *   <li>idx だけ: 文を書いたファイル</li>
     *   <li>path: 読み込みで読んだファイル（XML、Java のソース、properties）。line を渡すと、その行</li>
     * </ul>
     */
    private SourceTarget sourceTarget(HttpExchange ex, Map<String, String> params) throws IOException {
        if (params.containsKey("path")) {
            AppState.Snapshot snap = state.snapshot();
            long gen = parseLong(params.get("gen"), -1);
            if (snap == null || gen != snap.generation()) {
                sendJson(ex, 409, Map.of("error", "stale"));
                return null;
            }
            Path file = readableFile(snap.result(), params.get("path"));
            if (file == null) {
                sendJson(ex, 404, Map.of("error", "ファイルが見つかりません: " + params.get("path")));
                return null;
            }
            int line = (int) parseLong(params.get("line"), 1);
            return new SourceTarget(file, snap.result().root().relativize(file).toString(), Math.max(1, line));
        }
        if (params.containsKey("method")) {
            AppState.Snapshot snap = state.snapshot();
            GraphCache c = graphCache;
            long gen = parseLong(params.get("gen"), -1);
            if (snap == null || gen != snap.generation() || c == null || c.generation() != gen) {
                sendJson(ex, 409, Map.of("error", "stale"));
                return null;
            }
            int id = (int) parseLong(params.get("method"), -1);
            if (id < 0 || id >= c.graph().size()) {
                sendJson(ex, 404, Map.of("error", "メソッドが見つかりません。"));
                return null;
            }
            CallGraph.Method m = c.graph().method(id);
            int line = (int) parseLong(params.get("line"), m.line());
            return new SourceTarget(m.file(), m.relativePath(), line > 0 ? line : m.line());
        }
        SqlStatement s = statementOf(ex, params);
        if (s == null) {
            return null;
        }
        if (!params.containsKey("caller")) {
            return new SourceTarget(s.file(), s.relativePath(), s.startLine());
        }
        int caller = (int) parseLong(params.get("caller"), -1);
        if (caller < 0 || caller >= s.callers().size()) {
            sendJson(ex, 404, Map.of("error", "呼び出し元が見つかりません。"));
            return null;
        }
        Caller c = s.callers().get(caller);
        return new SourceTarget(c.file(), c.relativePath(), c.line());
    }

    /**
     * 呼び出し元や影響範囲のメソッドのファイルの中身を返す（画面のダイアログで表示する）。
     * 返すのは、open と同じパラメーターで決まる、読み込んだフォルダの中のファイルだけ。
     */
    private void source(HttpExchange ex, Map<String, String> params) throws IOException {
        SourceTarget t = sourceTarget(ex, params);
        if (t == null) {
            return;
        }
        byte[] bytes;
        try {
            if (Files.size(t.file()) > MAX_FILE_BYTES) {
                sendJson(ex, 413, Map.of("error", "ファイルが大きすぎるので表示しません（"
                        + (MAX_FILE_BYTES / 1024 / 1024) + " MB まで）: " + t.relativePath()));
                return;
            }
            bytes = Files.readAllBytes(t.file());
        } catch (IOException e) {
            sendJson(ex, 500, Map.of("error", "ファイルを読み込めません: " + e.getMessage()));
            return;
        }
        boolean xml = t.file().toString().toLowerCase(Locale.ROOT).endsWith(".xml");
        String text = xml ? mybatissqlsearch.core.MapperScanner.decode(bytes) : JavaSources.decode(bytes);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("path", t.relativePath().replace('\\', '/'));
        m.put("file", t.file().toString());
        // properties は色を付けずに表示する
        boolean java = t.file().toString().toLowerCase(Locale.ROOT).endsWith(".java");
        m.put("lang", xml ? "xml" : java ? "java" : "text");
        m.put("line", t.line());
        m.put("text", text.replace("\r\n", "\n").replace('\r', '\n'));
        sendJson(ex, 200, m);
    }

    private void openInEditor(HttpExchange ex, Path file, int line) throws IOException {
        String template = settings.editorCommand();
        try {
            if (template.isBlank()) {
                Desktop.getDesktop().open(file.toFile());
            } else {
                List<String> command = EditorCommand.build(template, file.toString(), line);
                new ProcessBuilder(command).start();
            }
            sendJson(ex, 200, Map.of("ok", true));
        } catch (Exception e) {
            Log.error("ファイルを開けませんでした: " + file, e);
            String hint = template.isBlank()
                    ? "拡張子（.xml や .java）に関連付けたアプリが無い可能性があります。設定でエディタのコマンドを指定してください。"
                    : "設定したエディタのコマンドを確かめてください。";
            sendJson(ex, 500, Map.of("error", "ファイルを開けませんでした: " + e.getMessage() + "\n" + hint));
        }
    }

    private void reveal(HttpExchange ex, Map<String, String> params) throws IOException {
        SqlStatement s = statementOf(ex, params);
        if (s == null) {
            return;
        }
        try {
            new ProcessBuilder("explorer.exe", "/select," + s.file().toAbsolutePath()).start();
            sendJson(ex, 200, Map.of("ok", true));
        } catch (Exception e) {
            sendJson(ex, 500, Map.of("error", "エクスプローラーを起動できませんでした: " + e.getMessage()));
        }
    }

    private void saveSettings(HttpExchange ex, Map<String, String> params) throws IOException {
        if (params.containsKey("editorCommand")) {
            settings.setEditorCommand(params.get("editorCommand"));
        }
        if (params.containsKey("traceVariables")) {
            settings.setTraceVariables(Boolean.parseBoolean(params.get("traceVariables")));
        }
        sendJson(ex, 200, stateJson());
    }

    private void export(HttpExchange ex, Map<String, String> params) throws IOException {
        AppState.Snapshot snap = state.snapshot();
        if (snap == null) {
            sendJson(ex, 409, Map.of("error", "フォルダを読み込んでから出力してください。"));
            return;
        }
        SearchQuery query;
        try {
            query = query(params);
        } catch (PatternSyntaxException e) {
            sendJson(ex, 400, Map.of("error", "正規表現が正しくありません: " + e.getDescription()));
            return;
        }
        String kind = params.getOrDefault("kind", "statements");
        if (kind.equals("impact")) {
            sendText(ex, 200, "text/csv; charset=utf-8", impactCsv(snap, query));
            return;
        }
        if (kind.equals("tables") || kind.equals("columns")) {
            sendText(ex, 200, "text/csv; charset=utf-8", kind.equals("tables")
                    ? tablesCsv(params) : columnsCsv(params));
            return;
        }
        StringBuilder sb = new StringBuilder("\uFEFF");
        csvRow(sb, List.of("種類", "namespace", "id", "databaseId", "書いた場所", "テーブル（操作）", "列（句）",
                "構文解析", "ファイル", "行", "SQL"));
        List<SqlStatement> list = snap.result().statements();
        List<Integer> matched = new ArrayList<>();
        for (int i = 0; i < list.size(); i++) {
            if (query.matches(list.get(i))) {
                matched.add(i);
            }
        }
        sortMatches(matched, list, params.getOrDefault("sort", "file"));
        for (int i : matched) {
            SqlStatement s = list.get(i);
            SqlAnalysis a = s.analysis();
            String parse = a.parsed() ? (a.failed() > 0 ? "一部の分岐で失敗: " + a.error() : "OK")
                    : a.heuristic() ? "失敗（テーブルは推定）: " + a.error() : a.error();
            csvRow(sb, List.of(s.type(), s.namespace(), s.id(), s.databaseId(), s.source().label(), s.tables(),
                    a.columnsLabel(), parse, s.relativePath(),
                    Integer.toString(s.startLine()), s.plainSql()));
        }
        sendText(ex, 200, "text/csv; charset=utf-8", sb.toString());
    }

    /** CRUD 表の CSV。画面と同じく、名前の絞り込み（filter）と並べ替え（rowSort、desc）を使い、行数の上限は設けない。 */
    private String tablesCsv(Map<String, String> params) {
        StringBuilder sb = new StringBuilder("\uFEFF");
        csvRow(sb, List.of("テーブル", "C（作る）", "R（読む）", "U（更新する）", "D（削除する）", "文"));
        for (Map<String, Object> row : tableRows(tables(params, Integer.MAX_VALUE), params)) {
            csvRow(sb, List.of(String.valueOf(row.get("name")), String.valueOf(row.get("c")),
                    String.valueOf(row.get("r")), String.valueOf(row.get("u")), String.valueOf(row.get("d")),
                    String.valueOf(row.get("total"))));
        }
        return sb.toString();
    }

    /** 列の使われ方の表の CSV。テーブル（table）、名前の絞り込み、並べ替えは画面と同じ。 */
    private String columnsCsv(Map<String, String> params) {
        StringBuilder sb = new StringBuilder("\uFEFF");
        csvRow(sb, List.of("列", "SELECT", "JOIN", "WHERE", "GROUP BY", "HAVING", "ORDER BY",
                "SET（書き込む列）", "値（書き込む式）", "ほかの句", "文"));
        for (Map<String, Object> row : tableRows(columns(params, Integer.MAX_VALUE), params)) {
            List<String> cells = new ArrayList<>();
            cells.add(String.valueOf(row.get("name")));
            for (String k : List.of("select", "join", "where", "group", "having", "order", "set", "value", "other",
                    "total")) {
                cells.add(String.valueOf(row.get(k)));
            }
            csvRow(sb, cells);
        }
        return sb.toString();
    }

    /** 表の行に、画面と同じ名前の絞り込み（含むかどうか、大文字と小文字は区別しない）と並べ替えを当てる。 */
    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> tableRows(Map<String, Object> table, Map<String, String> params) {
        if (table.containsKey("error")) {
            throw new IllegalArgumentException(String.valueOf(table.get("error")));
        }
        String filter = params.getOrDefault("filter", "").trim().toLowerCase(Locale.ROOT);
        List<Map<String, Object>> rows = new ArrayList<>();
        for (Map<String, Object> row : (List<Map<String, Object>>) table.getOrDefault("rows", List.of())) {
            if (filter.isEmpty() || String.valueOf(row.get("name")).toLowerCase(Locale.ROOT).contains(filter)) {
                rows.add(row);
            }
        }
        String key = params.getOrDefault("rowSort", "total");
        boolean desc = !"0".equals(params.getOrDefault("desc", "1"));
        Comparator<Map<String, Object>> byName = (a, b) ->
                compareNatural(String.valueOf(a.get("name")), String.valueOf(b.get("name")));
        Comparator<Map<String, Object>> order = key.equals("name") || !rows.isEmpty() && !(rows.get(0).get(key)
                instanceof Integer) ? byName : Comparator.comparingInt(r -> (Integer) r.get(key));
        rows.sort((desc ? order.reversed() : order).thenComparing(byName));
        return rows;
    }

    static void csvRow(StringBuilder sb, List<String> cells) {
        for (int i = 0; i < cells.size(); i++) {
            if (i > 0) {
                sb.append(',');
            }
            String c = csvSafe(cells.get(i)).replace("\r\n", "\n").replace("\n", "\r\n");
            sb.append('"').append(c.replace("\"", "\"\"")).append('"');
        }
        sb.append("\r\n");
    }

    /**
     * Excel が数式として扱う文字（= + - @、タブ、CR）で始まる値の先頭に ' を付ける（CSV インジェクションの対策）。
     * 引用符で囲んでも Excel は数式として扱うので、囲むだけでは防げない。
     */
    static String csvSafe(String value) {
        if (value.isEmpty()) {
            return value;
        }
        char c = value.charAt(0);
        return c == '=' || c == '+' || c == '-' || c == '@' || c == '\t' || c == '\r' ? "'" + value : value;
    }

    private void shutdown(HttpExchange ex) throws IOException {
        sendJson(ex, 200, Map.of("ok", true));
        Thread t = new Thread(() -> {
            try {
                Thread.sleep(300);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
            onShutdown.run();
        }, "shutdown");
        t.start();
    }

    // ---- 検索条件 ----

    /**
     * この検索の結果に入っていないかもしれないもの。ライブラリが作る文（libraries）と、SQL の見つからない mapper の
     * 呼び出しの数（unresolvedCalls）。MyBatis-Plus のようにテーブルを推定できるものは検索のテーブルの条件と
     * 一致するときだけ数える。推定できないものはいつも数える
     */
    static Map<String, Object> gaps(LoadResult r, SearchQuery query) {
        Map<String, mybatissqlsearch.model.LibraryType> typeOf = new HashMap<>();
        java.util.Set<String> libraries = new java.util.TreeSet<>();
        for (mybatissqlsearch.model.LibraryType t : r.libraryTypes()) {
            typeOf.put(t.type(), t);
            if (t.tables() == null || query.mayUseTables(t.tables())) {
                libraries.add(t.library());
            }
        }
        int calls = 0;
        for (mybatissqlsearch.model.UnresolvedCall u : r.unresolvedCalls()) {
            // ライブラリが作る文（selectById など）の呼び出しだけ、テーブルが分かる。mapper に書いたメソッドは分からない
            mybatissqlsearch.model.LibraryType t = u.stringId() ? null : typeOf.get(u.namespace());
            List<String> tables = t != null && t.generatedMethods().contains(u.method()) ? t.tables() : null;
            if (tables == null || query.mayUseTables(tables)) {
                calls += u.callers().size();
            }
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("libraries", new ArrayList<>(libraries));
        m.put("unresolvedCalls", calls);
        return m;
    }

    static SearchQuery query(Map<String, String> params) {
        return SearchQuery.compile(params.getOrDefault("q", ""), options(params));
    }

    static SearchQuery.Options options(Map<String, String> params) {
        SearchQuery.Mode mode = switch (params.getOrDefault("mode", "all")) {
            case "any" -> SearchQuery.Mode.ANY;
            case "regex" -> SearchQuery.Mode.REGEX;
            default -> SearchQuery.Mode.ALL;
        };
        Set<String> types = new LinkedHashSet<>();
        String typeParam = params.get("types");
        if (typeParam == null) {
            types.addAll(ALL_TYPES);
        } else {
            for (String t : typeParam.split(",")) {
                String u = t.trim().toUpperCase(Locale.ROOT);
                if (ALL_TYPES.contains(u)) {
                    types.add(u);
                }
            }
        }
        return new SearchQuery.Options(mode, "1".equals(params.get("case")), "1".equals(params.get("word")),
                "1".equals(params.get("ids")), types);
    }

    // ---- 入出力 ----

    private static Map<String, String> params(HttpExchange ex) throws IOException {
        Map<String, String> m = new LinkedHashMap<>();
        parseForm(ex.getRequestURI().getRawQuery(), m);
        if (ex.getRequestMethod().equals("POST")) {
            try (InputStream in = ex.getRequestBody()) {
                byte[] body = in.readNBytes(1024 * 1024);
                parseForm(new String(body, StandardCharsets.UTF_8), m);
            }
        }
        return m;
    }

    private static void parseForm(String raw, Map<String, String> into) {
        if (raw == null || raw.isEmpty()) {
            return;
        }
        for (String pair : raw.split("&")) {
            if (pair.isEmpty()) {
                continue;
            }
            int eq = pair.indexOf('=');
            String k = eq < 0 ? pair : pair.substring(0, eq);
            String v = eq < 0 ? "" : pair.substring(eq + 1);
            into.put(URLDecoder.decode(k, StandardCharsets.UTF_8), URLDecoder.decode(v, StandardCharsets.UTF_8));
        }
    }

    private static long parseLong(String s, long fallback) {
        try {
            return s == null ? fallback : Long.parseLong(s);
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    private static String resource(String name) throws IOException {
        try (InputStream in = WebServer.class.getResourceAsStream("/web/" + name)) {
            if (in == null) {
                throw new IOException("リソースがありません: " + name);
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private static void sendJson(HttpExchange ex, int status, Object body) throws IOException {
        sendText(ex, status, "application/json; charset=utf-8", Json.write(body));
    }

    private static void sendText(HttpExchange ex, int status, String contentType, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        var h = ex.getResponseHeaders();
        h.set("Content-Type", contentType);
        h.set("Cache-Control", "no-store");
        h.set("X-Content-Type-Options", "nosniff");
        h.set("Referrer-Policy", "no-referrer");
        if (contentType.startsWith("text/html")) {
            h.set("Content-Security-Policy", "default-src 'self'; img-src 'self' data:; "
                    + "frame-ancestors 'none'; base-uri 'none'; form-action 'none'");
            h.set("X-Frame-Options", "DENY");
        }
        ex.sendResponseHeaders(status, bytes.length == 0 ? -1 : bytes.length);
        if (bytes.length > 0) {
            try (OutputStream out = ex.getResponseBody()) {
                out.write(bytes);
            }
        }
    }
}
