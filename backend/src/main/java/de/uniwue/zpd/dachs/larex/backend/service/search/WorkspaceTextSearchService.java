package de.uniwue.zpd.dachs.larex.backend.service.search;

import de.uniwue.zpd.dachs.larex.backend.dto.SearchResultDto;
import de.uniwue.zpd.dachs.larex.backend.service.workspace.WorkspaceAccessService;
import de.uniwue.zpd.dachs.larex.backend.util.TextIndexDefaultsUtil;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.sql.Array;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.util.HtmlUtils;
import org.springframework.web.util.UriComponentsBuilder;

@Service
@Transactional(readOnly = true)
public class WorkspaceTextSearchService {

    private static final Pattern TOKEN_PATTERN = Pattern.compile("[\\p{L}\\p{N}]+(?:['’-][\\p{L}\\p{N}]+)*");
    private static final String MARKER_START = "__LAREX_MARK_START__";
    private static final String MARKER_END = "__LAREX_MARK_END__";
    private static final double FUZZY_SIMILARITY_THRESHOLD = 0.35d;
    private static final int FUZZY_TOKEN_MIN_LENGTH = 4;
    private static final int FUZZY_TOTAL_HIT_THRESHOLD = 3;
    private static final int MAX_LIMIT = 50;
    private static final String TEXT_INDEX = "CASE WHEN ptc.variant_index IS NULL OR ptc.variant_index < 0 THEN -1 ELSE ptc.variant_index END";
    private static final String SNIPPET_OPTIONS = "StartSel=" + MARKER_START
            + ",StopSel=" + MARKER_END
            + ",MaxFragments=2,MinWords=3,MaxWords=18,ShortWord=0,FragmentDelimiter= ... ";
    private static final String HIGHLIGHT_ALL_OPTIONS = "StartSel=" + MARKER_START
            + ",StopSel=" + MARKER_END
            + ",HighlightAll=true";
    private static final String HIT_ORDER = "anchor_score DESC, project_name ASC, page_name ASC, page_id ASC, anchor_key ASC";

    private enum MatchMode {
        AUTO,
        EXACT,
        FUZZY;

        static MatchMode of(String value) {
            for (MatchMode mode : values()) {
                if (mode.name().equalsIgnoreCase(value)) {
                    return mode;
                }
            }
            return AUTO;
        }
    }

    private enum Facet {
        NONE,
        TEXT_INDEX,
        PROJECT,
        REGION_TYPE
    }

    private final WorkspaceAccessService workspaceAccessService;
    private final NamedParameterJdbcTemplate jdbcTemplate;
    private final SearchLexiconService searchLexiconService;

    public WorkspaceTextSearchService(WorkspaceAccessService workspaceAccessService,
                                      NamedParameterJdbcTemplate jdbcTemplate,
                                      SearchLexiconService searchLexiconService) {
        this.workspaceAccessService = workspaceAccessService;
        this.jdbcTemplate = jdbcTemplate;
        this.searchLexiconService = searchLexiconService;
    }

    public SearchResultDto.WorkspaceTextResponse search(String workspaceId,
                                                        String query,
                                                        int limit,
                                                        int offset,
                                                        String match,
                                                        WorkspaceTextSearchFilters filters,
                                                        String userId) {
        String trimmedQuery = query == null ? "" : query.trim();
        int safeLimit = Math.max(1, Math.min(MAX_LIMIT, limit));
        int safeOffset = Math.max(0, offset);
        String target = filters.target().name().toLowerCase(Locale.ROOT);

        if (trimmedQuery.isBlank() || filters.excludesAllPages() || !workspaceAccessService.hasWorkspaceAccess(workspaceId, userId)) {
            return new SearchResultDto.WorkspaceTextResponse(
                    workspaceId, trimmedQuery, target, "exact", safeLimit, safeOffset,
                    0, 0, false, null, List.of(), safeOffset == 0 ? emptyFacets() : null);
        }

        Resolution resolution = resolve(workspaceId, trimmedQuery, match, filters);
        SearchQueryPlan plan = resolution.plan();
        Totals totals = resolution.totals();
        String matchKind = resolution.matchKind();
        boolean fuzzyExpanded = resolution.fuzzyExpanded();
        String suggestedQuery = resolution.suggestedQuery();

        List<SearchResultDto.TextHit> hits = totals.hits() == 0
                ? List.of()
                : fetchHits(workspaceId, plan, filters, safeLimit, safeOffset, matchKind);
        SearchResultDto.TextFacets facets = safeOffset == 0 ? fetchFacets(workspaceId, plan, filters) : null;

        return new SearchResultDto.WorkspaceTextResponse(
                workspaceId,
                trimmedQuery,
                target,
                matchKind,
                safeLimit,
                safeOffset,
                totals.hits(),
                totals.projects(),
                fuzzyExpanded,
                suggestedQuery,
                hits,
                facets
        );
    }

