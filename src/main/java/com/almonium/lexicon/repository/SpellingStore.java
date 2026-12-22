package com.almonium.lexicon.repository;

import java.math.BigDecimal;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

/**
 * The lexicon.spelling table: Wiktionary's verdict on every spelling of a language, as the writers' gate reads it.
 * It is asked only when the entries have nothing under a reader's word, and nothing of it is shown.
 */
@Repository
@RequiredArgsConstructor
public class SpellingStore {
    private static final TypeReference<List<String>> STRINGS = new TypeReference<>() {};

    private final NamedParameterJdbcTemplate jdbc;
    private final ObjectMapper objectMapper;

    /**
     * One spelling, lowercased. {@code word} is how it is written as a word of its own (German Haus), null when it is
     * none; {@code lemmas} the words it is a form of; {@code flags} the kinds of sense it has, as lemma_index.py
     * names them, with a small {@code n} added when the same letters with a capital are a name; {@code unfit} why the
     * headword lists would leave it out ({@link #UNFIT_NAME} and the others), null for a word worth an entry.
     */
    public record Spelling(String spelling, String word, String flags, List<String> lemmas, String unfit) {
        public boolean nameWithACapital() {
            return flags.contains("n") || flags.contains("N");
        }

        /** A word worth an entry for more than being two words run together (all'estero, not lorsqu'on). */
        public boolean isAWordOfItsOwn() {
            return unfit == null && flags.contains("L");
        }
    }

    public static final String UNFIT_NAME = "name";
    public static final String UNFIT_FORM = "form";
    public static final String UNFIT_SHORTENED = "shortened";
    public static final String UNFIT_FRAGMENT = "fragment";

    /** A headword close to what was typed, and how often its spelling is met. */
    public record Near(String headword, String pos, BigDecimal zipf) {}

    /**
     * The spelling as typed, then those that differ from it only by accents, apostrophes or soft hyphens (était for
     * etait), a word worth an entry first among them.
     */
    public List<Spelling> find(String language, String normalized) {
        return jdbc.query(
                """
                select spelling, word, flags, cast(lemmas as text) as lemmas, unfit
                from lexicon.spelling
                where language = :language
                  and (spelling = :spelling or spelling = lexicon.fold(:spelling)
                       or (lexicon.fold(spelling) = lexicon.fold(:spelling) and lexicon.fold(spelling) <> spelling))
                order by (spelling = :spelling) desc, unfit nulls first, spelling
                limit 8
                """,
                new MapSqlParameterSource().addValue("language", language).addValue("spelling", normalized),
                (row, index) -> spelling(row));
    }

    /**
     * Headwords of the language within {@code distance} edits of the word, accents aside. Every lexeme of the
     * language is compared, which for the largest is a few tens of milliseconds; it is asked only on a miss.
     */
    public List<Near> near(String language, String normalized, int distance) {
        return jdbc.query(
                """
                select headword, min(pos) as pos, max(zipf) as zipf
                from lexicon.lexeme
                where language = :language
                  and abs(length(headword) - length(:word)) <= :distance
                  and levenshtein_less_equal(lexicon.fold(headword), lexicon.fold(:word), :distance) <= :distance
                group by headword
                """,
                new MapSqlParameterSource()
                        .addValue("language", language)
                        .addValue("word", normalized)
                        .addValue("distance", distance),
                (row, index) -> new Near(row.getString("headword"), row.getString("pos"), row.getBigDecimal("zipf")));
    }

    /** Takes a batch of one build in; a spelling already there is replaced. */
    public void put(String language, String build, List<Spelling> spellings) {
        jdbc.batchUpdate(
                """
                insert into lexicon.spelling (language, spelling, word, flags, lemmas, unfit, build)
                values (:language, :spelling, :word, :flags, cast(:lemmas as jsonb), :unfit, :build)
                on conflict (language, spelling) do update
                set word = excluded.word, flags = excluded.flags, lemmas = excluded.lemmas, unfit = excluded.unfit,
                    build = excluded.build
                """,
                spellings.stream()
                        .map(spelling -> new MapSqlParameterSource()
                                .addValue("language", language)
                                .addValue("spelling", spelling.spelling())
                                .addValue("word", spelling.word())
                                .addValue("flags", spelling.flags())
                                .addValue("lemmas", objectMapper.writeValueAsString(spelling.lemmas()))
                                .addValue("unfit", spelling.unfit())
                                .addValue("build", build))
                        .toArray(MapSqlParameterSource[]::new));
    }

    /** Removes what an older build of the language's index held and this one does not. */
    public int retireOlderThan(String language, String build) {
        return jdbc.update(
                "delete from lexicon.spelling where language = :language and build <> :build",
                new MapSqlParameterSource().addValue("language", language).addValue("build", build));
    }

    private Spelling spelling(java.sql.ResultSet row) throws java.sql.SQLException {
        return new Spelling(
                row.getString("spelling"),
                row.getString("word"),
                row.getString("flags"),
                objectMapper.readValue(row.getString("lemmas"), STRINGS),
                row.getString("unfit"));
    }
}
