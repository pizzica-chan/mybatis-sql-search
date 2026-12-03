package com.example;

import java.util.List;
import java.util.Map;
import org.apache.ibatis.annotations.*;

public interface AccountMapper {

    String COLUMNS = "a.id, a.owner, a.balance";

    @Select({"SELECT " + COLUMNS, "FROM accounts a", "WHERE a.id = #{id}"})
    Account findById(long id);

    @Select("""
            SELECT a.id
            FROM accounts a
            WHERE a.owner = #{owner}
            """)
    List<Long> findByOwner(String owner);

    @Select("<script>SELECT * FROM accounts <where><if test='owner != null'>owner = #{owner}</if>"
            + "<include refid='com.example.CommonMapper.softDelete'><property name='alias' value='accounts'/></include>"
            + "</where></script>")
    List<Account> search(@Param("owner") String owner);

    @Insert("INSERT INTO accounts (owner, balance) VALUES (#{owner}, #{balance})")
    @SelectKey(statement = "SELECT LAST_INSERT_ID()", keyProperty = "id", before = false, resultType = long.class)
    int insert(Account account);

    @Update(value = "UPDATE accounts SET balance = balance + #{amount} WHERE id = #{id}", databaseId = "mysql")
    int addBalance(@Param("id") long id, @Param("amount") long amount);

    @Delete("DELETE FROM " + Tables.ACCOUNT + " WHERE id = #{id}")
    int delete(long id);

    @Select.List({
        @Select(value = "SELECT COUNT(*) FROM accounts", databaseId = "mysql"),
        @Select(value = "SELECT COUNT(1) FROM accounts", databaseId = "oracle")
    })
    int count();

    @SelectProvider(type = AccountSqlProvider.class, method = "findActive")
    List<Account> findActive(Map<String, Object> params);

    @UpdateProvider(AccountSqlProvider.class)
    int touch(long id);

    @DeleteProvider(type = AccountSqlProvider.class, method = "purge")
    int purge(String status);

    @InsertProvider(type = AccountSqlProvider.class, method = "insertHistory")
    int insertHistory(long id);
}
