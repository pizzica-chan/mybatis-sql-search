package mybatissqlsearch.core;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.function.Consumer;
import mybatissqlsearch.xml.XNode;

/**
 * mapper の ${...} を置き換える値を集める。
 *
 * <p>MyBatis は mybatis-config.xml の properties 要素の値で、mapper の ${...} を置き換える。
 * properties 要素は、子の property 要素を読んだあとに、resource か url で指定したファイルを読む（同じ名前ならファイルの値が勝つ）。
 * Spring Boot の application.properties の mybatis.configuration-properties.* も、同じ値として読む。
 */
final class ConfigProperties {

    private static final String SPRING_PREFIX = "mybatis.configuration-properties.";

    private final Map<String, String> values = new LinkedHashMap<>();
    private final List<Path> propertyFiles;
    private final Path root;
    private final Consumer<String> warn;

    ConfigProperties(Path root, List<Path> propertyFiles, Consumer<String> warn) {
        this.root = root;
        this.propertyFiles = propertyFiles;
        this.warn = warn;
    }

    Map<String, String> values() {
        return values;
    }

    /** mybatis-config.xml の configuration 要素から properties を読む。 */
    void readConfiguration(XNode configuration, String location) {
        for (XNode properties : configuration.childElements("properties")) {
            for (XNode p : properties.childElements("property")) {
                if (p.attr("name") != null) {
                    values.put(p.attr("name"), p.attr("value") == null ? "" : p.attr("value"));
                }
            }
            String resource = properties.attr("resource");
            String url = properties.attr("url");
            String target = resource != null ? resource : url;
            if (target == null || target.isBlank()) {
                continue;
            }
            Path file = findPropertyFile(target);
            if (file == null) {
                warn.accept(location + ": properties のファイルがフォルダの中に見つかりません: " + target);
                continue;
            }
            Properties loaded = load(file);
            if (loaded != null) {
                for (String name : loaded.stringPropertyNames()) {
                    values.put(name, loaded.getProperty(name));
                }
            }
        }
    }

    /** Spring Boot の application*.properties から mybatis.configuration-properties.* を読む。 */
    void readSpringBoot() {
        for (Path file : propertyFiles) {
            String name = file.getFileName().toString().toLowerCase(Locale.ROOT);
            if (!name.startsWith("application")) {
                continue;
            }
            Properties loaded = load(file);
            if (loaded == null) {
                continue;
            }
            for (String key : loaded.stringPropertyNames()) {
                if (key.startsWith(SPRING_PREFIX)) {
                    values.putIfAbsent(key.substring(SPRING_PREFIX.length()), loaded.getProperty(key));
                }
            }
        }
    }

    /**
     * resource（クラスパスの中の位置）や url で指定したファイルを、読み込むフォルダの中から探す。
     * 実行時のクラスパスは分からないので、パスの末尾が一致するファイルを使う。
     */
    private Path findPropertyFile(String target) {
        String normalized = target.replace('\\', '/');
        for (String prefix : List.of("classpath:", "file:")) {
            if (normalized.startsWith(prefix)) {
                normalized = normalized.substring(prefix.length());
            }
        }
        while (normalized.startsWith("/")) {
            normalized = normalized.substring(1);
        }
        int slash = normalized.lastIndexOf('/');
        String fileName = slash >= 0 ? normalized.substring(slash + 1) : normalized;
        Path best = null;
        for (Path f : propertyFiles) {
            String rel = root.relativize(f).toString().replace('\\', '/');
            if (rel.equals(normalized) || rel.endsWith("/" + normalized)) {
                return f;
            }
            if (best == null && f.getFileName().toString().equals(fileName)) {
                best = f;
            }
        }
        return best;
    }

    private Properties load(Path file) {
        try {
            Properties p = new Properties();
            // MyBatis と同じく、InputStream から読む（ISO-8859-1 と \\uXXXX の書き方）
            p.load(new ByteArrayInputStream(Files.readAllBytes(file)));
            return p;
        } catch (IOException | IllegalArgumentException e) {
            warn.accept(root.relativize(file) + ": properties のファイルを読めません: " + e.getMessage());
            return null;
        }
    }
}
