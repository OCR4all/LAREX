package de.uniwue.zpd.dachs.larex.backend.service.page.indexing;

import java.util.List;
import java.util.Set;

public final class PageFilterCriteriaBuilder {

    private final String filterOperator;
    private String textContent;
    private String textQuery;
    private List<String> labelIds;
    private List<String> tags;
    private Double confidenceMin;
    private Double confidenceMax;
    private List<String> confidenceElementTypes;
    private Boolean hasComments;
    private String commentText;
    private List<String> workflowStates;
    private String annotationPresence;
    private Boolean onlyWithOpenSubtasks;
    private List<PageFilterIndexService.XmlAttributePredicate> xmlAttributeFilters = List.of();
    private boolean hasTextMismatch;
    private Set<String> negatedFilters = Set.of();

    private PageFilterCriteriaBuilder(String filterOperator) {
        this.filterOperator = filterOperator;
    }

    public static PageFilterCriteriaBuilder matchAll() {
        return new PageFilterCriteriaBuilder("and");
    }

    public static PageFilterCriteriaBuilder matchAny() {
        return new PageFilterCriteriaBuilder("or");
    }

    public static PageFilterCriteriaBuilder withOperator(String filterOperator) {
        return new PageFilterCriteriaBuilder(filterOperator);
    }

    public PageFilterCriteriaBuilder textContent(String value) {
        textContent = value;
        return this;
    }

    public PageFilterCriteriaBuilder textQuery(String value) {
        textQuery = value;
        return this;
    }

    public PageFilterCriteriaBuilder labelIds(List<String> value) {
        labelIds = value;
        return this;
    }

    public PageFilterCriteriaBuilder tags(List<String> value) {
        tags = value;
        return this;
    }

    public PageFilterCriteriaBuilder confidence(Double min, Double max, List<String> elementTypes) {
        confidenceMin = min;
        confidenceMax = max;
        confidenceElementTypes = elementTypes;
        return this;
    }

    public PageFilterCriteriaBuilder hasComments(Boolean value) {
        hasComments = value;
        return this;
    }

    public PageFilterCriteriaBuilder commentText(String value) {
        commentText = value;
        return this;
    }

    public PageFilterCriteriaBuilder workflowStates(List<String> value) {
        workflowStates = value;
        return this;
    }

    public PageFilterCriteriaBuilder annotationPresence(String value) {
        annotationPresence = value;
        return this;
    }

    public PageFilterCriteriaBuilder onlyWithOpenSubtasks(Boolean value) {
        onlyWithOpenSubtasks = value;
        return this;
    }

    public PageFilterCriteriaBuilder xmlAttributeFilters(PageFilterIndexService.XmlAttributePredicate... value) {
        xmlAttributeFilters = List.of(value);
        return this;
    }

    public PageFilterCriteriaBuilder hasTextMismatch(boolean value) {
        hasTextMismatch = value;
        return this;
    }

    public PageFilterCriteriaBuilder negated(String... filterTypes) {
        negatedFilters = Set.of(filterTypes);
        return this;
    }

    public PageFilterCriteria build() {
        return new PageFilterCriteria(
                textContent,
                textQuery,
                labelIds,
                tags,
                confidenceMin,
                confidenceMax,
                confidenceElementTypes,
                hasComments,
                commentText,
                workflowStates,
                null,
                annotationPresence,
                onlyWithOpenSubtasks,
                xmlAttributeFilters,
                hasTextMismatch,
                negatedFilters,
                filterOperator
        );
    }
}
