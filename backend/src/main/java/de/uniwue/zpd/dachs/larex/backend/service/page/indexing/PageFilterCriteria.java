package de.uniwue.zpd.dachs.larex.backend.service.page.indexing;

import de.uniwue.zpd.dachs.larex.backend.dto.PageDto;
import java.util.List;
import java.util.Set;

public record PageFilterCriteria(
        String textContent,
        String textQuery,
        List<String> labelIds,
        List<String> tags,
        Double confidenceMin,
        Double confidenceMax,
        List<String> confidenceElementTypes,
        Boolean hasComments,
        String commentText,
        List<String> workflowStates,
        Boolean changesRequested,
        String annotationPresence,
        Boolean onlyWithOpenSubtasks,
        List<PageFilterIndexService.XmlAttributePredicate> xmlAttributeFilters,
        boolean hasTextMismatch,
        Set<String> negatedFilters,
        String filterOperator
) {

    public PageFilterCriteria {
        xmlAttributeFilters = xmlAttributeFilters == null ? List.of() : List.copyOf(xmlAttributeFilters);
        negatedFilters = negatedFilters == null ? Set.of() : Set.copyOf(negatedFilters);
        filterOperator = "and".equalsIgnoreCase(filterOperator) ? "and" : "or";
    }

    public static PageFilterCriteria of(PageDto.FilterRequest request) {
        List<PageFilterIndexService.XmlAttributePredicate> xmlAttributePredicates = request.xmlAttributeFilters() == null
                ? List.of()
                : request.xmlAttributeFilters().stream()
                        .map(filter -> new PageFilterIndexService.XmlAttributePredicate(
                                filter.elementName(),
                                filter.attributeName(),
                                filter.operator(),
                                filter.value(),
                                filter.negated()))
                        .toList();
        return new PageFilterCriteria(
                request.textContent(),
                request.textQuery(),
                request.labelIds(),
                request.tags(),
                request.confidenceMin(),
                request.confidenceMax(),
                request.confidenceElementTypes(),
                request.hasComments(),
                request.commentText(),
                request.workflowStates(),
                request.changesRequested(),
                request.annotationPresence(),
                request.onlyWithOpenSubtasks(),
                xmlAttributePredicates,
                Boolean.TRUE.equals(request.hasTextMismatch()),
                request.negatedFilters(),
                request.filterOperator()
        );
    }

    public boolean isActive() {
        return hasText(textContent)
                || hasText(textQuery)
                || (labelIds != null && !labelIds.isEmpty())
                || (tags != null && !tags.isEmpty())
                || confidenceMin != null
                || confidenceMax != null
                || (confidenceElementTypes != null && !confidenceElementTypes.isEmpty())
                || Boolean.TRUE.equals(hasComments)
                || hasText(commentText)
                || (workflowStates != null && !workflowStates.isEmpty())
                || Boolean.TRUE.equals(changesRequested)
                || "with_xml".equals(annotationPresence)
                || "without_xml".equals(annotationPresence)
                || Boolean.TRUE.equals(onlyWithOpenSubtasks)
                || xmlAttributeFilters.stream().anyMatch(predicate -> hasText(predicate.attributeName()))
                || hasTextMismatch;
    }

    public boolean matchAll() {
        return "and".equals(filterOperator);
    }

    public boolean isNegated(String filterType) {
        return negatedFilters.contains(filterType);
    }

    private static boolean hasText(String value) {
        return value != null && !value.isBlank();
    }
}