    private Resolution resolve(String workspaceId, String trimmedQuery, String match, WorkspaceTextSearchFilters filters) {
        jdbcTemplate.getJdbcOperations().execute("SET LOCAL plan_cache_mode = force_custom_plan");
        boolean phrase = trimmedQuery.indexOf('"') >= 0;
        SearchQueryPlan plan = SearchQueryPlan.exact(trimmedQuery);
        String matchKind = phrase ? "phrase" : "exact";
        Totals totals = countTotals(workspaceId, plan, filters);
        boolean fuzzyExpanded = false;
        String suggestedQuery = null;

        MatchMode matchMode = MatchMode.of(match);
        boolean attemptFuzzy = !filters.commentTarget() && !phrase && hasFuzzyEligibleToken(trimmedQuery) && switch (matchMode) {
            case FUZZY -> true;
            case AUTO -> totals.hits() < FUZZY_TOTAL_HIT_THRESHOLD;
            case EXACT -> false;
        };

        if (attemptFuzzy) {
            searchLexiconService.ensureWorkspaceLexicon(workspaceId);
            FuzzyExpansion expansion = buildFuzzyExpansion(workspaceId, trimmedQuery, matchMode != MatchMode.FUZZY);
            if (expansion.expanded()) {
                Totals fuzzyTotals = countTotals(workspaceId, expansion.plan(), filters);
                if (matchMode == MatchMode.FUZZY || fuzzyTotals.hits() > totals.hits()) {
                    plan = expansion.plan();
                    totals = fuzzyTotals;
                    matchKind = "fuzzy";
                    fuzzyExpanded = true;
                    suggestedQuery = expansion.suggestedQuery();
                }
            }
        }

        return new Resolution(plan, totals, matchKind, fuzzyExpanded, suggestedQuery);
    }

    public SearchResultDto.WorkspaceTextHitPages hitPages(String workspaceId,
                                                          String query,
                                                          String match,
                                                          WorkspaceTextSearchFilters filters,
                                                          String userId) {
        String trimmedQuery = query == null ? "" : query.trim();
        if (trimmedQuery.isBlank() || filters.excludesAllPages() || !workspaceAccessService.hasWorkspaceAccess(workspaceId, userId)) {
            return new SearchResultDto.WorkspaceTextHitPages(workspaceId, trimmedQuery, 0, List.of());
        }

        Resolution resolution = resolve(workspaceId, trimmedQuery, match, filters);
        if (resolution.totals().hits() == 0) {
            return new SearchResultDto.WorkspaceTextHitPages(workspaceId, trimmedQuery, 0, List.of());
        }

        MapSqlParameterSource params = baseParams(workspaceId, resolution.plan(), filters);
        String sql = "WITH raw_hits AS (" + rawHitsSql(resolution.plan(), filters, Facet.NONE, params) + ")"
                + " SELECT DISTINCT raw_hits.project_id, raw_hits.project_name, raw_hits.page_id, raw_hits.page_name, pg.sort_order"
                + " FROM raw_hits JOIN pages pg ON pg.id = raw_hits.page_id"
                + " ORDER BY raw_hits.project_name, raw_hits.project_id, pg.sort_order NULLS LAST, raw_hits.page_name, raw_hits.page_id";

        Map<String, String> projectNames = new LinkedHashMap<>();
        Map<String, List<String>> pageIdsByProject = new LinkedHashMap<>();
        jdbcTemplate.query(sql, params, rs -> {
            String projectId = rs.getString("project_id");
            projectNames.putIfAbsent(projectId, rs.getString("project_name"));
            pageIdsByProject.computeIfAbsent(projectId, ignored -> new ArrayList<>()).add(rs.getString("page_id"));
        });

        List<SearchResultDto.ProjectHitPages> projects = pageIdsByProject.entrySet().stream()
                .map(entry -> new SearchResultDto.ProjectHitPages(entry.getKey(), projectNames.get(entry.getKey()), entry.getValue()))
                .toList();
        long totalPages = projects.stream().mapToLong(project -> project.pageIds().size()).sum();
        return new SearchResultDto.WorkspaceTextHitPages(workspaceId, trimmedQuery, totalPages, projects);
    }

