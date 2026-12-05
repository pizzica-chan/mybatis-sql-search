package mybatissqlsearch.web;

import java.awt.AWTException;
import java.awt.Color;
import java.awt.Desktop;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.MenuItem;
import java.awt.PopupMenu;
import java.awt.RenderingHints;
import java.awt.SystemTray;
import java.awt.TrayIcon;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URL;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.swing.JOptionPane;
import javax.swing.UIManager;

/**
 * 画面版の起動と終了。
 *
 * <ul>
 *   <li>すでに起動していれば、新しく起動せずに、動いているアプリの画面をブラウザで開く</li>
 *   <li>起動したら、タスクトレイにアイコンを置き、ブラウザで画面を開く</li>
 *   <li>終了は、画面の「終了」ボタンか、タスクトレイのメニューから行う。ブラウザのタブを閉じても終了しない</li>
 * </ul>
 */
public final class Launcher {

    /** 既定のポート。使われていれば空いているポートを使う。 */
    static final int PREFERRED_PORT = 18765;

    private Launcher() {
    }

    /**
     * @param args フォルダ（省略可）、--no-browser（ブラウザを開かない）、--port=N（待ち受けるポート）
     */
    public static void start(String[] args) {
        String folder = null;
        boolean openBrowser = true;
        int preferredPort = PREFERRED_PORT;
        for (String a : args) {
            if (a.equals("--no-browser")) {
                openBrowser = false;
            } else if (a.startsWith("--port=")) {
                preferredPort = Integer.parseInt(a.substring("--port=".length()));
            } else {
                folder = Paths.get(WebServer.cleanPath(a)).toAbsolutePath().toString();
            }
        }

        Path dataDir = dataDir();
        Log.init(dataDir.resolve("app.log"));
        Path instanceFile = dataDir.resolve("instance.port");
        try {
            UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName());
        } catch (Exception ignored) {
            // 標準の見た目のまま動かす
        }

        Integer running = readPort(instanceFile);
        if (running != null && isOurApp(running)) {
            Log.info("起動済みのアプリ（ポート " + running + "）があるので、新しくは起動しません");
            if (openBrowser) {
                browse(url(running, folder));
            } else {
                System.out.println(url(running, null));
            }
            System.exit(0);
            return;
        }

