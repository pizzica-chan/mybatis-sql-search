package mybatissqlsearch.core;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import mybatissqlsearch.javasrc.Library;
import mybatissqlsearch.javasrc.LibraryMappers;
import mybatissqlsearch.model.Caller;
import mybatissqlsearch.model.LibraryType;
import mybatissqlsearch.model.UnresolvedCall;

/**
 * ライブラリが作る文（MyBatis-Plus の BaseMapper など）と、SQL の見つからない mapper の呼び出しを、読み込みの警告と、
 * 画面の「ここに入っていません」の注記に使う形にする
 */
final class LibraryReport {

    private LibraryReport() {
    }

    /** 画面の注記で使う、ライブラリの型ごとの、ライブラリが作る文のテーブル（Wrapper に書いた SQL のテーブルも足す）とメソッド */
    static List<LibraryType> libraryTypes(LibraryMappers.Result library) {
        return Stream.concat(library.mappers().stream(), library.services().stream())
                .map(m -> libraryType(m, library.wrapperTables())).toList();
    }

    private static LibraryType libraryType(LibraryMappers.LibraryMapper m, List<String> wrapperTables) {
        List<String> tables = null;
        if (m.table() != null && wrapperTables != null) {
            Set<String> all = new LinkedHashSet<>();
            all.add(m.table());
            all.addAll(wrapperTables);
            tables = List.copyOf(all);
        }
        Set<String> generated = new TreeSet<>(m.library().generatedMethods());
        generated.removeAll(m.declaredMethods());
        return new LibraryType(m.mapper(), m.library().label(), tables, Set.copyOf(generated));
    }

    /** ライブラリの型を継承した mapper とサービスのクラスと、MyBatis Generator の Example のクラスがあれば、読めない部分があることを警告する */
    static void warn(LibraryMappers.Result library, List<String> warnings) {
        groupByLibrary(library.mappers()).forEach((lib, list) -> warnings.add(lib.label() + " の型を継承した mapper が "
                + list.size() + " 個あります（" + typeNames(list, library) + "）。継承するだけでライブラリが作る文（"
                + lib.exampleMethod() + " など）は、"
                + "SQL がソースに無いので、一覧と CRUD 表に出ません。この文を呼んでいる所は、「SQL の見つからない mapper の呼び出し」"
                + "の警告に出します" + tableNote(lib, library)));
        groupByLibrary(library.services()).forEach((lib, list) -> warnings.add(lib.label() + " のサービスの型（"
                + list.stream().map(m -> simpleName(m.base())).distinct().collect(Collectors.joining("、"))
                + "）を継承したクラスが " + list.size() + " 個あります（" + typeNames(list, library)
                + "）。継承したメソッド（getById、list、save など）は、"
                + "ライブラリの中で mapper の文を呼ぶので、その呼び出しは呼び出し元、影響範囲、CRUD 表に出ません"
                + tableNote(lib, library)));
        if (!library.exampleClasses().isEmpty()) {
            warnings.add("MyBatis Generator の Example のクラスが " + library.exampleClasses().size() + " 個あります（"
                    + library.exampleClasses().get(0) + (library.exampleClasses().size() > 1 ? " ほか" : "")
                    + "）。Example で組み立てる条件（andNameEqualTo など）の列は、SQL には ${criterion.condition} としか"
                    + "書かれないので、列の検索と列の使われ方の表に出ません");
        }
    }

    /** 見つけた順のまま、ライブラリごとに分ける */
    private static Map<Library, List<LibraryMappers.LibraryMapper>> groupByLibrary(
            List<LibraryMappers.LibraryMapper> types) {
        Map<Library, List<LibraryMappers.LibraryMapper>> by = new LinkedHashMap<>();
        for (LibraryMappers.LibraryMapper m : types) {
            by.computeIfAbsent(m.library(), k -> new ArrayList<>()).add(m);
        }
        return by;
    }

