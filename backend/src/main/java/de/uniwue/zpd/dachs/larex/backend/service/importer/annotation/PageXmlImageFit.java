package de.uniwue.zpd.dachs.larex.backend.service.importer.annotation;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.transform.OutputKeys;
import javax.xml.transform.Transformer;
import javax.xml.transform.TransformerFactory;
import javax.xml.transform.dom.DOMSource;
import javax.xml.transform.stream.StreamResult;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;

public final class PageXmlImageFit {

    private PageXmlImageFit() {
    }

    public record Fitted(byte[] pageXml, int regionCount, int lineCount, boolean scaled) {
    }

    public static Fitted fit(byte[] pageXml, String imageFilename, int imageWidth, int imageHeight) throws IOException {
        Document document = parse(pageXml);
        Element page = firstElement(document, "Page");
        if (page == null) {
            throw new IOException("The PAGE XML document has no Page element.");
        }
        int sourceWidth = intAttribute(page, "imageWidth");
        int sourceHeight = intAttribute(page, "imageHeight");
        boolean scale = sourceWidth > 0 && sourceHeight > 0
                && (sourceWidth != imageWidth || sourceHeight != imageHeight);
        if (scale) {
            double sx = (double) imageWidth / sourceWidth;
            double sy = (double) imageHeight / sourceHeight;
            scale(document.getDocumentElement(), sx, sy, imageWidth - 1, imageHeight - 1);
        }
        page.setAttribute("imageFilename", imageFilename);
        page.setAttribute("imageWidth", Integer.toString(imageWidth));
        page.setAttribute("imageHeight", Integer.toString(imageHeight));
        return new Fitted(
                write(document),
                count(document, "TextRegion"),
                count(document, "TextLine"),
                scale);
    }

    private static void scale(Element element, double sx, double sy, int maxX, int maxY) {
        if (element.hasAttribute("points")) {
            element.setAttribute("points", scalePoints(element.getAttribute("points"), sx, sy, maxX, maxY));
        }
        if ("Point".equals(element.getLocalName()) && element.hasAttribute("x") && element.hasAttribute("y")) {
            element.setAttribute("x", Integer.toString(scaled(element.getAttribute("x"), sx, maxX)));
            element.setAttribute("y", Integer.toString(scaled(element.getAttribute("y"), sy, maxY)));
        }
        NodeList children = element.getChildNodes();
        for (int i = 0; i < children.getLength(); i++) {
            if (children.item(i) instanceof Element child) {
                scale(child, sx, sy, maxX, maxY);
            }
        }
    }

    static String scalePoints(String points, double sx, double sy, int maxX, int maxY) {
        StringBuilder result = new StringBuilder();
        for (String pair : points.trim().split("\\s+")) {
            int comma = pair.indexOf(',');
            if (comma < 0) {
                continue;
            }
            if (!result.isEmpty()) {
                result.append(' ');
            }
            result.append(scaled(pair.substring(0, comma), sx, maxX))
                    .append(',')
                    .append(scaled(pair.substring(comma + 1), sy, maxY));
        }
        return result.toString();
    }

    private static int scaled(String value, double factor, int max) {
        long scaled = Math.round(Double.parseDouble(value.trim()) * factor);
        return (int) Math.max(0, Math.min(max, scaled));
    }

    private static int intAttribute(Element element, String name) {
        try {
            return Integer.parseInt(element.getAttribute(name).trim());
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private static Element firstElement(Document document, String localName) {
        NodeList nodes = document.getElementsByTagNameNS("*", localName);
        return nodes.getLength() == 0 ? null : (Element) nodes.item(0);
    }

    private static int count(Document document, String localName) {
        return document.getElementsByTagNameNS("*", localName).getLength();
    }

    private static Document parse(byte[] xml) throws IOException {
        try {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            factory.setNamespaceAware(true);
            factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
            factory.setXIncludeAware(false);
            factory.setExpandEntityReferences(false);
            return factory.newDocumentBuilder().parse(new ByteArrayInputStream(xml));
        } catch (Exception e) {
            throw new IOException("Could not read the PAGE XML document: " + e.getMessage(), e);
        }
    }

    private static byte[] write(Node document) throws IOException {
        try {
            TransformerFactory factory = TransformerFactory.newInstance();
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_STYLESHEET, "");
            Transformer transformer = factory.newTransformer();
            transformer.setOutputProperty(OutputKeys.ENCODING, "UTF-8");
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            transformer.transform(new DOMSource(document), new StreamResult(output));
            return output.toByteArray();
        } catch (Exception e) {
            throw new IOException("Could not write the PAGE XML document: " + e.getMessage(), e);
        }
    }
}
