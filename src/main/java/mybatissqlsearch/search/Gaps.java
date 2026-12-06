package mybatissqlsearch.search;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import mybatissqlsearch.model.LibraryType;
import mybatissqlsearch.model.LoadResult;
import mybatissqlsearch.model.UnresolvedCall;

/**
 * 検索の結果に入っていないかもしれないもの。画面の「ここに入っていません」の注記に使う。
 * MyBatis-Plus のようにテーブルを推定できるものは、検索のテーブルの条件と一致するときだけ数え、推定できないものはいつも数える
 *
 * @param libraries       作る文（SQL がソースに無い文）が検索に一致しうるライブラリの名前（名前の順）
 * @param unresolvedCalls 検索に一致しうる、SQL の見つからない mapper の呼び出しの数（呼び出している所の数）
 */
public record Gaps(List<String> libraries, int unresolvedCalls) {

    public static Gaps of(LoadResult r, SearchQuery query) {
        Map<String, LibraryType> typeOf = new HashMap<>();
        Set<String> libraries = new TreeSet<>();
        for (LibraryType t : r.libraryTypes()) {
            typeOf.put(t.type(), t);
            if (t.tables() == null || query.mayUseTables(t.tables())) {
                libraries.add(t.library());
            }
        }
        int calls = 0;
        for (UnresolvedCall u : r.unresolvedCalls()) {
            // ライブラリが作る文（selectById など）の呼び出しだけ、テーブルが分かる。mapper に書いたメソッドは分からない
            LibraryType t = u.stringId() ? null : typeOf.get(u.namespace());
            List<String> tables = t != null && t.generatedMethods().contains(u.method()) ? t.tables() : null;
            if (tables == null || query.mayUseTables(tables)) {
                calls += u.callers().size();
            }
        }
        return new Gaps(List.copyOf(libraries), calls);
    }
}
