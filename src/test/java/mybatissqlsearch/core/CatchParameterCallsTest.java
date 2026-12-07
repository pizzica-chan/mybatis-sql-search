package mybatissqlsearch.core;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import mybatissqlsearch.javasrc.CallGraph;
import mybatissqlsearch.javasrc.JavaSources;
import mybatissqlsearch.model.LoadResult;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * catch の引数（RuoYi の catch (CaptchaException e) { e.getMessage() }）からの呼び出しを、呼び出しの木に入れることを確かめる
 */
class CatchParameterCallsTest {

    @TempDir
    static Path dir;
    private static CallGraph graph;

    private static void write(String relative, String text) throws Exception {
        Path p = dir.resolve(relative);
        Files.createDirectories(p.getParent());
        Files.writeString(p, text, StandardCharsets.UTF_8);
    }

    @BeforeAll
    static void load() throws Exception {
        write("e/BaseException.java", """
                package e;
                public class BaseException extends RuntimeException {
                    public String code() { return null; }
                }
                """);
        write("e/UserException.java", "package e; public class UserException extends BaseException { }");
        write("e/CaptchaException.java", "package e; public class CaptchaException extends UserException { }");
        write("s/Login.java", """
                package s;
                import e.CaptchaException;
                import e.UserException;
                public class Login {
                    public void single() { try { run(); } catch (CaptchaException ex) { ex.code(); } }
                    public void multi() { try { run(); } catch (UserException | IllegalStateException ex) { ex.code(); } }
                    void run() { }
                }
                """);
        LoadResult result = MapperScanner.load(dir, null, true);
        graph = CallGraph.build(new JavaSources(dir, result.sourceFiles(), w -> { }), result.sourceFiles(), n -> { });
    }

    @Test
    void callsFromCatchParameters() {
        // catch (A | B e) は A の型からの呼び出しにする
        assertEquals(List.of("Login.single", "Login.multi"), graph.callsTo("e.BaseException", "code").stream()
                .map(c -> graph.method(c.from()).displayName()).toList());
    }
}
