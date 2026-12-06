package mybatissqlsearch.core;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.stream.Collectors;
import mybatissqlsearch.model.LoadResult;
import mybatissqlsearch.model.SqlStatement;
import mybatissqlsearch.model.SqlVariable;
import org.junit.jupiter.api.Test;

/**
 * 呼び出し元が ${...} に渡す値の読み方（enum の変数、switch 式、自分のメソッドの戻り値、if と else で入れた変数、
 * String.format）を確かめる。ソースは src/test/resources/dollarvalues にある
 */
class DollarValuesTest {

    @Test
    void valuesDecidedBySwitchMethodsAndBranches() throws Exception {
        Path root = Paths.get(DollarValuesTest.class.getResource("/dollarvalues").toURI());
        LoadResult result = MapperScanner.load(root, null, true);
        SqlStatement s = result.statements().stream().filter(x -> x.fullId().equals("v.m.VMapper.byTable")).findFirst()
                .orElseThrow();
        SqlVariable table = s.variables().get(0);
        String byMethod = table.sites().stream().map(x -> x.method().replaceFirst("^.*\\.", "") + "="
                + (x.kind() == SqlVariable.Kind.CONSTANT ? String.join("|", x.values()) : "?"))
                .collect(Collectors.joining(", "));
        assertEquals("c1=users, c2=logs_2024, c3=SALES|ARCHIVE, c4=SALES, c5=a|b, c6=x1|x2, c7=v7, c8=t_c8, "
                + "c9=from_method, c13=?, c14=USERS, c15=r1|r2, c17=second, c18=?, c16=log_2024", byMethod);
    }
}
