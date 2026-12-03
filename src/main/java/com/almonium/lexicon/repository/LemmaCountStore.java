package com.almonium.lexicon.repository;

import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

/** How large the dictionary is, language by language. */
@Repository
@RequiredArgsConstructor
public class LemmaCountStore {
    private final NamedParameterJdbcTemplate jdbc;

    /** {@code language} is the upper-case code, as the application's {@code Language} constant spells it. */
    public record LemmaCount(String language, long lemmas) {}

    public List<LemmaCount> lemmas() {
        return jdbc.query(
                "select upper(language) as language, count(distinct lemma) as lemmas from lexicon.lexeme"
                        + " group by upper(language)",
                (row, index) -> new LemmaCount(row.getString("language"), row.getLong("lemmas")));
    }
}
