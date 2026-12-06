package mybatissqlsearch.model;

import java.util.List;

/**
 * 文の SQL に残った ${名前} と、その値を呼び出し元からたどった結果。
 *
 * @param name  ${...} の中の名前（例: table、sort.column）
 * @param param 値を受け取る mapper のメソッドの引数の名前。引数に結び付かなければ空文字
 * @param note  値をたどれなかった理由など、変数についての説明。無ければ空文字
 * @param sites 呼び出し元ごとの、渡している値
 */
public record SqlVariable(String name, String param, String note, List<Site> sites) {

    /** 呼び出し元で渡している値の種類。 */
    public enum Kind {
        /** ソースから値が決まる（文字列リテラルや定数） */
        CONSTANT,
        /** 呼び出し元のメソッドの引数をそのまま渡している */
        PARAMETER,
        /** ソースからは値が決まらない */
        UNKNOWN
    }

    /**
     * 1 つの呼び出し元で渡している値。
     *
     * @param relativePath 呼び出し元のファイル
     * @param line         呼び出しの行
     * @param method       呼び出し元のメソッド（「クラス.メソッド」の形）
     * @param expr         渡している式
     * @param kind         値の種類
     * @param values       値（CONSTANT のとき。条件演算子で値が分かれるときは、すべての候補）
     * @param detail       PARAMETER のときは引数の名前、UNKNOWN のときは値が決まらない理由
     * @param originPath   CONSTANT のとき、値を書いた定数やローカル変数のファイル。分からなければ空文字
     * @param originLine   originPath の行（無ければ 0）
     */
    public record Site(String relativePath, int line, String method, String expr, Kind kind, List<String> values,
                       String detail, String originPath, int originLine) {
    }
}
