package mybatissqlsearch.sql;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.EnumSet;
import java.util.List;
import mybatissqlsearch.model.SqlAnalysis;
import mybatissqlsearch.model.SqlAnalysis.Clause;
import org.junit.jupiter.api.Test;

class SqlAnalyzerTest {

    private static SqlAnalysis analyze(String sql, String type) {
        return SqlAnalyzer.analyze(List.of(sql), sql, type);
    }

    @Test
    void storedProceduresAndTableFunctionsAreRecorded() {
        assertEquals(List.of("refresh_stats"), analyze("CALL refresh_stats(#{id})", "UPDATE").routines());
        assertEquals(List.of("dbo.refresh_stats"), analyze("EXEC dbo.refresh_stats #{id}", "UPDATE").routines());
        assertEquals(List.of("pkg.refresh_stats"), analyze("{call pkg.refresh_stats(#{id})}", "UPDATE").routines());
        assertEquals(List.of("get_rows"), analyze("SELECT * FROM TABLE(get_rows(#{id}))", "SELECT").routines());
        SqlAnalysis join = analyze("SELECT u.name FROM users u JOIN get_rows(#{id}) r ON r.user_id = u.id", "SELECT");
        assertEquals(List.of("get_rows"), join.routines());
        // 関数のほかに書いたテーブルは、これまでどおり読む
        assertEquals("users(R)", join.tablesLabel());
    }

    @Test
    void builtInTableFunctionsAndScalarFunctionsAreNotRoutines() {
        assertEquals(List.of(), analyze("SELECT x FROM unnest(#{ids}) AS t(x)", "SELECT").routines());
        assertEquals(List.of(), analyze("SELECT n FROM generate_series(1, 10) AS n", "SELECT").routines());
        // SELECT 句や WHERE 句の関数は、テーブルの代わりにはならない
        assertEquals(List.of(), analyze("SELECT upper(name) FROM users WHERE f(id) = 1", "SELECT").routines());
        assertEquals(List.of(), analyze("SELECT seq.nextval FROM dual", "SELECT").routines());
    }

    @Test
    void joinsAndSubqueriesAreRead() {
        SqlAnalysis a = analyze("SELECT o.id FROM orders o JOIN customers c ON c.id = o.customer_id "
                + "WHERE o.id IN (SELECT order_id FROM order_items WHERE qty > #{qty})", "SELECT");
        assertTrue(a.parsed());
        assertEquals("orders(R), customers(R), order_items(R)", a.tablesLabel());
        assertTrue(a.columns().containsKey("customers.id"));
        assertTrue(a.columns().containsKey("orders.customer_id"));
    }

    @Test
    void writeTargetReadInSubqueryIsBothWriteAndRead() {
        SqlAnalysis a = analyze("DELETE FROM sessions WHERE id IN (SELECT id FROM sessions WHERE expired = 1)",
                "DELETE");
        assertEquals("sessions(RD)", a.tablesLabel());
    }

    @Test
    void mergeIsCreateAndUpdate() {
        SqlAnalysis a = analyze("MERGE INTO stock t USING incoming s ON (t.id = s.id) "
                + "WHEN MATCHED THEN UPDATE SET t.qty = s.qty "
                + "WHEN NOT MATCHED THEN INSERT (id, qty) VALUES (s.id, s.qty)", "UPDATE");
        assertTrue(a.parsed(), a.error());
        assertEquals("stock(CU), incoming(R)", a.tablesLabel());
    }

    @Test
    void dollarTableNameIsKeptAsWritten() {
        SqlAnalysis a = analyze("SELECT * FROM ${tableName} WHERE id = #{id}", "SELECT");
        assertTrue(a.parsed());
        assertEquals("${tableName}(R)", a.tablesLabel());
    }

    @Test
    void unparsableSqlFallsBackToGuessing() {
        SqlAnalysis a = analyze("INSERT INTO logs VALUES (#{a}) ON SOMETHING STRANGE ((", "INSERT");
        assertFalse(a.parsed());
        assertTrue(a.heuristic());
        assertFalse(a.error().isEmpty());
        assertEquals("logs(C)", a.tablesLabel());
    }

    @Test
    void dualIsNotATable() {
        assertEquals("", analyze("SELECT SYSDATE FROM DUAL", "SELECT").tablesLabel());
    }

