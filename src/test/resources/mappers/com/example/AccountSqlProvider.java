package com.example;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.apache.ibatis.jdbc.SQL;

public class AccountSqlProvider {

    public String findActive(Map<String, Object> params) {
        return new SQL() {{
            SELECT("a.id", "a.owner");
            SELECT("b.name");
            FROM(Tables.ACCOUNT + " a");
            LEFT_OUTER_JOIN("branches b ON b.id = a.branch_id");
            WHERE("a.status = 'ACTIVE'");
            if (params.get("owner") != null) {
                WHERE("a.owner = #{owner}");
            }
            OR();
            WHERE("a.vip = 1");
            ORDER_BY("a.id");
        }}.toString();
    }

    public static String provideSql(long id) {
        return new SQL()
                .UPDATE(Tables.ACCOUNT)
                .SET("touched_at = CURRENT_TIMESTAMP")
                .WHERE("id = #{id}")
                .toString();
    }

    public String purge(String status) {
        StringBuilder sb = new StringBuilder("DELETE FROM ");
        sb.append(Tables.HISTORY);
        sb.append(" WHERE status = #{status}");
        if (status.equals("ALL")) {
            sb.append(" AND 1 = 1");
        }
        return sb.toString();
    }

    public String insertHistory(long id) {
        List<String> cols = new ArrayList<>();
        cols.add("id");
        cols.add("snapshot");
        String sql = "INSERT INTO " + Tables.HISTORY + " (" + String.join(", ", cols) + ")";
        sql += " SELECT id, " + describe() + " FROM accounts WHERE id = #{id}";
        return sql;
    }

    private String describe() {
        return "owner";
    }
}
