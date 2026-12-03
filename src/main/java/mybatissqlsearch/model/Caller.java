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
 */
public record Caller(Path file, String relativePath, int line, String method, String code) {
}
