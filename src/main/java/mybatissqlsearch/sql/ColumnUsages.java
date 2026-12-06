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
import net.sf.jsqlparser.expression.AnalyticExpression;
import net.sf.jsqlparser.expression.Expression;
import net.sf.jsqlparser.expression.Function;
import net.sf.jsqlparser.expression.MySQLGroupConcat;
import net.sf.jsqlparser.expression.WindowDefinition;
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
import net.sf.jsqlparser.statement.select.AllColumns;
import net.sf.jsqlparser.statement.select.AllTableColumns;
import net.sf.jsqlparser.statement.select.FromItem;
import net.sf.jsqlparser.statement.select.Join;
import net.sf.jsqlparser.statement.select.OrderByElement;
import net.sf.jsqlparser.statement.select.ParenthesedSelect;
import net.sf.jsqlparser.statement.select.PlainSelect;
import net.sf.jsqlparser.statement.select.Select;
import net.sf.jsqlparser.statement.select.SelectItem;
import net.sf.jsqlparser.statement.select.SetOperationList;
import net.sf.jsqlparser.statement.select.Values;
import net.sf.jsqlparser.statement.select.WithItem;
import net.sf.jsqlparser.statement.update.Update;
import net.sf.jsqlparser.statement.update.UpdateSet;
import net.sf.jsqlparser.util.TablesNamesFinder;

/**
 * 構文解析した文の中で、列をどの句に書いたかと、テーブルを書かずに書いた列がどのテーブルの列かを調べる。
 *
 * <p>句は、副問い合わせの外側の句にも数える。テーブルは、列を書いた SELECT（副問い合わせ）の FROM と JOIN から決める。
 * 列に付けた別名がその SELECT に無ければ、外側の SELECT の別名を使う（相関副問い合わせ）。
 * テーブルを書かずに書いた列は、その SELECT の FROM と JOIN に書いたものがテーブル 1 つだけのとき、そのテーブルの列とする。
 *
 * <p>FROM の副問い合わせと WITH の名前の列（{@code (SELECT uid FROM orders) o} の {@code o.uid}）は、
 * 中の SELECT の列の並びで同じ名前の項目をたどり、元のテーブルの列とする（{@link #targets(Column)}）。
 * 項目が {@code SUM(x) s} のような計算した値なら、テーブルの列ではないので、たどった先を空にする。
 *
 * <p>{@code SELECT *} と {@code SELECT u.*}、列の並びを書かない {@code INSERT INTO t ...} は、テーブルのすべての列を使う。
 * テーブルの定義は読まないので、列の名前を「*」にした列（{@code users.*}）として記録する。
 * {@code SELECT *} は FROM と JOIN に書いたテーブルごとに記録する。副問い合わせと WITH の名前の * は記録せず、中の SELECT で読む列で数える。
 * DUAL の * は、SqlAnalyzer が文の使うテーブルと照らして外す。
 * EXISTS (SELECT * ...) の * は列を読まないので記録しない。
 */
final class ColumnUsages {

    private final IdentityHashMap<Column, EnumSet<Clause>> clauses = new IdentityHashMap<>();
    /** SELECT で付けた別名を ORDER BY などで使ったもの。列ではない。 */
    private final Set<Column> aliasRefs = java.util.Collections.newSetFromMap(new IdentityHashMap<>());
    /** JOIN ... USING (列) の列で、両側のテーブルの列に置き換えたもの */
    private final Set<Column> replaced = java.util.Collections.newSetFromMap(new IdentityHashMap<>());
    /** 句を調べて見つけた列。見つけた順。 */
    private final List<Column> found = new ArrayList<>();
    /** 列を書いた範囲で決まったテーブル。決まらない列は "?"。範囲で調べなかった列は入らない。 */
    private final IdentityHashMap<Column, String> tables = new IdentityHashMap<>();
    /** 副問い合わせの別名や WITH の名前の列と、中の SELECT でたどった先の列。空なら計算した値の列。 */
    private final IdentityHashMap<Column, List<Column>> targets = new IdentityHashMap<>();
    /** WITH の名前（比べる形）と、その WITH */
    private final Map<String, WithItem<?>> withItems = new HashMap<>();
    /** 副問い合わせを何段までたどるか。WITH RECURSIVE で同じ名前をたどり続けないようにする */
    private static final int MAX_DEPTH = 8;

