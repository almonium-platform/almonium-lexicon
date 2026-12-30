package com.almonium.lexicon.repository;

import com.almonium.lexicon.model.entity.Sense;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

public interface UsageRepository extends Repository<Sense, UUID> {
    interface VerbBase {
        String getWord();

        String getBase();
    }

    /**
     * A verb's listed forms and the spelling index can both supply the first word of a usage.
     * Consult the index even for a headword in its own right, such as the adjective "married".
     */
    @Query(nativeQuery = true, value = """
            with verbs as (
                select lower(l.lemma) as word, l.lemma, l.zipf, 0 as source
                from lexicon.lexeme l
                where l.language = :language and lower(l.lemma) in (:words) and l.pos in ('VERB','AUX')
                union all
                select f.normalized_form, l.lemma, l.zipf, 1
                from lexicon.lexeme_form f join lexicon.lexeme l on l.id = f.lexeme_id
                where f.language = :language and f.normalized_form in (:words) and l.pos in ('VERB','AUX')
                union all
                select sp.spelling, l.lemma, l.zipf, 2
                from lexicon.spelling sp
                cross join lateral jsonb_array_elements_text(sp.lemmas) base(lemma)
                join lexicon.lexeme l on l.language = sp.language and lower(l.lemma) = lower(base.lemma)
                where sp.language = :language and sp.spelling in (:words) and l.pos in ('VERB','AUX')
            )
            select word, lower(lemma) as base from verbs
            where lemma not like '% %'
            group by word, lower(lemma)
            order by word, min(source), max(zipf) desc nulls last, lower(lemma)
            """)
    List<VerbBase> verbBases(@Param("language") String language, @Param("words") List<String> words);

    @Query(nativeQuery = true, value = """
            select distinct on (normalized) phrase from lexicon.usage_phrase
            where language = :language and normalized like :pattern
            order by normalized, phrase limit :limit
            """)
    List<String> completions(
            @Param("language") String language, @Param("pattern") String pattern, @Param("limit") int limit);

    @Query(nativeQuery = true, value = """
            select s.* from lexicon.sense s join lexicon.lexeme l on l.id = s.lexeme_id
            where s.id in (select u.sense_id from lexicon.usage_phrase u
                           where u.language = :language and u.normalized = :normalized)
            order by case when starts_with(:normalized, lower(l.headword) || ' ') then length(l.headword) else 0 end desc,
                     l.zipf desc nulls last, l.headword, l.position, s.position, s.id
            """)
    List<Sense> matching(@Param("language") String language, @Param("normalized") String normalized);

    @Query(nativeQuery = true, value = """
            select exists (select from lexicon.usage_phrase
                           where language = :language and normalized = :normalized)
            """)
    boolean contains(@Param("language") String language, @Param("normalized") String normalized);
}
