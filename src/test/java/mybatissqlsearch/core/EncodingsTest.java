package mybatissqlsearch.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.nio.file.Paths;
import mybatissqlsearch.model.LoadResult;
import org.junit.jupiter.api.Test;

/**
 * Shift_JIS と宣言した mapper XML の機種依存文字と、iBATIS 2 の SQL マップの警告を確かめる。
 * ソースは src/test/resources/encodings にある（Cust.xml は Windows-31J で書いたファイル）
 */
class EncodingsTest {

    @Test
    void shiftJisMapperIsReadAsWindows31j() throws Exception {
        Path root = Paths.get(EncodingsTest.class.getResource("/encodings").toURI());
        LoadResult result = MapperScanner.load(root, null, false);
        assertEquals(1, result.statements().size());
        String sql = result.statements().get(0).plainSql();
        assertTrue(sql.contains("区分 = '①'"), sql);
        assertTrue(result.warnings().stream().anyMatch(w -> w.contains("Old.xml") && w.contains("iBATIS 2")),
                result.warnings()::toString);
    }
}
