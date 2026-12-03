package mybatissqlsearch.xml;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** XML の要素またはテキストを表す。行番号を持たせるために DOM ではなく独自の木にしている。 */
public final class XNode {
    private final String name;
    private final String text;
    private final Map<String, String> attributes;
    private final List<XNode> children;
    private final int startLine;
    private int endLine;

    private XNode(String name, String text, Map<String, String> attributes, int startLine) {
        this.name = name;
        this.text = text;
        this.attributes = attributes;
        this.children = name == null ? Collections.emptyList() : new ArrayList<>();
        this.startLine = startLine;
        this.endLine = startLine;
    }

    public static XNode element(String name, Map<String, String> attributes, int line) {
        return new XNode(name, null, new LinkedHashMap<>(attributes), line);
    }

    public static XNode text(String text, int line) {
        return new XNode(null, text, Collections.emptyMap(), line);
    }

    public boolean isText() {
        return name == null;
    }

    public String name() {
        return name;
    }

    public String text() {
        return text;
    }

    public String attr(String key) {
        return attributes.get(key);
    }

    public Map<String, String> attributes() {
        return Collections.unmodifiableMap(attributes);
    }

    public List<XNode> children() {
        return children;
    }

    public List<XNode> childElements(String elementName) {
        List<XNode> list = new ArrayList<>();
        for (XNode c : children) {
            if (!c.isText() && c.name.equals(elementName)) {
                list.add(c);
            }
        }
        return list;
    }

    void addChild(XNode child) {
        children.add(child);
    }

    public int startLine() {
        return startLine;
    }

    public int endLine() {
        return endLine;
    }

    void setEndLine(int endLine) {
        this.endLine = endLine;
    }
}
