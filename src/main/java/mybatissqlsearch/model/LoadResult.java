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
 * @param sourceFiles フォルダの下の Java のソース（影響範囲を調べるときに、呼び出しの木を作るのに使う）
 * @param xmlBeans    Spring の XML の設定ファイルで登録した Bean（呼び出しの木で、注入する Bean を選ぶのに使う）
 * @param allFiles    フォルダの下で読んだファイル（XML、Java のソース、properties）。ファイルの一覧に出す
 */
public record LoadResult(Path root, List<SqlStatement> statements, int mapperFiles, int javaFiles,
                         List<String> warnings, List<Path> sourceFiles, List<XmlBean> xmlBeans,
                         List<Path> allFiles) {
}
