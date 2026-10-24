package io.github.xxd763795151.fsconsole.esl.parser;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;
import org.xml.sax.InputSource;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import java.io.StringReader;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 安全的 XML 解析（禁用 DTD 与外部实体）。
 */
public final class XmlParser {

    private XmlParser() {
    }

    public static Element parse(String text) {
        if (text == null || text.isBlank() || !text.trim().startsWith("<")) {
            throw new IllegalArgumentException("结果不是 XML: " + abbreviate(text));
        }
        try {
            DocumentBuilderFactory f = DocumentBuilderFactory.newInstance();
            f.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            f.setFeature("http://xml.org/sax/features/external-general-entities", false);
            f.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
            f.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            f.setXIncludeAware(false);
            f.setExpandEntityReferences(false);
            DocumentBuilder builder = f.newDocumentBuilder();
            builder.setErrorHandler(null);
            Document doc = builder.parse(new InputSource(new StringReader(text.trim())));
            return doc.getDocumentElement();
        } catch (Exception e) {
            throw new IllegalArgumentException("无法解析 XML 结果: " + e.getMessage(), e);
        }
    }

    public static List<Element> children(Element parent, String name) {
        List<Element> result = new ArrayList<>();
        NodeList nodes = parent.getChildNodes();
        for (int i = 0; i < nodes.getLength(); i++) {
            Node n = nodes.item(i);
            if (n instanceof Element e && (name == null || name.equals(e.getTagName()))) {
                result.add(e);
            }
        }
        return result;
    }

    public static Element child(Element parent, String name) {
        List<Element> list = children(parent, name);
        return list.isEmpty() ? null : list.getFirst();
    }

    /** 叶子子元素的 名称 → 文本。 */
    public static Map<String, String> leafMap(Element parent) {
        Map<String, String> result = new LinkedHashMap<>();
        for (Element e : children(parent, null)) {
            if (children(e, null).isEmpty()) {
                result.put(e.getTagName(), e.getTextContent() == null ? "" : e.getTextContent().trim());
            }
        }
        return result;
    }

    static String abbreviate(String text) {
        if (text == null) {
            return "null";
        }
        String t = text.trim();
        return t.length() > 120 ? t.substring(0, 120) + "..." : t;
    }
}