    private Totals countTotals(String workspaceId, SearchQueryPlan plan, WorkspaceTextSearchFilters filters) {
        MapSqlParameterSource params = baseParams(workspaceId, plan, filters);
        String sql = "WITH raw_hits AS (" + rawHitsSql(plan, filters, Facet.NONE, params) + ")"
                + " SELECT COUNT(*) AS total_hits, COUNT(DISTINCT project_id) AS total_projects"
                + " FROM (SELECT DISTINCT page_id, anchor_key, project_id FROM raw_hits) anchors";
        Totals totals = jdbcTemplate.queryForObject(sql, params, (rs, rowNum) ->
                new Totals(rs.getLong("total_hits"), rs.getLong("total_projects")));
        return totals == null ? new Totals(0, 0) : totals;
    }

    private List<SearchResultDto.TextHit> fetchHits(String workspaceId,
                                                    SearchQueryPlan plan,
                                                    WorkspaceTextSearchFilters filters,
                                                    int limit,
                                                    int offset,
                                                    String matchKind) {
        MapSqlParameterSource params = baseParams(workspaceId, plan, filters)
                .addValue("limit", limit)
                .addValue("offset", offset);
        String sql = """
                WITH raw_hits AS (%1$s),
                best AS (
                    SELECT DISTINCT ON (page_id, anchor_key) raw_hits.*
                    FROM raw_hits
                    ORDER BY page_id,
                             anchor_key,
                             CASE element_kind WHEN 'LINE' THEN 0 WHEN 'REGION' THEN 1 WHEN 'WORD' THEN 2 WHEN 'GLYPH' THEN 3 ELSE 4 END,
                             CASE WHEN text_index = COALESCE(default_gt_index, 0) THEN 0 ELSE 1 END,
                             score DESC,
                             CHAR_LENGTH(full_text) DESC,
                             row_id ASC
                ),
                anchor_matches AS (
                    SELECT page_id,
                           anchor_key,
                           ARRAY_AGG(DISTINCT text_index ORDER BY text_index) AS matched_indices,
                           MAX(score) AS anchor_score
                    FROM raw_hits
                    GROUP BY page_id, anchor_key
                ),
                matched AS (
                    SELECT best.*, anchor_matches.matched_indices, anchor_matches.anchor_score
                    FROM best
                    JOIN anchor_matches ON anchor_matches.page_id = best.page_id
                                       AND anchor_matches.anchor_key = best.anchor_key
                )
                SELECT page_hits.*,
                       COALESCE(ts_headline('simple', full_text, %2$s, '%3$s'), full_text) AS snippet_marker
                FROM (
                    SELECT *
                    FROM matched
                    ORDER BY %4$s
                    LIMIT :limit OFFSET :offset
                ) page_hits
                ORDER BY %4$s
                """.formatted(rawHitsSql(plan, filters, Facet.NONE, params), plan.queryExpression(), SNIPPET_OPTIONS, HIT_ORDER);

        List<HitRow> rows = jdbcTemplate.query(sql, params, (rs, rowNum) -> new HitRow(
                rs.getString("workspace_id"),
                rs.getString("project_id"),
                rs.getString("project_name"),
                rs.getString("page_id"),
                rs.getString("page_name"),
                rs.getString("page_state"),
                rs.getString("text_line_id"),
                rs.getString("region_id"),
                rs.getString("element_kind"),
                rs.getString("element_id"),
                rs.getString("snippet_marker"),
                rs.getString("full_text"),
                rs.getDouble("anchor_score"),
                rs.getInt("text_index"),
                integerList(rs.getArray("matched_indices")),
                nullableDouble(rs, "confidence"),
                (Integer) rs.getObject("default_gt_index"),
                rs.getString("default_recognition_indices")
        ));
        if (rows.isEmpty()) {
            return List.of();
        }

        Map<String, AnchorDetails> details = fetchAnchorDetails(plan, params, rows);
        Map<String, List<SearchResultDto.RegionType>> regionTypes = fetchRegionTypes(rows);
        return rows.stream()
                .map(row -> toTextHit(row, matchKind, filters.commentTarget(),
                        details.getOrDefault(anchorKey(row.pageId(), row.textLineId(), row.regionId()), AnchorDetails.EMPTY),
                        regionTypes.getOrDefault(regionKey(row.pageId(), row.regionId()), List.of())))
                .toList();
    }

