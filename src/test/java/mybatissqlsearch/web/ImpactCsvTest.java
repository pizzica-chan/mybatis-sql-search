package mybatissqlsearch.web;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.List;
import java.util.stream.IntStream;
import mybatissqlsearch.core.Impact;
import mybatissqlsearch.core.MapperScanner;
import mybatissqlsearch.javasrc.CallGraph;
import mybatissqlsearch.javasrc.JavaSources;
import mybatissqlsearch.model.LoadResult;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** 影響範囲の CSV を、Spring の作りをまねたテスト用のプロジェクトで確かめる */
class ImpactCsvTest {

    private static List<String> rows;

    @BeforeAll
    static void load() throws Exception {
        Path root = Paths.get(ImpactCsvTest.class.getResource("/impact").toURI());
        LoadResult result = MapperScanner.load(root, null);
        CallGraph g = CallGraph.build(new JavaSources(root, result.sourceFiles(), w -> { }), result.sourceFiles(), n -> { });
        List<Integer> idxs = IntStream.range(0, result.statements().size()).boxed().toList();
        String csv = ImpactJson.impactCsvText(g, result.statements(), Impact.analyze(g, result.statements(), idxs));
        rows = Arrays.asList(csv.split("\r?\n"));
    }

    /** 区分と文の id が一致する行の、段・メソッド・入口・印・経路の列 */
    private static List<String> tree(String statementId) {
        return rows.stream().filter(r -> r.startsWith("\"文から呼び出し元へ\"") && r.contains("." + statementId + "\",\""))
                .map(r -> {
                    String[] c = r.substring(1, r.length() - 1).split("\",\"", -1);
                    return String.join(" | ", c[5], c[6], c[10], c[11], c[12]);
                }).toList();
    }

    @Test
    void headerAndRoutesComeFirst() {
        assertEquals("﻿\"区分\",\"文の種類\",\"文\",\"文のファイル\",\"文の行\",\"段\",\"メソッド\",\"メソッドのファイル\",\"行\","
                + "\"入口の種類\",\"入口\",\"印\",\"呼び出しの経路\"", rows.get(0));
        assertTrue(rows.get(1).startsWith("\"入口からの経路\""), rows.get(1));
        // 経路の行は、文から呼び出し元へ の行より前に並べる
        int lastRoute = 0;
        int firstTree = rows.size();
        for (int i = 1; i < rows.size(); i++) {
            if (rows.get(i).startsWith("\"入口からの経路\"")) {
                lastRoute = i;
            } else if (firstTree == rows.size()) {
                firstTree = i;
            }
        }
        assertTrue(lastRoute < firstTree, lastRoute + " " + firstTree);
    }

    @Test
    void treeRowsFollowCallersFromTheStatement() {
        // @ で始まる値は、Excel が式と見ないように ' を付けて書く
        assertEquals(List.of(
                "1 | AuditOnOrder.on | '@EventListener |  | AuditOnOrder.on → com.example.app.mapper.UserMapper.insertAudit",
                "2 | OrderAppService.place |  |  | OrderAppService.place → AuditOnOrder.on → com.example.app.mapper.UserMapper.insertAudit",
                "3 | OrderController.place | POST /orders |  | OrderController.place → OrderAppService.place → AuditOnOrder.on"
                        + " → com.example.app.mapper.UserMapper.insertAudit"), tree("insertAudit"));
    }

    @Test
    void repeatedMethodsAreNotExpandedTwice() {
        // ping と pong は互いに呼び合うので、2 回目の ping は「くり返し」。
        // both には left と right の 2 つから来るので、2 回目は呼び出し元を書かない
        String s = " → com.example.app.diamond.DiamondMapper.countTags";
        assertEquals(List.of(
                "1 | DiamondService.count |  |  | DiamondService.count" + s,
                "2 | DiamondService.ping |  |  | DiamondService.ping → DiamondService.count" + s,
                "3 | DiamondService.pong |  |  | DiamondService.pong → DiamondService.ping → DiamondService.count" + s,
                "4 | DiamondService.ping |  | くり返し | DiamondService.ping → DiamondService.pong → DiamondService.ping"
                        + " → DiamondService.count" + s,
                "2 | DiamondService.left |  |  | DiamondService.left → DiamondService.count" + s,
                "3 | DiamondService.both |  |  | DiamondService.both → DiamondService.left → DiamondService.count" + s,
                "4 | DiamondService.api | GET /tags/count |  | DiamondService.api → DiamondService.both → DiamondService.left"
                        + " → DiamondService.count" + s,
                "2 | DiamondService.right |  |  | DiamondService.right → DiamondService.count" + s,
                "3 | DiamondService.both |  | 呼び出し元は上と同じ | DiamondService.both → DiamondService.right"
                        + " → DiamondService.count" + s),
                tree("countTags"));
    }

    @Test
    void treeRowsCarryMarksAndNestedSelects() {
        assertTrue(tree("findOrders").contains("1 | OrphanService.unused |  | private、呼び出し元なし | "
                + "OrphanService.unused → com.example.app.mapper.UserMapper.findOrders"), tree("findOrders").toString());
        assertTrue(tree("insertMail").contains("2 | NotifyController.any | POST /notify/any | 実装 2 個 | "
                + "NotifyController.any →（実装 2 個） MailNotifyService.send → com.example.app.mapper.UserMapper.insertMail"),
                tree("insertMail").toString());
        // 親クラスのメソッドが返す mapper からの RoleApi の呼び出しも入れ、resultMap のネストした select は経路に書く
        assertEquals(List.of(
                "1 | RoleApi.roles | GET /api/users/{id}/roles |  | RoleApi.roles"
                        + " → com.example.app.mapper.UserMapper.findUserWithRoles（resultMap） → com.example.app.mapper.UserMapper.findRoles",
                "1 | RoleController.roles | GET /users/{id}/roles |  | RoleController.roles"
                        + " → com.example.app.mapper.UserMapper.findUserWithRoles（resultMap） → com.example.app.mapper.UserMapper.findRoles"),
                tree("findRoles"));
    }
}
