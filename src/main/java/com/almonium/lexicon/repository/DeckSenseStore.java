package com.almonium.lexicon.repository;

import com.almonium.lexicon.ask.Dictionary.DeckCount;
import com.almonium.lexicon.ask.Dictionary.DeckPage;
import com.almonium.lexicon.ask.Dictionary.DeckSense;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

/** Only the names in this switch can enter SQL. Each facet is a union, joined by intersection. */
@Repository
@RequiredArgsConstructor
public class DeckSenseStore {
    private final NamedParameterJdbcTemplate jdbc;

    public DeckCount count(String language, Map<String, List<String>> rules) {
        var params = new MapSqlParameterSource("language", language);
        String sql = "select count(distinct l.headword), count(*) " + matches(rules, params);
        return jdbc.queryForObject(sql, params, (rs, i) -> new DeckCount(rs.getLong(1), rs.getLong(2)));
    }

    private static String matches(Map<String, List<String>> rules, MapSqlParameterSource params) {
        var where = new StringBuilder();
        rules.forEach((facet, values) -> {
            var expression =
                    switch (facet) {
                        case "level" -> "s.cefr";
                        case "pos" -> "l.pos";
                        case "kind" -> "l.kind";
                        case "topic" -> "c.topics";
                        case "function" -> "c.functions";
                        case "style", "attitude" ->
                            "array(select jsonb_array_elements_text(s.labels->'" + facet + "'))";
                        case "domain", "formality", "time", "normativity", "politeness", "rare", "figurative" ->
                            "(s.labels->>'" + facet + "')";
                        default -> throw new IllegalArgumentException("Unknown dictionary filter");
                    };
            params.addValue(facet, values);
            String condition =
                    switch (facet) {
                        case "topic", "function", "style", "attitude" -> " && array[:" + facet + "]::text[]";
                        default -> " in (:" + facet + ")";
                    };
            where.append(" and ").append(expression).append(condition);
        });
        String tags = rules.containsKey("topic") || rules.containsKey("function")
                ? "join lexicon.sense_classification c on c.sense_key = s.sense_key"
                : "";
        return """
                from lexicon.lexeme l join lexicon.sense s on s.lexeme_id=l.id
                {tags}
                where l.language=:language {filters}
                  and exists (select 1 from lexicon.entry_version v
                              where v.language=l.language and v.headword=l.headword)
                """.replace("{tags}", tags).replace("{filters}", where);
    }

    public DeckPage page(String language, String fluent, Map<String, List<String>> rules, int offset, int limit) {
        var params = new MapSqlParameterSource("language", language)
                .addValue("fluent", fluent)
                .addValue("skip", Math.max(0, offset))
                .addValue("take", Math.clamp(limit, 1, 50));
        String matches = matches(rules, params);
        String sql = """
                select p.*,
                    (select e.text from lexicon.sense_example e where e.sense_id=p.id and e.origin='generated'
                     order by e.position limit 1) as example,
                    (select string_agg(g.gloss, ', ' order by g.rank) from lexicon.sense_gloss g
                     where g.sense_id=p.id and g.fluent_language=:fluent and g.rank<=2) as translation
                from (
                    select s.id, s.sense_key, l.headword, l.pos, s.cefr, s.definition,
                        count(*) over() as total, l.zipf, s.position
                    {matches}
                    order by s.cefr, l.zipf desc nulls last, l.headword, s.position, s.sense_key
                    limit :take offset :skip
                ) p order by p.cefr, p.zipf desc nulls last, p.headword, p.position, p.sense_key
                """.replace("{matches}", matches);
        return jdbc.query(sql, params, rows -> {
            var items = new ArrayList<DeckSense>();
            long total = 0;
            while (rows.next()) {
                total = rows.getLong("total");
                items.add(new DeckSense(
                        rows.getObject("sense_key", UUID.class),
                        rows.getString("headword"),
                        rows.getString("pos"),
                        rows.getString("cefr"),
                        rows.getString("definition"),
                        rows.getString("example"),
                        rows.getString("translation")));
            }
            return new DeckPage(total, items);
        });
    }
}
