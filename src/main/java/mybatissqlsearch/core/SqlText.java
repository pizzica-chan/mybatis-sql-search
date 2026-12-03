package mybatissqlsearch.core;

import java.util.ArrayList;
import java.util.List;

/** SQL の文字列を整える処理。 */
public final class SqlText {

    private SqlText() {
    }

    /** 空行を除き、行末の空白と、全行に共通する字下げを取り除く。 */
    public static String format(String sql) {
        return dedent(sql, false);
    }

    /** 行末の空白と、全行に共通する字下げを取り除く。空行は残す。 */
    public static String dedent(String text) {
        return dedent(text, true);
    }

    /** 次の行の字下げを、前の行に合わせる印。include で差し込んだ sql 要素の 2 行目以降に付ける。 */
    static final char CONTINUE = '\u0001';

    /**
     * include で差し込む sql 要素の中身を整える。sql 要素の字下げを取り除き、2 行目以降に印を付ける。
     * 印の付いた行は、最後に整えるときに、印の無い直前の行と同じ字下げになる。
     */
    static String continueIndent(String body) {
        String formatted = format(body);
        if (formatted.indexOf('\n') < 0) {
            return formatted;
        }
        return formatted.replace("\n", "\n" + CONTINUE);
    }

    private static String dedent(String text, boolean keepBlankLines) {
        List<String> lines = new ArrayList<>();
        String baseIndent = "";
        for (String line : text.split("\\r?\\n|\\r")) {
            String l = stripTrailing(line.replace("\t", "    "));
            if (!l.isEmpty() && l.charAt(0) == CONTINUE) {
                int k = 0;
                while (k < l.length() && l.charAt(k) == CONTINUE) {
                    k++;
                }
                l = baseIndent + l.substring(k);
            } else if (!l.isBlank()) {
                int i = 0;
                while (i < l.length() && l.charAt(i) == ' ') {
                    i++;
                }
                baseIndent = l.substring(0, i);
            }
            if (keepBlankLines || !l.isEmpty()) {
                lines.add(l);
            }
        }
        int indent = Integer.MAX_VALUE;
        for (String l : lines) {
            if (l.isEmpty()) {
                continue;
            }
            int i = 0;
            while (i < l.length() && l.charAt(i) == ' ') {
                i++;
            }
            indent = Math.min(indent, i);
        }
        StringBuilder sb = new StringBuilder();
        for (String l : lines) {
            if (sb.length() > 0) {
                sb.append('\n');
            }
            sb.append(l.substring(Math.min(indent, l.length())));
        }
        return sb.toString();
    }

    /** 連続する空白を 1 つの空白にまとめる。 */
    public static String collapse(String sql) {
        return sql.replaceAll("\\s+", " ").trim();
    }

    /** 先頭の空白と /* *&#47; コメントを飛ばした位置。何も無ければ -1。 */
    static int firstCodeIndex(String s) {
        int i = 0;
        while (i < s.length()) {
            char c = s.charAt(i);
            if (Character.isWhitespace(c)) {
                i++;
            } else if (s.startsWith("/*", i)) {
                int end = s.indexOf("*/", i + 2);
                if (end < 0) {
                    return -1;
                }
                i = end + 2;
            } else {
                return i;
            }
        }
        return -1;
    }

    /** 末尾の空白と /* *&#47; コメントを飛ばした、最後の文字の位置。何も無ければ -1。 */
    static int lastCodeIndex(String s) {
        int i = s.length() - 1;
        while (i >= 0) {
            char c = s.charAt(i);
            if (Character.isWhitespace(c)) {
                i--;
            } else if (i >= 1 && s.startsWith("*/", i - 1)) {
                int start = s.lastIndexOf("/*", i - 2);
                if (start < 0) {
                    return -1;
                }
                i = start - 1;
            } else {
                return i;
            }
        }
        return -1;
    }

    private static String stripTrailing(String s) {
        int end = s.length();
        while (end > 0 && Character.isWhitespace(s.charAt(end - 1))) {
            end--;
        }
        return s.substring(0, end);
    }
}
