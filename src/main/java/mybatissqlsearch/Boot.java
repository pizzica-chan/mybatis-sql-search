package mybatissqlsearch;

import java.awt.GraphicsEnvironment;
import java.lang.reflect.Method;
import javax.swing.JOptionPane;

/**
 * jar の起動の入口。このクラスだけ Java 8 で読める形にしてある。
 * 古い Java で起動したときに、何も表示されずに終わるのを防ぎ、必要な版を案内する。
 */
public final class Boot {

    private static final int REQUIRED = 17;

    private Boot() {
    }

    public static void main(String[] args) throws Exception {
        int version = javaVersion();
        if (version < REQUIRED) {
            String message = "MyBatis SQL Search には Java " + REQUIRED + " 以降が必要です。\n"
                    + "いま起動に使った Java: " + System.getProperty("java.version") + "（"
                    + System.getProperty("java.home") + "）\n\n"
                    + "Java " + REQUIRED + " 以降を入れて、環境変数 JAVA_HOME にそのフォルダを設定してください。";
            System.err.println(message);
            boolean cli = args.length > 0 && ("--cli".equals(args[0]) || "--stop".equals(args[0]));
            if (!cli && !GraphicsEnvironment.isHeadless()) {
                JOptionPane.showMessageDialog(null, message, "MyBatis SQL Search", JOptionPane.ERROR_MESSAGE);
            }
            System.exit(1);
        }
        Method main = Class.forName("mybatissqlsearch.App").getMethod("main", String[].class);
        main.invoke(null, (Object) args);
    }

    /** "1.8" は 8、"17" は 17 を返す。 */
    private static int javaVersion() {
        String spec = System.getProperty("java.specification.version", "1.8");
        try {
            return spec.startsWith("1.") ? Integer.parseInt(spec.substring(2)) : Integer.parseInt(spec);
        } catch (NumberFormatException e) {
            return 0;
        }
    }
}
