package mybatissqlsearch.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;
import java.util.Set;
import mybatissqlsearch.model.LoadResult;
import mybatissqlsearch.model.SqlStatement;
import mybatissqlsearch.search.SearchQuery;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class MapperScannerTest {

    private static LoadResult result;

    @BeforeAll
    static void load() throws Exception {
        Path root = Paths.get(MapperScannerTest.class.getResource("/mappers").toURI());
        result = MapperScanner.load(root, null);
    }

    static SqlStatement get(String fullId) {
        return get(fullId, "");
    }

    static SqlStatement get(String fullId, String databaseId) {
        return result.statements().stream()
                .filter(s -> s.fullId().equals(fullId) && s.databaseId().equals(databaseId))
                .findFirst().orElseThrow(() -> new AssertionError("文がありません: " + fullId + " " + databaseId));
    }

    @Test
    void readsOnlyMapperFiles() {
        // UserMapper, CommonMapper, ProductMapper, OrderMapper。mybatis-config.xml は mapper ではない。BrokenMapper は解析できない
        assertEquals(4, result.mapperFiles());
        // AccountMapper だけ。Provider と定数のクラスはアノテーションの文を持たない
        assertEquals(1, result.javaFiles());
        assertTrue(result.warnings().stream().anyMatch(w -> w.contains("BrokenMapper.xml")));
    }

    // ---- mapper XML ----

    @Test
    void expandsIncludeWithProperty() {
        SqlStatement s = get("com.example.UserMapper.findUsers");
        assertEquals("SELECT u.id, u.name, u.email FROM app_users u WHERE u.name LIKE #{name} "
                + "AND u.email = #{email} ORDER BY u.name ORDER BY u.id", s.searchText());
        assertEquals("app_users(R)", s.tables());
        assertTrue(s.annotatedSql().contains("/*IF name != null*/"));
        assertTrue(s.annotatedSql().contains("/*WHEN sort == 'name'*/"));
        // 開始タグが 2 行にまたがるので、始まりの行を返す
        assertEquals(12, s.startLine());
        assertEquals(29, s.endLine());
        assertTrue(s.rawSource().startsWith("<select id=\"findUsers\""));
        assertEquals(SqlStatement.Source.XML, s.source());
        // choose の分岐ごとに解析する（ORDER BY が 2 回続く SQL は文法に合わない）
        assertTrue(s.analysis().parsed());
        assertEquals(2, s.analysis().variants());
        assertEquals(0, s.analysis().failed());
        assertTrue(s.analysis().columns().containsKey("app_users.email"), s.analysis().columns().toString());
    }

    @Test
    void expandsForeachAndCdata() {
        SqlStatement s = get("com.example.UserMapper.findByIds");
        assertEquals("SELECT u.id, u.name, u.email FROM users u JOIN departments d ON d.id = u.dept_id "
                + "WHERE u.id IN (#{id}) AND u.age >= 20", s.searchText());
        assertEquals("users(R), departments(R)", s.tables());
        assertTrue(s.analysis().columns().containsKey("users.dept_id"));
        assertTrue(s.analysis().columns().containsKey("departments.id"));
    }

    @Test
    void removesTrailingCommaInSet() {
        SqlStatement s = get("com.example.UserMapper.updateUser");
        assertEquals("UPDATE users SET name = #{name}, email = #{email} WHERE id = #{id}", s.searchText());
        assertEquals("users(U)", s.tables());
    }

    @Test
    void trimAndSelectKey() {
        SqlStatement s = get("com.example.UserMapper.insertUser");
        // selectKey の SQL も検索できるように、検索に使う SQL のあとに足す
        assertEquals("INSERT INTO users (id, name) VALUES ( #{id}, #{name} )\nSELECT nextval('user_seq')", s.searchText());
        assertEquals("INSERT INTO users (id, name) VALUES ( #{id}, #{name} )", SqlText.collapse(s.plainSql()));
        assertTrue(s.annotatedSql().contains("SELECTKEY order=BEFORE keyProperty=id resultType=long: SELECT nextval('user_seq')"));
        assertTrue(s.annotatedSql().contains("/*BIND pattern = '%' + name + '%'*/"));
        assertEquals("users(C)", s.tables());
    }

    @Test
    void crossNamespaceIncludeAndNestedInclude() {
        SqlStatement s = get("com.example.UserMapper.deleteOld");
        assertEquals("DELETE FROM users WHERE created_at < #{date} AND users.tenant_id = #{tenantId} "
                + "AND users.deleted = 0", s.searchText());
        assertEquals("users(D)", s.tables());
        // CommonMapper の入れ子の include（refid="softDelete"）は、MyBatis では UserMapper の namespace で探して失敗する
        assertEquals(1, result.warnings().stream()
                .filter(w -> w.contains("com.example.UserMapper.softDelete")).count(), result.warnings().toString());
    }

    @Test
    void missingAndCircularIncludeAreWarnings() {
        assertEquals(1, result.warnings().stream().filter(w -> w.contains("missingFragment")).count());
        assertEquals(1, result.warnings().stream().filter(w -> w.contains("循環")).count());
        assertEquals("users(R), user_roles(R), roles(R)", get("com.example.UserMapper.countAll").tables());
    }

    @Test
    void readsShiftJis() {
        SqlStatement s = get("jp.example.OrderMapper.findOrders");
        assertEquals("SELECT o.注文番号, o.金額 FROM 注文 o WHERE o.状態 = '出荷済み'", s.searchText());
        assertEquals("注文(R)", s.tables());
    }

    @Test
    void configPropertiesAndDatabaseId() {
        // mybatis-config.xml の property より、resource のファイルの値が勝つ
        assertEquals("SELECT p.id, p.name FROM sales.products p ORDER BY p.price DESC LIMIT 10",
                get("com.example.ProductMapper.topProducts", "mysql").searchText());
        assertEquals("SELECT p.id, p.name FROM sales.products p ORDER BY p.price DESC FETCH FIRST 10 ROWS ONLY",
                get("com.example.ProductMapper.topProducts", "oracle").searchText());
        assertEquals("SELECT p.id, p.name FROM sales.products p ORDER BY p.price DESC LIMIT 5",
                get("com.example.ProductMapper.topProducts").searchText());
        assertEquals("sales.products(R)", get("com.example.ProductMapper.topProducts", "oracle").tables());
        // enable-default-value
        assertEquals("SELECT * FROM product_archive", get("com.example.ProductMapper.withDefault").searchText());
        // Spring Boot の mybatis.configuration-properties
        assertEquals("INSERT INTO audit_log (msg) VALUES (#{msg})", get("com.example.ProductMapper.audit").searchText());
    }

    @Test
    void duplicateIdsWarnOnlyForSameDatabaseId() {
        List<String> dup = result.warnings().stream().filter(w -> w.contains("文の id が重複")).toList();
        assertEquals(1, dup.size(), dup.toString());
        assertTrue(dup.get(0).contains("com.example.ProductMapper.dupe"));
    }

    @Test
    void crudOfSubqueryAndInsertSelect() {
        assertEquals("stock(U), products(R)", get("com.example.ProductMapper.moveStock").tables());
        assertEquals("product_history(C), products(R)", get("com.example.ProductMapper.copyProducts").tables());
    }

    @Test
    void dollarPlaceholdersAreParsed() {
        SqlStatement s = get("com.example.ProductMapper.sortBy");
        assertTrue(s.analysis().parsed(), s.analysis().error());
        assertEquals("products(R)", s.tables());
    }

    @Test
    void langAttributeIsNoted() {
        SqlStatement s = get("com.example.ProductMapper.chooseOrder");
        assertTrue(s.notes().get(0).contains("lang=\"raw\""));
        assertEquals(2, s.analysis().variants());
    }

    // ---- Java のアノテーション ----

    @Test
    void annotationArrayIsJoinedWithSpaceAndConstantsAreResolved() {
        SqlStatement s = get("com.example.AccountMapper.findById");
        assertEquals("SELECT a.id, a.owner, a.balance FROM accounts a WHERE a.id = #{id}", s.searchText());
        assertEquals(SqlStatement.Source.ANNOTATION, s.source());
        assertEquals("SELECT", s.type());
        assertTrue(s.rawSource().startsWith("@Select({"), s.rawSource());
        assertEquals("accounts(R)", s.tables());
    }

    @Test
    void textBlock() {
        assertEquals("SELECT a.id FROM accounts a WHERE a.owner = #{owner}",
                get("com.example.AccountMapper.findByOwner").searchText());
    }

    @Test
    void scriptIsExpandedLikeXmlWithCrossMapperInclude() {
        SqlStatement s = get("com.example.AccountMapper.search");
        assertEquals("SELECT * FROM accounts WHERE owner = #{owner} AND accounts.deleted = 0", s.searchText());
        assertTrue(s.annotatedSql().contains("/*IF owner != null*/"));
        // <script> の中の include は MyBatis では使えない
        assertTrue(s.notes().stream().anyMatch(n -> n.contains("<include> は MyBatis では使えず")), s.notes().toString());
    }

    @Test
    void selectKeyAnnotationAndDatabaseId() {
        SqlStatement insert = get("com.example.AccountMapper.insert");
        assertTrue(insert.annotatedSql().startsWith("/*SELECTKEY order=AFTER keyProperty=id: SELECT LAST_INSERT_ID()*/"),
                insert.annotatedSql());
        assertEquals("accounts(C)", insert.tables());
        assertEquals("accounts(U)", get("com.example.AccountMapper.addBalance", "mysql").tables());
        assertEquals("DELETE FROM accounts WHERE id = #{id}", get("com.example.AccountMapper.delete").searchText());
        assertEquals("SELECT COUNT(*) FROM accounts", get("com.example.AccountMapper.count", "mysql").searchText());
        assertEquals("SELECT COUNT(1) FROM accounts", get("com.example.AccountMapper.count", "oracle").searchText());
    }

    // ---- Provider ----

    @Test
    void providerWithSqlBuilderAnonymousClass() {
        SqlStatement s = get("com.example.AccountMapper.findActive");
        assertEquals("SELECT a.id, a.owner, b.name FROM accounts a LEFT OUTER JOIN branches b ON b.id = a.branch_id "
                + "WHERE (a.status = 'ACTIVE' AND a.owner = #{owner}) OR (a.vip = 1) ORDER BY a.id", s.searchText());
        assertEquals(SqlStatement.Source.PROVIDER, s.source());
        assertEquals("accounts(R), branches(R)", s.tables());
        assertTrue(s.rawSource().contains("// ---- Provider: "), s.rawSource());
        assertTrue(s.notes().stream().anyMatch(n -> n.contains("AccountSqlProvider#findActive")), s.notes().toString());
    }

    @Test
    void providerDefaultMethodAndChainedBuilder() {
        SqlStatement s = get("com.example.AccountMapper.touch");
        assertEquals("UPDATE accounts SET touched_at = CURRENT_TIMESTAMP WHERE (id = #{id})", s.searchText());
        assertEquals("accounts(U)", s.tables());
    }

    @Test
    void providerWithStringBuilder() {
        SqlStatement s = get("com.example.AccountMapper.purge");
        assertEquals("DELETE FROM account_history WHERE status = #{status} AND 1 = 1", s.searchText());
        assertEquals("account_history(D)", s.tables());
    }

    @Test
    void providerWithStringConcatenationAndHelpers() {
        SqlStatement s = get("com.example.AccountMapper.insertHistory");
        assertEquals("INSERT INTO account_history (id, snapshot) SELECT id, owner FROM accounts WHERE id = #{id}",
                s.searchText());
        assertEquals("account_history(C), accounts(R)", s.tables());
    }

    // ---- 検索 ----

    @Test
    void search() {
        Set<String> all = Set.of("SELECT", "INSERT", "UPDATE", "DELETE");
        assertEquals(Set.of("findUsers", "findByIds"), ids(search("u.email", SearchQuery.Mode.ALL, false, all)));
        // 記号の前後の空白は区別しない
        assertEquals(Set.of("findByIds"), ids(search("d.id=u.dept_id", SearchQuery.Mode.ALL, false, all)));
        // 除外
        assertEquals(Set.of("findUsers"), ids(search("u.email -JOIN", SearchQuery.Mode.ALL, false, all)));
        // 語句
        assertEquals(Set.of("findUsers"), ids(search("\"order by u.id\"", SearchQuery.Mode.ALL, false, all)));
        // 単語単位: users に一致させ、app_users と user_roles には一致させない
        assertEquals(Set.of("findByIds", "updateUser", "insertUser", "deleteOld", "countAll"),
                ids(search("users", SearchQuery.Mode.ALL, true, all)));
        // 種類で絞る
        assertEquals(Set.of("updateUser"), ids(search("users", SearchQuery.Mode.ALL, true, Set.of("UPDATE"))));
        // 正規表現
        assertEquals(Set.of("deleteOld"), ids(search("tenant_id\\s*=", SearchQuery.Mode.REGEX, false, all)));
        // OR
        assertEquals(Set.of("findOrders", "findActive"), ids(search("出荷済み branches", SearchQuery.Mode.ANY, true, all)));
    }

    @Test
    void searchFilters() {
        Set<String> all = Set.of("SELECT", "INSERT", "UPDATE", "DELETE");
        assertEquals(Set.of("updateUser"), ids(search("update:users", SearchQuery.Mode.ALL, false, all)));
        assertEquals(Set.of("deleteOld"), ids(search("delete:USERS", SearchQuery.Mode.ALL, false, all)));
        // テーブル名のワイルドカードと、schema を除いた名前
        assertEquals(Set.of("purge", "insertHistory"), ids(search("table:account_h*", SearchQuery.Mode.ALL, false, all)));
        assertEquals(3, search("table:products source:xml -select:stock", SearchQuery.Mode.ALL, false, all).stream()
                .filter(s -> s.id().equals("topProducts")).count());
        // 列
        assertEquals(Set.of("findByIds"), ids(search("col:departments.id", SearchQuery.Mode.ALL, false, all)));
        // 書いた場所と databaseId
        assertEquals(Set.of("findActive", "touch", "purge", "insertHistory"),
                ids(search("source:provider", SearchQuery.Mode.ALL, false, all)));
        assertEquals(Set.of("addBalance", "count"), ids(search("source:java db:mysql", SearchQuery.Mode.ALL, false, all)));
    }

    @Test
    void columnClauseFilters() {
        Set<String> all = Set.of("SELECT", "INSERT", "UPDATE", "DELETE");
        assertEquals(Set.of("findByIds"), ids(search("join:users.dept_id", SearchQuery.Mode.ALL, false, all)));
        assertEquals(Set.of("findByIds"), ids(search("cond:departments.id", SearchQuery.Mode.ALL, false, all)));
        assertEquals(Set.of("findByIds"), ids(search("col@join,where:users.dept_id", SearchQuery.Mode.ALL, false, all)));
        assertEquals(Set.of(), ids(search("where:users.dept_id", SearchQuery.Mode.ALL, false, all)));
        assertEquals(Set.of("updateUser"), ids(search("set:users.email", SearchQuery.Mode.ALL, false, all)));
        // WHERE で users の列を使い、JOIN はしない文
        assertEquals(Set.of("updateUser", "deleteOld", "countAll"),
                ids(search("where:users.* -join:*", SearchQuery.Mode.ALL, false, all)));
        // | で区切った値は、どれかに一致すればよい
        assertEquals(Set.of("findByIds", "updateUser"),
                ids(search("col@join,set:users.dept_id|users.email", SearchQuery.Mode.ALL, false, all)));
        // 句の名前が正しくなければ、ふつうの検索語として扱う
        assertEquals(Set.of(), ids(search("col@nowhere:users.id", SearchQuery.Mode.ALL, false, all)));
    }

    private static List<SqlStatement> search(String q, SearchQuery.Mode mode, boolean word, Set<String> types) {
        SearchQuery query = SearchQuery.compile(q, new SearchQuery.Options(mode, false, word, false, types));
        return result.statements().stream().filter(query::matches).toList();
    }

    private static Set<String> ids(List<SqlStatement> list) {
        Set<String> set = new java.util.HashSet<>();
        list.forEach(s -> set.add(s.id()));
        assertFalse(list.size() != set.size(), list.toString());
        return set;
    }
}
