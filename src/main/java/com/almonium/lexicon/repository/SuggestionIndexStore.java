package com.almonium.lexicon.repository;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Optional;
import java.util.zip.GZIPInputStream;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
@RequiredArgsConstructor
public class SuggestionIndexStore {
    private final JdbcTemplate jdbc;

    public record Candidate(String headword, boolean approved) {}

    public Optional<Candidate> exact(String language, String normalized) {
        return jdbc
                .query(
                        "select headword, approved from lexicon.suggestion_word where language = ? and normalized = ?",
                        (row, i) -> new Candidate(row.getString(1), row.getBoolean(2)),
                        language,
                        normalized)
                .stream()
                .findFirst();
    }

    /** A gzip snapshot starts with its language, then one JSON array of rows per line.
     * Readers see the previous complete language until the replacement commits. */
    @Transactional(rollbackFor = IOException.class)
    public int replace(byte[] snapshot) throws IOException {
        try (var lines = new BufferedReader(new InputStreamReader(
                new GZIPInputStream(new ByteArrayInputStream(snapshot)), StandardCharsets.UTF_8))) {
            String language = lines.readLine();
            if (language == null || !language.matches("[a-z]{2,3}")) {
                throw new IllegalArgumentException("Missing language");
            }
            jdbc.queryForList("select pg_advisory_xact_lock(hashtext('suggestion-index'), hashtext(?))", language);
            jdbc.update("delete from lexicon.suggestion_word where language = ?", language);
            int count = 0;
            for (String line; (line = lines.readLine()) != null; ) {
                count += jdbc.update("""
                        insert into lexicon.suggestion_word(language, normalized, headword, zipf, approved, source_varieties)
                        select ?, r->>0, r->>1, cast(r->>2 as numeric), cast(r->>3 as boolean), r->4
                        from jsonb_array_elements(cast(? as jsonb)) r
                        """, language, line);
            }
            return count;
        }
    }
}
