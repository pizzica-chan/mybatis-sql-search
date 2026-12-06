package mybatissqlsearch.model;

import java.nio.file.Path;

/**
 * 文を呼び出している Java のコードの場所。
 *
 * @param file         呼び出しを書いたファイル
 * @param relativePath 読み込んだフォルダからの相対パス
 * @param line         呼び出しを書いた行
 * @param method       呼び出しを書いたメソッド（「クラス.メソッド」の形）
 * @param code         呼び出しを書いた行のコード（前後の空白を除く）
 * @param via          resultMap のネストした select（{@code <association select="...">} など）でこの文を実行する文。
 *                     コードが呼ぶのはその文で、この文はその文の結果を作るときに動く。直接の呼び出しなら空文字
 * @param note         この文を呼ぶとは限らない呼び出しの理由（{@link #NAMESPACE_UNKNOWN}）。確かな呼び出しなら空文字
 */
public record Caller(Path file, String relativePath, int line, String method, String code, String via, String note) {

    /**
     * 共通の DAO が文の id の前に付ける namespace が分からないので、同じ id の文をすべて呼び出し先の候補にした呼び出し
     */
    public static final String NAMESPACE_UNKNOWN = "namespace 不明";

    public Caller(Path file, String relativePath, int line, String method, String code) {
        this(file, relativePath, line, method, code, "", "");
    }

    public Caller(Path file, String relativePath, int line, String method, String code, String via) {
        this(file, relativePath, line, method, code, via, "");
    }

    /** 同じ場所で、note を付けた呼び出し */
    public Caller withNote(String note) {
        return new Caller(file, relativePath, line, method, code, via, note);
    }
}
