package mybatissqlsearch.core;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.file.Path;
import java.nio.file.Paths;
import mybatissqlsearch.model.LoadResult;
import mybatissqlsearch.model.SqlStatement;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Spring で MyBatis に渡す ${...} の値（application.yml、application-dev.properties、Spring の XML の
 * SqlSessionFactoryBean）を読むかを確かめる。ソースは src/test/resources/springprops にある
 */
class SpringPropertiesTest {

    private static SqlStatement statement;

    @BeforeAll
    static void load() throws Exception {
        Path root = Paths.get(SpringPropertiesTest.class.getResource("/springprops").toURI());
        LoadResult result = MapperScanner.load(root, null, false);
        statement = result.statements().get(0);
    }

    @Test
    void valuesFromSpring() {
        // t は mybatis-config.xml にも application.yml にもある。MyBatis と同じく Spring で渡した値を使う
        assertEquals("SELECT * FROM yml_t JOIN xml_keep USING (id) JOIN dotted_tbl USING (id) JOIN props_x USING (id)"
                + " JOIN value_v USING (id) JOIN late_tbl USING (id) JOIN bracket_tbl USING (id)"
                + " JOIN camel_tbl USING (id) WHERE c = 'quoted # not comment'", statement.searchText());
    }

    @Test
    void tablesComeFromTheReplacedSql() {
        assertEquals("yml_t(R), xml_keep(R), dotted_tbl(R), props_x(R), value_v(R), late_tbl(R), bracket_tbl(R),"
                + " camel_tbl(R)", statement.tables());
    }
}