    private Map<String, AnchorDetails> fetchAnchorDetails(SearchQueryPlan plan, MapSqlParameterSource searchParams, List<HitRow> rows) {
        Set<String> pageIds = new LinkedHashSet<>();
        Set<String> lineIds = new LinkedHashSet<>();
        Set<String> regionIds = new LinkedHashSet<>();
        for (HitRow row : rows) {
            if (row.textLineId() != null) {
                pageIds.add(row.pageId());
                lineIds.add(row.textLineId());
            } else if (row.regionId() != null) {
                pageIds.add(row.pageId());
                regionIds.add(row.regionId());
            }
        }
        if (pageIds.isEmpty()) {
            return Map.of();
        }

        MapSqlParameterSource params = new MapSqlParameterSource()
                .addValues(searchParams.getValues())
                .addValue("detailPageIds", pageIds);
        List<String> anchorConditions = new ArrayList<>();
        if (!lineIds.isEmpty()) {
            anchorConditions.add("ptc.text_line_id IN (:detailLineIds)");
            params.addValue("detailLineIds", lineIds);
        }
        if (!regionIds.isEmpty()) {
            anchorConditions.add("(ptc.text_line_id IS NULL AND ptc.region_id IN (:detailRegionIds))");
            params.addValue("detailRegionIds", regionIds);
        }

        String sql = """
                SELECT ptc.page_id,
                       ptc.text_line_id,
                       ptc.region_id,
                       ptc.comment_entry,
                       %1$s AS text_index,
                       ptc.text_content,
                       ptc.confidence,
                       COALESCE(ts_headline('simple', ptc.text_content, %2$s, '%3$s'), ptc.text_content) AS highlighted
                FROM page_text_content ptc
                WHERE ptc.page_id IN (:detailPageIds)
                  AND (%4$s)
                  AND ptc.text_content IS NOT NULL
                  AND (ptc.comment_entry OR ptc.element_kind IN ('LINE', 'REGION'))
                ORDER BY text_index ASC, ptc.id ASC
                """.formatted(TEXT_INDEX, plan.queryExpression(), HIGHLIGHT_ALL_OPTIONS, String.join(" OR ", anchorConditions));

        Map<String, AnchorDetails> details = new HashMap<>();
        jdbcTemplate.query(sql, params, rs -> {
            String key = anchorKey(rs.getString("page_id"), rs.getString("text_line_id"), rs.getString("region_id"));
            AnchorDetails anchor = details.computeIfAbsent(key, ignored -> new AnchorDetails(new ArrayList<>(), new ArrayList<>()));
            if (rs.getBoolean("comment_entry")) {
                anchor.comments().add(rs.getString("text_content"));
            } else {
                anchor.variants().add(new VariantRow(
                        rs.getInt("text_index"),
                        rs.getString("text_content"),
                        highlightHtml(rs.getString("highlighted"), rs.getString("text_content")),
                        nullableDouble(rs, "confidence")
                ));
            }
        });
        return details;
    }

