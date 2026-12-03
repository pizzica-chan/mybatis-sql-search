package mybatissqlsearch.web;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.LocalDateTime;

/** javaw で起動するとコンソールが無いので、エラーをファイルに書き残す。 */
final class Log {

    private static final long MAX_SIZE = 1024 * 1024;
    private static Path file;

    private Log() {
    }

    static synchronized void init(Path logFile) {
        file = logFile;
        try {
            Files.createDirectories(logFile.getParent());
            if (Files.exists(logFile) && Files.size(logFile) > MAX_SIZE) {
                Files.move(logFile, logFile.resolveSibling(logFile.getFileName() + ".old"),
                        java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException ignored) {
            // ログが書けなくてもアプリは動かす
        }
    }

    static void info(String message) {
        write("INFO  " + message);
    }

    static void error(String message, Throwable e) {
        StringWriter sw = new StringWriter();
        if (e != null) {
            e.printStackTrace(new PrintWriter(sw));
        }
        write("ERROR " + message + System.lineSeparator() + sw);
    }

    private static synchronized void write(String line) {
        String text = LocalDateTime.now() + " " + line + System.lineSeparator();
        if (file == null) {
            System.err.print(text);
            return;
        }
        try {
            Files.writeString(file, text, StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException ignored) {
            System.err.print(text);
        }
    }
}
