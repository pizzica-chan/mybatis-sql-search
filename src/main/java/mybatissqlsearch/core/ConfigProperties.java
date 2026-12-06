package mybatissqlsearch.core;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import mybatissqlsearch.xml.XNode;

/**
 * mapper の ${...} を置き換える値を集める。
 *
 * <p>MyBatis は mybatis-config.xml の properties 要素の値で、mapper の ${...} を置き換える。
 * properties 要素は、子の property 要素を読んだあとに、resource か url で指定したファイルを読む（同じ名前ならファイルの値が勝つ）。
 * Spring で渡した値（Spring Boot の application.properties と application.yml の mybatis.configuration-properties.*、
 * Spring の XML の設定ファイルの SqlSessionFactoryBean の configurationProperties）も読み、mybatis-config.xml の値より優先する。
 */
final class ConfigProperties {

    /**
     * mybatis.configuration-properties.名前。Spring はキーの書き方の違い（configurationProperties、
     * configuration_properties、[名前] の括弧）を同じキーとして扱う
     */
    private static final Pattern SPRING_KEY = Pattern.compile(
            "(?i)mybatis\\.configuration[-_]?properties(?:\\.\\[(.+)\\]|\\.(.+)|\\[(.+)\\])");
    /** YAML の「キー: 値」。キーは引用符で囲んでもよい */
    private static final Pattern YAML_ENTRY = Pattern.compile(
            "(\"[^\"]*\"|'[^']*'|[^:\\s][^:]*?)\\s*:(?:\\s+(.*))?");

    private final Map<String, String> values = new LinkedHashMap<>();
    /** Spring で渡した値。mybatis-config.xml の値より優先する */
    private final Map<String, String> spring = new LinkedHashMap<>();
    /**
     * MyBatis-Plus のテーブル名の設定（mybatis-plus.global-config.db-config の table-prefix など）。
     * キーは db-config より後ろを、小文字にして - と _ を除いたもの（tableprefix）
     */
    private final Map<String, String> mybatisPlus = new LinkedHashMap<>();
    /**
     * MyBatis-Plus のテーブル名の作り方が分からない理由（分かるときは null）。設定ファイルによって値が違う（application.yml と
     * application-prod.yml など、どれを使うかは起動のしかたで決まる）、YAML を読まない書き方で書いた、設定サーバーから
     * 設定を読む、Spring の XML の設定ファイルで設定しているとき
     */
    private String mybatisPlusUnknown;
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

    private static final String MYBATIS_PLUS_DB_CONFIG = "mybatisplus.globalconfig.dbconfig.";
    private static final String MYBATIS_PLUS_GLOBAL_CONFIG = "mybatisplus.globalconfig";
    /** 設定を設定サーバーから読むときのキー（relaxedKey の形） */
    private static final List<String> CONFIG_SERVER = List.of("spring.cloud.nacos.config.", "spring.cloud.config.uri",
            "spring.cloud.consul.config.", "apollo.meta", "apollo.bootstrap.");
    private static final java.util.regex.Pattern CONFIG_SERVER_IMPORT =
            java.util.regex.Pattern.compile("(?i)\\b(?:nacos|configserver|consul|apollo):");
    /** YAML の、1 つのファイルの中で値が違うキーと、読まない書き方（{ }、| など）で書いたキー（loadYaml で集める） */
    private final java.util.Set<String> yamlUnread = new java.util.LinkedHashSet<>();

    /** Spring はキーの - と _ と大文字小文字の違いを同じキーとして扱う */
    private static String relaxedKey(String key) {
        return key.toLowerCase(Locale.ROOT).replace("-", "").replace("_", "");
    }
    private static final java.util.regex.Pattern MYBATIS_PLUS_XML_NAMING = java.util.regex.Pattern.compile(
            "name\\s*=\\s*[\"'](?:tablePrefix|tableFormat|tableUnderline|schema)[\"']");