    /**
     * @param st      文
     * @param selects 文の中の SELECT（副問い合わせを含む）。外側から内側の順に並べる
     */
    static ColumnUsages of(Statement st, List<Select> selects, Set<Select> existsSelects) {
        ColumnUsages u = new ColumnUsages();
        u.collectWithItems(withItemsOf(st));
        for (Select s : selects) {
            u.collectWithItems(s.getWithItemsList());
        }
        u.statement(st);
        for (Select s : selects) {
            if (s instanceof PlainSelect ps) {
                u.plainSelect(ps, !existsSelects.contains(ps));
            } else if (s instanceof SetOperationList ops) {
                u.setOperationOrder(ops);
            } else {
                u.tag(orderBy(s.getOrderByElements()), Clause.ORDER);
            }
        }
        return u;
    }

    /**
     * UNION などの最後の ORDER BY。並べ替えに使うのは結果の項目なので、最初の SELECT の項目の名前か別名、または番号で
     * 何番目の項目かを決め、それぞれの SELECT の同じ番目の項目に書いた列を ORDER BY の列として数える。
     * 項目を決められない式はそのまま ORDER BY の列にする
     */
    private void setOperationOrder(SetOperationList ops) {
        List<PlainSelect> branches = new ArrayList<>();
        for (Select each : ops.getSelects() == null ? List.<Select>of() : ops.getSelects()) {
            Select inner = each;
            while (inner instanceof ParenthesedSelect p && p.getSelect() != null) {
                inner = p.getSelect();
            }
            branches.add(inner instanceof PlainSelect ps ? ps : null);
        }
        PlainSelect first = branches.isEmpty() ? null : branches.get(0);
        for (Expression e : orderBy(ops.getOrderByElements())) {
            int index = -1;
            if (first != null && first.getSelectItems() != null) {
                List<SelectItem<?>> items = first.getSelectItems();
                if (e instanceof net.sf.jsqlparser.expression.LongValue n && n.getValue() >= 1 && n.getValue() <= items.size()) {
                    index = (int) n.getValue() - 1;
                } else if (e instanceof Column c && (c.getTable() == null || c.getTable().getName() == null)) {
                    for (int i = 0; i < items.size() && index < 0; i++) {
                        SelectItem<?> item = items.get(i);
                        String name = item.getAlias() != null && item.getAlias().getName() != null
                                ? item.getAlias().getName()
                                : item.getExpression() instanceof Column ic ? ic.getColumnName() : null;
                        if (name != null && key(name).equals(key(c.getColumnName()))) {
                            index = i;
                        }
                    }
                }
            }
            if (index < 0) {
                tag(e, Clause.ORDER);
                continue;
            }
            if (e instanceof Column c) {
                aliasRefs.add(c);
            }
            for (PlainSelect b : branches) {
                if (b != null && b.getSelectItems() != null && index < b.getSelectItems().size()) {
                    tag(b.getSelectItems().get(index).getExpression(), Clause.ORDER);
                }
            }
        }
    }

    /**
     * 句を調べて見つけた列。TablesNamesFinder は GROUP BY・ORDER BY・INSERT の列の並びなどを調べないので、
     * それらの列はここにだけ入る。
     */
    List<Column> found() {
        return found;
    }

    /** SELECT で付けた別名を参照しているだけで、列ではないか。USING の列を両側のテーブルの列に置き換えた元の列も含む */
    boolean isSelectAlias(Column c) {
        return aliasRefs.contains(c) || replaced.contains(c);
    }

    Set<Clause> clauses(Column c) {
        EnumSet<Clause> set = clauses.get(c);
        return set == null ? EnumSet.of(Clause.OTHER) : set;
    }

    /** 範囲から決まったテーブル。決まらなければ "?"。範囲で調べなかった列と、{@link #targets(Column)} のある列は null。 */
    String table(Column c) {
        return tables.get(c);
    }

    /**
     * 副問い合わせの別名や WITH の名前の列なら、中の SELECT でたどった先の列（たどった先の列にも、さらに先があることがある）。
     * 計算した値の列なら空。そのほかの列は null。
     */
    List<Column> targets(Column c) {
        return targets.get(c);
    }

