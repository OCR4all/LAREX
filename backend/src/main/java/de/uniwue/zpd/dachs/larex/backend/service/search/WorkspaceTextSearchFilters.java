package de.uniwue.zpd.dachs.larex.backend.service.search;

import java.util.List;
import java.util.Objects;
import java.util.Set;

public record WorkspaceTextSearchFilters(
        Target target,
        List<Integer> textIndices,
        List<String> projectIds,
        CommentFilter comments,
        List<String> regionTypes,
        Double minConfidence,
        Double maxConfidence,
        Set<String> pageIds
) {

    public enum Target {
        TEXT,
        COMMENTS
    }

    public enum CommentFilter {
        ANY,
        WITH,
        WITHOUT
    }

    public static WorkspaceTextSearchFilters none() {
        return of(null, null, null, null, null, null, null);
    }

    public static WorkspaceTextSearchFilters of(String target,
                                                List<Integer> textIndices,
                                                List<String> projectIds,
                                                String comments,
                                                List<String> regionTypes,
                                                Double minConfidence,
                                                Double maxConfidence) {
        Double min = clampConfidence(minConfidence);
        Double max = clampConfidence(maxConfidence);
        return new WorkspaceTextSearchFilters(
                "comments".equalsIgnoreCase(target) ? Target.COMMENTS : Target.TEXT,
                textIndices == null ? List.of() : textIndices.stream()
                        .filter(Objects::nonNull)
                        .map(index -> index < 0 ? -1 : index)
                        .distinct()
                        .sorted()
                        .toList(),
                nonBlank(projectIds),
                parseCommentFilter(comments),
                nonBlank(regionTypes),
                min != null && min > 0.0 ? min : null,
                max != null && max < 1.0 ? max : null,
                null
        );
    }

    public WorkspaceTextSearchFilters withPageIds(Set<String> restrictedPageIds) {
        return new WorkspaceTextSearchFilters(target, textIndices, projectIds, comments, regionTypes, minConfidence, maxConfidence,
                restrictedPageIds == null ? null : Set.copyOf(restrictedPageIds));
    }

    public boolean excludesAllPages() {
        return pageIds != null && pageIds.isEmpty();
    }

    public boolean commentTarget() {
        return target == Target.COMMENTS;
    }

    private static CommentFilter parseCommentFilter(String value) {
        if ("with".equalsIgnoreCase(value)) {
            return CommentFilter.WITH;
        }
        if ("without".equalsIgnoreCase(value)) {
            return CommentFilter.WITHOUT;
        }
        return CommentFilter.ANY;
    }

    private static Double clampConfidence(Double value) {
        if (value == null || !Double.isFinite(value)) {
            return null;
        }
        return Math.max(0.0, Math.min(1.0, value));
    }

    private static List<String> nonBlank(List<String> values) {
        if (values == null) {
            return List.of();
        }
        return values.stream()
                .filter(value -> value != null && !value.isBlank())
                .map(String::trim)
                .distinct()
                .toList();
    }
}
