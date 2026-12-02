package de.uniwue.zpd.dachs.larex.backend.service.importer.annotation;

import tools.jackson.databind.JsonNode;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

public final class IiifAnnotationDiscovery {

    private static final Pattern NON_OCR_METADATA = Pattern.compile("\\b(mets|mods|tei|marc|dublin ?core|rdf|bibtex|ead)\\b");

    private IiifAnnotationDiscovery() {
    }

    public static List<IiifAnnotationSource> discover(JsonNode canvas, String presentationVersion) {
        List<IiifAnnotationSource> sources = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        for (JsonNode link : linkedResources(canvas, presentationVersion)) {
            IiifAnnotationSource source = structured(link);
            if (source != null && seen.add(source.url())) {
                sources.add(source);
            }
        }
        JsonNode annotationContainers = "3".equals(presentationVersion)
                ? canvas.path("annotations")
                : canvas.path("otherContent");
        for (JsonNode container : items(annotationContainers)) {
            IiifAnnotationSource source = annotations(container, presentationVersion);
            if (source != null && (source.url() == null || seen.add(source.url()))) {
                sources.add(source);
            }
        }
        return List.copyOf(sources);
    }

    static IiifAnnotationSource.Kind classify(String format, String profile, String label, String url) {
        String f = lower(format);
        String p = lower(profile);
        String l = lower(label);
        String u = lower(url);
        if (p.contains("primaresearch.org/page") || l.contains("page xml") || l.contains("page-xml")) {
            return IiifAnnotationSource.Kind.PAGE_XML;
        }
        if (p.contains("loc.gov/standards/alto") || f.contains("alto") || l.contains("alto")) {
            return IiifAnnotationSource.Kind.ALTO;
        }
        if (p.contains("abbyy") || l.contains("finereader")) {
            return IiifAnnotationSource.Kind.FINE_READER;
        }
        if (p.contains("hocr") || f.contains("hocr") || l.contains("hocr")) {
            return IiifAnnotationSource.Kind.HOCR;
        }
        if (NON_OCR_METADATA.matcher(p + " " + l).find() || NON_OCR_METADATA.matcher(u).find()) {
            return null;
        }
        if (f.equals("application/xml") || f.equals("text/xml")) {
            return IiifAnnotationSource.Kind.XML;
        }
        return null;
    }

    private static List<JsonNode> linkedResources(JsonNode canvas, String presentationVersion) {
        List<JsonNode> links = new ArrayList<>();
        links.addAll(items(canvas.path("seeAlso")));
        links.addAll(items(canvas.path("rendering")));
        if ("3".equals(presentationVersion)) {
            for (JsonNode page : items(canvas.path("items"))) {
                for (JsonNode annotation : items(page.path("items"))) {
                    for (JsonNode body : items(annotation.path("body"))) {
                        links.addAll(items(body.path("seeAlso")));
                    }
                }
            }
        } else {
            for (JsonNode image : items(canvas.path("images"))) {
                links.addAll(items(image.path("resource").path("seeAlso")));
                links.addAll(items(image.path("seeAlso")));
            }
        }
        return links;
    }

    private static IiifAnnotationSource structured(JsonNode link) {
        String url = id(link);
        if (url == null) {
            return null;
        }
        String format = text(link.path("format"));
        String profile = text(link.path("profile"));
        String label = text(link.path("label"));
        IiifAnnotationSource.Kind kind = classify(format, profile, label, url);
        return kind == null ? null : new IiifAnnotationSource(kind, url, format, profile, label, null);
    }

    private static IiifAnnotationSource annotations(JsonNode container, String presentationVersion) {
        String url = id(container);
        String label = text(container.path("label"));
        boolean inline = "3".equals(presentationVersion)
                ? container.path("items").isArray()
                : container.path("resources").isArray();
        if (inline) {
            JsonNode entries = "3".equals(presentationVersion) ? container.path("items") : container.path("resources");
            if (entries.isEmpty()) {
                return null;
            }
            return new IiifAnnotationSource(IiifAnnotationSource.Kind.ANNOTATIONS, null, null, null, label, container.toString());
        }
        if (url == null) {
            return null;
        }
        return new IiifAnnotationSource(IiifAnnotationSource.Kind.ANNOTATIONS, url, null, null, label, null);
    }

    static List<JsonNode> items(JsonNode node) {
        if (node == null || node.isMissingNode() || node.isNull()) {
            return List.of();
        }
        if (node.isArray()) {
            List<JsonNode> children = new ArrayList<>();
            node.forEach(children::add);
            return children;
        }
        return List.of(node);
    }

    static String id(JsonNode node) {
        if (node == null || node.isMissingNode() || node.isNull()) {
            return null;
        }
        if (node.isString()) {
            return blankToNull(node.asString());
        }
        String id = blankToNull(node.path("id").asString(null));
        return id != null ? id : blankToNull(node.path("@id").asString(null));
    }

    static String text(JsonNode node) {
        if (node == null || node.isMissingNode() || node.isNull()) {
            return null;
        }
        if (node.isString() || node.isNumber()) {
            return blankToNull(node.asString());
        }
        List<String> parts = new ArrayList<>();
        if (node.isObject() && node.has("@value")) {
            return text(node.path("@value"));
        }
        for (JsonNode child : node.isArray() ? items(node) : node.values()) {
            String part = text(child);
            if (part != null) {
                parts.add(part);
            }
        }
        return parts.isEmpty() ? null : String.join(" ", parts);
    }

    private static String lower(String value) {
        return value == null ? "" : value.toLowerCase(Locale.ROOT);
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }
}
