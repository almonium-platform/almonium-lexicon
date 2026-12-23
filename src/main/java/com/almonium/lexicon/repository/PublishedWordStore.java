package com.almonium.lexicon.repository;

import com.almonium.lexicon.ask.Dictionary.LanguageRevision;
import com.almonium.lexicon.ask.Dictionary.PublishedWord;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
@RequiredArgsConstructor
public class PublishedWordStore {
    private final NamedParameterJdbcTemplate jdbc;

    /** Publication updates the standing lexemes in one transaction. Include every row, so deleting
     * an older headword changes the revision even when the latest timestamp stays the same. */
    public List<LanguageRevision> revisions() {
        return jdbc.query(
                """
                select language, sum(hash_record_extended(row(id, headword, entry_version, updated_at), 0)) as revision
                from lexicon.lexeme group by language order by language
                """, (row, index) -> new LanguageRevision(row.getString("language"), row.getString("revision")));
    }

    /** Same eligibility as LexemeRepository.publishedEntry, one timestamp for all homographs. */
    public List<PublishedWord> page(String language, String after, int limit) {
        return jdbc.query(
                """
                select l.headword, max(l.updated_at) as modified
                from lexicon.lexeme l
                where l.language = :language and l.headword > :after
                  and exists (select 1 from lexicon.entry_version v
                              where v.language = l.language and v.headword = l.headword)
                  and exists (select 1 from lexicon.sense s where s.lexeme_id = l.id)
                group by l.headword order by l.headword limit :limit
                """,
                Map.of("language", language, "after", after, "limit", Math.clamp(limit, 1, 10000)),
                (row, index) -> new PublishedWord(
                        row.getString("headword"), row.getTimestamp("modified").toInstant()));
    }
}