    private Map<String, List<SearchResultDto.RegionType>> fetchRegionTypes(List<HitRow> rows) {
        Set<String> pageIds = new LinkedHashSet<>();
        Set<String> regionIds = new LinkedHashSet<>();
        for (HitRow row : rows) {
            if (row.regionId() != null) {
                pageIds.add(row.pageId());
                regionIds.add(row.regionId());
            }
        }
        if (regionIds.isEmpty()) {
            return Map.of();
        }

        MapSqlParameterSource params = new MapSqlParameterSource()
                .addValue("pageIds", pageIds)
                .addValue("regionIds", regionIds);
        Map<String, List<String>> tokensByRegion = new LinkedHashMap<>();
        jdbcTemplate.query("""
                SELECT DISTINCT page_id, element_id, label_id
                FROM page_label_index
                WHERE element_type = 'REGION'
                  AND page_id IN (:pageIds)
                  AND element_id IN (:regionIds)
                  AND label_id LIKE 'region|%'
                ORDER BY label_id
                """, params, rs -> {
            tokensByRegion.computeIfAbsent(regionKey(rs.getString("page_id"), rs.getString("element_id")), ignored -> new ArrayList<>())
                    .add(rs.getString("label_id"));
        });

        Map<String, List<SearchResultDto.RegionType>> result = new HashMap<>();
        tokensByRegion.forEach((key, tokens) -> {
            List<SearchResultDto.RegionType> types = tokens.stream().map(WorkspaceTextSearchService::parseRegionToken).toList();
            Set<String> typedKinds = types.stream()
                    .filter(type -> type.type() != null)
                    .map(SearchResultDto.RegionType::kind)
                    .collect(Collectors.toSet());
            result.put(key, types.stream()
                    .filter(type -> type.type() != null || !typedKinds.contains(type.kind()))
                    .toList());
        });
        return result;
    }

    private SearchResultDto.TextFacets fetchFacets(String workspaceId, SearchQueryPlan plan, WorkspaceTextSearchFilters filters) {
        String anchorCount = "COUNT(DISTINCT page_id || '|' || anchor_key) AS hit_count";

        List<SearchResultDto.IndexFacet> indices = filters.commentTarget()
                ? List.of()
                : facetQuery(workspaceId, plan, filters, Facet.TEXT_INDEX,
                "SELECT text_index, " + anchorCount + " FROM raw_hits GROUP BY text_index ORDER BY text_index",
                (rs, rowNum) -> new SearchResultDto.IndexFacet(rs.getInt("text_index"), rs.getLong("hit_count")));

        List<SearchResultDto.ProjectFacet> projects = facetQuery(workspaceId, plan, filters, Facet.PROJECT,
                "SELECT project_id, project_name, " + anchorCount
                        + " FROM raw_hits GROUP BY project_id, project_name ORDER BY hit_count DESC, project_name ASC",
                (rs, rowNum) -> new SearchResultDto.ProjectFacet(
                        rs.getString("project_id"), rs.getString("project_name"), rs.getLong("hit_count")));

        List<SearchResultDto.RegionTypeFacet> regionTypes = facetQuery(workspaceId, plan, filters, Facet.REGION_TYPE,
                """
                SELECT li.label_id, COUNT(DISTINCT raw_hits.page_id || '|' || raw_hits.anchor_key) AS hit_count
                FROM raw_hits
                JOIN page_label_index li ON li.page_id = raw_hits.page_id
                                        AND li.element_type = 'REGION'
                                        AND li.element_id = raw_hits.region_id
                WHERE li.label_id LIKE 'region|%'
                GROUP BY li.label_id
                ORDER BY hit_count DESC, li.label_id ASC
                """,
                (rs, rowNum) -> {
                    SearchResultDto.RegionType type = parseRegionToken(rs.getString("label_id"));
                    return new SearchResultDto.RegionTypeFacet(type.token(), type.kind(), type.type(), rs.getLong("hit_count"));
                });

        return new SearchResultDto.TextFacets(indices, projects, regionTypes);
    }

    private <T> List<T> facetQuery(String workspaceId,
                                   SearchQueryPlan plan,
                                   WorkspaceTextSearchFilters filters,
                                   Facet facet,
                                   String selectSql,
                                   RowMapper<T> mapper) {
        MapSqlParameterSource params = baseParams(workspaceId, plan, filters);
        String sql = "WITH raw_hits AS (" + rawHitsSql(plan, filters, facet, params) + ") " + selectSql;
        return jdbcTemplate.query(sql, params, mapper);
    }

    private MapSqlParameterSource baseParams(String workspaceId, SearchQueryPlan plan, WorkspaceTextSearchFilters filters) {
        MapSqlParameterSource params = new MapSqlParameterSource()
                .addValue("workspaceId", workspaceId)
                .addValue("commentTarget", filters.commentTarget());
        plan.bind(params);
        return params;
    }

