package mybatissqlsearch.web;

import java.util.List;

/** 書き出す CSV の行。Excel で開く前提で、値を引用符で囲み、改行を CRLF にする */
final class Csv {

    private Csv() {
    }

    static void row(StringBuilder sb, List<String> cells) {
        for (int i = 0; i < cells.size(); i++) {
            if (i > 0) {
                sb.append(',');
            }
            String c = safe(cells.get(i)).replace("\r\n", "\n").replace("\n", "\r\n");
            sb.append('"').append(c.replace("\"", "\"\"")).append('"');
        }
        sb.append("\r\n");
    }

    /**
     * Excel が数式として扱う文字（= + - @、タブ、CR）で始まる値の先頭に ' を付ける（CSV インジェクションの対策）。
     * 引用符で囲んでも Excel は数式として扱うので、囲むだけでは防げない。
     */
    static String safe(String value) {
        if (value.isEmpty()) {
            return value;
        }
        char c = value.charAt(0);
        return c == '=' || c == '+' || c == '-' || c == '@' || c == '\t' || c == '\r' ? "'" + value : value;
    }
}
