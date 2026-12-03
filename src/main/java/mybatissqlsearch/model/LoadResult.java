package mybatissqlsearch.model;

import java.nio.file.Path;
import java.util.List;

/**
 * フォルダを読み込んだ結果。
 *
 * @param root        読み込んだフォルダ
 * @param statements  展開した文
 * @param mapperFiles mapper として読めた XML の数
 * @param javaFiles   MyBatis のアノテーションで SQL を書いた Java のソースの数
 * @param warnings    読み込み中の警告（解析できない XML、見つからない include など）
 */
public record LoadResult(Path root, List<SqlStatement> statements, int mapperFiles, int javaFiles,
                         List<String> warnings) {
}
