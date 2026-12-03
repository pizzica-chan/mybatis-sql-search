package mybatissqlsearch.web;

import java.util.ArrayList;
import java.util.List;

/**
 * 「エディタで開く」のコマンドを組み立てる。
 *
 * <p>設定の文字列を空白で引数に分け（"..." の中の空白では分けない）、各引数の {file} と {line} を置き換える。
 * シェルを通さずに起動するので、ファイル名に記号が含まれていても別のコマンドとして解釈されない。
 */
final class EditorCommand {

    private EditorCommand() {
    }

    static List<String> build(String template, String file, int line) {
        List<String> args = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        boolean quoted = false;
        boolean hasToken = false;
        for (int i = 0; i < template.length(); i++) {
            char c = template.charAt(i);
            if (c == '"') {
                quoted = !quoted;
                hasToken = true;
            } else if (Character.isWhitespace(c) && !quoted) {
                if (hasToken) {
                    args.add(current.toString());
                    current.setLength(0);
                    hasToken = false;
                }
            } else {
                current.append(c);
                hasToken = true;
            }
        }
        if (hasToken) {
            args.add(current.toString());
        }
        List<String> result = new ArrayList<>();
        for (String a : args) {
            result.add(a.replace("{file}", file).replace("{line}", Integer.toString(line)));
        }
        return result;
    }
}