    private static List<WithItem<?>> withItemsOf(Statement st) {
        if (st instanceof Select s) {
            return s.getWithItemsList();
        } else if (st instanceof Insert ins) {
            return ins.getWithItemsList();
        } else if (st instanceof Update upd) {
            return upd.getWithItemsList();
        } else if (st instanceof Delete del) {
            return del.getWithItemsList();
        } else if (st instanceof Merge merge) {
            return merge.getWithItemsList();
        }
        return null;
    }

    private void collectWithItems(List<WithItem<?>> list) {
        if (list == null) {
            return;
        }
        for (WithItem<?> w : list) {
            if (w.getAlias() != null && w.getSelect() != null) {
                withItems.putIfAbsent(key(w.getAlias().getName()), w);
            }
        }
    }

    private void statement(Statement st) {
        if (st instanceof Update upd) {
            Scope scope = new Scope();
            scope.add(upd.getTable());
            scope.add(upd.getFromItem());
            scope.addJoins(upd.getStartJoins());
            scope.addJoins(upd.getJoins());
            List<Object> nodes = new ArrayList<>();
            List<Column> written = sets(upd.getUpdateSets(), nodes);
            nodes.add(tag(upd.getWhere(), Clause.WHERE));
            nodes.addAll(joins(upd.getTable(), upd.getStartJoins()));
            // UPDATE t SET ... FROM a JOIN b USING (k) の JOIN の左は、FROM に書いたもの
            nodes.addAll(joins(upd.getFromItem() != null ? upd.getFromItem() : upd.getTable(), upd.getJoins()));
            nodes.add(tag(orderBy(upd.getOrderByElements()), Clause.ORDER));
            nodes.add(returning(upd.getReturningClause()));
            scope.resolve(nodes);
            if (upd.getStartJoins() == null || upd.getStartJoins().isEmpty()) {
                // MySQL の UPDATE a JOIN b SET ... は b の列も更新できるので、テーブルを書かない列は決めない
                writtenTo(written, upd.getTable());
            }
        } else if (st instanceof Delete del) {
            Scope scope = new Scope();
            scope.add(del.getTable());
            if (del.getUsingList() != null) {
                del.getUsingList().forEach(scope::add);
            }
            scope.addJoins(del.getJoins());
            List<Object> nodes = new ArrayList<>();
            nodes.add(tag(del.getWhere(), Clause.WHERE));
            nodes.addAll(joins(del.getTable(), del.getJoins()));
            nodes.add(tag(orderBy(del.getOrderByElements()), Clause.ORDER));
            nodes.add(returning(del.getReturningClause()));
            scope.resolve(nodes);
        } else if (st instanceof Insert ins) {
            Scope scope = new Scope();
            scope.add(ins.getTable());
            List<Object> nodes = new ArrayList<>();
            nodes.add(tag(ins.getColumns(), Clause.SET));
            if ((ins.getColumns() == null || ins.getColumns().isEmpty()) && ins.getSetUpdateSets() == null
                    && ins.getTable() != null && ins.getTable().getName() != null) {
                // INSERT INTO t VALUES (...) と INSERT INTO t SELECT ... は、t のすべての列に値を入れる
                nodes.add(tag(List.of(allColumns(ins.getTable())), Clause.SET));
            }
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
            List<Column> written = new ArrayList<>();
            nodes.add(tag(merge.getOnCondition(), Clause.JOIN));
            if (merge.getOperations() != null) {
                for (MergeOperation op : merge.getOperations()) {
                    if (op instanceof MergeUpdate mu) {
                        written.addAll(sets(mu.getUpdateSets(), nodes));
                        nodes.add(tag(mu.getWhereCondition(), Clause.WHERE));
                        nodes.add(tag(mu.getDeleteWhereCondition(), Clause.WHERE));
                    } else if (op instanceof MergeInsert mi) {
                        List<Column> inserted = tag(mi.getColumns(), Clause.SET);
                        nodes.add(inserted);
                        written.addAll(inserted);
                        if ((mi.getColumns() == null || mi.getColumns().isEmpty()) && merge.getTable() != null
                                && merge.getTable().getName() != null) {
                            // WHEN NOT MATCHED THEN INSERT VALUES (...) は、すべての列に値を入れる
                            nodes.add(tag(List.of(allColumns(merge.getTable())), Clause.SET));
                        }
                        nodes.add(tag(mi.getValues(), Clause.VALUE));
                        nodes.add(tag(mi.getWhereCondition(), Clause.WHERE));
                    }
                }
            }
            scope.resolve(nodes);
            writtenTo(written, merge.getTable());
        }
    }

