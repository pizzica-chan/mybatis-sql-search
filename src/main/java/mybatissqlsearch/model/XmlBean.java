package mybatissqlsearch.model;

import java.util.Map;

/**
 * Spring の XML の設定ファイルで登録した Bean。
 *
 * @param name         Bean の名前（id か name の最初の名前。どちらも無ければ「クラスの名前#0」）
 * @param className    class 属性に書いたクラス（パッケージ付きの名前）
 * @param propertyRefs property 要素の名前から、ref で入れる Bean の名前
 */
public record XmlBean(String name, String className, Map<String, String> propertyRefs) {
}