    /**
     * application.yml などに書いた、MyBatis-Plus がエンティティからテーブル名を作る設定。
     * table-format を書いたとき、値に ${...} を書いたときと、mybatisPlusUnknown の理由があるときは、
     * テーブル名を推定できないものとする
     */
    mybatissqlsearch.javasrc.LibraryMappers.TableNaming mybatisPlusNaming() {
        String prefix = mybatisPlus.getOrDefault("tableprefix", "");
        String underline = mybatisPlus.getOrDefault("tableunderline", "true");
        String schema = mybatisPlus.getOrDefault("schema", "");
        String reason = mybatisPlusUnknown != null ? mybatisPlusUnknown
                : mybatisPlus.containsKey("tableformat") ? "db-config の table-format を設定しています"
                : (prefix + underline + schema).contains("${") ? "db-config の値に ${...} を書いています"
                : null;
        return new mybatissqlsearch.javasrc.LibraryMappers.TableNaming(unquote(prefix),
                !underline.equalsIgnoreCase("false"), unquote(schema), reason);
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

    /** Spring の XML の設定ファイルで、SqlSessionFactoryBean の configurationProperties に書いた値を読む。 */
    void readSpringXml(byte[] bytes, String location) {
        SpringXmlBeans.sessionFactoryProperties(bytes).forEach(spring::putIfAbsent);
        // MyBatis-Plus の GlobalConfig.DbConfig の bean で、テーブル名の作り方を設定している
        String text = new String(bytes, java.nio.charset.StandardCharsets.UTF_8);
        if (text.contains("com.baomidou") && MYBATIS_PLUS_XML_NAMING.matcher(text).find() && mybatisPlusUnknown == null) {
            mybatisPlusUnknown = "Spring の XML でテーブル名の作り方を設定しています: " + location;
        }
    }

    /**
     * Spring Boot の application*.properties と application*.yml から mybatis.configuration-properties.* を読み、
     * Spring で渡した値を mybatis-config.xml の値に重ねる。MyBatis は Spring から渡した値を、mybatis-config.xml の
     * properties 要素の値より優先する。MyBatis-Plus のテーブル名の作り方の設定も読み、bootstrap*.yml からは
     * 設定サーバーを使うかだけを見る。最後に 1 回だけ呼ぶ
     */
    void readSpringBoot() {
        for (Path file : propertyFiles) {
            String name = file.getFileName().toString().toLowerCase(Locale.ROOT);
            boolean bootstrap = name.startsWith("bootstrap");
            if (!name.startsWith("application") && !bootstrap) {
                continue;
            }
            Map<String, String> loaded;
            if (name.endsWith(".yml") || name.endsWith(".yaml")) {
                yamlUnread.clear();
                loaded = loadYaml(file);
                // 1 つのファイルの中で値が違う（--- で区切ったプロファイルごとの値）か、読まない書き方（{ } など）で書いた
                for (String key : yamlUnread) {
                    String relaxed = relaxedKey(key);
                    boolean mybatisPlusKey = relaxed.startsWith(MYBATIS_PLUS_GLOBAL_CONFIG)
                            || MYBATIS_PLUS_GLOBAL_CONFIG.startsWith(relaxed + ".");
                    if (mybatisPlusKey && mybatisPlusUnknown == null) {
                        mybatisPlusUnknown = "テーブル名の作り方の設定（" + key + "）の値が 1 つに決まらないか、"
                                + "読まない書き方です: " + root.relativize(file);
                    }
                }
            } else {
                Properties p = load(file);
                loaded = new LinkedHashMap<>();
                if (p != null) {
                    p.stringPropertyNames().forEach(k -> loaded.put(k, p.getProperty(k)));
                }
            }
            for (Map.Entry<String, String> e : loaded.entrySet()) {
                String relaxed = relaxedKey(e.getKey());
                if (CONFIG_SERVER.stream().anyMatch(relaxed::startsWith)
                        || relaxed.equals("spring.config.import") && CONFIG_SERVER_IMPORT.matcher(e.getValue()).find()) {
                    if (mybatisPlusUnknown == null) {
                        mybatisPlusUnknown = "設定サーバー（Nacos など）から設定を読んでいるので、テーブル名の作り方の設定が"
                                + "分かりません: " + root.relativize(file);
                    }
                }
            }
            if (bootstrap) {
                // bootstrap.yml は設定サーバーを使うかを見るだけにする
                continue;
            }
            loaded.forEach((key, value) -> {
                String relaxed = relaxedKey(key);
                if (relaxed.startsWith(MYBATIS_PLUS_DB_CONFIG)) {
                    String old = mybatisPlus.putIfAbsent(relaxed.substring(MYBATIS_PLUS_DB_CONFIG.length()),
                            value.trim());
                    if (old != null && !old.equals(value.trim()) && mybatisPlusUnknown == null) {
                        mybatisPlusUnknown = "設定ファイルによって " + key + " の値が違います: "
                                + root.relativize(file);
                    }
                }
                Matcher m = SPRING_KEY.matcher(key);
                if (m.matches()) {
                    String name2 = m.group(1) != null ? m.group(1) : m.group(2) != null ? m.group(2) : m.group(3);
                    spring.putIfAbsent(name2, value);
                }
            });
        }
        values.putAll(spring);
    }

    /**
     * YAML のファイルを、Spring と同じ「a.b.c」の形のキーにして読む。入れ子のマップと、1 行に書いた値だけを読む。
     * リストの項目、複数行の値（| や &gt;）、{ } や [ ] で書いた値は読まない
     */
    private Map<String, String> loadYaml(Path file) {
        Map<String, String> out = new LinkedHashMap<>();
        List<String> lines;
        try {
            lines = Files.readAllLines(file, StandardCharsets.UTF_8);
        } catch (IOException | java.io.UncheckedIOException e) {
            warn.accept(root.relativize(file) + ": YAML のファイルを読めません: " + e.getMessage());
            return out;
        }
        Deque<int[]> indents = new ArrayDeque<>();
        Deque<String> keys = new ArrayDeque<>();
        int skipDeeperThan = -1;
        for (String raw : lines) {
            String line = stripYamlComment(raw);
            if (line.isBlank()) {
                continue;
            }
            int indent = line.length() - line.stripLeading().length();
            String body = line.strip();
            if (indent == 0 && (body.equals("---") || body.equals("..."))) {
                indents.clear();
                keys.clear();
                skipDeeperThan = -1;
                continue;
            }
            if (skipDeeperThan >= 0) {
                if (indent > skipDeeperThan) {
                    continue;
                }
                skipDeeperThan = -1;
            }
            while (!indents.isEmpty() && indents.peek()[0] >= indent) {
                indents.pop();
                keys.pop();
            }
            if (body.startsWith("- ") || body.equals("-")) {
                skipDeeperThan = indent;
                continue;
            }
            Matcher m = YAML_ENTRY.matcher(body);
            if (!m.matches()) {
                continue;
            }
            String key = unquote(m.group(1).strip());
            String value = m.group(2) == null ? "" : m.group(2).strip();
            String full = keys.isEmpty() ? key : keys.peek() + "." + key;
            if (value.isEmpty()) {
                indents.push(new int[] {indent});
                keys.push(full);
            } else if (value.startsWith("|") || value.startsWith(">")) {
                skipDeeperThan = indent;
                yamlUnread.add(full);
            } else if (!value.startsWith("{") && !value.startsWith("[") && !value.startsWith("&")
                    && !value.startsWith("*")) {
                String old = out.putIfAbsent(full, unquote(value));
                if (old != null && !old.equals(unquote(value))) {
                    yamlUnread.add(full);
                }
            } else {
                yamlUnread.add(full);
            }
        }
        return out;
    }

    /** 行の # から後ろ（コメント）を除く。引用符の中の # は残す */
    private static String stripYamlComment(String line) {
        char quote = 0;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (quote != 0) {
                if (c == quote) {
                    quote = 0;
                }
            } else if (c == '\'' || c == '"') {
                quote = c;
            } else if (c == '#' && (i == 0 || Character.isWhitespace(line.charAt(i - 1)))) {
                return line.substring(0, i);
            }
        }
        return line;
    }

    private static String unquote(String s) {
        if (s.length() >= 2 && s.charAt(0) == '\'' && s.charAt(s.length() - 1) == '\'') {
            return s.substring(1, s.length() - 1).replace("''", "'");
        }
        if (s.length() >= 2 && s.charAt(0) == '"' && s.charAt(s.length() - 1) == '"') {
            return s.substring(1, s.length() - 1).replace("\\\"", "\"").replace("\\\\", "\\");
        }
        return s;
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