    /**
     * UPDATE の SET の左辺と MERGE の UPDATE SET・INSERT の列は、テーブルを書かなくても、書き込む先のテーブルの列。
     * FROM や USING にもテーブルを書いた文でも、どのテーブルの列かが決まる。
     */
    private void writtenTo(List<Column> written, Table target) {
        if (target == null || target.getName() == null) {
            return;
        }
        for (Column c : written) {
            if (c.getTable() == null || c.getTable().getName() == null) {
                setTable(c, target.getFullyQualifiedName());
            }
        }
    }

    private void plainSelect(PlainSelect ps, boolean star) {
        Scope scope = new Scope();
        scope.add(ps.getFromItem());
        scope.addJoins(ps.getJoins());
        List<Object> nodes = new ArrayList<>();
        if (ps.getSelectItems() != null) {
            List<Expression> items = new ArrayList<>();
            for (SelectItem<?> item : ps.getSelectItems()) {
                items.add(item.getExpression());
                if (!star) {
                    continue;
                }
                if (item.getExpression() instanceof AllTableColumns all && all.getTable() != null) {
                    items.add(allColumns(all.getTable()));
                } else if (item.getExpression() instanceof AllColumns) {
                    for (String table : scope.tableNames) {
                        items.add(allColumns(new Table(table)));
                    }
                }
            }
            items.addAll(namedWindowExpressions(ps));
            nodes.add(tag(items, Clause.SELECT));
        }
        nodes.addAll(joins(ps.getFromItem(), ps.getJoins()));
        nodes.add(tag(ps.getWhere(), Clause.WHERE));
        if (ps.getGroupBy() != null) {
            nodes.add(tag(ps.getGroupBy().getGroupByExpressionList(), Clause.GROUP));
        }
        nodes.add(tag(ps.getHaving(), Clause.HAVING));
        List<Expression> orderExpressions = orderBy(ps.getOrderByElements());
        List<Column> ordering = tag(orderExpressions, Clause.ORDER);
        nodes.add(ordering);
        nodes.add(markSelectAliases(ps, orderExpressions, ordering, Clause.ORDER));
        if (ps.getGroupBy() != null) {
            List<Expression> groupExpressions = new ArrayList<>();
            for (Object o : ps.getGroupBy().getGroupByExpressionList()) {
                if (o instanceof Expression e) {
                    groupExpressions.add(e);
                }
            }
            nodes.add(markSelectAliases(ps, groupExpressions, columnsIn(groupExpressions), Clause.GROUP));
        }
        scope.resolve(nodes);
    }

    /**
     * ORDER BY cnt のように、SELECT で付けた別名だけを書いたものを、列から外す。その別名の項目と、ORDER BY 2 のように
     * 番号で指した項目に書いた列は、clause の句の列としても数える（SELECT u.name AS n ... ORDER BY n の users.name）
     */
    private List<Column> markSelectAliases(PlainSelect ps, List<Expression> expressions, List<Column> columns,
            Clause clause) {
        List<Column> out = new ArrayList<>();
        List<SelectItem<?>> items = ps.getSelectItems();
        if (items == null || expressions.isEmpty()) {
            return out;
        }
        Map<String, SelectItem<?>> aliases = new HashMap<>();
        for (SelectItem<?> item : items) {
            if (item.getAlias() != null && item.getAlias().getName() != null) {
                aliases.putIfAbsent(key(item.getAlias().getName()), item);
            }
        }
        for (Column c : columns) {
            SelectItem<?> item = aliases.get(key(c.getColumnName()));
            if ((c.getTable() == null || c.getTable().getName() == null) && item != null) {
                aliasRefs.add(c);
                out.addAll(tag(item.getExpression(), clause));
            }
        }
        for (Expression e : expressions) {
            if (e instanceof net.sf.jsqlparser.expression.LongValue n && n.getValue() >= 1 && n.getValue() <= items.size()) {
                out.addAll(tag(items.get((int) n.getValue() - 1).getExpression(), clause));
            }
        }
        return out;
    }