    private String rawHitsSql(SearchQueryPlan plan, WorkspaceTextSearchFilters filters, Facet excluded, MapSqlParameterSource params) {
        String query = plan.queryExpression();
        StringBuilder sql = new StringBuilder("""
                SELECT ptc.id AS row_id,
                       l.workspace_id AS workspace_id,
                       pr.id AS project_id,
                       pr.name AS project_name,
                       pr.default_gt_index AS default_gt_index,
                       pr.default_recognition_indices AS default_recognition_indices,
                       p.id AS page_id,
                       p.name AS page_name,
                       p.workflow_state AS page_state,
                       ptc.text_line_id AS text_line_id,
                       ptc.region_id AS region_id,
                       ptc.element_kind AS element_kind,
                       ptc.element_id AS element_id,
                       ptc.text_content AS full_text,
                       ptc.confidence AS confidence,
                       %1$s AS text_index,
                       COALESCE('l:' || ptc.text_line_id, 'r:' || ptc.region_id, 'x:' || ptc.id) AS anchor_key,
                       ts_rank_cd(ptc.search_vector, %2$s) AS score
                FROM page_text_content ptc
                JOIN pages p ON p.id = ptc.page_id
                JOIN projects pr ON pr.id = p.project_id
                JOIN libraries l ON l.id = pr.library_id
                WHERE l.workspace_id = :workspaceId
                  AND ptc.comment_entry = :commentTarget
                  AND ptc.text_content IS NOT NULL
                  AND ptc.search_vector IS NOT NULL
                  AND ptc.search_vector @@ %2$s
                """.formatted(TEXT_INDEX, query));

        if (excluded != Facet.TEXT_INDEX && !filters.commentTarget() && !filters.textIndices().isEmpty()) {
            sql.append(" AND ").append(TEXT_INDEX).append(" IN (:textIndices)");
            params.addValue("textIndices", filters.textIndices());
        }
        if (excluded != Facet.PROJECT && !filters.projectIds().isEmpty()) {
            sql.append(" AND pr.id IN (:projectIds)");
            params.addValue("projectIds", filters.projectIds());
        }
        if (filters.pageIds() != null) {
            sql.append(" AND p.id = ANY(string_to_array(:pageIds, ','))");
            params.addValue("pageIds", String.join(",", filters.pageIds()));
        }
        if (excluded != Facet.REGION_TYPE && !filters.regionTypes().isEmpty()) {
            sql.append("""
                     AND EXISTS (
                        SELECT 1
                        FROM page_label_index li
                        WHERE li.page_id = ptc.page_id
                          AND li.element_type = 'REGION'
                          AND li.element_id = ptc.region_id
                          AND li.label_id IN (:regionTypes)
                    )
                    """);
            params.addValue("regionTypes", filters.regionTypes());
        }
        if (!filters.commentTarget()) {
            String commentExists = """
                    EXISTS (
                        SELECT 1
                        FROM page_text_content c
                        WHERE c.page_id = ptc.page_id
                          AND c.comment_entry
                          AND ((ptc.text_line_id IS NOT NULL AND c.text_line_id = ptc.text_line_id)
                               OR (ptc.text_line_id IS NULL AND c.text_line_id IS NULL AND c.region_id = ptc.region_id))
                    )
                    """;
            switch (filters.comments()) {
                case WITH -> sql.append(" AND ").append(commentExists);
                case WITHOUT -> sql.append(" AND NOT ").append(commentExists);
                default -> {
                }
            }
            if (filters.minConfidence() != null) {
                sql.append(" AND ptc.confidence >= :minConfidence");
                params.addValue("minConfidence", filters.minConfidence());
            }
            if (filters.maxConfidence() != null) {
                sql.append(" AND ptc.confidence <= :maxConfidence");
                params.addValue("maxConfidence", filters.maxConfidence());
            }
        }
        return sql.toString();
    }

