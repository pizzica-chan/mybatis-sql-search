package mybatissqlsearch.web;

import java.util.ArrayList;
import java.util.List;
import java.util.prefs.Preferences;

/** 利用者の設定。Windows ではレジストリ（HKCU\Software\JavaSoft\Prefs）に保存される。 */
final class Settings {

    private static final int MAX_RECENT = 10;
    /** 保存先のノード。テストでは別のノードを指定して、利用者の設定を書き換えないようにする。 */
    private final Preferences prefs = Preferences.userRoot().node(
            System.getProperty("mybatissqlsearch.prefsNode", "mybatissqlsearch"));

    synchronized List<String> recentFolders() {
        List<String> list = new ArrayList<>();
        for (String s : prefs.get("recentFolders", "").split("\n")) {
            if (!s.isBlank()) {
                list.add(s);
            }
        }
        return list;
    }

    synchronized void addRecentFolder(String folder) {
        List<String> list = recentFolders();
        list.removeIf(s -> s.equalsIgnoreCase(folder));
        list.add(0, folder);
        while (list.size() > MAX_RECENT) {
            list.remove(list.size() - 1);
        }
        prefs.put("recentFolders", String.join("\n", list));
    }

    synchronized String editorCommand() {
        return prefs.get("editorCommand", "");
    }

    synchronized void setEditorCommand(String command) {
        prefs.put("editorCommand", command == null ? "" : command.trim());
    }

    /** SQL に残った ${...} の値を、呼び出し元からたどるか。既定はたどる */
    synchronized boolean traceVariables() {
        return prefs.getBoolean("traceVariables", true);
    }

    synchronized void setTraceVariables(boolean on) {
        prefs.putBoolean("traceVariables", on);
    }
}