    /**
     * JOIN の ON と USING の列。USING (user_id) の列は、結合する両方のテーブルの列なので、JOIN の右のテーブルの列と、
     * 左が FROM のテーブル 1 つだけならそのテーブルの列として記録する（左が 2 つ以上なら、どのテーブルの列か決めない）。
     */
    private List<Object> joins(FromItem from, List<Join> joins) {
        List<Object> nodes = new ArrayList<>();
        if (joins == null) {
            return nodes;
        }
        for (int i = 0; i < joins.size(); i++) {
            Join j = joins.get(i);
            Collection<Expression> on = j.getOnExpressions();
            if (on != null) {
                nodes.add(tag(new ArrayList<>(on), Clause.JOIN));
            }
            if (j.getUsingColumns() == null) {
                continue;
            }
            List<Expression> using = new ArrayList<>();
            Table right = sideOf(j.getFromItem());
            Table left = i == 0 ? sideOf(from) : null;
            for (Column c : j.getUsingColumns()) {
                if (right == null || c.getTable() != null && c.getTable().getName() != null) {
                    using.add(c);
                    continue;
                }
                using.add(new Column(right, c.getColumnName()));
                if (left != null) {
                    using.add(new Column(left, c.getColumnName()));
                } else {
                    using.add(c);
                    continue;
                }
                replaced.add(c);
            }
            nodes.add(tag(using, Clause.JOIN));
        }
        return nodes;
    }

    /** USING の列を書くときに使う、結合する側の名前（別名か、テーブルの名前） */
    private static Table sideOf(FromItem item) {
        if (item == null) {
            return null;
        }
        if (item.getAlias() != null && item.getAlias().getName() != null) {
            return new Table(item.getAlias().getName());
        }
        return item instanceof Table t && t.getName() != null ? t : null;
    }

    /** SET の左辺と右辺の列に句を記録し、左辺の列を返す。 */
    private List<Column> sets(List<UpdateSet> sets, List<Object> nodes) {
        List<Column> written = new ArrayList<>();
        if (sets == null) {
            return written;
        }
        for (UpdateSet set : sets) {
            List<Column> left = tag(set.getColumns(), Clause.SET);
            nodes.add(left);
            written.addAll(left);
            nodes.add(tag(set.getValues(), Clause.VALUE));
        }
        return written;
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

    /** FROM や JOIN に書いた副問い合わせと WITH の名前。columnNames は WITH t (a, b) の列の並び（無ければ null）。 */
    private record Derived(Select select, List<String> columnNames) {
    }

    /** SELECT などの FROM と JOIN に書いたもの。 */
    private final class Scope {
        private final int depth;
        private int sources;
        private final List<String> tableNames = new ArrayList<>();
        private final List<Derived> derivedSources = new ArrayList<>();
        private final Map<String, String> aliases = new HashMap<>();
        private final Map<String, Derived> derived = new HashMap<>();

        Scope() {
            this(0);
        }

        Scope(int depth) {
            this.depth = depth;
        }

        void add(FromItem item) {
            if (item == null) {
                return;
            }
            sources++;
            String alias = item.getAlias() != null && item.getAlias().getName() != null
                    ? key(item.getAlias().getName()) : null;
            if (item instanceof Table t && t.getName() != null) {
                WithItem<?> w = t.getSchemaName() == null ? withItems.get(key(t.getName())) : null;
                if (w != null) {
                    addDerived(new Derived(w.getSelect(), withColumnNames(w)), key(t.getName()), alias);
                    return;
                }
                String name = t.getFullyQualifiedName();
                tableNames.add(name);
                aliases.putIfAbsent(key(name), name);
                aliases.putIfAbsent(key(t.getName()), name);
                if (alias != null) {
                    aliases.put(alias, name);
                }
            } else if (item instanceof Select sub) {
                addDerived(new Derived(sub, null), null, alias);
            } else if (alias != null) {
                // テーブル関数などに付けた別名は、どのテーブルの列かが決まらない
                aliases.put(alias, "?");
            }
        }

        private void addDerived(Derived d, String name, String alias) {
            derivedSources.add(d);
            if (name != null) {
                derived.put(name, d);
            }
            if (alias != null) {
                derived.put(alias, d);
                aliases.remove(alias);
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
                    resolve(c);
                }
            }
        }

        void resolve(Column c) {
            Table qualifier = c.getTable();
            if (qualifier != null && qualifier.getName() != null) {
                Derived d = derived.get(key(qualifier.getFullyQualifiedName()));
                if (d == null && qualifier.getSchemaName() == null) {
                    d = derived.get(key(qualifier.getName()));
                }
                if (d != null) {
                    setTargets(c, lookup(d, c.getColumnName(), depth + 1));
                    return;
                }
                String t = aliases.get(key(qualifier.getFullyQualifiedName()));
                if (t == null) {
                    t = aliases.get(key(qualifier.getName()));
                }
                if (t != null) {
                    setTable(c, t);
                }
            } else if (sources == 1 && tableNames.size() == 1) {
                setTable(c, tableNames.get(0));
            } else if (sources == 1 && derivedSources.size() == 1) {
                setTargets(c, lookup(derivedSources.get(0), c.getColumnName(), depth + 1));
            } else if (sources > 0) {
                setTable(c, "?");
            }
        }
    }