    private SearchResultDto.TextHit toTextHit(HitRow row,
                                              String matchKind,
                                              boolean commentTarget,
                                              AnchorDetails details,
                                              List<SearchResultDto.RegionType> regionTypes) {
        Set<Integer> matchedIndices = new LinkedHashSet<>(row.matchedIndices());
        List<SearchResultDto.TextVariant> variants = details.variants().stream()
                .map(variant -> new SearchResultDto.TextVariant(
                        variant.textIndex(),
                        variant.text(),
                        variant.html(),
                        variant.confidence(),
                        !commentTarget && matchedIndices.contains(variant.textIndex())))
                .toList();

        return new SearchResultDto.TextHit(
                row.workspaceId(),
                row.projectId(),
                row.projectName(),
                row.pageId(),
                row.pageName(),
                row.pageState(),
                row.textLineId(),
                row.regionId(),
                row.elementKind(),
                row.elementId(),
                highlightHtml(row.snippetMarker(), row.fullText()),
                row.fullText(),
                row.score(),
                matchKind,
                commentTarget ? null : row.textIndex(),
                commentTarget ? List.of() : List.copyOf(matchedIndices),
                commentTarget ? null : row.confidence(),
                TextIndexDefaultsUtil.effectiveGtIndex(row.defaultGtIndex()),
                TextIndexDefaultsUtil.fromCsv(row.defaultRecognitionIndices()),
                variants,
                commentTarget ? List.of() : List.copyOf(details.comments()),
                regionTypes,
                previewUrl(row)
        );
    }

    private FuzzyExpansion buildFuzzyExpansion(String workspaceId, String query, boolean includeOriginalWhenExpanded) {
        LinkedHashMap<String, List<String>> expansions = new LinkedHashMap<>();
        Matcher matcher = TOKEN_PATTERN.matcher(query);
        while (matcher.find()) {
            String normalizedToken = normalizeToken(matcher.group());
            if (normalizedToken.length() < FUZZY_TOKEN_MIN_LENGTH) {
                continue;
            }

            MapSqlParameterSource params = new MapSqlParameterSource()
                    .addValue("workspaceId", workspaceId)
                    .addValue("term", normalizedToken)
                    .addValue("similarityThreshold", FUZZY_SIMILARITY_THRESHOLD);

            List<String> suggestions = jdbcTemplate.queryForList("""
                    SELECT normalized_token
                    FROM search_lexicon_entries
                    WHERE workspace_id = :workspaceId
                      AND similarity(normalized_token, :term) >= :similarityThreshold
                    GROUP BY normalized_token
                    ORDER BY MAX(similarity(normalized_token, :term)) DESC,
                             SUM(occurrence_count) DESC,
                             normalized_token ASC
                    LIMIT 3
                    """, params, String.class);

            List<String> distinct = suggestions.stream()
                    .filter(candidate -> candidate != null && !candidate.isBlank() && !normalizedToken.equals(candidate))
                    .distinct()
                    .toList();
            if (!distinct.isEmpty()) {
                expansions.put(normalizedToken, distinct);
            }
        }

        if (expansions.isEmpty()) {
            return FuzzyExpansion.none();
        }

        List<String> queryGroups = new ArrayList<>();
        List<String> suggestedTerms = new ArrayList<>();
        Matcher termMatcher = TOKEN_PATTERN.matcher(query);
        while (termMatcher.find()) {
            String token = normalizeToken(termMatcher.group());
            List<String> suggestions = expansions.get(token);
            if (suggestions == null || suggestions.isEmpty()) {
                queryGroups.add(quoteTsqueryLexeme(token));
                suggestedTerms.add(token);
                continue;
            }

            LinkedHashSet<String> alternatives = new LinkedHashSet<>();
            if (includeOriginalWhenExpanded) {
                alternatives.add(token);
            }
            alternatives.addAll(suggestions);
            queryGroups.add("(" + alternatives.stream()
                    .map(WorkspaceTextSearchService::quoteTsqueryLexeme)
                    .collect(Collectors.joining(" | ")) + ")");
            suggestedTerms.add(suggestions.getFirst());
        }

        String suggestedQuery = String.join(" ", suggestedTerms);
        return new FuzzyExpansion(
                true,
                suggestedQuery.equalsIgnoreCase(query.trim()) ? null : suggestedQuery,
                SearchQueryPlan.fuzzy(String.join(" & ", queryGroups))
        );
    }

    static SearchResultDto.RegionType parseRegionToken(String token) {
        String kind = null;
        String type = null;
        for (String part : token.split("\\|")) {
            int separator = part.indexOf('=');
            if (separator < 0) {
                continue;
            }
            String key = part.substring(0, separator);
            String value = URLDecoder.decode(part.substring(separator + 1), StandardCharsets.UTF_8);
            switch (key) {
                case "kind" -> kind = value;
                case "textType", "subType" -> type = value;
                default -> {
                }
            }
        }
        return new SearchResultDto.RegionType(token, kind, type);
    }

