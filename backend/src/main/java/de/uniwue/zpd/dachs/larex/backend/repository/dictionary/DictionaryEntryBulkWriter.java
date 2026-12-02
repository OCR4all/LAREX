package de.uniwue.zpd.dachs.larex.backend.repository.dictionary;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

@Component
public class DictionaryEntryBulkWriter {

    private static final int BATCH_SIZE = 1000;

    private static final String INSERT_SQL = """
            INSERT INTO controlled_dictionary_entries
                (id, dictionary_id, surface_form, normalized_value, source_entry_key, metadata_json, created, updated)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?)
            """;

    private final JdbcTemplate jdbcTemplate;

    public DictionaryEntryBulkWriter(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public Set<String> findNormalizedValues(String dictionaryId) {
        Set<String> values = new HashSet<>();
        jdbcTemplate.query(
                "SELECT normalized_value FROM controlled_dictionary_entries WHERE dictionary_id = ?",
                rs -> {
                    values.add(rs.getString(1));
                },
                dictionaryId
        );
        return values;
    }

    public void deleteAll(String dictionaryId) {
        jdbcTemplate.update("DELETE FROM controlled_dictionary_entries WHERE dictionary_id = ?", dictionaryId);
    }

    public void insert(String dictionaryId, List<NewEntry> entries) {
        if (entries.isEmpty()) {
            return;
        }
        Timestamp now = Timestamp.valueOf(LocalDateTime.now());
        jdbcTemplate.batchUpdate(INSERT_SQL, entries, BATCH_SIZE, (ps, entry) -> {
            ps.setString(1, UUID.randomUUID().toString());
            ps.setString(2, dictionaryId);
            ps.setString(3, entry.surfaceForm());
            ps.setString(4, entry.normalizedValue());
            ps.setString(5, entry.sourceEntryKey());
            ps.setString(6, entry.metadataJson());
            ps.setTimestamp(7, now);
            ps.setTimestamp(8, now);
        });
    }

    public record NewEntry(String surfaceForm, String normalizedValue, String sourceEntryKey, String metadataJson) {
    }
}
