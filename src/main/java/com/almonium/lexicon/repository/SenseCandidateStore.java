package com.almonium.lexicon.repository;

import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

/** Every sense a word of a book may have, whichever way the word reaches its entry. */
@Repository
@RequiredArgsConstructor
public class SenseCandidateStore {
    private final NamedParameterJdbcTemplate jdbc;

    /** {@code word} is the one asked about, {@code headword} the entry that has the sense. */
    public record SenseCandidate(
            String word, UUID sense, String lemma, String pos, String definition, String headword) {}

    /**
     * The senses of lower-case words, reached by headword, lemma, form, alias or the index of spellings. Another
     * spelling of a lexeme (colour beside color) is an alias of its entry, written at publication, so no part of
     * this reads {@code lexeme.spellings}: the part that did walked every lexeme of the language for each question
     * and made the planner read the whole table for the last join (413 ms for ten words on 24 December 2026, 1 ms
     * without it, the same rows). The studio's {@code catalog/sense_candidates.py} asks the same of this schema
     * directly where it has a login to it; a change here belongs there too.
     */
    public List<SenseCandidate> of(String language, List<String> words) {
        return jdbc.query(
                """
                with wanted(word) as (select unnest(cast(:words as text[]))), hits as (
                    select w.word, l.id from wanted w join lexicon.lexeme l
                      on l.language = :language and (lower(l.headword) = w.word or lower(l.lemma) = w.word)
                    union
                    select w.word, f.lexeme_id from wanted w join lexicon.lexeme_form f
                      on f.language = :language and f.normalized_form = w.word
                    union
                    select w.word, l.id from wanted w join lexicon.entry_alias a
                      on a.language = :language and a.normalized_alias = w.word
                      join lexicon.lexeme l on l.language = a.language and l.headword = a.headword
                    union
                    select w.word, l.id from wanted w join lexicon.spelling sp
                      on sp.language = :language and sp.spelling = w.word
                      cross join lateral jsonb_array_elements_text(sp.lemmas) base(lemma)
                      join lexicon.lexeme l on l.language = sp.language and lower(l.lemma) = lower(base.lemma)
                )
                select h.word, s.sense_key, l.lemma, l.pos, s.definition, l.headword
                from hits h join lexicon.lexeme l on l.id = h.id
                join lexicon.sense s on s.lexeme_id = h.id
                """,
                new MapSqlParameterSource()
                        .addValue("language", language)
                        .addValue("words", words.toArray(String[]::new)),
                (row, index) -> new SenseCandidate(
                        row.getString("word"),
                        row.getObject("sense_key", UUID.class),
                        row.getString("lemma"),
                        row.getString("pos"),
                        row.getString("definition"),
                        row.getString("headword")));
    }
}
