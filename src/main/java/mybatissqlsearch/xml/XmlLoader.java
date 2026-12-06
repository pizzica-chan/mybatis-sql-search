package mybatissqlsearch.xml;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.StringReader;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.Map;
import javax.xml.parsers.ParserConfigurationException;
import javax.xml.parsers.SAXParser;
import javax.xml.parsers.SAXParserFactory;
import org.xml.sax.Attributes;
import org.xml.sax.InputSource;
import org.xml.sax.Locator;
import org.xml.sax.SAXException;
import org.xml.sax.XMLReader;
import org.xml.sax.ext.LexicalHandler;
import org.xml.sax.helpers.DefaultHandler;

/** XML を行番号付きの {@link XNode} の木として読む。DTD はネットワークから取りに行かない。 */
public final class XmlLoader {

    private XmlLoader() {
    }

    public static XNode parse(byte[] content, String systemId) throws IOException, SAXException {
        return parse(new InputSource(new ByteArrayInputStream(content)), systemId);
    }

    /**
     * 文字列にした XML を解析する。XML の宣言の encoding は使わない（宣言と違う文字コードで読んだ文字列を渡せる）
     */
    public static XNode parseText(String text, String systemId) throws IOException, SAXException {
        return parse(new InputSource(new StringReader(text)), systemId);
    }

    private static XNode parse(InputSource source, String systemId) throws IOException, SAXException {
        SAXParserFactory factory = SAXParserFactory.newInstance();
        factory.setNamespaceAware(false);
        factory.setValidating(false);
        setFeature(factory, "http://apache.org/xml/features/nonvalidating/load-external-dtd", false);
        setFeature(factory, "http://xml.org/sax/features/external-general-entities", false);
        setFeature(factory, "http://xml.org/sax/features/external-parameter-entities", false);
        SAXParser parser;
        try {
            parser = factory.newSAXParser();
        } catch (ParserConfigurationException e) {
            throw new IllegalStateException(e);
        }
        XMLReader reader = parser.getXMLReader();
        Handler handler = new Handler();
        reader.setEntityResolver((publicId, sysId) -> new InputSource(new StringReader("")));
        reader.setContentHandler(handler);
        reader.setErrorHandler(handler);
        try {
            reader.setProperty("http://xml.org/sax/properties/lexical-handler", handler);
        } catch (SAXException ignored) {
            // CDATA の区切りが分からなくても読み込みは続ける
        }
        source.setSystemId(systemId);
        reader.parse(source);
        return handler.root;
    }

    private static void setFeature(SAXParserFactory factory, String name, boolean value) {
        try {
            factory.setFeature(name, value);
        } catch (Exception ignored) {
            // パーサーが対応していない機能は設定しない
        }
    }

    /**
     * CDATA の区切りでテキストを分ける。MyBatis は CDATA と前後のテキストを別の部品として扱い、部品の間に空白を入れるので、
     * それに合わせる。コメントでは区切らない（MyBatis もコメントを除いたうえで前後のテキストを 1 つにつなげる）。
     */
    private static final class Handler extends DefaultHandler implements LexicalHandler {
        private final Deque<XNode> stack = new ArrayDeque<>();
        private final StringBuilder pendingText = new StringBuilder();
        private int pendingTextLine = -1;
        private Locator locator;
        private XNode root;

        @Override
        public void setDocumentLocator(Locator locator) {
            this.locator = locator;
        }

        private int line() {
            return locator == null ? 0 : locator.getLineNumber();
        }

        @Override
        public void startElement(String uri, String localName, String qName, Attributes atts) {
            flushText();
            Map<String, String> map = new LinkedHashMap<>();
            for (int i = 0; i < atts.getLength(); i++) {
                map.put(atts.getQName(i), atts.getValue(i));
            }
            XNode node = XNode.element(qName, map, line());
            if (stack.isEmpty()) {
                root = node;
            } else {
                stack.peek().addChild(node);
            }
            stack.push(node);
        }

        @Override
        public void endElement(String uri, String localName, String qName) {
            flushText();
            XNode node = stack.pop();
            node.setEndLine(line());
        }

        @Override
        public void characters(char[] ch, int start, int length) {
            if (pendingText.length() == 0) {
                pendingTextLine = line();
            }
            pendingText.append(ch, start, length);
        }

        private void flushText() {
            if (pendingText.length() > 0 && !stack.isEmpty()) {
                stack.peek().addChild(XNode.text(pendingText.toString(), pendingTextLine));
            }
            pendingText.setLength(0);
        }

        @Override
        public void startCDATA() {
            flushText();
        }

        @Override
        public void endCDATA() {
            flushText();
        }

        @Override
        public void startDTD(String name, String publicId, String systemId) {
        }

        @Override
        public void endDTD() {
        }

        @Override
        public void startEntity(String name) {
        }

        @Override
        public void endEntity(String name) {
        }

        @Override
        public void comment(char[] ch, int start, int length) {
        }

        @Override
        public void fatalError(org.xml.sax.SAXParseException e) throws SAXException {
            throw e;
        }

        @Override
        public void error(org.xml.sax.SAXParseException e) {
            // 検証はしないので、致命的でないエラーは無視する
        }
    }
}
