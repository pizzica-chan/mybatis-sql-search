package mybatissqlsearch.core;

import java.nio.file.Path;
import java.util.List;
import mybatissqlsearch.model.SqlStatement;

/**
 * SQL に展開したが、まだ構文解析していない文。構文解析はまとめて並列に行う。
 *
 * @param resolved 展開した SQL
 * @param raw      元の記述（XML か Java のソース）
 */
public record ResolvedStatement(
        Path file,
        String relativePath,
        String namespace,
        String id,
        String type,
        String databaseId,
        SqlStatement.Source source,
        int startLine,
        int endLine,
        SqlResolver.Resolved resolved,
        String raw,
        List<String> notes) {

    public String key() {
        return (namespace.isEmpty() ? id : namespace + "." + id) + "\u0000" + databaseId;
    }
}
