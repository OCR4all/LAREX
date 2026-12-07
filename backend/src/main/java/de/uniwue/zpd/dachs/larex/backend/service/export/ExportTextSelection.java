package de.uniwue.zpd.dachs.larex.backend.service.export;

import de.uniwue.zpd.dachs.larex.backend.dto.page.core.PageDto;
import de.uniwue.zpd.dachs.larex.backend.dto.page.region.RegionDto;
import de.uniwue.zpd.dachs.larex.backend.dto.page.text.GlyphDto;
import de.uniwue.zpd.dachs.larex.backend.dto.page.text.TextContentVariantDto;
import de.uniwue.zpd.dachs.larex.backend.dto.page.text.TextLineDto;
import de.uniwue.zpd.dachs.larex.backend.dto.page.text.WordDto;
import de.uniwue.zpd.dachs.larex.backend.util.TextIndexDefaultsUtil;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

record ExportTextSelection(int textIndex, boolean fallback) {

    private static final String VARIANTS = "textContentVariants";

    PageDto apply(PageDto page, ObjectMapper objectMapper) {
        if (fallback || page == null) {
            return page;
        }
        JsonNode tree = objectMapper.valueToTree(page);
        keepSelectedIndex(tree);
        return objectMapper.treeToValue(tree, PageDto.class);
    }

    int linesWithoutSelectedText(PageDto page) {
        if (page == null) {
            return 0;
        }
        int count = 0;
        for (TextLineDto line : textLines(page.regions(), new ArrayList<>())) {
            LineText text = new LineText();
            text.add(line.textContentVariants(), textIndex);
            if (line.words() != null) {
                for (WordDto word : line.words()) {
                    if (word == null) {
                        continue;
                    }
                    text.add(word.textContentVariants(), textIndex);
                    if (word.glyphs() != null) {
                        for (GlyphDto glyph : word.glyphs()) {
                            if (glyph != null) {
                                text.add(glyph.textContentVariants(), textIndex);
                            }
                        }
                    }
                }
            }
            if (!text.selected && text.other) {
                count++;
            }
        }
        return count;
    }

    String warning(int lines, int pages) {
        String index = textIndex == TextIndexDefaultsUtil.UNINDEXED_TEXT_INDEX
                ? "no text without an index"
                : "no text at index " + textIndex;
        String subject = lines + (lines == 1 ? " line" : " lines")
                + " on " + pages + (pages == 1 ? " page" : " pages")
                + (lines == 1 ? " has " : " have ") + index;
        return fallback
                ? subject + ", so text from another index was used."
                : subject + ", so " + (lines == 1 ? "it was" : "they were") + " exported empty.";
    }

    private void keepSelectedIndex(JsonNode node) {
        if (node instanceof ObjectNode object) {
            for (Map.Entry<String, JsonNode> field : object.properties()) {
                if (VARIANTS.equals(field.getKey()) && field.getValue() instanceof ArrayNode variants) {
                    removeOtherIndices(variants);
                } else {
                    keepSelectedIndex(field.getValue());
                }
            }
        } else if (node instanceof ArrayNode array) {
            for (JsonNode element : array) {
                keepSelectedIndex(element);
            }
        }
    }

    private void removeOtherIndices(ArrayNode variants) {
        for (int i = variants.size() - 1; i >= 0; i--) {
            JsonNode index = variants.get(i).get("index");
            Integer value = index == null || !index.isIntegralNumber() ? null : index.intValue();
            if (!TextIndexDefaultsUtil.matchesTextIndex(value, textIndex)) {
                variants.remove(i);
            }
        }
    }

    private static List<TextLineDto> textLines(List<RegionDto> regions, List<TextLineDto> lines) {
        if (regions == null) {
            return lines;
        }
        for (RegionDto region : regions) {
            if (region == null) {
                continue;
            }
            if (region.textLines() != null) {
                region.textLines().stream().filter(java.util.Objects::nonNull).forEach(lines::add);
            }
            textLines(region.nestedRegions(), lines);
        }
        return lines;
    }

    private static final class LineText {
        private boolean selected;
        private boolean other;

        private void add(List<TextContentVariantDto> variants, int textIndex) {
            if (variants == null) {
                return;
            }
            for (TextContentVariantDto variant : variants) {
                if (variant == null || variant.unicode() == null || variant.unicode().isBlank()) {
                    continue;
                }
                if (TextIndexDefaultsUtil.matchesTextIndex(variant.index(), textIndex)) {
                    selected = true;
                } else {
                    other = true;
                }
            }
        }
    }
}