    /** 型の名前を 5 個まで、推定したテーブルを付けて並べる（UserMapper: users） */
    private static String typeNames(List<LibraryMappers.LibraryMapper> list, LibraryMappers.Result library) {
        return list.stream().limit(5).map(m -> withTable(m, library)).collect(Collectors.joining("、"))
                + (list.size() > 5 ? " ほか" : "");
    }

    /** クラスの名前と、推定したテーブル（UserMapper: user）。テーブルを推定できないときは名前だけ */
    private static String withTable(LibraryMappers.LibraryMapper m, LibraryMappers.Result library) {
        if (!m.library().infersTables() || library.unknownReason() != null) {
            return simpleName(m.mapper());
        }
        return simpleName(m.mapper()) + ": " + (m.table() == null ? "テーブル不明" : m.table());
    }

    /** テーブルを推定するライブラリでは、推定のしかたと、画面の注記の出し方を書く */
    private static String tableNote(Library lib, LibraryMappers.Result library) {
        if (!lib.infersTables()) {
            return "";
        }
        if (library.unknownReason() != null) {
            return "。テーブルを推定できないので、画面の「ここに入っていません」の注記は、検索のテーブルの条件にかかわらず"
                    + "いつも出します（" + library.unknownReason() + "）";
        }
        List<String> wrapper = library.wrapperTables();
        return "。テーブルはエンティティの @TableName か、クラス名を小文字とアンダースコアにした名前に、"
                + "application.yml などの table-prefix と schema を付けて推定しました。"
                + (wrapper.isEmpty() ? "" : "Wrapper の inSql や apply などに書いた SQL の from と join のテーブル（"
                        + names(wrapper) + "）も、どの mapper の文も使うものとします。")
                + "テーブルを指定した検索（table:user など）では、これらのテーブルと一致するときだけ、"
                + "画面に「ここに入っていません」の注記を出します。テーブル不明の mapper と、mapper に書いたメソッドの呼び出しは、"
                + "いつも注記に数えます。括弧の中の推定したテーブルが実際と違うと、関係のある検索でも注記が出ないので、"
                + "実際のテーブルと見比べてください";
    }

    /**
     * SQL の見つからない mapper の呼び出しを、mapper ごとにまとめて警告に出し、画面で数えるために返す。
     * キーは「namespace#メソッド名」か、SqlSession に渡した文の id
     */
    static List<UnresolvedCall> unresolvedCalls(Map<String, List<Caller>> calls, LibraryMappers.Result library,
                                                List<String> warnings) {
        List<UnresolvedCall> out = new ArrayList<>();
        for (Map.Entry<String, List<Caller>> e : calls.entrySet()) {
            String key = e.getKey();
            int hash = key.indexOf('#');
            boolean stringId = hash < 0;
            int split = stringId ? key.lastIndexOf('.') : hash;
            out.add(new UnresolvedCall(key.substring(0, split), key.substring(split + 1), stringId,
                    List.copyOf(e.getValue())));
        }
        Map<String, LibraryMappers.LibraryMapper> libraryOf = new HashMap<>();
        for (LibraryMappers.LibraryMapper m : library.mappers()) {
            libraryOf.put(m.mapper(), m);
        }
        Map<String, List<UnresolvedCall>> byMapper = new LinkedHashMap<>();
        for (UnresolvedCall u : out) {
            byMapper.computeIfAbsent((u.stringId() ? "id:" : "") + u.namespace(), k -> new ArrayList<>()).add(u);
        }
        for (List<UnresolvedCall> list : byMapper.values()) {
            UnresolvedCall first = list.get(0);
            List<Caller> sites = list.stream().flatMap(u -> u.callers().stream()).toList();
            String methods = list.stream().limit(5).map(UnresolvedCall::method).collect(Collectors.joining("、"))
                    + (list.size() > 5 ? " ほか " + (list.size() - 5) + " 個" : "");
            String where = sites.stream().limit(3).map(c -> c.relativePath() + ":" + c.line())
                    .collect(Collectors.joining("、")) + (sites.size() > 3 ? " ほか" : "");
            LibraryMappers.LibraryMapper lib = first.stringId() ? null : libraryOf.get(first.namespace());
            String reason = first.stringId() ? "jar の中の mapper の文か、id の誤りかもしれません"
                    : lib == null ? "ライブラリが作る文か、jar の中の mapper の文かもしれません"
                    : libraryReason(simpleName(first.namespace()), lib, list);
            warnings.add((first.stringId()
                    ? "SQL の見つからない文の id: " + first.namespace() + " の " + methods + " を SqlSession に渡しています"
                    : "SQL の見つからない mapper の呼び出し: " + simpleName(first.namespace()) + " の " + methods
                            + " を呼んでいます")
                    + "（" + sites.size() + " か所: " + where + "）。" + reason
                    + "。この呼び出しで使うテーブルは、検索と CRUD 表に出ません");
        }
        return List.copyOf(out);
    }

