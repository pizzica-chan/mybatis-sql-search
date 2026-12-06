package v.s;
import v.m.*;
import java.util.*;
public class VSvc {
    private VMapper m;
    private static final String PREFIX = "t_";
    public void c1() { m.byTable(Tables.USERS, 1); }
    public void c2() { m.byTable(Tables.LOGS, 1); }
    public void c3(Kind k) { m.byTable(k.name(), 1); }
    public void c4() { m.byTable(Kind.SALES.name(), 1); }
    public void c5(boolean f) { m.byTable(f ? "a" : "b", 1); }
    public void c6(int k) { String t = switch (k) { case 1 -> "x1"; default -> "x2"; }; m.byTable(t, 1); }
    public void c7() { m.byTable(String.valueOf("v7"), 1); }
    public void c8() { m.byTable(PREFIX + "c8", 1); }
    public void c9() { m.byTable(tableName(), 1); }
    private String tableName() { return "from_method"; }
    public void c10() { Query q = new Query(); q.setTable("q_t"); m.byQuery(q); }
    public void c11() { Map<String, Object> p = new HashMap<>(); p.put("t", "map_t"); m.byMap(p); }
    public void c12() { m.byMap(Map.of("t", "mapof_t")); }
    public void c13() { m.byTable(Kind.ARCHIVE.table(), 1); }
    public void c14() { m.byTable("users".toUpperCase(), 1); }
    public void c15() { String t; if (Math.random() > 0.5) { t = "r1"; } else { t = "r2"; } m.byTable(t, 1); }
    public void c17() { String t = "first"; t = "second"; m.byTable(t, 1); }
    public void c18() { m.byTable(overridable(), 1); }
    public String overridable() { return "o"; }
    public void c16() { m.byTable(String.format("log_%d", 2024), 1); }
}
