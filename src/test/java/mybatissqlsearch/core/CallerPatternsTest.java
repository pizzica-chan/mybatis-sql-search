package mybatissqlsearch.core;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;
import mybatissqlsearch.model.LoadResult;
import mybatissqlsearch.model.SqlStatement;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * いろいろな書き方の mapper の呼び出しを、呼び出し元の検索が見つけるかを確かめる。
 * ソースは src/test/resources/callers にあり、行の末尾のコメントの番号（1 から 17、D1 から D4）が見つけるべき呼び出し、
 * N1 から N8 が呼び出し元にしてはいけない呼び出し。
 */
class CallerPatternsTest {

    private static LoadResult result;

    @BeforeAll
    static void load() throws Exception {
        Path root = Paths.get(CallerPatternsTest.class.getResource("/callers").toURI());
        result = MapperScanner.load(root, null, false);
    }

    private static List<String> callers(String fullId) {
        SqlStatement s = result.statements().stream().filter(x -> x.fullId().equals(fullId)).findFirst()
                .orElseThrow(() -> new AssertionError("文がありません: " + fullId));
        return s.callers().stream()
                .map(c -> c.relativePath().replace('\\', '/').replace("p/", "") + ":" + c.line() + " " + c.method())
                .toList();
    }

    private static List<String> member(String id) {
        return callers("p.mapper.MemberMapper." + id);
    }

    @Test
    void defaultMethodsOfTheMapperCallItsOwnStatements() {
        assertEquals(List.of("mapper/MemberMapper.java:16 MemberMapper.findTwice",
                "mapper/MemberMapper.java:17 MemberMapper.findTwice", "svc/Others.java:27 Others.fq",
                "svc/Probes.java:47 Probes.listGet"), member("findById"));
        assertEquals(List.of("mapper/MemberMapper.java:13 MemberMapper.upsert",
                "svc/MemberServiceImpl.java:14 MemberServiceImpl.c", "svc/Probes.java:42 Probes.cast"), member("insert"));
    }

    @Test
    void mappersHeldByOtherObjectsAndInnerClasses() {
        assertEquals(List.of("mapper/MemberMapper.java:13 MemberMapper.upsert", "svc/Others.java:23 Others.viaField",
                "svc/Probes.java:36 Inner.f"), member("update"));
        assertEquals(List.of("svc/Others.java:19 Others.viaGetter", "svc/Probes.java:30 Probes.stat"),
                member("insertTags"));
        assertEquals(List.of("svc/StaticUse.java:5 StaticUse.a"), member("searchPage"));
        assertEquals(List.of("svc/StaticUse.java:9 StaticUse.b"), member("insertAll"));
    }

    @Test
    void lambdasAndTypeArgumentsDecideTheMapper() {
        assertEquals(List.of("svc/MemberServiceImpl.java:8 MemberServiceImpl.a", "svc/Probes.java:18 Probes.run",
                "svc/Probes.java:52 Probes.consumer"), member("search"));
        assertEquals(List.of("svc/MemberServiceImpl.java:11 MemberServiceImpl.b", "svc/Others.java:15 Others.viaRecord",
                "svc/Probes.java:25 Probes.async"), member("searchByMap"));
    }

    @Test
    void statementIdsBuiltFromConstantsAndShortIds() {
        assertEquals(List.of("dao/MemberDao.java:15 MemberDao.a", "dao/MemberDao.java:19 MemberDao.b",
                "svc/Template.java:19 Template.a"), member("countBy"));
        assertEquals(List.of("dao/MemberDao.java:24 MemberDao.c", "svc/Template.java:20 Template.a"),
                member("updateStatus"));
        assertEquals(List.of("dao/MemberDao.java:19 MemberDao.b", "svc/Template.java:21 Template.a"),
                member("findDormant"));
        assertEquals(List.of("dao/ShortIdDao.java:11 ShortIdDao.a"), member("purgeWithdrawn"));
        // 2 つの namespace にある id は、namespace を省くと MyBatis がエラーにするので、どちらの呼び出し元にもしない
        assertEquals(List.of(), member("findArchived"));
        assertEquals(List.of(), callers("p.mapper.OtherMapper.findArchived"));
    }

    @Test
    void callsThatAreNotMapperCallsAreNotCounted() {
        for (SqlStatement s : result.statements()) {
            for (String c : callers(s.fullId())) {
                assertEquals(false, c.startsWith("neg/") || c.contains("MemberDao.d"), s.fullId() + " " + c);
            }
        }
    }
}
