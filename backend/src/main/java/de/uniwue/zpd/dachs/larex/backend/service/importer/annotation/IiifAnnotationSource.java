package de.uniwue.zpd.dachs.larex.backend.service.importer.annotation;

import java.util.Comparator;
import java.util.List;
import java.util.Locale;

public record IiifAnnotationSource(
        Kind kind,
        String url,
        String format,
        String profile,
        String label,
        String inlineJson
) {

    public enum Kind {
        PAGE_XML("PAGE XML"),
        ALTO("ALTO"),
        FINE_READER("FineReader XML"),
        HOCR("hOCR"),
        XML("XML"),
        ANNOTATIONS("IIIF annotations");

        private final String label;

        Kind(String label) {
            this.label = label;
        }

        public String label() {
            return label;
        }

        public boolean structuredOcr() {
            return this != ANNOTATIONS;
        }
    }

    public enum Selection {
        NONE, AUTO, PAGE_XML, ALTO, FINE_READER, HOCR, ANNOTATIONS;

        public static Selection parse(String value) {
            if (value == null || value.isBlank()) {
                return NONE;
            }
            try {
                return valueOf(value.trim().toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException e) {
                throw new IllegalArgumentException("Unsupported annotation source: " + value);
            }
        }

        boolean accepts(Kind kind) {
            return switch (this) {
                case NONE -> false;
                case AUTO -> true;
                case PAGE_XML -> kind == Kind.PAGE_XML || kind == Kind.XML;
                case ALTO -> kind == Kind.ALTO || kind == Kind.XML;
                case FINE_READER -> kind == Kind.FINE_READER || kind == Kind.XML;
                case HOCR -> kind == Kind.HOCR || kind == Kind.XML;
                case ANNOTATIONS -> kind == Kind.ANNOTATIONS;
            };
        }

        boolean acceptsDetected(Kind detected) {
            return this == AUTO || this == ANNOTATIONS || accepts(detected) && detected != Kind.XML;
        }
    }

    public boolean inline() {
        return inlineJson != null;
    }

    public String describe() {
        return kind.label() + (url == null ? " (embedded in the manifest)" : " from " + url);
    }

    public static List<IiifAnnotationSource> candidates(List<IiifAnnotationSource> sources, Selection selection) {
        if (sources == null || selection == Selection.NONE) {
            return List.of();
        }
        return sources.stream()
                .filter(source -> selection.accepts(source.kind()))
                .sorted(Comparator.comparingInt(source -> source.kind().ordinal()))
                .toList();
    }
}