    private void setTable(Column c, String table) {
        tables.put(c, table);
        targets.remove(c);
    }

    private void setTargets(Column c, List<Column> list) {
        targets.put(c, list);
        tables.remove(c);
    }

    private static List<String> withColumnNames(WithItem<?> w) {
        if (w.getWithItemList() == null || w.getWithItemList().isEmpty()) {
            return null;
        }
        List<String> names = new ArrayList<>();
        for (SelectItem<?> item : w.getWithItemList()) {
            names.add(key(String.valueOf(item.getExpression())));
        }
        return names;
    }

    /**
     * 副問い合わせ（WITH の名前）の列 name を、中の SELECT の列の並びでたどる。UNION なら、それぞれの SELECT でたどる。
     * 計算した値の項目は、テーブルの列ではないので返さない。
     */
    private List<Column> lookup(Derived d, String name, int depth) {
        List<Column> out = new ArrayList<>();
        if (depth > MAX_DEPTH || name == null) {
            return out;
        }
        String k = key(name);
        for (PlainSelect ps : branches(d.select())) {
            List<SelectItem<?>> items = ps.getSelectItems();
            if (items == null) {
                continue;
            }
            SelectItem<?> hit = null;
            if (d.columnNames() != null) {
                int i = d.columnNames().indexOf(k);
                if (i >= 0 && i < items.size() && !(items.get(i).getExpression() instanceof AllColumns)) {
                    hit = items.get(i);
                }
            } else {
                hit = findItem(items, k);
            }
            if (hit != null) {
                if (hit.getExpression() instanceof Column col) {
                    out.add(col);
                }
                continue;
            }
            Column star = d.columnNames() == null ? throughStar(ps, items, name, depth) : null;
            if (star == null) {
                // 列の並びに無い名前は、どのテーブルの列かが決まらない
                star = new Column(name);
                setTable(star, "?");
            }
            out.add(star);
        }
        return out;
    }

    /** 別名か、別名を付けない列の名前が k の項目 */
    private static SelectItem<?> findItem(List<SelectItem<?>> items, String k) {
        for (SelectItem<?> item : items) {
            if (item.getAlias() != null && k.equals(key(item.getAlias().getName()))) {
                return item;
            }
        }
        for (SelectItem<?> item : items) {
            if (item.getAlias() == null && item.getExpression() instanceof Column col
                    && k.equals(key(col.getColumnName()))) {
                return item;
            }
        }
        return null;
    }

    /**
     * 列の並びに無い名前を、中の SELECT の * から来た列とみなし、中の範囲でテーブルを決めた列を作る。
     * * が無ければ null。* が 2 つ以上あれば、どれから来たかが決まらないので、テーブルを "?" にする。
     */
    private Column throughStar(PlainSelect ps, List<SelectItem<?>> items, String name, int depth) {
        List<SelectItem<?>> stars = new ArrayList<>();
        for (SelectItem<?> item : items) {
            if (item.getExpression() instanceof AllColumns) {
                stars.add(item);
            }
        }
        if (stars.isEmpty()) {
            return null;
        }
        if (stars.size() > 1) {
            Column c = new Column(name);
            setTable(c, "?");
            return c;
        }
        Column c = stars.get(0).getExpression() instanceof AllTableColumns all && all.getTable() != null
                ? new Column(all.getTable(), name) : new Column(name);
        Scope scope = new Scope(depth);
        scope.add(ps.getFromItem());
        scope.addJoins(ps.getJoins());
        scope.resolve(c);
        return c;
    }

