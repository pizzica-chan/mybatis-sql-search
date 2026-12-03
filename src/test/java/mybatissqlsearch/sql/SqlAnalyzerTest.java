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
}
