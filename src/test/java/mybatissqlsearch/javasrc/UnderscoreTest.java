package mybatissqlsearch.javasrc;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

/** 名前の無い変数 _ を読み直すときに、文字列とコメントの中の _ を変えないことを確かめる */
class UnderscoreTest {

    @Test
    void onlyUnderscoresOutsideLiteralsAndCommentsAreReplaced() {
        String src = "class A { /* _ */ // _\n String s = \"_\"; char c = '_'; String t = \"\"\"\n _ \"\"\";"
                + " int a_b = 1; void f() { try { } catch (Exception _) { } } }";
        String expected = "class A { /* _ */ // _\n String s = \"_\"; char c = '_'; String t = \"\"\"\n _ \"\"\";"
                + " int a_b = 1; void f() { try { } catch (Exception $) { } } }";
        assertEquals(expected, JavaSources.replaceUnderscores(src));
    }
}
