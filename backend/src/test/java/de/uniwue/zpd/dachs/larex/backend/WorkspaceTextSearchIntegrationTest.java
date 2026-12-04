package de.uniwue.zpd.dachs.larex.backend;

import de.uniwue.zpd.dachs.larex.backend.dto.SearchResultDto;
import de.uniwue.zpd.dachs.larex.backend.entity.Library;
import de.uniwue.zpd.dachs.larex.backend.entity.Page;
import de.uniwue.zpd.dachs.larex.backend.entity.PageLabelIndex;
import de.uniwue.zpd.dachs.larex.backend.entity.PageTextContent;
import de.uniwue.zpd.dachs.larex.backend.entity.PageTextContent.Anchor;
import de.uniwue.zpd.dachs.larex.backend.entity.PageTextContent.ElementKind;
import de.uniwue.zpd.dachs.larex.backend.entity.Project;
import de.uniwue.zpd.dachs.larex.backend.entity.workspace.PersonalWorkspace;
import de.uniwue.zpd.dachs.larex.backend.repository.page.PageLabelIndexRepository;
import de.uniwue.zpd.dachs.larex.backend.repository.library.LibraryRepository;
import de.uniwue.zpd.dachs.larex.backend.repository.page.PageRepository;
import de.uniwue.zpd.dachs.larex.backend.repository.page.PageTextContentRepository;
import de.uniwue.zpd.dachs.larex.backend.repository.project.ProjectRepository;
import de.uniwue.zpd.dachs.larex.backend.repository.workspace.PersonalWorkspaceRepository;
import de.uniwue.zpd.dachs.larex.backend.service.page.indexing.PageFilterCriteria;
import de.uniwue.zpd.dachs.larex.backend.service.page.indexing.PageFilterCriteriaBuilder;
import de.uniwue.zpd.dachs.larex.backend.service.search.WorkspacePageFilterService;
import de.uniwue.zpd.dachs.larex.backend.service.search.WorkspaceTextSearchFilters;
import de.uniwue.zpd.dachs.larex.backend.service.search.WorkspaceTextSearchService;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.transaction.annotation.Transactional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

@Import(TestcontainersConfiguration.class)
@SpringBootTest
@Transactional
class WorkspaceTextSearchIntegrationTest {

    private static final String USER_ID = "text-search-user";
    private static final String HEADING = "region|kind=TextRegion|textType=heading";

    @Autowired private WorkspaceTextSearchService searchService;
    @Autowired private WorkspacePageFilterService pageFilterService;
    @Autowired private PersonalWorkspaceRepository personalWorkspaceRepository;
    @Autowired private LibraryRepository libraryRepository;
    @Autowired private ProjectRepository projectRepository;
    @Autowired private PageRepository pageRepository;
    @Autowired private PageTextContentRepository textContentRepository;
    @Autowired private PageLabelIndexRepository labelIndexRepository;

    private String workspaceId;
    private Project alpha;
    private Project beta;

    @BeforeEach
    void setUp() {
        PersonalWorkspace workspace = personalWorkspaceRepository.save(new PersonalWorkspace(USER_ID));
        workspaceId = workspace.getId();
        Library library = libraryRepository.save(new Library(workspaceId, "text-search-library"));
        alpha = projectRepository.save(new Project("Alpha", "first", library));
        beta = projectRepository.save(new Project("Beta", "second", library));

        Page alphaPage = new Page("alpha-1", null, alpha);
        alphaPage.setWorkflowState(Page.WorkflowState.DONE);
        alphaPage = pageRepository.save(alphaPage);
        Page betaPage = pageRepository.save(new Page("beta-1", null, beta));

        Anchor line1 = new Anchor("l1", "r1", ElementKind.LINE, "l1");
        Anchor line2 = new Anchor("l2", "r1", ElementKind.LINE, "l2");
        Anchor line3 = new Anchor("l3", "r2", ElementKind.LINE, "l3");
        Anchor region2 = new Anchor(null, "r2", ElementKind.REGION, "r2");
        index(alphaPage,
                PageTextContent.text(alphaPage, line1, "the quick fox", 0, 0.95),
                PageTextContent.text(alphaPage, line1, "the quack fox", 1, 0.4),
                PageTextContent.text(alphaPage, new Anchor("l1", "r1", ElementKind.WORD, "w1"), "fox", 0, 0.9),
                PageTextContent.comment(alphaPage, line1, "check fox spelling"),
                PageTextContent.text(alphaPage, line2, "fox hunt", 1, 0.3),
                PageTextContent.text(alphaPage, line3, "a fox appears", null, null),
                PageTextContent.text(alphaPage, region2, "fox region text", 0, null),
                PageTextContent.comment(alphaPage, Anchor.page(), "fox page note"));
        index(betaPage, PageTextContent.text(betaPage, new Anchor("l1", "r9", ElementKind.LINE, "l1"), "fox elsewhere", 0, null));

        labelIndexRepository.saveAllAndFlush(List.of(
                new PageLabelIndex(alphaPage, "region|kind=TextRegion", "r1", PageLabelIndex.ElementType.REGION),
                new PageLabelIndex(alphaPage, HEADING, "r1", PageLabelIndex.ElementType.REGION),
                new PageLabelIndex(alphaPage, "region|kind=TextRegion", "r2", PageLabelIndex.ElementType.REGION)
        ));
    }

