package com.almonium.lexicon.repository;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * The lexicon reads behind Spell the sound. Languages are lower-case, as the lexicon spells them; varieties are BCP-47
 * tags (en-GB).
 */
@Repository
@RequiredArgsConstructor
public class SpellTheSoundStore {
    private final NamedParameterJdbcTemplate jdbc;
    private final ObjectMapper objectMapper;

    /** A lemma's first reading in a variety, as the aligner reads it. */
    public record Reading(String lemma, String ipa, double zipf) {}

    /** What the card shows about one word: its reading, a clip of it, its meaning and the spellings that count. */
    public record WordDetail(
            String lemma, String ipa, UUID clipId, String pos, String definition, List<String> spellings) {}

    /**
     * Every one-word lemma of the language with an IPA reading in the variety, its first reading, one row per lemma
     * (the most frequent lexeme speaks for it). Lemmas written with anything but lower-case letters are left out: a
     * proper name or an abbreviation is not a spelling to learn.
     */
    public List<Reading> readings(String language, String variety) {
        return jdbc.query(
                """
                select distinct on (l.lemma) l.lemma, p.phonemic, coalesce(l.zipf, 0) as zipf
                from lexicon.pronunciation p
                join lexicon.lexeme l on l.id = p.lexeme_id
                where l.language = :language and p.variety = :variety and p.rank = 1
                  and p.lexeme_form_id is null and p.spelling is null and p.phonemic is not null
                  and l.kind = 'word' and l.lemma ~ '^[a-z]+$'
                order by l.lemma, l.zipf desc nulls last, l.homograph_no
                """,
                new MapSqlParameterSource("language", language).addValue("variety", variety),
                (row, index) -> new Reading(row.getString("lemma"), row.getString("phonemic"), row.getDouble("zipf")));
    }

    /**
     * The card details for a lemma in a variety. The sense the learner saved is preferred when {@code senseKey} names
     * one of the lemma's senses; otherwise the first sense of the lexeme with the most senses, so night the noun
     * speaks for night rather than the "night!" said for goodbye (lexemes of one lemma share a frequency). A verified clip at normal pace is
     * preferred over an unverified one.
     */
    public Optional<WordDetail> detail(String language, String variety, String lemma, UUID senseKey) {
        return jdbc
                .query(
                        """
                        with lexemes as (
                            select l.* from lexicon.lexeme l
                            where l.language = :language and l.lemma = :lemma and l.kind = 'word'
                        ), chosen as (
                            select s.lexeme_id, s.definition
                            from lexicon.sense s join lexemes l on l.id = s.lexeme_id
                            order by (s.sense_key = cast(:senseKey as uuid)) is true desc,
                                     (select count(*) from lexicon.sense o where o.lexeme_id = l.id) desc,
                                     l.homograph_no, s.position
                            limit 1
                        )
                        select l.lemma, l.pos, c.definition, p.phonemic, l.spellings,
                               (select a.id from lexicon.audio_clip a
                                where a.pronunciation_id = p.id and a.pace = 1.00
                                  and a.status in ('verified', 'unverified')
                                order by a.status = 'verified' desc, a.created_at desc limit 1) as clip_id
                        from chosen c
                        join lexemes l on l.id = c.lexeme_id
                        join lexicon.pronunciation p
                          on p.lexeme_id = l.id and p.variety = :variety and p.rank = 1
                         and p.lexeme_form_id is null and p.spelling is null
                        limit 1
                        """,
                        new MapSqlParameterSource("language", language)
                                .addValue("variety", variety)
                                .addValue("lemma", lemma)
                                .addValue("senseKey", senseKey),
                        (row, index) -> new WordDetail(
                                row.getString("lemma"),
                                row.getString("phonemic"),
                                row.getObject("clip_id", UUID.class),
                                row.getString("pos"),
                                row.getString("definition"),
                                spellings(row.getString("spellings"))))
                .stream()
                .findFirst();
    }

    /** The first sense's definition of a lemma, for the homophone line. */
    public Optional<String> definition(String language, String lemma) {
        return jdbc
                .queryForList(
                        """
                        select s.definition from lexicon.sense s
                        join lexicon.lexeme l on l.id = s.lexeme_id
                        where l.language = :language and l.lemma = :lemma and l.kind = 'word'
                        order by (select count(*) from lexicon.sense o where o.lexeme_id = l.id) desc,
                                 l.homograph_no, s.position
                        limit 1
                        """, new MapSqlParameterSource("language", language).addValue("lemma", lemma), String.class)
                .stream()
                .findFirst();
    }

    /** The {@code text} of each entry in a lexeme's {@code spellings} JSON ({@code [{"text": "colour", ...}]}). */
    private List<String> spellings(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        List<String> texts = new ArrayList<>();
        for (JsonNode spelling : objectMapper.readTree(json)) {
            String text = spelling.path("text").asString("");
            if (!text.isBlank()) {
                texts.add(text);
            }
        }
        return texts;
    }
}