    @Test
    void columnsRememberTheirClauses() {
        SqlAnalysis a = analyze("SELECT u.name, COUNT(*) FROM users u JOIN orders o ON o.user_id = u.id "
                + "WHERE u.email = #{email} AND o.status IN (SELECT code FROM statuses WHERE active = 1) "
                + "GROUP BY u.name HAVING MAX(o.total) > 0 ORDER BY u.name", "SELECT");
        assertTrue(a.parsed(), a.error());
        assertEquals(EnumSet.of(Clause.SELECT, Clause.GROUP, Clause.ORDER), a.columns().get("users.name"));
        assertEquals(EnumSet.of(Clause.JOIN), a.columns().get("orders.user_id"));
        assertEquals(EnumSet.of(Clause.JOIN), a.columns().get("users.id"));
        assertEquals(EnumSet.of(Clause.WHERE), a.columns().get("users.email"));
        assertEquals(EnumSet.of(Clause.HAVING), a.columns().get("orders.total"));
        // 副問い合わせの列は、副問い合わせの中の句と外側の句の両方に数え、副問い合わせの FROM のテーブルの列にする
        assertEquals(EnumSet.of(Clause.SELECT, Clause.WHERE), a.columns().get("statuses.code"));
        assertEquals(EnumSet.of(Clause.WHERE), a.columns().get("statuses.active"));
    }

    @Test
    void correlatedSubqueryUsesOuterAlias() {
        SqlAnalysis a = analyze("SELECT id FROM users u WHERE EXISTS "
                + "(SELECT 1 FROM orders o WHERE o.user_id = u.id AND o.status = 'OPEN')", "SELECT");
        assertEquals(EnumSet.of(Clause.SELECT, Clause.WHERE), a.columns().get("users.id"));
        assertTrue(a.columns().get("orders.user_id").contains(Clause.WHERE));
        assertTrue(a.columns().containsKey("orders.status"));
        assertFalse(a.columns().containsKey("?.id"), a.columns().toString());
    }

    @Test
    void writeStatementsMarkSetAndValueColumns() {
        SqlAnalysis upd = analyze("UPDATE users SET name = #{name}, updated = created WHERE id = #{id}", "UPDATE");
        assertEquals(EnumSet.of(Clause.SET), upd.columns().get("users.name"));
        assertEquals(EnumSet.of(Clause.VALUE), upd.columns().get("users.created"));
        assertEquals(EnumSet.of(Clause.WHERE), upd.columns().get("users.id"));

        SqlAnalysis ins = analyze("INSERT INTO logs (id, message) VALUES (#{id}, #{message})", "INSERT");
        assertEquals(EnumSet.of(Clause.SET), ins.columns().get("logs.message"));

        SqlAnalysis del = analyze("DELETE FROM sessions WHERE expired_at < #{now}", "DELETE");
        assertEquals(EnumSet.of(Clause.WHERE), del.columns().get("sessions.expired_at"));
    }

    @Test
    void selectAliasInOrderByIsNotAColumn() {
        SqlAnalysis a = analyze("SELECT dept_id, COUNT(*) AS cnt FROM users GROUP BY dept_id ORDER BY cnt DESC", "SELECT");
        assertEquals(EnumSet.of(Clause.SELECT, Clause.GROUP), a.columns().get("users.dept_id"));
        assertFalse(a.columns().containsKey("users.cnt"), a.columns().toString());
    }

    @Test
    void orderByAliasOrPositionCountsTheColumnsOfTheItem() {
        SqlAnalysis alias = analyze("SELECT u.name AS n, o.total FROM users u JOIN orders o ON o.uid = u.id ORDER BY n DESC",
                "SELECT");
        assertEquals(EnumSet.of(Clause.SELECT, Clause.ORDER), alias.columns().get("users.name"));
        assertFalse(alias.columns().containsKey("?.n"), alias.columns().toString());
        // 別名が列の名前と同じでも、その項目の列を ORDER BY の列にする
        assertEquals(EnumSet.of(Clause.SELECT, Clause.ORDER),
                analyze("SELECT name AS name FROM users ORDER BY name", "SELECT").columns().get("users.name"));
        SqlAnalysis position = analyze("SELECT dept_id, COUNT(*) FROM emp GROUP BY 1 ORDER BY 2 DESC, 1", "SELECT");
        assertEquals(EnumSet.of(Clause.SELECT, Clause.GROUP, Clause.ORDER), position.columns().get("emp.dept_id"));
        SqlAnalysis grouped = analyze("SELECT YEAR(created_at) AS y, COUNT(*) AS c FROM orders GROUP BY y", "SELECT");
        assertEquals(EnumSet.of(Clause.SELECT, Clause.GROUP), grouped.columns().get("orders.created_at"));
    }

