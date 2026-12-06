package mybatissqlsearch.model;

import java.nio.file.Path;
import java.util.List;

/**
 * mapper の 1 つの文を、SQL に展開した結果。
 *
 * @param file         文を書いたファイル（mapper XML か Java のソース）
 * @param relativePath 読み込んだフォルダからの相対パス
 * @param namespace    mapper の namespace（Java では mapper インターフェースの完全な名前）
 * @param id           文の id（Java ではメソッド名）
 * @param type         SELECT / INSERT / UPDATE / DELETE
 * @param databaseId   databaseId 属性。無ければ空文字
 * @param source       どこに書いた文か
 * @param startLine    文の開始行
 * @param endLine      文の終了行
 * @param annotatedSql 動的 SQL の条件をコメントで残した SQL
 * @param plainSql     条件のコメントを除いた SQL
 * @param searchText   検索に使う、空白を 1 つにまとめた SQL
 * @param rawSource    元の記述（XML か Java のソース）
 * @param notes        展開や解析での注意（lang 属性、Provider からの推定など）
 * @param analysis     SQL の構文解析の結果
 * @param callers      文を呼び出している Java のコード（型の名前から推定したもの）
 * @param runBy        resultMap のネストした select でこの文を実行する文の完全な id（それを実行する文も含む）
 * @param variables    SQL に残った ${...} と、呼び出し元が渡している値
 */
public record SqlStatement(
        Path file,
        String relativePath,
        String namespace,
        String id,
        String type,
        String databaseId,
        Source source,
        int startLine,
        int endLine,
        String annotatedSql,
        String plainSql,
        String searchText,
        String rawSource,
        List<String> notes,
        SqlAnalysis analysis,
        List<Caller> callers,
        List<String> runBy,
        List<SqlVariable> variables) {

    /** 文を書いた場所の種類。 */
    public enum Source {
        /** mapper XML */
        XML("XML"),
        /** @Select などのアノテーション */
        ANNOTATION("アノテーション"),
        /** @SelectProvider などの Provider クラス */
        PROVIDER("Provider");

        private final String label;

        Source(String label) {
            this.label = label;
        }

        public String label() {
            return label;
        }
    }

    public String fullId() {
        return namespace == null || namespace.isEmpty() ? id : namespace + "." + id;
    }

    /** 一覧に出すテーブル名。例: users(R), orders(CU) */
    public String tables() {
        return analysis.tablesLabel();
    }
}