        try {
            AppState state = new AppState();
            Settings settings = new Settings();
            WebServer[] holder = new WebServer[1];
            Runnable shutdown = () -> {
                Log.info("終了します");
                if (holder[0] != null) {
                    holder[0].stop();
                    try {
                        if (Integer.valueOf(holder[0].port()).equals(readPort(instanceFile))) {
                            Files.deleteIfExists(instanceFile);
                        }
                    } catch (IOException ignored) {
                        // 次の起動時に、動いていないことを確かめてから上書きする
                    }
                }
                System.exit(0);
            };
            WebServer server = WebServer.start(preferredPort, state, settings, shutdown);
            holder[0] = server;
            int port = server.port();
            Files.writeString(instanceFile, Integer.toString(port), StandardCharsets.UTF_8);
            Log.info("起動しました: http://127.0.0.1:" + port + "/");
            installTray(port, shutdown);
            if (folder == null) {
                // フォルダを指定せずに起動したときは、前回読み込んだフォルダを読み込んでおく
                List<String> recent = settings.recentFolders();
                if (!recent.isEmpty() && Files.isDirectory(Paths.get(recent.get(0)))) {
                    Path last = Paths.get(recent.get(0));
                    state.startLoad(last, () -> settings.addRecentFolder(last.toString()));
                }
            }
            if (openBrowser) {
                browse(url(port, folder));
            } else {
                System.out.println("http://127.0.0.1:" + port + "/");
            }
        } catch (Exception e) {
            Log.error("起動できませんでした", e);
            JOptionPane.showMessageDialog(null, "起動できませんでした: " + e, "MyBatis SQL Search",
                    JOptionPane.ERROR_MESSAGE);
            System.exit(1);
        }
    }

    /**
     * 起動しているアプリを、画面の「終了」と同じ手順で終了する（stop.bat から使う）。
     * アプリのプロセスが終わるまで待つので、戻ったあとは jar を上書きできる。
     *
     * @return 0: 終了した、または起動していなかった。1: 終了できなかった
     */
    public static int stop() {
        Path instanceFile = dataDir().resolve("instance.port");
        Integer port = readPort(instanceFile);
        Long pid = port == null ? null : ping(port);
        if (pid == null) {
            System.out.println("MyBatis SQL Search は起動していません。");
            return 0;
        }
        String base = "http://127.0.0.1:" + port;
        try {
            HttpClient client = HttpClient.newBuilder()
                    .connectTimeout(Duration.ofSeconds(2)).build();
            String html = client.send(HttpRequest.newBuilder(URI.create(base + "/")).GET().build(),
                    HttpResponse.BodyHandlers.ofString()).body();
            Matcher m = Pattern
                    .compile("name=\"app-token\" content=\"([0-9a-fA-F]+)\"").matcher(html);
            if (!m.find()) {
                System.out.println("終了できませんでした: アプリの応答からトークンを読めませんでした。");
                return 1;
            }
            int status = client.send(HttpRequest.newBuilder(URI.create(base + "/api/shutdown"))
                    .header("X-Token", m.group(1)).POST(HttpRequest.BodyPublishers.noBody()).build(),
                    HttpResponse.BodyHandlers.discarding()).statusCode();
            if (status != 200) {
                System.out.println("終了できませんでした: アプリが終了の要求を受け付けませんでした（HTTP " + status + "）。");
                return 1;
            }
        } catch (IOException e) {
            System.out.println("終了できませんでした: " + e.getMessage());
            return 1;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return 1;
        }
        if (!waitForExit(port, pid)) {
            System.out.println("終了を要求しましたが、10 秒たってもアプリが終わりません。");
            return 1;
        }
        System.out.println("MyBatis SQL Search を終了しました。");
        return 0;
    }

    /** アプリのプロセスが終わるまで、最長 10 秒待つ。pid が分からない古い版では、応答が無くなるまで待つ。 */
    private static boolean waitForExit(int port, long pid) {
        if (pid > 0) {
            Optional<ProcessHandle> p = ProcessHandle.of(pid);
            if (p.isEmpty()) {
                return true;
            }
            try {
                p.get().onExit().get(10, TimeUnit.SECONDS);
                return true;
            } catch (TimeoutException e) {
                return false;
            } catch (Exception e) {
                return !p.get().isAlive();
            }
        }
        long deadline = System.currentTimeMillis() + 10_000;
        while (System.currentTimeMillis() < deadline) {
            if (ping(port) == null) {
                try {
                    // サーバーを止めてからプロセスが終わるまでの間を待つ
                    Thread.sleep(1000);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                return true;
            }
            try {
                Thread.sleep(200);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
        return false;
    }

    /** そのポートでこのアプリが動いていれば、プロセス ID（応答に無い古い版は 0）。動いていなければ null。 */
    private static Long ping(int port) {
        try {
            HttpURLConnection c = (HttpURLConnection) new URL("http://127.0.0.1:" + port + "/api/ping").openConnection();
            c.setConnectTimeout(500);
            c.setReadTimeout(1000);
            try (var in = c.getInputStream()) {
                String body = new String(in.readAllBytes(), StandardCharsets.UTF_8);
                if (!body.contains("\"" + WebServer.APP_ID + "\"")) {
                    return null;
                }
                Matcher m = Pattern.compile("\"pid\"\\s*:\\s*(\\d+)").matcher(body);
                return m.find() ? Long.parseLong(m.group(1)) : 0L;
            } finally {
                c.disconnect();
            }
        } catch (IOException e) {
            return null;
        }
    }

    static Path dataDir() {
        String override = System.getProperty("mybatissqlsearch.dataDir");
        if (override != null && !override.isBlank()) {
            return Paths.get(override);
        }
        String local = System.getenv("LOCALAPPDATA");
        if (local != null && !local.isBlank()) {
            return Paths.get(local, "MyBatisSqlSearch");
        }
        return Paths.get(System.getProperty("user.home"), ".mybatis-sql-search");
    }

    private static String url(int port, String folder) {
        String base = "http://127.0.0.1:" + port + "/";
        return folder == null ? base : base + "?load=" + URLEncoder.encode(folder, StandardCharsets.UTF_8);
    }

    private static Integer readPort(Path file) {
        try {
            return Integer.parseInt(Files.readString(file, StandardCharsets.UTF_8).trim());
        } catch (Exception e) {
            return null;
        }
    }

    /** そのポートで、このアプリが動いているか。別のアプリが同じポートを使っていることもあるので、応答の中身で見分ける。 */
    private static boolean isOurApp(int port) {
        return ping(port) != null;
    }

    private static void browse(String url) {
        try {
            if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.BROWSE)) {
                Desktop.getDesktop().browse(URI.create(url));
                return;
            }
        } catch (Exception e) {
            Log.error("ブラウザを開けませんでした", e);
        }
        try {
            new ProcessBuilder("rundll32", "url.dll,FileProtocolHandler", url).start();
        } catch (IOException e) {
            Log.error("ブラウザを開けませんでした", e);
        }
    }

    private static void installTray(int port, Runnable shutdown) {
        if (!SystemTray.isSupported()) {
            return;
        }
        PopupMenu menu = new PopupMenu();
        MenuItem open = new MenuItem("画面を開く");
        open.addActionListener(e -> browse(url(port, null)));
        MenuItem exit = new MenuItem("終了");
        exit.addActionListener(e -> shutdown.run());
        menu.add(open);
        menu.addSeparator();
        menu.add(exit);
        TrayIcon icon = new TrayIcon(trayImage(), "MyBatis SQL Search", menu);
        icon.setImageAutoSize(true);
        icon.addActionListener(e -> browse(url(port, null)));
        try {
            SystemTray.getSystemTray().add(icon);
        } catch (AWTException e) {
            Log.error("タスクトレイにアイコンを置けませんでした", e);
        }
    }

    private static BufferedImage trayImage() {
        BufferedImage img = new BufferedImage(32, 32, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = img.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        g.setColor(new Color(0x2563eb));
        g.fillRoundRect(1, 1, 30, 30, 8, 8);
        g.setColor(Color.WHITE);
        g.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 13));
        g.drawString("SQL", 3, 21);
        g.dispose();
        return img;
    }
}
