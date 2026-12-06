package mybatissqlsearch;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.PatternSyntaxException;
import mybatissqlsearch.core.MapperScanner;
import mybatissqlsearch.model.Caller;
import mybatissqlsearch.model.LoadResult;
import mybatissqlsearch.model.SqlStatement;
import mybatissqlsearch.search.SearchQuery;

/** コマンドラインで検索し、一致した文と展開した SQL を表示する。 */
final class Cli {

    private static final String USAGE = String.join(System.lineSeparator(),
            "使い方: java -jar mybatis-sql-search.jar --cli <フォルダ> [オプション] [検索語...]",
            "  --or          いずれかの語を含む文を探す（既定はすべての語を含む文）",
            "  --regex       検索語を正規表現として扱う",
            "  --case        大文字と小文字を区別する",
            "  --word        単語単位で探す",
            "  --ids         namespace・id・ファイル名も検索する",
            "  --type=T,...  対象の種類（SELECT,INSERT,UPDATE,DELETE）",
            "  --annotated   動的 SQL の条件をコメントで残した SQL を表示する",
            "  --list        SQL を表示せず、一致した文の一覧だけを表示する",
            "  --            これより後ろの引数は、-- で始まっていてもオプションとして扱わない",
            "",
            "検索語には、次の絞り込みの条件も書けます（先頭に - を付けると、条件に合わない文を探します）。",
            "  table:名前    テーブルを使う文（select: insert: update: delete: で操作も指定できる）",
            "  col:名前      列を参照する文（テーブル.列 でも書ける。テーブル.* はテーブルのどれかの列）",
            "  where: join: cond: selcol: group: having: order: set: value:",
            "                その句に列を書いた文（cond: は WHERE・JOIN・HAVING のどれか。例: cond:users.email）",
            "  col@where,order:名前   @ のあとに並べた句のどれかに列を書いた文",
            "  source:xml / annotation / provider / java   文を書いた場所",
            "  db:名前       databaseId（db:none は databaseId の無い文）",
            "  parse:ok / parse:ng   SQL を構文解析できた文 / できなかった文",
            "  called:yes / called:no   Java のコードから呼び出している文 / 呼び出しが見つからない文",
            "  名前の中の * と ? はワイルドカードで、| は「または」の区切りです。");

    private static final Set<String> ALL_TYPES = Set.of("SELECT", "INSERT", "UPDATE", "DELETE");

    private Cli() {
    }

    /** 空白を含む引数は、1 つの語として探すように引用符で囲む（正規表現のときはそのまま）。 */
    private static String quoteIfSpaced(String a, SearchQuery.Mode mode) {
        return a.contains(" ") && !a.startsWith("\"") && mode != SearchQuery.Mode.REGEX ? "\"" + a + "\"" : a;
    }

    static int run(String[] args) throws Exception {
        if (args.length == 0) {
            System.err.println(USAGE);
            return 2;
        }
        if (args[0].startsWith("--")) {
            System.err.println("最初の引数にはフォルダを指定してください。");
            System.err.println(USAGE);
            return 2;
        }
        Path root = Paths.get(args[0]);
        if (!Files.isDirectory(root)) {
            System.err.println((Files.exists(root)
                    ? "ファイルが指定されています。フォルダを指定してください: " : "フォルダが見つかりません: ") + root);
            return 2;
        }
        SearchQuery.Mode mode = SearchQuery.Mode.ALL;
        boolean caseSensitive = false;
        boolean wholeWord = false;
        boolean includeIds = false;
        boolean annotated = false;
        boolean listOnly = false;
        Set<String> types = ALL_TYPES;
        boolean optionsDone = false;
        List<String> terms = new ArrayList<>();
        for (int i = 1; i < args.length; i++) {
            String a = args[i];
            if (optionsDone) {
                terms.add(quoteIfSpaced(a, mode));
                continue;
            }
            switch (a) {
                case "--" -> optionsDone = true;
                case "--or" -> mode = SearchQuery.Mode.ANY;
                case "--regex" -> mode = SearchQuery.Mode.REGEX;
                case "--case" -> caseSensitive = true;
                case "--word" -> wholeWord = true;
                case "--ids" -> includeIds = true;
                case "--annotated" -> annotated = true;
                case "--list" -> listOnly = true;
                default -> {
                    if (a.startsWith("--type=")) {
                        Set<String> chosen = new LinkedHashSet<>();
                        for (String t : a.substring("--type=".length()).toUpperCase(Locale.ROOT).split(",")) {
                            if (!t.isBlank()) {
                                chosen.add(t.trim());
                            }
                        }
                        if (chosen.isEmpty() || !ALL_TYPES.containsAll(chosen)) {
                            System.err.println("--type には SELECT, INSERT, UPDATE, DELETE をカンマで区切って指定してください: "
                                    + a.substring("--type=".length()));
                            return 2;
                        }
                        types = chosen;
                    } else if (a.startsWith("--")) {
                        System.err.println("このオプションはありません: " + a);
                        System.err.println(USAGE);
                        return 2;
                    } else {
                        terms.add(quoteIfSpaced(a, mode));
                    }
                }
            }
        }
        SearchQuery query;
        try {
            query = SearchQuery.compile(String.join(" ", terms),
                    new SearchQuery.Options(mode, caseSensitive, wholeWord, includeIds, types));
        } catch (PatternSyntaxException e) {
            System.err.println("正規表現が正しくありません: " + e.getDescription());
            return 2;
        }

        // ${...} の値もたどる。FROM ${table} の文を、呼び出し元が渡す値（table:sales）でも探せるようにするため
        LoadResult result = MapperScanner.load(root, null, true);
        for (String w : result.warnings()) {
            System.err.println("警告: " + w);
        }
        int hits = 0;
        for (SqlStatement s : result.statements()) {
            if (!query.matches(s)) {
                continue;
            }
            hits++;
            System.out.println("== " + s.type() + " " + s.fullId()
                    + (s.databaseId().isEmpty() ? "" : " [databaseId=" + s.databaseId() + "]")
                    + "  (" + s.source().label() + " " + s.relativePath() + ":" + s.startLine() + ")");
            String tables = s.tables().isEmpty() ? "（なし）" : s.tables();
            System.out.println("   テーブル: " + tables
                    + (s.analysis().parsed() ? "" : s.analysis().heuristic()
                            ? "  ※構文解析できないので推定: " + s.analysis().error() : "  ※" + s.analysis().error()));
            if (!listOnly) {
                for (Caller c : s.callers()) {
                    // resultMap のネストした select で実行する文には、コードが呼ぶ文を添える（画面の印と同じ）
                    System.out.println("   呼び出し元: " + c.relativePath() + ":" + c.line() + "  " + c.method()
                            + (c.via().isEmpty() ? "" : "  → " + c.via() + "（resultMap）")
                            + (c.note().isEmpty() ? "" : "  ※" + c.note() + "（同じ id の文をすべて候補にした）"));
                }
                for (String note : s.notes()) {
                    System.out.println("   注意: " + note);
                }
                System.out.println(annotated ? s.annotatedSql() : s.plainSql());
                System.out.println();
            }
        }
        System.err.printf("%d 件 / 全 %d 件（mapper XML %d ファイル、Java %d ファイル）%n",
                hits, result.statements().size(), result.mapperFiles(), result.javaFiles());
        return 0;
    }
}
