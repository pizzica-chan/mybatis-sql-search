package mybatissqlsearch;

import mybatissqlsearch.web.Launcher;

/** 起動の入口。引数の先頭が --cli ならコマンドラインで、それ以外はブラウザの画面で動く。 */
public final class App {

    private App() {
    }

    public static void main(String[] args) throws Exception {
        if (args.length > 0 && args[0].equals("--cli")) {
            System.exit(Cli.run(java.util.Arrays.copyOfRange(args, 1, args.length)));
            return;
        }
        Launcher.start(args);
    }
}
