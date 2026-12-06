package mybatissqlsearch.web;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.List;
import mybatissqlsearch.core.Impact;
import mybatissqlsearch.core.MapperScanner;
import mybatissqlsearch.javasrc.CallGraph;
import mybatissqlsearch.javasrc.JavaSources;
import mybatissqlsearch.model.LoadResult;
import mybatissqlsearch.model.SqlStatement;
import org.junit.jupiter.api.Test;

/** namespace の分からない共通の DAO を通した呼び出しに、影響範囲の CSV が「namespace 不明」の印を付けるかを確かめる */
class DaoPrefixCsvTest {

    @Test
    void uncertainCallsAreMarkedInRoutesAndTree() throws Exception {
        Path root = Paths.get(DaoPrefixCsvTest.class.getResource("/daoprefix").toURI());
        LoadResult result = MapperScanner.load(root, null, false);
        CallGraph g = CallGraph.build(new JavaSources(root, result.sourceFiles(), w -> { }), result.sourceFiles(), n -> { });
        List<SqlStatement> list = result.statements();
        int idx = -1;
        for (int i = 0; i < list.size(); i++) {
            if (list.get(i).fullId().equals("x.m.ItemMapper.findAll")) {
                idx = i;
            }
        }
        String csv = ImpactJson.impactCsvText(g, list, Impact.analyze(g, list, List.of(idx)));
        // 印と呼び出しの経路の列
        List<String> cols = Arrays.stream(csv.split("\r?\n")).skip(1)
                .map(r -> r.substring(1, r.length() - 1).split("\",\"", -1))
                .map(c -> c[0] + " | " + c[11] + " | " + c[12]).toList();
        assertEquals(List.of(
                "入口からの経路 | namespace 不明 | Service.d →（namespace 不明） x.m.ItemMapper.findAll",
                "文から呼び出し元へ | namespace 不明、呼び出し元なし | Service.d →（namespace 不明） x.m.ItemMapper.findAll"),
                cols);
    }
}
