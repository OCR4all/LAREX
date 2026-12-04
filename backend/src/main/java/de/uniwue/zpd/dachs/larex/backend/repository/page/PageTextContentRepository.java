package de.uniwue.zpd.dachs.larex.backend.repository.page;

import de.uniwue.zpd.dachs.larex.backend.entity.PageTextContent;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.Collection;
import java.util.List;

@Repository
public interface PageTextContentRepository extends JpaRepository<PageTextContent, String> {

    /**
     * Find all text content records for a page.
     */
    List<PageTextContent> findByPageId(String pageId);

    /**
     * Delete all text content records for a page (used before re-indexing).
     */
    @Modifying
    @Query("DELETE FROM PageTextContent p WHERE p.page.id = :pageId")
    void deleteByPageId(@Param("pageId") String pageId);

    @Modifying
    @Query("DELETE FROM PageTextContent p WHERE p.page.id IN :pageIds")
    int deleteByPageIdIn(@Param("pageIds") Collection<String> pageIds);

    /**
     * Find page IDs that contain the given text substring (case-insensitive).
     */
    @Query("SELECT DISTINCT p.page.id FROM PageTextContent p WHERE LOWER(p.textContent) LIKE LOWER(CONCAT('%', :searchText, '%'))")
    List<String> findPageIdsByTextContentContaining(@Param("searchText") String searchText);

    /**
     * Find page IDs within a project that contain the given text substring.
     */
    @Query("SELECT DISTINCT p.page.id FROM PageTextContent p WHERE p.page.project.id = :projectId AND LOWER(p.textContent) LIKE LOWER(CONCAT('%', :searchText, '%'))")
    List<String> findPageIdsByProjectIdAndTextContentContaining(
            @Param("projectId") String projectId,
            @Param("searchText") String searchText);

    /**
     * Find page IDs within a project that have at least one indexed comment entry.
     */
    @Query("SELECT DISTINCT p.page.id FROM PageTextContent p WHERE p.page.project.id = :projectId AND p.commentEntry = true")
    List<String> findPageIdsByProjectIdWithComments(@Param("projectId") String projectId);

    @Query(value = """
            SELECT DISTINCT ptc.page_id
            FROM page_text_content ptc
            JOIN pages p ON p.id = ptc.page_id
            WHERE p.project_id = :projectId
              AND ptc.comment_entry = false
              AND ptc.search_vector @@ websearch_to_tsquery('simple', :query)
            """, nativeQuery = true)
    List<String> findPageIdsByProjectIdAndTextQuery(@Param("projectId") String projectId, @Param("query") String query);

    @Query("""
            SELECT DISTINCT p.page.id
            FROM PageTextContent p
            WHERE p.page.project.id = :projectId
              AND p.commentEntry = true
              AND LOWER(p.textContent) LIKE LOWER(CONCAT('%', :searchText, '%'))
            """)
    List<String> findPageIdsByProjectIdAndCommentContaining(
            @Param("projectId") String projectId,
            @Param("searchText") String searchText);

    /**
     * Find text line IDs within a page that contain the given text substring.
     */
    @Query("SELECT DISTINCT p.textLineId FROM PageTextContent p WHERE p.page.id = :pageId AND p.textLineId IS NOT NULL AND p.commentEntry = false AND LOWER(p.textContent) LIKE LOWER(CONCAT('%', :searchText, '%'))")
    List<String> findTextLineIdsByPageIdAndTextContentContaining(
            @Param("pageId") String pageId,
            @Param("searchText") String searchText);

    /**
     * Find text region IDs within a page that contain the given text substring.
     */
    @Query("SELECT DISTINCT p.regionId FROM PageTextContent p WHERE p.page.id = :pageId AND p.regionId IS NOT NULL AND p.commentEntry = false AND LOWER(p.textContent) LIKE LOWER(CONCAT('%', :searchText, '%'))")
    List<String> findRegionIdsByPageIdAndTextContentContaining(
            @Param("pageId") String pageId,
            @Param("searchText") String searchText);

    @Query("SELECT p FROM PageTextContent p JOIN FETCH p.page page JOIN FETCH page.project WHERE page.project.id = :projectId AND p.commentEntry = false")
    List<PageTextContent> findTextByProjectId(@Param("projectId") String projectId);

    @Query("SELECT p FROM PageTextContent p JOIN FETCH p.page page JOIN FETCH page.project WHERE page.project.id = :projectId AND page.id IN :pageIds AND p.commentEntry = false")
    List<PageTextContent> findTextByProjectIdAndPageIds(
            @Param("projectId") String projectId,
            @Param("pageIds") List<String> pageIds);

    /**
     * Check if a page has any indexed text content.
     */
    boolean existsByPageId(String pageId);

    /**
     * Count indexed pages in a project.
     */
    @Query("SELECT COUNT(DISTINCT p.page.id) FROM PageTextContent p WHERE p.page.project.id = :projectId")
    long countIndexedPagesByProjectId(@Param("projectId") String projectId);

    @Query("""
            SELECT DISTINCT p.page.id
            FROM PageTextContent p
            WHERE p.page.project.id = :projectId
              AND p.page.id IN :pageIds
            """)
    List<String> findIndexedPageIdsByProjectIdAndPageIds(
            @Param("projectId") String projectId,
            @Param("pageIds") Collection<String> pageIds);

    /**
     * Delete all text content records for all pages in a project (used when deleting a project).
     */
    @Modifying
    @Query("DELETE FROM PageTextContent p WHERE p.page.project.id = :projectId")
    void deleteByPageProjectId(@Param("projectId") String projectId);

    @Modifying
    @Query(value = """
            UPDATE page_text_content
            SET normalized_text = lower(regexp_replace(coalesce(text_content, ''), '\\s+', ' ', 'g')),
                search_vector = to_tsvector('simple', lower(regexp_replace(coalesce(text_content, ''), '\\s+', ' ', 'g')))
            WHERE page_id = :pageId
            """, nativeQuery = true)
    int refreshSearchFieldsByPageId(@Param("pageId") String pageId);

    @Query("""
            SELECT p.textContent
            FROM PageTextContent p
            WHERE p.page.project.id = :projectId
              AND p.commentEntry = false
              AND p.textContent IS NOT NULL
            """)
    List<String> findTextContentsByProjectId(@Param("projectId") String projectId);

    @Query("SELECT DISTINCT p.page.id FROM PageTextContent p WHERE p.elementKind IS NULL")
    List<String> findPageIdsWithLegacyRows();
}