    /** SqlSession に渡した文の id の値が決まらない呼び出しがあれば、その呼び出しが呼び出し元に入らないことを警告する */
    static void undeterminedIds(List<Caller> calls, List<String> warnings) {
        if (calls.isEmpty()) {
            return;
        }
        String where = calls.stream().limit(3).map(c -> c.relativePath() + ":" + c.line())
                .collect(Collectors.joining("、")) + (calls.size() > 3 ? " ほか" : "");
        warnings.add("文の id の値が決まらない SqlSession の呼び出しが " + calls.size() + " か所あります（" + where + "）。"
                + "メソッドの戻り値や引数から組み立てた id と、条件演算子の片方の値は読めないので、"
                + "この呼び出しはその id の文の呼び出し元と影響範囲に入りません");
    }

    /**
     * 相手の型が決まらない式から文の id と同じ名前のメソッドを呼んでいる所があれば、mapper の呼び出しなら呼び出し元に
     * 入っていないことを警告する
     */
    static void untypedCalls(List<Caller> calls, List<String> warnings) {
        if (calls.isEmpty()) {
            return;
        }
        String where = calls.stream().limit(3).map(c -> c.relativePath() + ":" + c.line() + "（" + c.code() + "）")
                .collect(Collectors.joining("、")) + (calls.size() > 3 ? " ほか" : "");
        warnings.add("型が決まらない式から、文の id と同じ名前のメソッドを呼んでいる所が " + calls.size() + " か所あります（"
                + where + "）。mapper の呼び出しなら、その文の呼び出し元と影響範囲に入っていません");
    }

    /** ライブラリの型を継承した mapper の呼び出しの理由。mapper に書いたメソッドは、ライブラリが作る文と分けて書く */
    private static String libraryReason(String mapper, LibraryMappers.LibraryMapper lib, List<UnresolvedCall> calls) {
        List<String> declared = calls.stream().map(UnresolvedCall::method)
                .filter(lib.declaredMethods()::contains).toList();
        List<String> inherited = calls.stream().map(UnresolvedCall::method)
                .filter(n -> !lib.declaredMethods().contains(n)).toList();
        String libraryBase = lib.library().label() + " の " + simpleName(lib.base());
        if (declared.isEmpty()) {
            return mapper + " は " + libraryBase + " を継承しているので、ライブラリが起動時に作る文です";
        }
        return (inherited.isEmpty() ? "" : mapper + " は " + libraryBase + " を継承しているので、"
                + names(inherited) + " はライブラリが起動時に作る文です。")
                + names(declared) + " は " + mapper + " に書いたメソッドで、ライブラリが作る文ではありません。"
                + "jar の中の mapper の文か、SQL を書き忘れたメソッドかもしれません";
    }

    /** 名前を 5 個まで「、」でつなぐ */
    private static String names(List<String> names) {
        return names.stream().limit(5).collect(Collectors.joining("、")) + (names.size() > 5 ? " ほか" : "");
    }

    private static String simpleName(String name) {
        return name.substring(name.lastIndexOf('.') + 1);
    }
}
