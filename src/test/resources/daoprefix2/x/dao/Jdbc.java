package x.dao;
import org.springframework.jdbc.core.JdbcTemplate;
public class Jdbc {
    private JdbcTemplate jdbc;
    private String schema;
    public int purge(String table) { return jdbc.update(schema + table); }
}