    @Test
    void orderByOfUnionCountsTheItemsOfEachSelect() {
        SqlAnalysis a = analyze("SELECT id FROM users UNION SELECT user_id FROM orders ORDER BY id", "SELECT");
        assertEquals(EnumSet.of(Clause.SELECT, Clause.ORDER), a.columns().get("users.id"));
        assertEquals(EnumSet.of(Clause.SELECT, Clause.ORDER), a.columns().get("orders.user_id"));
        assertFalse(a.columns().containsKey("?.id"), a.columns().toString());
        SqlAnalysis p = analyze("(SELECT id, name AS nm FROM users) UNION ALL (SELECT oid, title FROM orders) ORDER BY nm",
                "SELECT");
        assertEquals(EnumSet.of(Clause.SELECT, Clause.ORDER), p.columns().get("orders.title"));
        assertEquals(EnumSet.of(Clause.SELECT), p.columns().get("orders.oid"));
    }

    @Test
    void selectStarIsRecordedAsAllColumnsOfEachTable() {
        SqlAnalysis a = analyze("SELECT * FROM users WHERE id = #{id}", "SELECT");
        assertEquals(EnumSet.of(Clause.SELECT), a.columns().get("users.*"));
        assertEquals(EnumSet.of(Clause.WHERE), a.columns().get("users.id"));

        // JOIN した文の * は、それぞれのテーブルの *
        SqlAnalysis join = analyze("SELECT * FROM users u JOIN orders o ON o.user_id = u.id", "SELECT");
        assertEquals(EnumSet.of(Clause.SELECT), join.columns().get("users.*"));
        assertEquals(EnumSet.of(Clause.SELECT), join.columns().get("orders.*"));

        // 別名.* は、別名のテーブルの *
        SqlAnalysis alias = analyze("SELECT u.*, o.amount FROM users u JOIN orders o ON o.user_id = u.id", "SELECT");
        assertEquals(EnumSet.of(Clause.SELECT), alias.columns().get("users.*"));
        assertFalse(alias.columns().containsKey("orders.*"), alias.columns().toString());
        assertFalse(alias.columns().containsKey("u.*"), alias.columns().toString());
    }

    @Test
    void starThatReadsNoColumnIsNotRecorded() {
        // COUNT(*) と掛け算は列を読まない
        SqlAnalysis count = analyze("SELECT COUNT(*), price * qty AS total FROM items", "SELECT");
        assertFalse(count.columns().containsKey("items.*"), count.columns().toString());
        assertTrue(count.columns().containsKey("items.price"), count.columns().toString());

        // EXISTS の中の SELECT * は、行があるかだけを調べる
        SqlAnalysis exists = analyze("SELECT id FROM users u WHERE EXISTS (SELECT * FROM orders o WHERE o.user_id = u.id)",
                "SELECT");
        assertFalse(exists.columns().containsKey("orders.*"), exists.columns().toString());
        assertTrue(exists.columns().containsKey("orders.user_id"), exists.columns().toString());

        // 導出テーブルの * は、導出テーブルの中で読む列で数える
        SqlAnalysis derived = analyze("SELECT * FROM (SELECT id, name FROM users) t", "SELECT");
        assertFalse(derived.columns().keySet().stream().anyMatch(k -> k.endsWith(".*")), derived.columns().toString());
        assertTrue(derived.columns().containsKey("users.name"), derived.columns().toString());

        // 副問い合わせの別名.*、WITH の名前の *、DUAL の * も、テーブルの列ではない
        for (String sql : List.of("SELECT t.* FROM (SELECT id FROM users) t",
                "WITH t AS (SELECT id, name FROM users) SELECT * FROM t",
                "SELECT * FROM dual")) {
            SqlAnalysis a = analyze(sql, "SELECT");
            assertFalse(a.columns().keySet().stream().anyMatch(k -> k.endsWith(".*")), sql + " " + a.columns());
        }
    }

