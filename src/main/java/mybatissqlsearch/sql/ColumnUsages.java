package mybatissqlsearch.sql;

import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import mybatissqlsearch.model.SqlAnalysis.Clause;
import net.sf.jsqlparser.expression.Expression;
import net.sf.jsqlparser.schema.Column;
import net.sf.jsqlparser.schema.Table;
import net.sf.jsqlparser.statement.ReturningClause;
import net.sf.jsqlparser.statement.Statement;
import net.sf.jsqlparser.statement.delete.Delete;
import net.sf.jsqlparser.statement.insert.Insert;
import net.sf.jsqlparser.statement.merge.Merge;
import net.sf.jsqlparser.statement.merge.MergeInsert;
import net.sf.jsqlparser.statement.merge.MergeOperation;
import net.sf.jsqlparser.statement.merge.MergeUpdate;
import net.sf.jsqlparser.statement.select.FromItem;
import net.sf.jsqlparser.statement.select.Join;
import net.sf.jsqlparser.statement.select.OrderByElement;
import net.sf.jsqlparser.statement.select.PlainSelect;
import net.sf.jsqlparser.statement.select.Select;
import net.sf.jsqlparser.statement.select.SelectItem;
import net.sf.jsqlparser.statement.select.Values;
import net.sf.jsqlparser.statement.update.Update;
import net.sf.jsqlparser.statement.update.UpdateSet;
import net.sf.jsqlparser.util.TablesNamesFinder;

/**
 * 構文解析した文の中で、列をどの句に書いたかと、テーブルを書かずに書いた列がどのテーブルの列かを調べる。
 *
 * <p>句は、副問い合わせの外側の句にも数える。テーブルは、列を書いた SELECT（副問い合わせ）の FROM と JOIN から決める。
 * 列に付けた別名がその SELECT に無ければ、外側の SELECT の別名を使う（相関副問い合わせ）。
 * テーブルを書かずに書いた列は、その SELECT の FROM と JOIN に書いたものがテーブル 1 つだけのとき、そのテーブルの列とする。
 */
final class ColumnUsages {

    private final IdentityHashMap<Column, EnumSet<Clause>> clauses = new IdentityHashMap<>();
    /** SELECT で付けた別名を ORDER BY などで使ったもの。列ではない。 */
    private final Set<Column> aliasRefs = java.util.Collections.newSetFromMap(new IdentityHashMap<>());
    /** 句を調べて見つけた列。見つけた順。 */
    private final List<Column> found = new ArrayList<>();
    /** 列を書いた範囲で決まったテーブル。決まらない列は "?"。範囲で調べなかった列は入らない。 */
    private final IdentityHashMap<Column, String> tables = new IdentityHashMap<>();

    /**
     * @param st      文
     * @param selects 文の中の SELECT（副問い合わせを含む）。外側から内側の順に並べる
     */
    static ColumnUsages of(Statement st, List<Select> selects) {
        ColumnUsages u = new ColumnUsages();
        u.statement(st);
        for (Select s : selects) {
            if (s instanceof PlainSelect ps) {
                u.plainSelect(ps);
            } else {
                u.tag(orderBy(s.getOrderByElements()), Clause.ORDER);
            }
        }
        return u;
    }

    /**
     * 句を調べて見つけた列。TablesNamesFinder は GROUP BY・ORDER BY・INSERT の列の並びなどを調べないので、
     * それらの列はここにだけ入る。
     */
    List<Column> found() {
        return found;
    }

    /** SELECT で付けた別名を参照しているだけで、列ではないか。 */
    boolean isSelectAlias(Column c) {
        return aliasRefs.contains(c);
    }

    Set<Clause> clauses(Column c) {
        EnumSet<Clause> set = clauses.get(c);
        return set == null ? EnumSet.of(Clause.OTHER) : set;
    }

    /** 範囲から決まったテーブル。決まらなければ "?"。範囲で調べなかった列は null。 */
    String table(Column c) {
        return tables.get(c);
    }

