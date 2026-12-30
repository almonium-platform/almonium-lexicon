package com.almonium.lexicon.repository;

import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
@RequiredArgsConstructor
public class LanguageCoverageStore {
    private final JdbcTemplate jdbc;

    // Match LemmaCountStore: a withdrawn headword may still have version history.
    private static final String PUBLISHED = """
            with published as (
              select l.id, l.language, l.headword, l.lemma from lexicon.lexeme l
              where exists (select from lexicon.entry_version v
                            where v.language=l.language and v.headword=l.headword)
            )
            """;

    public List<Map<String, Object>> entries() {
        return jdbc.queryForList(PUBLISHED + """
                , pronunciations as (
                  select p.lexeme_id, bool_or(nullif(p.phonemic,'') is not null) ipa,
                         bool_or(a.status='verified') audio
                  from lexicon.pronunciation p left join lexicon.audio_clip a on a.pronunciation_id=p.id
                  where p.lexeme_form_id is null group by p.lexeme_id
                ), words as (
                  select l.language,l.headword,count(*) lexemes,bool_or(p.ipa) ipa,bool_or(p.audio) audio,
                         bool_or(exists(select from lexicon.lexeme_form f
                                        where f.lexeme_id=l.id and f.normalized_form<>lower(l.lemma))) forms
                  from published l left join pronunciations p on p.lexeme_id=l.id
                  group by l.language,l.headword
                )
                select language,count(*) entries,sum(lexemes) lexemes,
                       count(*) filter(where ipa) ipa,count(*) filter(where audio) audio,
                       count(*) filter(where forms) forms
                from words group by language
                """);
    }

    public List<Map<String, Object>> varieties() {
        return jdbc.queryForList(PUBLISHED + """
                select distinct l.language,p.variety,a.engine
                from published l join lexicon.pronunciation p on p.lexeme_id=l.id
                left join lexicon.audio_clip a on a.pronunciation_id=p.id and a.status='verified'
                where p.lexeme_form_id is null order by 1,2,3
                """);
    }

    // The null target is the denominator, including senses with no translations.
    // The publisher assigns rank 1 to the first actual gloss, skipping no-word notes.
    public List<Map<String, Object>> meanings() {
        return jdbc.queryForList(PUBLISHED + """
                , senses as (
                  select l.language,s.id,s.cefr,s.no_word
                  from published l join lexicon.sense s on s.lexeme_id=l.id
                )
                select language,cefr,null::text target,count(*) senses,
                       count(*) filter(where exists(select from lexicon.sense_example x where x.sense_id=s.id)) examples,
                       0 notes
                from senses s group by language,cefr
                union all
                select language,cefr,g.fluent_language,count(*),0,0
                from senses s join lexicon.sense_gloss g on g.sense_id=s.id and g.rank=1
                group by language,cefr,g.fluent_language
                union all
                select language,cefr,target,0,0,count(*)
                from senses s cross join lateral jsonb_object_keys(s.no_word) target
                group by language,cefr,target
                """);
    }

    public List<Map<String, Object>> indexes() {
        return jdbc.queryForList("""
                select language,count(*) spellings,
                       count(*) filter(where jsonb_array_length(lemmas)>0) mapped,0 suggestions,0 reviewed
                from lexicon.spelling group by language
                union all
                select language,0,0,count(*) filter(where approved),0 from lexicon.suggestion_word group by language
                union all
                select language,0,0,0,count(distinct word) from lexicon.formation
                where active and opus and astra group by language
                """);
    }
}
