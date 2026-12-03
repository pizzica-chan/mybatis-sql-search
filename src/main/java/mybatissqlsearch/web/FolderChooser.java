package mybatissqlsearch.web;

import java.io.File;
import java.util.concurrent.atomic.AtomicReference;
import javax.swing.JFileChooser;
import javax.swing.JFrame;
import javax.swing.SwingUtilities;

/**
 * フォルダを選ぶダイアログ。ブラウザの画面からはフォルダの絶対パスを取れないので、Java 側でダイアログを開く。
 */
final class FolderChooser {

    private FolderChooser() {
    }

    /** 選んだフォルダの絶対パスを返す。キャンセルしたら null。 */
    static synchronized String choose(String current) throws Exception {
        AtomicReference<String> result = new AtomicReference<>();
        SwingUtilities.invokeAndWait(() -> {
            // ブラウザの後ろに隠れないように、最前面の見えない親ウィンドウを使う
            JFrame owner = new JFrame();
            owner.setUndecorated(true);
            owner.setAlwaysOnTop(true);
            owner.setSize(1, 1);
            owner.setLocationRelativeTo(null);
            owner.setVisible(true);
            owner.toFront();
            try {
                JFileChooser chooser = new JFileChooser();
                if (current != null && !current.isBlank() && new File(current).isDirectory()) {
                    chooser.setCurrentDirectory(new File(current));
                }
                chooser.setFileSelectionMode(JFileChooser.DIRECTORIES_ONLY);
                chooser.setDialogTitle("mapper XML のあるフォルダを選ぶ");
                if (chooser.showOpenDialog(owner) == JFileChooser.APPROVE_OPTION) {
                    result.set(chooser.getSelectedFile().getAbsolutePath());
                }
            } finally {
                owner.dispose();
            }
        });
        return result.get();
    }
}
