package mybatissqlsearch.javasrc;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;

/** MyBatis-Plus の Wrapper に書いた SQL の断片から、from と join の後ろのテーブルを取り出す */
class WrapperSqlTest {

    private static String tables(String sql) {
        Set<String> out = new TreeSet<>();
        boolean known = LibraryMappers.sqlTables(sql, out);
        return out + (known ? "" : " 不明");
    }

    @Test
    void tablesAfterFromAndJoin() {
        assertEquals("[a, b, c]", tables("select 1 from a x, b as y left join c on c.id = x.id where 1 = 1"));
        assertEquals("[app.users]", tables("select id from `app`.`users`"));
        // from (select ...) は中の SQL のテーブル
        assertEquals("[d]", tables("select * from (select id from d) t"));
        assertEquals("[]", tables("limit 10"));
        assertEquals("[e]", tables("select id from e where code = 'x'"));
    }

    @Test
    void unknownWhenTableIsNotWritten() {
        // ${...} と、足して組み立てた部分（\0）はテーブルが分からない
        assertEquals("[] 不明", tables("select id from ${table}"));
        assertEquals("[] 不明", tables("select id from \0 where x = 1"));
        assertEquals("[a] 不明", tables("select id from a join \0"));
    }
}