    private static String previewUrl(HitRow row) {
        UriComponentsBuilder builder = UriComponentsBuilder.fromPath("/api/projects/{projectId}/pages/{pageId}/text-preview");
        if (row.textLineId() != null && !row.textLineId().isBlank()) {
            builder.queryParam("textLineId", row.textLineId());
        } else if (row.regionId() != null && !row.regionId().isBlank()) {
            builder.queryParam("regionId", row.regionId());
        } else {
            return null;
        }
        return builder.encode().buildAndExpand(row.projectId(), row.pageId()).toUriString();
    }

    private static String regionKey(String pageId, String regionId) {
        return pageId + "|" + regionId;
    }

    private static String anchorKey(String pageId, String textLineId, String regionId) {
        if (textLineId != null) {
            return pageId + "|l:" + textLineId;
        }
        return pageId + "|r:" + regionId;
    }

    private static String highlightHtml(String marked, String fallback) {
        String source = marked == null || marked.isBlank() ? fallback : marked;
        if (source == null) {
            return "";
        }
        return HtmlUtils.htmlEscape(source)
                .replace(MARKER_START, "<mark>")
                .replace(MARKER_END, "</mark>");
    }

    private static List<Integer> integerList(Array array) throws SQLException {
        if (array == null) {
            return List.of();
        }
        Object[] values = (Object[]) array.getArray();
        return Arrays.stream(values)
                .filter(Objects::nonNull)
                .map(value -> ((Number) value).intValue())
                .sorted(Comparator.naturalOrder())
                .toList();
    }

    private static Double nullableDouble(ResultSet rs, String column) throws SQLException {
        double value = rs.getDouble(column);
        return rs.wasNull() ? null : value;
    }

    private static boolean hasFuzzyEligibleToken(String query) {
        Matcher matcher = TOKEN_PATTERN.matcher(query == null ? "" : query);
        while (matcher.find()) {
            if (matcher.group().length() >= FUZZY_TOKEN_MIN_LENGTH) {
                return true;
            }
        }
        return false;
    }

    private static String normalizeToken(String token) {
        return Normalizer.normalize(token == null ? "" : token, Normalizer.Form.NFC)
                .toLowerCase(Locale.ROOT)
                .trim();
    }

    private static String quoteTsqueryLexeme(String token) {
        return "'" + token.replace("'", "''") + "'";
    }

    private static SearchResultDto.TextFacets emptyFacets() {
        return new SearchResultDto.TextFacets(List.of(), List.of(), List.of());
    }

    private record SearchQueryPlan(String queryExpression, String query, String tsQuery) {
        static SearchQueryPlan exact(String query) {
            return new SearchQueryPlan("websearch_to_tsquery('simple', :query)", query, null);
        }

        static SearchQueryPlan fuzzy(String tsQuery) {
            return new SearchQueryPlan("to_tsquery('simple', :tsQuery)", null, tsQuery);
        }

        void bind(MapSqlParameterSource params) {
            if (query != null) {
                params.addValue("query", query);
            }
            if (tsQuery != null) {
                params.addValue("tsQuery", tsQuery);
            }
        }
    }

    private record FuzzyExpansion(boolean expanded, String suggestedQuery, SearchQueryPlan plan) {
        static FuzzyExpansion none() {
            return new FuzzyExpansion(false, null, null);
        }
    }

    private record Totals(long hits, long projects) {
    }

    private record Resolution(SearchQueryPlan plan, Totals totals, String matchKind, boolean fuzzyExpanded, String suggestedQuery) {
    }

    private record HitRow(
            String workspaceId,
            String projectId,
            String projectName,
            String pageId,
            String pageName,
            String pageState,
            String textLineId,
            String regionId,
            String elementKind,
            String elementId,
            String snippetMarker,
            String fullText,
            double score,
            int textIndex,
            List<Integer> matchedIndices,
            Double confidence,
            Integer defaultGtIndex,
            String defaultRecognitionIndices
    ) {
    }

    private record VariantRow(int textIndex, String text, String html, Double confidence) {
    }

    private record AnchorDetails(List<VariantRow> variants, List<String> comments) {
        static final AnchorDetails EMPTY = new AnchorDetails(List.of(), List.of());
    }
}