    @Test
    void derivedTableColumnsAreTracedToBaseColumns() {
        // 副問い合わせの別名の列は、中の SELECT の列。計算した値（SUM(x) s）は列ではない
        SqlAnalysis join = analyze("SELECT u.name, o.s FROM users u "
                + "LEFT JOIN (SELECT uid, SUM(x) s FROM orders GROUP BY uid) o ON o.uid = u.id", "SELECT");
        assertEquals(EnumSet.of(Clause.SELECT, Clause.JOIN, Clause.GROUP), join.columns().get("orders.uid"));
        assertFalse(join.columns().keySet().stream().anyMatch(k -> k.startsWith("?.")), join.columns().toString());

        SqlAnalysis where = analyze("SELECT t.id FROM (SELECT id, name FROM users) t WHERE t.name = #{name}", "SELECT");
        assertEquals(EnumSet.of(Clause.SELECT, Clause.WHERE), where.columns().get("users.name"));

        // 別名を付けた項目、テーブルを書かない列、何段も重ねた副問い合わせ
        assertEquals(EnumSet.of(Clause.SELECT),
                analyze("SELECT t.uid FROM (SELECT o.user_id AS uid FROM orders o) t", "SELECT").columns().get("orders.user_id"));
        assertEquals(EnumSet.of(Clause.SELECT, Clause.ORDER),
                analyze("SELECT id FROM (SELECT id FROM users) t ORDER BY id", "SELECT").columns().get("users.id"));
        assertEquals(EnumSet.of(Clause.SELECT),
                analyze("SELECT t.id FROM (SELECT * FROM (SELECT id FROM users) i) t", "SELECT").columns().get("users.id"));

        // 中が SELECT * なら、中のテーブルの列。中のテーブルが 2 つ以上なら決まらない
        assertEquals(EnumSet.of(Clause.SELECT),
                analyze("SELECT t.email FROM (SELECT * FROM users) t", "SELECT").columns().get("users.email"));
        assertTrue(analyze("SELECT t.email FROM (SELECT * FROM users u JOIN orders o ON o.uid = u.id) t", "SELECT")
                .columns().containsKey("?.email"));

        // UNION なら、それぞれの SELECT の列
        SqlAnalysis union = analyze("SELECT x.id FROM (SELECT id FROM a UNION SELECT id FROM b) x WHERE x.id > 0", "SELECT");
        assertEquals(EnumSet.of(Clause.SELECT, Clause.WHERE), union.columns().get("a.id"));
        assertEquals(EnumSet.of(Clause.SELECT, Clause.WHERE), union.columns().get("b.id"));

        // 中の列の並びに無い名前は、どのテーブルの列かが決まらない
        assertTrue(analyze("SELECT id FROM (SELECT id FROM users) t WHERE name = 'a'", "SELECT")
                .columns().containsKey("?.name"));
    }

    @Test
    void withColumnsAreTracedToBaseColumns() {
        SqlAnalysis a = analyze("WITH t AS (SELECT id, name FROM users) SELECT t.id FROM t WHERE t.name = 'a'", "SELECT");
        assertEquals(EnumSet.of(Clause.SELECT, Clause.WHERE), a.columns().get("users.name"));
        assertFalse(a.columns().keySet().stream().anyMatch(k -> k.startsWith("t.")), a.columns().toString());

        // WITH t (a, b) は位置で対応させる
        assertEquals(EnumSet.of(Clause.SELECT, Clause.WHERE),
                analyze("WITH t (a, b) AS (SELECT id, name FROM users) SELECT t.a FROM t WHERE t.b = 'x'", "SELECT")
                        .columns().get("users.name"));
        // WITH の中で別の WITH を使う
        assertEquals(EnumSet.of(Clause.SELECT, Clause.WHERE),
                analyze("WITH a AS (SELECT id FROM users), b AS (SELECT id FROM a) SELECT b.id FROM b WHERE b.id = 1",
                        "SELECT").columns().get("users.id"));
        // WITH RECURSIVE で同じ名前を使っても止まる
        SqlAnalysis rec = analyze("WITH RECURSIVE t AS (SELECT * FROM nodes UNION ALL "
                + "SELECT n.* FROM nodes n JOIN t ON n.parent_id = t.id) SELECT t.name FROM t", "SELECT");
        assertEquals(EnumSet.of(Clause.SELECT), rec.columns().get("nodes.name"));
        assertEquals(EnumSet.of(Clause.JOIN), rec.columns().get("nodes.id"));
        // WITH の中で自分自身から SELECT * する形も、たどり続けずに止まる
        SqlAnalysis self = analyze("WITH RECURSIVE t AS (SELECT id FROM nodes UNION ALL SELECT * FROM t WHERE id < 10) "
                + "SELECT t.id FROM t", "SELECT");
        assertTrue(self.parsed());
        assertTrue(self.columns().get("nodes.id").contains(Clause.SELECT), self.columns().toString());
    }

