package mybatissqlsearch.core;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.StringReader;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.regex.Pattern;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import mybatissqlsearch.model.XmlBean;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NamedNodeMap;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;
import org.xml.sax.InputSource;

/** Spring の XML の設定ファイル（beans 要素のファイル）から、bean 要素で登録したクラスを読む */
final class SpringXmlBeans {

    /** beans 要素で始まるファイル。名前空間の接頭辞（beans:beans）も含める */
    static final Pattern BEANS_ROOT = Pattern.compile("<(?:[\\w-]+:)?beans[\\s>]");

    private SpringXmlBeans() {
    }

    /** bean 要素を読む。XML として読めなければ空 */
    static List<XmlBean> read(byte[] bytes) {
        Document doc = parse(bytes);
        if (doc == null) {
            return List.of();
        }
        List<XmlBean> out = new ArrayList<>();
        NodeList all = doc.getElementsByTagName("*");
        for (int i = 0; i < all.getLength(); i++) {
            Element e = (Element) all.item(i);
            if (!isTag(e, "bean")) {
                continue;
            }
            String className = e.getAttribute("class").strip();
            // 抽象の定義と、ファクトリーのメソッドで作る Bean は、作るクラスが class 属性と違うので読まない
            if (className.isEmpty() || "true".equals(e.getAttribute("abstract")) || e.hasAttribute("factory-method")) {
                continue;
            }
            out.add(new XmlBean(beanName(e, className), className.replace('$', '.'), propertyRefs(e)));
        }
        return out;
    }

    /**
     * SqlSessionFactoryBean の configurationProperties に書いた値。MyBatis は mapper の ${...} をこの値で置き換える。
     * props 要素、map 要素、properties の形式で書いた value 要素を読む。ほかの Bean を ref で指したものは読まない
     */
    static Map<String, String> sessionFactoryProperties(byte[] bytes) {
        Document doc = parse(bytes);
        Map<String, String> out = new LinkedHashMap<>();
        if (doc == null) {
            return out;
        }
        NodeList all = doc.getElementsByTagName("*");
        for (int i = 0; i < all.getLength(); i++) {
            Element bean = (Element) all.item(i);
            if (!isTag(bean, "bean") || !bean.getAttribute("class").strip().endsWith("SqlSessionFactoryBean")) {
                continue;
            }
            for (Element p : children(bean, "property")) {
                if (!p.getAttribute("name").strip().equals("configurationProperties")) {
                    continue;
                }
                for (Element props : children(p, "props")) {
                    for (Element prop : children(props, "prop")) {
                        out.putIfAbsent(prop.getAttribute("key").strip(), prop.getTextContent().strip());
                    }
                }
                for (Element map : children(p, "map")) {
                    for (Element entry : children(map, "entry")) {
                        String value = entry.hasAttribute("value") ? entry.getAttribute("value")
                                : children(entry, "value").stream().map(Node::getTextContent).findFirst().orElse(null);
                        if (value != null) {
                            out.putIfAbsent(entry.getAttribute("key").strip(), value.strip());
                        }
                    }
                }
                for (Element value : children(p, "value")) {
                    Properties loaded = new Properties();
                    try {
                        loaded.load(new StringReader(value.getTextContent()));
                    } catch (IOException | IllegalArgumentException e) {
                        continue;
                    }
                    loaded.stringPropertyNames().forEach(k -> out.putIfAbsent(k, loaded.getProperty(k)));
                }
            }
        }
        out.remove("");
        return out;
    }

    private static List<Element> children(Element parent, String name) {
        List<Element> out = new ArrayList<>();
        for (Node c = parent.getFirstChild(); c != null; c = c.getNextSibling()) {
            if (c instanceof Element e && isTag(e, name)) {
                out.add(e);
            }
        }
        return out;
    }

    private static Document parse(byte[] bytes) {
        try {
            DocumentBuilderFactory f = DocumentBuilderFactory.newInstance();
            f.setNamespaceAware(false);
            f.setValidating(false);
            f.setExpandEntityReferences(false);
            f.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            f.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false);
            f.setFeature("http://xml.org/sax/features/external-general-entities", false);
            f.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
            DocumentBuilder b = f.newDocumentBuilder();
            b.setErrorHandler(null);
            return b.parse(new InputSource(new ByteArrayInputStream(bytes)));
        } catch (Exception e) {
            return null;
        }
    }

    private static boolean isTag(Node n, String name) {
        String tag = n.getNodeName();
        return tag.equals(name) || tag.endsWith(":" + name);
    }

    private static String beanName(Element e, String className) {
        String id = e.getAttribute("id").strip();
        if (!id.isEmpty()) {
            return id;
        }
        for (String n : e.getAttribute("name").split("[,;\\s]+")) {
            if (!n.isEmpty()) {
                return n;
            }
        }
        return className + "#0";
    }

    /** property 要素（ref 属性か、子の ref 要素）と、p:名前-ref 属性で入れる Bean の名前 */
    private static Map<String, String> propertyRefs(Element bean) {
        Map<String, String> out = new LinkedHashMap<>();
        NamedNodeMap attrs = bean.getAttributes();
        for (int i = 0; i < attrs.getLength(); i++) {
            String n = attrs.item(i).getNodeName();
            if (n.startsWith("p:") && n.endsWith("-ref")) {
                out.put(n.substring(2, n.length() - 4), attrs.item(i).getNodeValue().strip());
            }
        }
        for (Node c = bean.getFirstChild(); c != null; c = c.getNextSibling()) {
            if (!(c instanceof Element p) || !isTag(p, "property") || p.getAttribute("name").isEmpty()) {
                continue;
            }
            String ref = p.getAttribute("ref").strip();
            if (ref.isEmpty()) {
                for (Node r = p.getFirstChild(); r != null; r = r.getNextSibling()) {
                    if (r instanceof Element re && isTag(re, "ref")) {
                        ref = re.getAttribute("bean").strip();
                    }
                }
            }
            if (!ref.isEmpty()) {
                out.put(p.getAttribute("name").strip(), ref);
            }
        }
        return out;
    }
}