    private static List<PlainSelect> branches(Select s) {
        List<PlainSelect> list = new ArrayList<>();
        if (s instanceof PlainSelect ps) {
            list.add(ps);
        } else if (s instanceof SetOperationList ops && ops.getSelects() != null) {
            for (Select each : ops.getSelects()) {
                list.addAll(branches(each));
            }
        } else if (s instanceof ParenthesedSelect p) {
            list.addAll(branches(p.getSelect()));
        }
        return list;
    }

    /** テーブルのすべての列を表す、列の名前が「*」の列 */
    private static Column allColumns(Table table) {
        return new Column(table, "*");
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

        @Override
        public <S> Void visit(AnalyticExpression a, S context) {
            super.visit(a, context);
            for (Expression e : windowExpressions(a)) {
                e.accept(this, context);
            }
            return null;
        }

        @Override
        public <S> Void visit(Function f, S context) {
            super.visit(f, context);
            for (Expression e : functionExpressions(f)) {
                e.accept(this, context);
            }
            return null;
        }

        @Override
        public <S> Void visit(MySQLGroupConcat g, S context) {
            super.visit(g, context);
            for (Expression e : groupConcatExpressions(g)) {
                e.accept(this, context);
            }
            return null;
        }
    }

    /** 集計関数の中の ORDER BY（STRING_AGG(x, ',' ORDER BY y) など）と、KEEP (... ORDER BY ...) に書いた式 */
    static List<Expression> functionExpressions(Function f) {
        List<Expression> out = new ArrayList<>(orderBy(f.getOrderByElements()));
        if (f.getKeep() != null) {
            out.addAll(orderBy(f.getKeep().getOrderByElements()));
        }
        return out;
    }

    /** MySQL の GROUP_CONCAT(x ORDER BY y) の x と y */
    static List<Expression> groupConcatExpressions(MySQLGroupConcat g) {
        List<Expression> out = new ArrayList<>();
        if (g.getExpressionList() != null) {
            for (Object e : g.getExpressionList()) {
                if (e instanceof Expression x) {
                    out.add(x);
                }
            }
        }
        out.addAll(orderBy(g.getOrderByElements()));
        return out;
    }

    /**
     * ウィンドウ関数の OVER (PARTITION BY ... ORDER BY ...) と、WITHIN GROUP (ORDER BY ...)、KEEP (... ORDER BY ...) に書いた式。
     * TablesNamesFinder はこれらの中を調べないので、列を集めるときに足す。
     */
    static List<Expression> windowExpressions(AnalyticExpression a) {
        List<Expression> out = new ArrayList<>();
        if (a.getPartitionExpressionList() != null) {
            for (Object e : a.getPartitionExpressionList()) {
                if (e instanceof Expression x) {
                    out.add(x);
                }
            }
        }
        out.addAll(orderBy(a.getOrderByElements()));
        out.addAll(orderBy(a.getFuncOrderBy()));
        if (a.getKeep() != null) {
            out.addAll(orderBy(a.getKeep().getOrderByElements()));
        }
        if (a.getFilterExpression() != null) {
            out.add(a.getFilterExpression());
        }
        return out;
    }

    /** SELECT の WINDOW w AS (PARTITION BY ... ORDER BY ...) に書いた式 */
    static List<Expression> namedWindowExpressions(PlainSelect ps) {
        List<Expression> out = new ArrayList<>();
        if (ps.getWindowDefinitions() == null) {
            return out;
        }
        for (WindowDefinition w : ps.getWindowDefinitions()) {
            if (w.getPartitionBy() != null && w.getPartitionBy().getPartitionExpressionList() != null) {
                for (Object e : w.getPartitionBy().getPartitionExpressionList()) {
                    if (e instanceof Expression x) {
                        out.add(x);
                    }
                }
            }
            if (w.getOrderBy() != null) {
                out.addAll(orderBy(w.getOrderBy().getOrderByElements()));
            }
        }
        return out;
    }
}