    @Test
    void searchesEveryTextIndexAndGroupsMatchesPerLine() {
        SearchResultDto.WorkspaceTextResponse response = search(WorkspaceTextSearchFilters.none());

        assertThat(response.totalHits()).isEqualTo(5);
        assertThat(response.totalProjectCount()).isEqualTo(2);
        assertThat(response.hits()).extracting(SearchResultDto.TextHit::fullText)
                .doesNotContain("fox page note", "check fox spelling", "fox");

        SearchResultDto.TextHit line = hit(response, alpha, "l1");
        assertThat(line.fullText()).isEqualTo("the quick fox");
        assertThat(line.elementKind()).isEqualTo("LINE");
        assertThat(line.textIndex()).isZero();
        assertThat(line.confidence()).isEqualTo(0.95);
        assertThat(line.matchedIndices()).containsExactly(0, 1);
        assertThat(line.gtIndex()).isZero();
        assertThat(line.pageState()).isEqualTo("DONE");
        assertThat(line.comments()).containsExactly("check fox spelling");
        assertThat(line.variants())
                .extracting(SearchResultDto.TextVariant::textIndex, SearchResultDto.TextVariant::text, SearchResultDto.TextVariant::matched)
                .containsExactly(tuple(0, "the quick fox", true), tuple(1, "the quack fox", true));
        assertThat(line.variants().getFirst().html()).isEqualTo("the quick <mark>fox</mark>");
        assertThat(line.regionTypes()).extracting(SearchResultDto.RegionType::kind, SearchResultDto.RegionType::type)
                .containsExactly(tuple("TextRegion", "heading"));

        assertThat(hit(response, alpha, "l3").matchedIndices()).containsExactly(-1);
        SearchResultDto.TextHit region = response.hits().stream()
                .filter(hit -> hit.textLineId() == null)
                .findFirst()
                .orElseThrow();
        assertThat(region.regionId()).isEqualTo("r2");
        assertThat(region.variants()).extracting(SearchResultDto.TextVariant::text).containsExactly("fox region text");

        assertThat(response.facets().indices())
                .extracting(SearchResultDto.IndexFacet::textIndex, SearchResultDto.IndexFacet::count)
                .containsExactly(tuple(-1, 1L), tuple(0, 3L), tuple(1, 2L));
    }

    @Test
    void filtersByTextIndex() {
        SearchResultDto.WorkspaceTextResponse response = search(filters(List.of(1), null, "any", null, null, null));

        assertThat(response.totalHits()).isEqualTo(2);
        SearchResultDto.TextHit line = hit(response, alpha, "l1");
        assertThat(line.fullText()).isEqualTo("the quack fox");
        assertThat(line.matchedIndices()).containsExactly(1);
        assertThat(response.facets().indices()).extracting(SearchResultDto.IndexFacet::textIndex).containsExactly(-1, 0, 1);
    }

    @Test
    void filtersByAttachedComments() {
        assertThat(search(filters(null, null, "with", null, null, null)).hits())
                .extracting(SearchResultDto.TextHit::textLineId)
                .containsExactly("l1");
        assertThat(search(filters(null, null, "without", null, null, null)).totalHits()).isEqualTo(4);
    }

    @Test
    void filtersByRegionTypeAndProject() {
        assertThat(search(filters(null, null, "any", List.of(HEADING), null, null)).hits())
                .extracting(SearchResultDto.TextHit::textLineId)
                .containsExactlyInAnyOrder("l1", "l2");

        SearchResultDto.WorkspaceTextResponse betaOnly = search(filters(null, List.of(beta.getId()), "any", null, null, null));
        assertThat(betaOnly.totalHits()).isEqualTo(1);
        assertThat(betaOnly.facets().projects())
                .extracting(SearchResultDto.ProjectFacet::projectName, SearchResultDto.ProjectFacet::count)
                .containsExactly(tuple("Alpha", 4L), tuple("Beta", 1L));
    }

