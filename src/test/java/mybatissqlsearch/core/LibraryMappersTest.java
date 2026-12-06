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
        // toString、default メソッド、@Flush のメソッド、文のあるメソッド、JdbcTemplate に渡す SQL、
        // 同じパッケージの同じ単純名のクラス（MapStruct の ItemMapper）の呼び出しは含めない。
        // ServiceImpl の baseMapper と getBaseMapper()、MyBatis Dynamic SQL の default メソッドの this::count は含める
        assertEquals(new TreeSet<>(Set.of("UserMapper.selectById", "UserMapper.deleteById", "OrderMapper.insert",
                "ItemMapper.findGone", "com.legacy.LegacyMapper.find", "p.m.ItemMapper.nope",
                "UserMapper.selectCount", "UserMapper.selectList", "CountMapper.count")), labels);
        // this::count を書いた default メソッドの中の 1 か所だけにし、その default メソッドの呼び出しは数えない
        assertEquals("[CountMapper.count]", r.unresolvedCalls().stream()
                .filter(u -> u.label().equals("CountMapper.count")).findFirst().orElseThrow()
                .callers().stream().map(c -> c.method()).toList().toString());
        assertEquals(java.util.List.of("MyBatis Dynamic SQL", "MyBatis-Plus"), r.libraries());
        // ライブラリが作る文のテーブルを、エンティティの @TableName か、クラス名と table-prefix から推定する。
        // MyBatis Dynamic SQL の型は推定しない
        assertEquals(new TreeSet<>(Set.of("p.m.UserMapper=[users]", "p.m.OrderMapper=[t_order_line]",
                "p.s.UserServiceImpl=[users]", "p.s.IUserService=[users]", "p.d.CountMapper=null")),
                r.libraryTypes().stream().map(t -> t.type() + "=" + t.tables())
                        .collect(Collectors.toCollection(TreeSet::new)));
        assertTrue(r.warnings().stream().anyMatch(w -> w.contains("（OrderMapper: t_order_line、UserMapper: users）")),
                r.warnings().toString());
        assertEquals(1, r.exampleClasses());
        assertEquals(1, r.kotlinFiles());
        // 解析できない mapper XML（BrokenMapper.xml）と Java のソース（Broken.java）
        assertEquals(2, r.unreadableFiles(), r.warnings().toString());
        assertTrue(r.warnings().stream().anyMatch(w -> w.startsWith("MyBatis-Plus の型を継承した mapper が 2 個")),
                r.warnings().toString());
        assertTrue(r.warnings().stream().anyMatch(w -> w.startsWith("SQL の見つからない mapper の呼び出し: UserMapper の")
                && w.contains("MyBatis-Plus の BaseMapper を継承している")), r.warnings().toString());
        assertTrue(r.warnings().stream().anyMatch(w -> w.startsWith("Kotlin のソース（.kt）が 1 個")), r.warnings().toString());
        // IService と ServiceImpl を継承した型は mapper ではなく、サービスとして警告する
        assertTrue(r.warnings().stream().anyMatch(w -> w.startsWith(
                "MyBatis-Plus のサービスの型（IService、ServiceImpl）を継承したクラスが 2 個")), r.warnings().toString());
        // 文のある呼び出しは、これまでどおり呼び出し元に出る
        assertEquals("[Svc.a, UserServiceImpl.a]", r.statements().stream()
                .filter(s -> s.fullId().equals("p.m.UserMapper.findActive"))
                .findFirst().orElseThrow().callers().stream().map(c -> c.method()).toList().toString());
        // MapStruct の ItemMapper の all() は、MyBatis の ItemMapper.all の呼び出しにしない
        // （呼び出し元は default メソッドの touchAll と、Svc.a の mapper の呼び出しと、Svc.a の文字列の id）
        assertEquals("[ItemMapper.touchAll, Svc.a, Svc.a]", r.statements().stream()
                .filter(s -> s.fullId().equals("p.m.ItemMapper.all"))
                .findFirst().orElseThrow().callers().stream().map(c -> c.method()).toList().toString());
    }
}
