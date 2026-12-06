package mybatissqlsearch.core;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;
import mybatissqlsearch.javasrc.MybatisPlusTables.TableNaming;

/**
 * application.yml などと Spring の XML の設定ファイルから、MyBatis-Plus がエンティティからテーブル名を作る設定
 * （mybatis-plus.global-config.db-config）を集める。値が 1 つに決まらないときは、テーブル名を推定しない
 */
final class MybatisPlusConfig {

    private static final String DB_CONFIG = "mybatisplus.globalconfig.dbconfig.";
    private static final String GLOBAL_CONFIG = "mybatisplus.globalconfig";
    /** 設定を設定サーバーから読むときのキー（relaxedKey の形） */
    private static final List<String> CONFIG_SERVER = List.of("spring.cloud.nacos.config.", "spring.cloud.config.uri",
            "spring.cloud.consul.config.", "apollo.meta", "apollo.bootstrap.");
    private static final Pattern CONFIG_SERVER_IMPORT = Pattern.compile("(?i)\\b(?:nacos|configserver|consul|apollo):");
    /** Spring の XML の、GlobalConfig.DbConfig の bean でテーブル名の作り方を決めるプロパティ */
    private static final Pattern XML_NAMING = Pattern.compile(
            "name\\s*=\\s*[\"'](?:tablePrefix|tableFormat|tableUnderline|schema)[\"']");

    /** db-config の値。キーは db-config より後ろを relaxedKey の形にしたもの（tableprefix） */
    private final Map<String, String> dbConfig = new LinkedHashMap<>();
    /**
     * テーブル名の作り方が分からない理由（分かるときは null）。設定ファイルによって値が違う（application.yml と
     * application-prod.yml など、どれを使うかは起動のしかたで決まる）、YAML を読まない書き方で書いた、設定サーバーから
     * 設定を読む、Spring の XML の設定ファイルで設定しているとき。最初に見つけた理由だけを残す
     */
    private String unknownReason;

    /** Spring はキーの - と _ と大文字小文字の違いを同じキーとして扱う */
    static String relaxedKey(String key) {
        return key.toLowerCase(Locale.ROOT).replace("-", "").replace("_", "");
    }

    private void unknown(String reason) {
        if (unknownReason == null) {
            unknownReason = reason;
        }
    }

    /** 設定サーバー（Nacos など）から設定を読むキーなら、テーブル名の作り方は分からない */
    void checkConfigServer(String key, String value, String file) {
        String relaxed = relaxedKey(key);
        if (CONFIG_SERVER.stream().anyMatch(relaxed::startsWith)
                || relaxed.equals("spring.config.import") && CONFIG_SERVER_IMPORT.matcher(value).find()) {
            unknown("設定サーバー（Nacos など）から設定を読んでいるので、テーブル名の作り方の設定が分かりません: " + file);
        }
    }

    /** 設定ファイルの値を受け取る。db-config の値がほかのファイルの値と違えば、テーブル名の作り方は分からない */
    void put(String key, String value, String file) {
        String relaxed = relaxedKey(key);
        if (!relaxed.startsWith(DB_CONFIG)) {
            return;
        }
        String old = dbConfig.putIfAbsent(relaxed.substring(DB_CONFIG.length()), value.trim());
        if (old != null && !old.equals(value.trim())) {
            unknown("設定ファイルによって " + key + " の値が違います: " + file);
        }
    }

    /**
     * YAML の、1 つのファイルの中で値が違うキーか、読まない書き方（{ } など）で書いたキーを受け取る。
     * MyBatis-Plus の設定のキーなら、テーブル名の作り方は分からない
     */
    void unreadYamlKey(String key, String file) {
        String relaxed = relaxedKey(key);
        if (relaxed.startsWith(GLOBAL_CONFIG) || GLOBAL_CONFIG.startsWith(relaxed + ".")) {
            unknown("テーブル名の作り方の設定（" + key + "）の値が 1 つに決まらないか、読まない書き方です: " + file);
        }
    }

    /** Spring の XML の設定ファイルを調べる。GlobalConfig.DbConfig の bean でテーブル名の作り方を設定していれば、分からない */
    void checkSpringXml(String text, String location) {
        if (text.contains("com.baomidou") && XML_NAMING.matcher(text).find()) {
            unknown("Spring の XML でテーブル名の作り方を設定しています: " + location);
        }
    }

    /**
     * テーブル名の作り方の設定。table-format を書いたとき、値に ${...} を書いたときと、ほかの理由で分からないときは、
     * テーブル名を推定できないものとする
     */
    TableNaming naming() {
        String prefix = dbConfig.getOrDefault("tableprefix", "");
        String underline = dbConfig.getOrDefault("tableunderline", "true");
        String schema = dbConfig.getOrDefault("schema", "");
        String reason = unknownReason != null ? unknownReason
                : dbConfig.containsKey("tableformat") ? "db-config の table-format を設定しています"
                : (prefix + underline + schema).contains("${") ? "db-config の値に ${...} を書いています"
                : null;
        return new TableNaming(ConfigProperties.unquote(prefix), !underline.equalsIgnoreCase("false"),
                ConfigProperties.unquote(schema), reason);
    }
}