    private void statement(Statement st) {
        if (st instanceof Update upd) {
            Scope scope = new Scope();
            scope.add(upd.getTable());
            scope.add(upd.getFromItem());
            scope.addJoins(upd.getStartJoins());
            scope.addJoins(upd.getJoins());
            List<Object> nodes = new ArrayList<>();
            sets(upd.getUpdateSets(), nodes);
            nodes.add(tag(upd.getWhere(), Clause.WHERE));
            nodes.addAll(joins(upd.getStartJoins()));
            nodes.addAll(joins(upd.getJoins()));
            nodes.add(tag(orderBy(upd.getOrderByElements()), Clause.ORDER));
            nodes.add(returning(upd.getReturningClause()));
            scope.resolve(nodes);
        } else if (st instanceof Delete del) {
            Scope scope = new Scope();
            scope.add(del.getTable());
            if (del.getUsingList() != null) {
                del.getUsingList().forEach(scope::add);
            }
            scope.addJoins(del.getJoins());
            List<Object> nodes = new ArrayList<>();
            nodes.add(tag(del.getWhere(), Clause.WHERE));
            nodes.addAll(joins(del.getJoins()));
            nodes.add(tag(orderBy(del.getOrderByElements()), Clause.ORDER));
            nodes.add(returning(del.getReturningClause()));
            scope.resolve(nodes);
        } else if (st instanceof Insert ins) {
            Scope scope = new Scope();
            scope.add(ins.getTable());
            List<Object> nodes = new ArrayList<>();
            nodes.add(tag(ins.getColumns(), Clause.SET));
            if (ins.getSelect() instanceof Values values) {
                tag(values.getExpressions(), Clause.VALUE);
            }
            sets(ins.getSetUpdateSets(), nodes);
            sets(ins.getDuplicateUpdateSets(), nodes);
            nodes.add(returning(ins.getReturningClause()));
            scope.resolve(nodes);
        } else if (st instanceof Merge merge) {
            Scope scope = new Scope();
            scope.add(merge.getTable());
            scope.add(merge.getFromItem());
            List<Object> nodes = new ArrayList<>();
            nodes.add(tag(merge.getOnCondition(), Clause.JOIN));
            if (merge.getOperations() != null) {
                for (MergeOperation op : merge.getOperations()) {
                    if (op instanceof MergeUpdate mu) {
                        sets(mu.getUpdateSets(), nodes);
                        nodes.add(tag(mu.getWhereCondition(), Clause.WHERE));
                        nodes.add(tag(mu.getDeleteWhereCondition(), Clause.WHERE));
                    } else if (op instanceof MergeInsert mi) {
                        nodes.add(tag(mi.getColumns(), Clause.SET));
                        nodes.add(tag(mi.getValues(), Clause.VALUE));
                        nodes.add(tag(mi.getWhereCondition(), Clause.WHERE));
                    }
                }
            }
            scope.resolve(nodes);
        }
    }

    private void plainSelect(PlainSelect ps) {
        Scope scope = new Scope();
        scope.add(ps.getFromItem());
        scope.addJoins(ps.getJoins());
        List<Object> nodes = new ArrayList<>();
        if (ps.getSelectItems() != null) {
            List<Expression> items = new ArrayList<>();
            for (SelectItem<?> item : ps.getSelectItems()) {
                items.add(item.getExpression());
            }
            nodes.add(tag(items, Clause.SELECT));
        }
        nodes.addAll(joins(ps.getJoins()));
        nodes.add(tag(ps.getWhere(), Clause.WHERE));
        if (ps.getGroupBy() != null) {
            nodes.add(tag(ps.getGroupBy().getGroupByExpressionList(), Clause.GROUP));
        }
        nodes.add(tag(ps.getHaving(), Clause.HAVING));
        List<Column> ordering = tag(orderBy(ps.getOrderByElements()), Clause.ORDER);
        nodes.add(ordering);
        markSelectAliases(ps, ordering);
        if (ps.getGroupBy() != null) {
            markSelectAliases(ps, columnsIn(ps.getGroupBy().getGroupByExpressionList()));
        }
        scope.resolve(nodes);
    }

    /** ORDER BY cnt のように、SELECT で付けた別名だけを書いたものを、列から外す。 */
    private void markSelectAliases(PlainSelect ps, List<Column> columns) {
        if (ps.getSelectItems() == null || columns.isEmpty()) {
            return;
        }
        Set<String> aliases = new java.util.HashSet<>();
        for (SelectItem<?> item : ps.getSelectItems()) {
            if (item.getAlias() != null && item.getAlias().getName() != null) {
                aliases.add(key(item.getAlias().getName()));
            }
        }
        for (Column c : columns) {
            if ((c.getTable() == null || c.getTable().getName() == null) && aliases.contains(key(c.getColumnName()))) {
                aliasRefs.add(c);
            }
        }
    }

    private List<Object> joins(List<Join> joins) {
        List<Object> nodes = new ArrayList<>();
        if (joins == null) {
            return nodes;
        }
        for (Join j : joins) {
            Collection<Expression> on = j.getOnExpressions();
            if (on != null) {
                nodes.add(tag(new ArrayList<>(on), Clause.JOIN));
            }
            if (j.getUsingColumns() != null) {
                nodes.add(tag(new ArrayList<Expression>(j.getUsingColumns()), Clause.JOIN));
            }
        }
        return nodes;
    }

