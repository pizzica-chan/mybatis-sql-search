package mybatissqlsearch.model;

import java.util.List;
import java.util.Set;

/**
 * 継承するだけで文を作るライブラリ（MyBatis-Plus など）の型を継承した mapper かサービスのクラス。
 *
 * @param type    クラスの名前（パッケージ付き）
 * @param library ライブラリの名前
 * @param tables  そのライブラリが作る文が使うテーブル（小文字）。エンティティから推定したテーブルと、Wrapper に書いた SQL の
 *                テーブル。推定できなければ null
 * @param generatedMethods ライブラリがこの mapper に作る文のメソッド（selectById など）。mapper に書いたメソッドは入らない。
 *                ほかのメソッドの呼び出しではどのテーブルを使うか分からない
 */
public record LibraryType(String type, String library, List<String> tables, Set<String> generatedMethods) {
}
