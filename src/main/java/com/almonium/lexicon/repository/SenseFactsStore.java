package com.almonium.lexicon.repository;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * The facts of a sense as a model is given them to tell two words apart. The jsonb columns are handed over as the
 * text the lexicon stores, since they are only ever quoted to the model.
 */
@Repository
@RequiredArgsConstructor
public class SenseFactsStore {
    private final NamedParameterJdbcTemplate jdbc;

    /** One sense with the word it belongs to; a null field is one the lexicon says nothing in. */
    public record SenseFacts(
            UUID senseKey,
            String language,
            String headword,
            String partOfSpeech,
            String wordGrammar,
            String definition,
            String cefr,
            String labels,
            String regions,
            String grammar,
            String frames,
            String collocations,
            String antonyms,
            String standardAlternative,
            List<String> examples) {}

    /** Only return translations of the requested senses, even when several share a headword. */
    public Map<UUID, List<String>> translations(String language, String fluent, List<UUID> keys) {
        if (keys.isEmpty()) return Map.of();
        return jdbc.query("""
                select s.sense_key, g.gloss
                from lexicon.sense s join lexicon.lexeme l on l.id = s.lexeme_id
                join lexicon.sense_gloss g on g.sense_id = s.id
                where s.sense_key in (:keys) and l.language = :language
                  and g.fluent_language = :fluent and trim(g.gloss) <> ''
                order by s.sense_key, (g.exact is true) desc, g.rank
                """, Map.of("keys", keys, "language", language, "fluent", fluent), rows -> {
            Map<UUID, List<String>> result = new HashMap<>();
            while (rows.next()) {
                var lines = result.computeIfAbsent(rows.getObject("sense_key", UUID.class), key -> new ArrayList<>());
                String text = rows.getString("gloss");
                if (!lines.contains(text)) lines.add(text);
            }
            return result;
        });
    }

    public Optional<SenseFacts> facts(UUID senseKey) {
        MapSqlParameterSource key = new MapSqlParameterSource("key", senseKey);
        List<String> examples = jdbc.queryForList("""
                select e.text from lexicon.sense_example e join lexicon.sense s on s.id = e.sense_id
                where s.sense_key = :key order by e.position limit 2
                """, key, String.class);
        return jdbc
                .query(
                        """
                        select l.language, l.headword, l.pos, nullif(l.grammar::text, '{}') as word_grammar,
                               s.definition, s.cefr, s.labels::text as labels, s.regions::text as regions,
                               s.grammar::text as grammar, s.frames::text as frames,
                               s.collocations::text as collocations, s.antonyms::text as antonyms,
                               s.standard_alternative
                        from lexicon.sense s join lexicon.lexeme l on l.id = s.lexeme_id
                        where s.sense_key = :key
                        """,
                        key,
                        (row, index) -> new SenseFacts(
                                senseKey,
                                row.getString("language"),
                                row.getString("headword"),
                                row.getString("pos"),
                                row.getString("word_grammar"),
                                row.getString("definition"),
                                row.getString("cefr"),
                                row.getString("labels"),
                                row.getString("regions"),
                                row.getString("grammar"),
                                row.getString("frames"),
                                row.getString("collocations"),
                                row.getString("antonyms"),
                                row.getString("standard_alternative"),
                                examples))
                .stream()
                .findFirst();
    }
}