    @Test
    void setTargetsBelongToWrittenTable() {
        // FROM や USING に別のものを書いても、SET の左辺は書き込む先のテーブルの列
        SqlAnalysis upd = analyze("UPDATE users SET name = s.name FROM (SELECT id, name FROM staging) s "
                + "WHERE users.id = s.id", "UPDATE");
        assertEquals(EnumSet.of(Clause.SET), upd.columns().get("users.name"));
        assertEquals(EnumSet.of(Clause.SELECT, Clause.VALUE), upd.columns().get("staging.name"));

        SqlAnalysis merge = analyze("MERGE INTO stock t USING incoming s ON (t.id = s.id) "
                + "WHEN MATCHED THEN UPDATE SET qty = s.qty WHEN NOT MATCHED THEN INSERT (id, qty) VALUES (s.id, s.qty)",
                "UPDATE");
        assertEquals(EnumSet.of(Clause.SET), merge.columns().get("stock.qty"));
        assertEquals(EnumSet.of(Clause.JOIN, Clause.SET), merge.columns().get("stock.id"));

        // MySQL の UPDATE a JOIN b SET ... は、JOIN したテーブルの列も更新できるので決めない
        SqlAnalysis multi = analyze("UPDATE users u JOIN orders o ON o.uid = u.id SET total = 1", "UPDATE");
        assertTrue(multi.columns().containsKey("?.total"), multi.columns().toString());
    }

    @Test
    void insertWithoutColumnListWritesAllColumns() {
        SqlAnalysis values = analyze("INSERT INTO logs VALUES (#{id}, #{message})", "INSERT");
        assertEquals(EnumSet.of(Clause.SET), values.columns().get("logs.*"));

        SqlAnalysis copy = analyze("INSERT INTO users_bak SELECT * FROM users", "INSERT");
        assertEquals(EnumSet.of(Clause.SET), copy.columns().get("users_bak.*"));
        assertEquals(EnumSet.of(Clause.SELECT), copy.columns().get("users.*"));

        SqlAnalysis merge = analyze("MERGE INTO stock t USING incoming s ON (t.id = s.id) "
                + "WHEN NOT MATCHED THEN INSERT VALUES (s.id, s.qty)", "UPDATE");
        assertEquals(EnumSet.of(Clause.SET), merge.columns().get("stock.*"));

        // 列を書いた INSERT は、書いた列だけ
        SqlAnalysis listed = analyze("INSERT INTO logs (id) VALUES (#{id})", "INSERT");
        assertFalse(listed.columns().containsKey("logs.*"), listed.columns().toString());
    }

    @Test
    void unqualifiedColumnInJoinIsUnknownTable() {
        SqlAnalysis a = analyze("SELECT * FROM a JOIN b ON a.id = b.a_id WHERE flag = 1", "SELECT");
        assertEquals(EnumSet.of(Clause.WHERE), a.columns().get("?.flag"));
    }

    @Test
    void choiceVariantsAreMerged() {
        SqlAnalysis a = SqlAnalyzer.analyze(List.of("SELECT * FROM a ORDER BY x", "SELECT * FROM a JOIN b ON a.id = b.id"),
                "", "SELECT");
        assertEquals(2, a.variants());
        assertEquals(0, a.failed());
        assertEquals("a(R), b(R)", a.tablesLabel());
    }

    @Test
    void emptySqlIsNotGuessed() {
        SqlAnalysis empty = SqlAnalyzer.analyze(List.of(" "), "", "SELECT");
        assertFalse(empty.parsed());
        // 空の SQL からはテーブルを推定していないので、推定の印を付けない
        assertFalse(empty.heuristic());
        assertEquals("SQL が空です", empty.error());
        SqlAnalysis broken = SqlAnalyzer.analyze(List.of("SELECT FROM WHERE x"), "SELECT FROM WHERE x", "SELECT");
        assertTrue(broken.heuristic());
    }

