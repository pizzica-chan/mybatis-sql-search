package mybatissqlsearch.search;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import mybatissqlsearch.model.LibraryType;
import mybatissqlsearch.model.LoadResult;
import mybatissqlsearch.model.SqlStatement;
import mybatissqlsearch.model.UnresolvedCall;

/**
 * 検索の結果に入っていないかもしれないもの。画面の「ここに入っていません」の注記に使う。
 * MyBatis-Plus のようにテーブルを推定できるものは、検索のテーブルの条件と一致するときだけ数え、推定できないものはいつも数える
 *
 * @param libraries       作る文（SQL がソースに無い文）が検索に一致しうるライブラリの名前（名前の順）
 * @param unresolvedCalls 検索に一致しうる、SQL の見つからない mapper の呼び出しの数（呼び出している所の数）
 * @param routines        ストアドプロシージャか関数を呼ぶ文のうち、テーブルと列の条件を除けば検索に一致する文の数。
 *                        その中で使うテーブルと列は、CRUD 表と列の使われ方の表に入っていない
 * @param routinesOutside routines のうち、検索に一致しない文の数。テーブルと列の条件で外れて、SQL の一覧と影響範囲に入っていない
 */
public record Gaps(List<String> libraries, int unresolvedCalls, int routines, int routinesOutside) {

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
        int routines = 0;
        int routinesOutside = 0;
        for (SqlStatement s : r.statements()) {
            if (!s.analysis().routines().isEmpty() && query.matchesIgnoringTables(s)) {
                routines++;
                if (!query.matches(s)) {
                    routinesOutside++;
                }
            }
        }
        return new Gaps(List.copyOf(libraries), calls, routines, routinesOutside);
    }
}
