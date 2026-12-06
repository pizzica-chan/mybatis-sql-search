package mybatissqlsearch.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;
import mybatissqlsearch.model.LoadResult;
import mybatissqlsearch.model.UnresolvedCall;
import org.junit.jupiter.api.Test;

/**
 * SQL の見つからない mapper の呼び出し（MyBatis-Plus の BaseMapper が作る文、読み込んだ mapper に無いメソッド、
 * 読み込んでいない namespace の文の id）と、読めないもの（Kotlin のソース、MyBatis Generator の Example）の警告を確かめる。
 * ソースは src/test/resources/librarymappers にある
 */
class LibraryMappersTest {

    @Test
    void callsWithoutSqlAreReported() throws Exception {
        Path root = Paths.get(LibraryMappersTest.class.getResource("/librarymappers").toURI());
        LoadResult r = MapperScanner.load(root, null, false);
        Set<String> labels = r.unresolvedCalls().stream().map(UnresolvedCall::label)
                .collect(Collectors.toCollection(TreeSet::new));
        // toString、default メソッド、文のあるメソッド、JdbcTemplate に渡す SQL は含めない
        assertEquals(new TreeSet<>(Set.of("UserMapper.selectById", "UserMapper.deleteById", "OrderMapper.insert",
                "ItemMapper.findGone", "com.legacy.LegacyMapper.find", "p.m.ItemMapper.nope")), labels);
        assertEquals(1, r.exampleClasses());
        assertEquals(1, r.kotlinFiles());
        assertTrue(r.warnings().stream().anyMatch(w -> w.startsWith("MyBatis-Plus の型を継承した mapper が 2 個")),
                r.warnings().toString());
        assertTrue(r.warnings().stream().anyMatch(w -> w.startsWith("SQL の見つからない mapper の呼び出し: UserMapper の")
                && w.contains("MyBatis-Plus の BaseMapper を継承している")), r.warnings().toString());
        assertTrue(r.warnings().stream().anyMatch(w -> w.startsWith("Kotlin のソース（.kt）が 1 個")), r.warnings().toString());
        // 文のある呼び出しは、これまでどおり呼び出し元に出る
        assertEquals("[Svc.a]", r.statements().stream().filter(s -> s.fullId().equals("p.m.UserMapper.findActive"))
                .findFirst().orElseThrow().callers().stream().map(c -> c.method()).toList().toString());
    }
}