    private void sets(List<UpdateSet> sets, List<Object> nodes) {
        if (sets == null) {
            return;
        }
        for (UpdateSet set : sets) {
            nodes.add(tag(set.getColumns(), Clause.SET));
            nodes.add(tag(set.getValues(), Clause.VALUE));
        }
    }

    private Object returning(ReturningClause r) {
        if (r == null) {
            return List.of();
        }
        List<Expression> items = new ArrayList<>();
        for (Object o : r) {
            if (o instanceof SelectItem<?> item) {
                items.add(item.getExpression());
            }
        }
        return tag(items, Clause.SELECT);
    }

    private static List<Expression> orderBy(List<OrderByElement> elements) {
        List<Expression> list = new ArrayList<>();
        if (elements != null) {
            for (OrderByElement e : elements) {
                list.add(e.getExpression());
            }
        }
        return list;
    }

    /** 式の中の列に句を記録し、見つけた列を返す。 */
    private List<Column> tag(Object node, Clause clause) {
        List<Column> found = columnsIn(node);
        for (Column c : found) {
            EnumSet<Clause> set = clauses.get(c);
            if (set == null) {
                set = EnumSet.noneOf(Clause.class);
                clauses.put(c, set);
                this.found.add(c);
            }
            set.add(clause);
        }
        return found;
    }

    private static List<Column> columnsIn(Object node) {
        Grabber g = new Grabber();
        if (node instanceof Expression e) {
            g.grab(e);
        } else if (node instanceof Collection<?> list) {
            for (Object o : list) {
                if (o instanceof Expression e) {
                    g.grab(e);
                }
            }
        }
        return g.found;
    }

    /** SELECT などの FROM と JOIN に書いたもの。 */
    private final class Scope {
        private int sources;
        private final List<String> tableNames = new ArrayList<>();
        private final Map<String, String> aliases = new HashMap<>();

        void add(FromItem item) {
            if (item == null) {
                return;
            }
            sources++;
            if (item instanceof Table t && t.getName() != null) {
                String name = t.getFullyQualifiedName();
                tableNames.add(name);
                aliases.putIfAbsent(key(name), name);
                aliases.putIfAbsent(key(t.getName()), name);
            }
            if (item.getAlias() != null && item.getAlias().getName() != null) {
                // 副問い合わせに付けた別名は、テーブルとしては扱わない
                aliases.put(key(item.getAlias().getName()),
                        item instanceof Table aliased ? aliased.getFullyQualifiedName() : "?");
            }
        }

        void addJoins(List<Join> joins) {
            if (joins != null) {
                for (Join j : joins) {
                    add(j.getFromItem());
                }
            }
        }

        /**
         * 範囲の中の列のテーブルを決める。副問い合わせの中の列も含むが、
         * 副問い合わせは外側より後に調べるので、内側の範囲で決まったテーブルで上書きされる。
         */
        @SuppressWarnings("unchecked")
        void resolve(List<Object> nodes) {
            for (Object n : nodes) {
                for (Column c : (List<Column>) n) {
                    Table qualifier = c.getTable();
                    if (qualifier != null && qualifier.getName() != null) {
                        String t = aliases.get(key(qualifier.getFullyQualifiedName()));
                        if (t == null) {
                            t = aliases.get(key(qualifier.getName()));
                        }
                        if (t != null) {
                            tables.put(c, t);
                        }
                    } else if (sources == 1 && tableNames.size() == 1) {
                        tables.put(c, tableNames.get(0));
                    } else if (sources > 0) {
                        tables.put(c, "?");
                    }
                }
            }
        }
    }

    private static String key(String name) {
        return name == null ? "" : name.replace("`", "").replace("\"", "").replace("[", "").replace("]", "")
                .toLowerCase(Locale.ROOT);
    }

    /** 式の中の列を、副問い合わせの中も含めて集める。 */
    private static final class Grabber extends TablesNamesFinder<Void> {
        final List<Column> found = new ArrayList<>();

        void grab(Expression e) {
            if (e == null) {
                return;
            }
            try {
                getTables(e);
            } catch (UnsupportedOperationException ignored) {
                // TablesNamesFinder が扱わない式の中は調べない
            }
        }

        @Override
        public <S> Void visit(Column column, S context) {
            found.add(column);
            return super.visit(column, context);
        }
    }
}
