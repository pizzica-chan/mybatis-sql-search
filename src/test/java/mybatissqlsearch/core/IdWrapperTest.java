package mybatissqlsearch.core;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;
import mybatissqlsearch.model.LoadResult;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * 文の id を引数で受け取って SqlSession に渡すメソッド（共通の DAO）に、文の id を渡す呼び出しを見つけるかを確かめる。
 * ソースは src/test/resources/wrappers にある
 */
class IdWrapperTest {

    private static LoadResult result;

    @BeforeAll
    static void load() throws Exception {
        Path root = Paths.get(IdWrapperTest.class.getResource("/wrappers").toURI());
        result = MapperScanner.load(root, null, false);
    }

    private static List<String> callers(String fullId) {
        return result.statements().stream().filter(s -> s.fullId().equals(fullId)).findFirst().orElseThrow()
                .callers().stream().map(c -> c.method()).toList();
    }

    @Test
    void callsThroughWrappersOfSqlSession() {
        // label は文字列を SqlSession に渡さないので、呼び出し元にしない
        assertEquals(List.of("OrderService.a"), callers("Order.list"));
        assertEquals(List.of("OrderService.b"), callers("Order.one"));
        assertEquals(List.of("OrderService.c"), callers("Order.add"));
        assertEquals(List.of("OrderService.d"), callers("Order.cnt"));
    }
}
