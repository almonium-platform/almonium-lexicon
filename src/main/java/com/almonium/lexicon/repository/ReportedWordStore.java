package com.almonium.lexicon.repository;

import com.almonium.lexicon.ask.Dictionary.Reported;
import com.almonium.lexicon.ask.Dictionary.Standing;
import java.math.BigDecimal;
import java.util.Optional;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * What the dictionary says of a word or sense a member reported. The reports themselves are kept by the backend
 * the member belongs to; here is only what they point at.
 */
@Repository
@RequiredArgsConstructor
public class ReportedWordStore {
    private final NamedParameterJdbcTemplate jdbc;

    /** The lexeme a report is about and the version of its entry the reporter was shown. */
    public record Target(UUID lexemeId, String headword, int entryVersion) {}

    public Optional<Target> senseTarget(String language, UUID senseKey) {
        return jdbc
                .query(
                        """
                        select l.id, l.headword, l.entry_version
                        from lexicon.sense s join lexicon.lexeme l on l.id = s.lexeme_id
                        where s.sense_key = :key and l.language = :language
                        """,
                        new MapSqlParameterSource("key", senseKey).addValue("language", language),
                        (row, index) -> new Target(
                                row.getObject("id", UUID.class),
                                row.getString("headword"),
                                row.getInt("entry_version")))
                .stream()
                .findFirst();
    }

    /** The most common lexeme written under, or lemmatised to, this headword. */
    public Optional<Target> wordTarget(String language, String headword) {
        return jdbc
                .query(
                        """
                        select id, headword, entry_version from lexicon.lexeme
                        where language = :language and (headword = :headword or lemma = :headword)
                        order by zipf desc nulls last, homograph_no
                        limit 1
                        """,
                        new MapSqlParameterSource("language", language).addValue("headword", headword),
                        (row, index) -> new Target(
                                row.getObject("id", UUID.class),
                                row.getString("headword"),
                                row.getInt("entry_version")))
                .stream()
                .findFirst();
    }

    /** How a reported word or sense stands in the dictionary now. */
    public Standing standing(Reported reported) {
        return jdbc.queryForObject(
                """
                select (select s.definition from lexicon.sense s where s.sense_key = cast(:key as uuid)) as definition,
                       (select max(l.zipf) from lexicon.lexeme l
                         where l.language = :language and l.headword = :headword) as zipf,
                       coalesce(
                           (select l.entry_version from lexicon.sense s join lexicon.lexeme l on l.id = s.lexeme_id
                             where s.sense_key = cast(:key as uuid)),
                           (select max(l.entry_version) from lexicon.lexeme l
                             where l.language = :language and l.headword = :headword),
                           0) as current_version
                """,
                new MapSqlParameterSource("key", reported.senseKey())
                        .addValue("language", reported.language())
                        .addValue("headword", reported.headword()),
                (row, index) -> new Standing(
                        row.getString("definition"),
                        row.getObject("zipf", BigDecimal.class),
                        row.getInt("current_version")));
    }
}
