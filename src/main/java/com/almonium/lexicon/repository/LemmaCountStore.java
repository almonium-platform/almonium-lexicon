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

    public record EntryCount(String language, long entries) {}

    public List<LemmaCount> lemmas() {
        return jdbc.query(
                "select upper(language) as language, count(distinct lemma) as lemmas from lexicon.lexeme"
                        + " group by upper(language)",
                (row, index) -> new LemmaCount(row.getString("language"), row.getLong("lemmas")));
    }

    /**
     * Headwords that stand and have a published version. A lexeme without a version is left from before versions
     * were kept, and a version without a lexeme is of an entry since withdrawn.
     */
    public List<EntryCount> entries() {
        return jdbc.query("""
                select upper(l.language) as language, count(distinct l.headword) as entries
                from lexicon.lexeme l
                where exists (select 1 from lexicon.entry_version v
                              where v.language = l.language and v.headword = l.headword)
                group by upper(l.language)
                order by entries desc, language
                """, (row, index) -> new EntryCount(row.getString("language"), row.getLong("entries")));
    }
}