    @Test
    void windowAndAggregateOrderColumnsAreCounted() {
        SqlAnalysis a = analyze("SELECT name, ROW_NUMBER() OVER (PARTITION BY dept_id ORDER BY salary DESC) rn, "
                + "LISTAGG(name, ',') WITHIN GROUP (ORDER BY hired), MAX(sal) KEEP (DENSE_RANK FIRST ORDER BY grade), "
                + "STRING_AGG(code, ',' ORDER BY seq), COUNT(*) FILTER (WHERE flag = 1) FROM emp", "SELECT");
        assertTrue(a.parsed(), a.error());
        for (String col : List.of("emp.dept_id", "emp.salary", "emp.hired", "emp.grade", "emp.seq", "emp.flag")) {
            assertEquals(EnumSet.of(Clause.SELECT), a.columns().get(col), col);
        }
        SqlAnalysis named = analyze("SELECT SUM(sal) OVER w FROM emp WINDOW w AS (PARTITION BY dept_id ORDER BY hired)",
                "SELECT");
        assertEquals(EnumSet.of(Clause.SELECT), named.columns().get("emp.dept_id"));
        assertEquals(EnumSet.of(Clause.SELECT), named.columns().get("emp.hired"));
        SqlAnalysis concat = analyze("SELECT GROUP_CONCAT(name ORDER BY seq SEPARATOR ',') FROM tags", "SELECT");
        assertEquals(EnumSet.of(Clause.SELECT), concat.columns().get("tags.name"));
        assertEquals(EnumSet.of(Clause.SELECT), concat.columns().get("tags.seq"));
    }

    @Test
    void usingColumnsBelongToBothSides() {
        SqlAnalysis a = analyze("SELECT o.id FROM users u JOIN orders o USING (user_id) JOIN items USING (order_id)",
                "SELECT");
        assertTrue(a.parsed(), a.error());
        assertEquals(EnumSet.of(Clause.JOIN), a.columns().get("users.user_id"));
        assertEquals(EnumSet.of(Clause.JOIN), a.columns().get("orders.user_id"));
        // 左に 2 つ以上のテーブルがあれば、右のテーブルの列にだけ決める
        assertEquals(EnumSet.of(Clause.JOIN), a.columns().get("items.order_id"));
        assertEquals(EnumSet.of(Clause.JOIN), a.columns().get("?.order_id"));
        // UPDATE ... FROM a JOIN b USING (k) の左は FROM のテーブルで、更新するテーブルではない
        SqlAnalysis upd = analyze("UPDATE t SET v = a.v FROM a JOIN b USING (k) WHERE t.id = a.id", "UPDATE");
        assertEquals(EnumSet.of(Clause.JOIN), upd.columns().get("a.k"));
        assertEquals(null, upd.columns().get("t.k"));
    }

    @Test
    void wholeSqlPlaceholderGivesAReadableError() {
        SqlAnalysis a = analyze("${sql}", "SELECT");
        assertFalse(a.parsed());
        assertEquals("SQL の全体が値の分からない ${...} なので、構文解析できません", a.error());
    }

    @Test
    void sqlServerBracketNamesAreParsedOnlyWhenNeeded() {
        SqlAnalysis a = analyze("UPDATE [dbo].[Users] SET [Name] = ? WHERE [Id] = ?", "UPDATE");
        assertTrue(a.parsed(), a.error());
        assertEquals(EnumSet.of(Clause.SET), a.columns().get("[dbo].[Users].[Name]"));
        // PostgreSQL の配列の添え字は、角かっこを名前としない読み方のまま
        SqlAnalysis arr = analyze("SELECT arr[1] FROM t", "SELECT");
        assertEquals(EnumSet.of(Clause.SELECT), arr.columns().get("t.arr"));
    }

    @Test
    void tablesCreatedBySelectIntoAndCreateTable() {
        assertEquals("{new_t=[C], t=[R]}", analyze("SELECT * INTO new_t FROM t WHERE f = 1", "SELECT").tables().toString());
        assertEquals("{t2=[C], t=[R]}", analyze("CREATE TABLE t2 AS SELECT * FROM t", "INSERT").tables().toString());
        assertEquals("{tmp_x=[D]}", analyze("DROP TABLE IF EXISTS tmp_x", "DELETE").tables().toString());
    }