    @Test
    void restrictsHitsToPagesMatchingThePageFilter() {
        WorkspaceTextSearchFilters done = WorkspaceTextSearchFilters.none()
                .withPageIds(pageFilterService.filterPages(workspaceId, criteria(List.of("DONE"), null), List.of(), USER_ID));
        assertThat(search(done).totalHits()).isEqualTo(4);

        WorkspaceTextSearchFilters elsewhere = WorkspaceTextSearchFilters.none()
                .withPageIds(pageFilterService.filterPages(workspaceId, criteria(null, "elsewhere"), List.of(), USER_ID));
        assertThat(search(elsewhere).hits()).extracting(SearchResultDto.TextHit::fullText).containsExactly("fox elsewhere");

        WorkspaceTextSearchFilters nothing = WorkspaceTextSearchFilters.none()
                .withPageIds(pageFilterService.filterPages(workspaceId, criteria(null, "spelling"), List.of(), USER_ID));
        assertThat(search(nothing).totalHits()).isZero();
    }

    @Test
    void listsEveryPageWithAHitGroupedByProject() {
        SearchResultDto.WorkspaceTextHitPages pages = searchService.hitPages(workspaceId, "fox", "exact", WorkspaceTextSearchFilters.none(), USER_ID);

        assertThat(pages.totalPages()).isEqualTo(2);
        assertThat(pages.projects())
                .extracting(SearchResultDto.ProjectHitPages::projectName, project -> project.pageIds().size())
                .containsExactly(tuple("Alpha", 1), tuple("Beta", 1));
        assertThat(searchService.hitPages(workspaceId, "fox", "exact", filters(null, null, "with", null, null, null), USER_ID).projects())
                .extracting(SearchResultDto.ProjectHitPages::projectName)
                .containsExactly("Alpha");
    }

    @Test
    void filtersByConfidenceOfTheMatchingText() {
        SearchResultDto.WorkspaceTextResponse response = search(filters(null, null, "any", null, null, 0.5));

        assertThat(response.hits()).extracting(SearchResultDto.TextHit::fullText)
                .containsExactlyInAnyOrder("the quack fox", "fox hunt");
    }

    @Test
    void searchesCommentsWhenTargeted() {
        SearchResultDto.WorkspaceTextResponse response = searchService.search(workspaceId, "fox", 20, 0, "exact",
                WorkspaceTextSearchFilters.of("comments", null, null, null, null, null, null), USER_ID);

        assertThat(response.target()).isEqualTo("comments");
        assertThat(response.hits()).extracting(SearchResultDto.TextHit::fullText)
                .containsExactlyInAnyOrder("check fox spelling", "fox page note");
        SearchResultDto.TextHit lineComment = hit(response, alpha, "l1");
        assertThat(lineComment.variants()).extracting(SearchResultDto.TextVariant::text)
                .containsExactly("the quick fox", "the quack fox");
    }

    private void index(Page page, PageTextContent... rows) {
        textContentRepository.saveAllAndFlush(List.of(rows));
        textContentRepository.refreshSearchFieldsByPageId(page.getId());
    }

    private SearchResultDto.WorkspaceTextResponse search(WorkspaceTextSearchFilters filters) {
        return searchService.search(workspaceId, "fox", 20, 0, "exact", filters, USER_ID);
    }

    private static WorkspaceTextSearchFilters filters(List<Integer> indices,
                                                      List<String> projectIds,
                                                      String comments,
                                                      List<String> regionTypes,
                                                      Double minConfidence,
                                                      Double maxConfidence) {
        return WorkspaceTextSearchFilters.of("text", indices, projectIds, comments, regionTypes, minConfidence, maxConfidence);
    }

    private static PageFilterCriteria criteria(List<String> workflowStates, String textQuery) {
        return PageFilterCriteriaBuilder.matchAll().workflowStates(workflowStates).textQuery(textQuery).build();
    }

    private static SearchResultDto.TextHit hit(SearchResultDto.WorkspaceTextResponse response, Project project, String textLineId) {
        return response.hits().stream()
                .filter(hit -> hit.projectId().equals(project.getId()) && textLineId.equals(hit.textLineId()))
                .findFirst()
                .orElseThrow();
    }
}
