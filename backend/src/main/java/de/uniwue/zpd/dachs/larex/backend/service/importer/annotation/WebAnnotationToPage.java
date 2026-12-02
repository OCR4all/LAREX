package de.uniwue.zpd.dachs.larex.backend.service.importer.annotation;

import com.maxnth.page4j.geometry.Point;
import com.maxnth.page4j.geometry.Polygon;
import com.maxnth.page4j.geometry.Rect;
import com.maxnth.page4j.model.Metadata;
import com.maxnth.page4j.model.MetadataItem;
import com.maxnth.page4j.model.OrderedGroup;
import com.maxnth.page4j.model.OrderedGroupBuilder;
import com.maxnth.page4j.model.Page;
import com.maxnth.page4j.model.ReadingOrder;
import com.maxnth.page4j.model.Region;
import com.maxnth.page4j.model.RegionRef;
import com.maxnth.page4j.model.TextEquiv;
import com.maxnth.page4j.model.TextLine;
import com.maxnth.page4j.model.TextLineBuilder;
import com.maxnth.page4j.model.TextRegion;
import com.maxnth.page4j.model.TextRegionBuilder;
import com.maxnth.page4j.model.Word;
import com.maxnth.page4j.model.WordBuilder;
import com.maxnth.page4j.model.value.Language;
import com.maxnth.page4j.model.value.MetadataItemType;
import com.maxnth.page4j.model.value.PageDateTime;
import tools.jackson.databind.JsonNode;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class WebAnnotationToPage {

    public static final String IMPORT_STEP_NAME = "LAREX IIIF annotation import";

    private static final Pattern XYWH = Pattern.compile("xywh=(?:(pixel|percent):)?([\\d.]+),([\\d.]+),([\\d.]+),([\\d.]+)");
    private static final Pattern POINTS_ATTRIBUTE = Pattern.compile("points\\s*=\\s*[\"']([^\"']+)[\"']");
    private static final Pattern PATH_ATTRIBUTE = Pattern.compile("\\sd\\s*=\\s*[\"']([^\"']+)[\"']");
    private static final Pattern RECT_ELEMENT = Pattern.compile("<rect\\b([^>]*)>");
    private static final Pattern NUMBER = Pattern.compile("-?\\d*\\.?\\d+(?:[eE][-+]?\\d+)?");
    private static final Pattern PATH_TOKEN = Pattern.compile("[MmLlHhVvZzCcSsQqTtAa]|-?\\d*\\.?\\d+(?:[eE][-+]?\\d+)?");
    private static final Pattern TAG = Pattern.compile("<[^>]+>");

    private WebAnnotationToPage() {
    }

    public record Target(String canvasId, String imageFilename, int imageWidth, int imageHeight,
                         Long canvasWidth, Long canvasHeight) {
    }

    public record Result(Page page, int skippedAnnotations) {
    }

    private enum Granularity { BLOCK, LINE, WORD, OTHER }

    private enum Purpose { TEXT, COMMENT }

    private record Item(Granularity granularity, Purpose purpose, Polygon polygon, String text, Language language) {
    }

    private static final Item SKIPPED_FOR_OTHER_CANVAS = new Item(Granularity.OTHER, Purpose.COMMENT, Polygon.EMPTY, "", null);

    public static Optional<Result> convert(JsonNode container, Target target, String sourceDescription) {
        String containerGranularity = IiifAnnotationDiscovery.text(container.path("textGranularity"));
        List<Item> items = new ArrayList<>();
        int skipped = 0;
        for (JsonNode annotation : annotations(container)) {
            Item item = item(annotation, containerGranularity, target);
            if (item == null) {
                skipped++;
            } else if (item != SKIPPED_FOR_OTHER_CANVAS) {
                items.add(item);
            }
        }
        if (items.stream().noneMatch(item -> item.purpose() == Purpose.TEXT)) {
            return Optional.empty();
        }
        return Optional.of(new Result(page(items, target, sourceDescription), skipped));
    }

    private static List<JsonNode> annotations(JsonNode container) {
        if (container.path("items").isArray()) {
            return IiifAnnotationDiscovery.items(container.path("items"));
        }
        if (container.path("resources").isArray()) {
            return IiifAnnotationDiscovery.items(container.path("resources"));
        }
        if (container.isArray()) {
            return IiifAnnotationDiscovery.items(container);
        }
        return List.of();
    }

    private static Item item(JsonNode annotation, String containerGranularity, Target target) {
        Purpose purpose = purpose(annotation);
        if (purpose == null) {
            return null;
        }
        JsonNode targetNode = annotation.has("target") ? annotation.path("target") : annotation.path("on");
        JsonNode selectorTarget = firstTargetOnCanvas(targetNode, target.canvasId());
        if (selectorTarget == null) {
            return SKIPPED_FOR_OTHER_CANVAS;
        }
        Body body = body(annotation.has("body") ? annotation.path("body") : annotation.path("resource"));
        if (body.text() == null || body.text().isBlank()) {
            return null;
        }
        Polygon polygon = toImage(canvasPolygon(selectorTarget, target), target);
        if (polygon.size() < 3) {
            return null;
        }
        String granularity = IiifAnnotationDiscovery.text(annotation.path("textGranularity"));
        return new Item(
                granularity(granularity != null ? granularity : containerGranularity),
                purpose,
                polygon,
                body.text(),
                language(body.language()));
    }

    private static Purpose purpose(JsonNode annotation) {
        List<JsonNode> motivations = IiifAnnotationDiscovery.items(annotation.path("motivation"));
        if (motivations.isEmpty()) {
            return Purpose.TEXT;
        }
        for (JsonNode motivation : motivations) {
            String value = motivation.asString("").toLowerCase(Locale.ROOT);
            if (value.endsWith("supplementing") || value.endsWith("transcribing") || value.endsWith("painting")) {
                return Purpose.TEXT;
            }
            if (value.endsWith("commenting")) {
                return Purpose.COMMENT;
            }
        }
        return null;
    }

    private static Granularity granularity(String value) {
        if (value == null) {
            return Granularity.OTHER;
        }
        return switch (value.trim().toLowerCase(Locale.ROOT)) {
            case "block", "paragraph" -> Granularity.BLOCK;
            case "line" -> Granularity.LINE;
            case "word", "glyph" -> Granularity.WORD;
            default -> Granularity.OTHER;
        };
    }

    private static JsonNode firstTargetOnCanvas(JsonNode targetNode, String canvasId) {
        for (JsonNode candidate : IiifAnnotationDiscovery.items(targetNode)) {
            String source = candidate.isString()
                    ? candidate.asString()
                    : firstNonNull(
                            IiifAnnotationDiscovery.id(candidate.path("source")),
                            IiifAnnotationDiscovery.id(candidate.path("full")),
                            IiifAnnotationDiscovery.id(candidate));
            if (source == null || canvasId == null || stripFragment(source).equals(stripFragment(canvasId))) {
                return candidate;
            }
        }
        return null;
    }

    private static Polygon canvasPolygon(JsonNode target, Target canvas) {
        long width = canvas.canvasWidth() != null && canvas.canvasWidth() > 0 ? canvas.canvasWidth() : canvas.imageWidth();
        long height = canvas.canvasHeight() != null && canvas.canvasHeight() > 0 ? canvas.canvasHeight() : canvas.imageHeight();
        if (target.isString()) {
            return fragment(target.asString(), width, height).orElse(rectangle(0, 0, width, height));
        }
        List<JsonNode> selectors = new ArrayList<>(IiifAnnotationDiscovery.items(target.path("selector")));
        for (JsonNode selector : List.copyOf(selectors)) {
            selectors.addAll(IiifAnnotationDiscovery.items(selector.path("item")));
            selectors.addAll(IiifAnnotationDiscovery.items(selector.path("default")));
        }
        for (JsonNode selector : selectors) {
            String value = selector.path("value").asString(selector.path("chars").asString(null));
            if (value != null && value.contains("<")) {
                Optional<Polygon> svg = svg(value);
                if (svg.isPresent()) {
                    return svg.get();
                }
            }
        }
        for (JsonNode selector : selectors) {
            String value = selector.path("value").asString(null);
            if (value != null) {
                Optional<Polygon> fragment = fragment(value, width, height);
                if (fragment.isPresent()) {
                    return fragment.get();
                }
            }
        }
        String id = IiifAnnotationDiscovery.id(target);
        if (id != null) {
            Optional<Polygon> fragment = fragment(id, width, height);
            if (fragment.isPresent()) {
                return fragment.get();
            }
        }
        return rectangle(0, 0, width, height);
    }

    static Optional<Polygon> fragment(String value, long canvasWidth, long canvasHeight) {
        Matcher matcher = XYWH.matcher(value);
        if (!matcher.find()) {
            return Optional.empty();
        }
        double x = Double.parseDouble(matcher.group(2));
        double y = Double.parseDouble(matcher.group(3));
        double w = Double.parseDouble(matcher.group(4));
        double h = Double.parseDouble(matcher.group(5));
        if ("percent".equals(matcher.group(1))) {
            x = x * canvasWidth / 100;
            y = y * canvasHeight / 100;
            w = w * canvasWidth / 100;
            h = h * canvasHeight / 100;
        }
        if (w <= 0 || h <= 0) {
            return Optional.empty();
        }
        return Optional.of(rectangle(x, y, w, h));
    }

    static Optional<Polygon> svg(String svg) {
        Matcher points = POINTS_ATTRIBUTE.matcher(svg);
        if (points.find()) {
            List<double[]> coordinates = pairs(numbers(points.group(1)));
            if (coordinates.size() >= 3) {
                return Optional.of(polygon(coordinates));
            }
        }
        Matcher path = PATH_ATTRIBUTE.matcher(svg);
        if (path.find()) {
            List<double[]> coordinates = path(path.group(1));
            if (coordinates.size() >= 3) {
                return Optional.of(polygon(coordinates));
            }
        }
        Matcher rect = RECT_ELEMENT.matcher(svg);
        if (rect.find()) {
            Map<String, Double> attributes = numericAttributes(rect.group(1));
            Double width = attributes.get("width");
            Double height = attributes.get("height");
            if (width != null && height != null && width > 0 && height > 0) {
                return Optional.of(rectangle(attributes.getOrDefault("x", 0d), attributes.getOrDefault("y", 0d), width, height));
            }
        }
        return Optional.empty();
    }

    private static List<double[]> path(String d) {
        List<double[]> points = new ArrayList<>();
        Matcher tokens = PATH_TOKEN.matcher(d);
        List<String> parts = new ArrayList<>();
        while (tokens.find()) {
            parts.add(tokens.group());
        }
        boolean exact = true;
        char command = 'M';
        double x = 0;
        double y = 0;
        int index = 0;
        while (index < parts.size()) {
            String token = parts.get(index);
            if (Character.isLetter(token.charAt(0))) {
                command = token.charAt(0);
                index++;
                if (command == 'Z' || command == 'z') {
                    continue;
                }
            }
            boolean relative = Character.isLowerCase(command);
            int arity = switch (Character.toUpperCase(command)) {
                case 'M', 'L', 'T' -> 2;
                case 'H', 'V' -> 1;
                case 'S', 'Q' -> 4;
                case 'C' -> 6;
                case 'A' -> 7;
                default -> 0;
            };
            if (arity == 0 || index + arity > parts.size()) {
                break;
            }
            double[] values = new double[arity];
            try {
                for (int i = 0; i < arity; i++) {
                    values[i] = Double.parseDouble(parts.get(index + i));
                }
            } catch (NumberFormatException e) {
                break;
            }
            index += arity;
            switch (Character.toUpperCase(command)) {
                case 'H' -> x = relative ? x + values[0] : values[0];
                case 'V' -> y = relative ? y + values[0] : values[0];
                default -> {
                    if (Character.toUpperCase(command) != 'M' && Character.toUpperCase(command) != 'L') {
                        exact = false;
                    }
                    x = relative ? x + values[arity - 2] : values[arity - 2];
                    y = relative ? y + values[arity - 1] : values[arity - 1];
                }
            }
            points.add(new double[]{x, y});
            if (command == 'M') {
                command = 'L';
            } else if (command == 'm') {
                command = 'l';
            }
        }
        if (exact || points.size() < 3) {
            return points;
        }
        Rect box = polygon(points).boundingBox();
        return List.of(
                new double[]{box.left(), box.top()},
                new double[]{box.right(), box.top()},
                new double[]{box.right(), box.bottom()},
                new double[]{box.left(), box.bottom()});
    }

    private static Map<String, Double> numericAttributes(String attributes) {
        Map<String, Double> values = new LinkedHashMap<>();
        Matcher matcher = Pattern.compile("(\\w+)\\s*=\\s*[\"']([-\\d.]+)[\"']").matcher(attributes);
        while (matcher.find()) {
            try {
                values.put(matcher.group(1), Double.parseDouble(matcher.group(2)));
            } catch (NumberFormatException ignored) {
                values.remove(matcher.group(1));
            }
        }
        return values;
    }

    private static List<Double> numbers(String value) {
        List<Double> numbers = new ArrayList<>();
        Matcher matcher = NUMBER.matcher(value);
        while (matcher.find()) {
            numbers.add(Double.parseDouble(matcher.group()));
        }
        return numbers;
    }

    private static List<double[]> pairs(List<Double> numbers) {
        List<double[]> pairs = new ArrayList<>();
        for (int i = 0; i + 1 < numbers.size(); i += 2) {
            pairs.add(new double[]{numbers.get(i), numbers.get(i + 1)});
        }
        return pairs;
    }

    private static Polygon rectangle(double x, double y, double w, double h) {
        return polygon(List.of(
                new double[]{x, y},
                new double[]{x + w, y},
                new double[]{x + w, y + h},
                new double[]{x, y + h}));
    }

    private static Polygon polygon(List<double[]> coordinates) {
        Polygon.Builder builder = Polygon.builder();
        for (double[] point : coordinates) {
            builder.add((int) Math.round(point[0]), (int) Math.round(point[1]));
        }
        return builder.build();
    }

    private static Polygon toImage(Polygon canvasPolygon, Target target) {
        double sx = target.canvasWidth() != null && target.canvasWidth() > 0
                ? (double) target.imageWidth() / target.canvasWidth() : 1;
        double sy = target.canvasHeight() != null && target.canvasHeight() > 0
                ? (double) target.imageHeight() / target.canvasHeight() : 1;
        int maxX = Math.max(0, target.imageWidth() - 1);
        int maxY = Math.max(0, target.imageHeight() - 1);
        List<Point> points = new ArrayList<>();
        for (Point point : canvasPolygon.points()) {
            Point mapped = new Point(
                    clamp((int) Math.round(point.x() * sx), maxX),
                    clamp((int) Math.round(point.y() * sy), maxY));
            if (points.isEmpty() || !points.getLast().equals(mapped)) {
                points.add(mapped);
            }
        }
        if (points.size() > 1 && points.getFirst().equals(points.getLast())) {
            points.removeLast();
        }
        return new Polygon(points);
    }

    private static int clamp(int value, int max) {
        return Math.max(0, Math.min(max, value));
    }

    private record Body(String text, String language) {
    }

    private static Body body(JsonNode bodies) {
        List<String> texts = new ArrayList<>();
        String language = null;
        for (JsonNode body : IiifAnnotationDiscovery.items(bodies)) {
            if (body.isString()) {
                continue;
            }
            String purpose = body.path("purpose").asString("").toLowerCase(Locale.ROOT);
            if (purpose.endsWith("tagging") || purpose.endsWith("classifying") || purpose.endsWith("linking")) {
                continue;
            }
            String value = firstNonNull(
                    body.path("value").asString(null),
                    body.path("chars").asString(null),
                    body.path("@value").asString(null));
            if (value == null) {
                continue;
            }
            String format = body.path("format").asString("");
            texts.add(format.contains("html") || value.contains("</") ? stripHtml(value) : value.strip());
            if (language == null) {
                language = IiifAnnotationDiscovery.text(body.path("language"));
            }
        }
        return new Body(texts.isEmpty() ? null : String.join(" ", texts).strip(), language);
    }

    static String stripHtml(String html) {
        String text = html.replaceAll("(?i)<br\\s*/?>", " ");
        text = TAG.matcher(text).replaceAll("");
        return text.replace("&nbsp;", " ")
                .replace("&lt;", "<")
                .replace("&gt;", ">")
                .replace("&quot;", "\"")
                .replace("&#39;", "'")
                .replace("&apos;", "'")
                .replace("&amp;", "&")
                .replaceAll("\\s+", " ")
                .strip();
    }

    private static Language language(String code) {
        if (code == null || code.isBlank()) {
            return null;
        }
        String name = Locale.forLanguageTag(code.trim()).getDisplayLanguage(Locale.ENGLISH);
        if (name.isBlank()) {
            return null;
        }
        try {
            return Language.fromXml(name);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private static final class RegionDraft {
        final Polygon polygon;
        final String text;
        final Language language;
        final List<LineDraft> lines = new ArrayList<>();
        final List<String> comments = new ArrayList<>();

        RegionDraft(Polygon polygon, String text, Language language) {
            this.polygon = polygon;
            this.text = text;
            this.language = language;
        }
    }

    private static final class LineDraft {
        final Item item;
        final List<Item> words = new ArrayList<>();

        LineDraft(Item item) {
            this.item = item;
        }
    }

    private static Page page(List<Item> items, Target target, String sourceDescription) {
        List<Item> texts = items.stream().filter(item -> item.purpose() == Purpose.TEXT).toList();
        List<Item> blocks = texts.stream().filter(item -> item.granularity() == Granularity.BLOCK).toList();
        List<Item> lines = texts.stream().filter(item -> item.granularity() == Granularity.LINE).toList();
        List<Item> words = texts.stream().filter(item -> item.granularity() == Granularity.WORD).toList();
        List<Item> others = texts.stream().filter(item -> item.granularity() == Granularity.OTHER).toList();

        List<RegionDraft> regions = new ArrayList<>();
        List<RegionDraft> blockRegions = new ArrayList<>();
        for (Item block : blocks) {
            RegionDraft region = new RegionDraft(block.polygon(), lines.isEmpty() && words.isEmpty() ? null : block.text(), block.language());
            if (lines.isEmpty() && words.isEmpty()) {
                region.lines.add(new LineDraft(block));
            }
            blockRegions.add(region);
            regions.add(region);
        }

        List<Item> lineItems = lines.isEmpty() ? words : lines;
        List<Item> wordItems = lines.isEmpty() ? List.of() : words;
        List<LineDraft> lineDrafts = new ArrayList<>();
        RegionDraft run = null;
        for (Item line : lineItems) {
            LineDraft draft = new LineDraft(line);
            lineDrafts.add(draft);
            RegionDraft container = containing(blockRegions, line.polygon());
            if (container != null) {
                container.lines.add(draft);
                run = null;
                continue;
            }
            if (run == null) {
                run = new RegionDraft(null, null, line.language());
                regions.add(run);
            }
            run.lines.add(draft);
        }
        for (Item word : wordItems) {
            LineDraft line = containingLine(lineDrafts, word.polygon());
            if (line != null) {
                line.words.add(word);
            }
        }
        for (Item other : others) {
            RegionDraft region = new RegionDraft(other.polygon(), null, other.language());
            region.lines.add(new LineDraft(other));
            regions.add(region);
        }
        for (Item comment : items.stream().filter(item -> item.purpose() == Purpose.COMMENT).toList()) {
            RegionDraft region = containing(regions, comment.polygon());
            if (region == null) {
                region = new RegionDraft(comment.polygon(), null, null);
                regions.add(region);
            }
            region.comments.add(comment.text());
        }

        List<Region> pageRegions = new ArrayList<>();
        List<RegionRef> order = new ArrayList<>();
        int regionIndex = 0;
        for (RegionDraft draft : regions) {
            regionIndex++;
            String regionId = "iiif_r" + regionIndex;
            List<TextLine> textLines = new ArrayList<>();
            int lineIndex = 0;
            for (LineDraft line : draft.lines) {
                lineIndex++;
                String lineId = regionId + "_l" + lineIndex;
                List<Word> pageWords = new ArrayList<>();
                int wordIndex = 0;
                for (Item word : line.words) {
                    wordIndex++;
                    pageWords.add(WordBuilder.builder()
                            .id(lineId + "_w" + wordIndex)
                            .coords(word.polygon())
                            .textEquivs(List.of(textEquiv(word.text())))
                            .build());
                }
                textLines.add(TextLineBuilder.builder()
                        .id(lineId)
                        .primaryLanguage(line.item.language())
                        .coords(line.item.polygon())
                        .words(pageWords)
                        .textEquivs(List.of(textEquiv(line.item.text())))
                        .build());
            }
            Polygon polygon = draft.polygon != null ? draft.polygon : enclosing(textLines);
            TextRegionBuilder region = TextRegionBuilder.builder()
                    .id(regionId)
                    .primaryLanguage(draft.language)
                    .comments(draft.comments.isEmpty() ? null : String.join("\n", draft.comments))
                    .coords(polygon)
                    .textLines(textLines);
            String regionText = draft.text != null ? draft.text : joinedText(textLines);
            if (regionText != null) {
                region.textEquivs(List.of(textEquiv(regionText)));
            }
            pageRegions.add(region.build());
            order.add(new RegionRef(regionId));
        }

        OrderedGroup group = OrderedGroupBuilder.builder()
                .id("iiif_ro")
                .members(order)
                .build();
        PageDateTime now = PageDateTime.now();
        Metadata metadata = new Metadata(
                null,
                "LAREX",
                now,
                now,
                null,
                List.of(),
                List.of(new MetadataItem(
                        MetadataItemType.PROCESSING_STEP,
                        IMPORT_STEP_NAME,
                        "Converted from " + sourceDescription + " to PAGE XML.",
                        now,
                        List.of())));
        return Page.builder()
                .metadata(metadata)
                .imageFilename(target.imageFilename())
                .imageWidth(target.imageWidth())
                .imageHeight(target.imageHeight())
                .readingOrder(new ReadingOrder(null, group))
                .regions(pageRegions)
                .build();
    }

    private static TextEquiv textEquiv(String text) {
        return new TextEquiv(null, null, null, null, null, null, text);
    }

    private static String joinedText(List<TextLine> lines) {
        List<String> texts = lines.stream()
                .flatMap(line -> line.textEquivs().stream().limit(1))
                .map(TextEquiv::unicode)
                .toList();
        return texts.isEmpty() ? null : String.join("\n", texts);
    }

    private static Polygon enclosing(List<TextLine> lines) {
        int minX = Integer.MAX_VALUE;
        int minY = Integer.MAX_VALUE;
        int maxX = Integer.MIN_VALUE;
        int maxY = Integer.MIN_VALUE;
        for (TextLine line : lines) {
            Rect box = line.coords().boundingBox();
            minX = Math.min(minX, box.left());
            minY = Math.min(minY, box.top());
            maxX = Math.max(maxX, box.right());
            maxY = Math.max(maxY, box.bottom());
        }
        return rectangle(minX, minY, maxX - minX, maxY - minY);
    }

    private static RegionDraft containing(List<RegionDraft> regions, Polygon polygon) {
        Point center = centroid(polygon);
        for (RegionDraft region : regions) {
            if (region.polygon != null && region.polygon.contains(center.x(), center.y())) {
                return region;
            }
        }
        return null;
    }

    private static LineDraft containingLine(List<LineDraft> lines, Polygon polygon) {
        Point center = centroid(polygon);
        for (LineDraft line : lines) {
            if (line.item.polygon().contains(center.x(), center.y())) {
                return line;
            }
        }
        return null;
    }

    private static Point centroid(Polygon polygon) {
        return polygon.boundingBox().center();
    }

    private static String stripFragment(String uri) {
        int hash = uri.indexOf('#');
        return hash < 0 ? uri : uri.substring(0, hash);
    }

    @SafeVarargs
    private static <T> T firstNonNull(T... values) {
        for (T value : values) {
            if (value != null) {
                return value;
            }
        }
        return null;
    }
}