    @Test
    void jdbcCallEscapesAreParsed() {
        SqlAnalysis a = analyze("{call proc_x(#{a}, #{b, mode=OUT, jdbcType=INTEGER})}", "SELECT");
        assertTrue(a.parsed(), a.error());
        assertTrue(analyze("{? = call fn_total(?)}", "SELECT").parsed());
    }

    @Test
    void guessedWritesFollowTheKeywordBeforeTheName() {
        // JSqlParser が読めない、データを書き換える WITH。DELETE の対象は D、INSERT の対象は C、WITH の名前はテーブルにしない
        SqlAnalysis cte = analyze("WITH moved AS (DELETE FROM src WHERE d < ? RETURNING *) INSERT INTO dst SELECT * FROM moved",
                "INSERT");
        assertFalse(cte.parsed());
        assertEquals("{src=[D], dst=[C]}", cte.tables().toString());
        assertTrue(cte.error().startsWith("構文解析のライブラリ（JSqlParser）が"), cte.error());
        // ON DUPLICATE KEY UPDATE と FOR UPDATE の後ろの語は、テーブルにしない
        SqlAnalysis upsert = analyze("INSERT INTO t (id, v) SELECT id, v FROM s WHERE x = ${broken ON DUPLICATE KEY UPDATE v = 1",
                "INSERT");
        assertEquals("{t=[C, U], s=[R]}", upsert.tables().toString());
        SqlAnalysis lock = analyze("SELECT * FROM t WHERE x = ${broken FOR UPDATE NOWAIT", "SELECT");
        assertEquals("{t=[R]}", lock.tables().toString());
        // is_delete や pre_merge のような列の名前は、DELETE や MERGE と見なさない
        assertEquals("{t=[R]}", analyze("SELECT id, is_delete FROM t WHERE x = ${broken", "SELECT").tables().toString());
        assertEquals("{x=[C], t=[R]}",
                analyze("SELECT id, pre_merge INTO x FROM t WHERE y = ${broken", "SELECT").tables().toString());
        // 構文解析できない DROP TABLE の複数のテーブルと TRUNCATE
        assertEquals("{a=[D], b=[D]}", analyze("DROP TABLE IF EXISTS a, b", "DELETE").tables().toString());
        assertEquals("{t=[D]}", analyze("TRUNCATE TABLE t ${broken", "DELETE").tables().toString());
    }

    @Test
    void dropOfIndexIsNotATable() {
        assertEquals("{}", analyze("DROP INDEX idx_users_name", "DELETE").tables().toString());
        assertEquals("{v=[D]}", analyze("DROP VIEW v", "DELETE").tables().toString());
    }

    @Test
    void generatorConditionBeforeValueIsParsed() {
        // MyBatis Generator の Example_Where_Clause。${criterion.condition} には「name =」のような列と演算子が入る
        String single = "select id, name from users WHERE ( ${criterion.condition} #{criterion.value} ) "
                + "order by ${orderByClause}";
        String between = "select id, name from users WHERE ( ${criterion.condition} #{criterion.value} "
                + "and #{criterion.secondValue} ) order by ${orderByClause}";
        SqlAnalysis a = SqlAnalyzer.analyze(List.of(single, between), single, "SELECT");
        assertTrue(a.parsed(), a.error());
        assertEquals(0, a.failed(), a.error());
        assertEquals(EnumSet.of(Clause.SELECT), a.columns().get("users.name"));
    }

    @Test
    void guessingIgnoresCommentsAndStrings() {
        SqlAnalysis a = analyze("SELECT a FROM t1 -- JOIN old_t ON x\nWHERE a = 'FROM fake_t' AND b = 'it''s FROM q' "
                + "CONNECT BY PRIOR ??? x", "SELECT");
        assertTrue(a.heuristic());
        assertEquals("t1(R)", a.tablesLabel());
        SqlAnalysis d = analyze("DELETE /* FROM old_t */ FROM t2 WHERE a = 'INTO x' ON SOMETHING STRANGE ((", "DELETE");
        assertTrue(d.heuristic());
        assertEquals("t2(D)", d.tablesLabel());
    }
}
