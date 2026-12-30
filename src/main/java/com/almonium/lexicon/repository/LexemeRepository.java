package com.almonium.lexicon.repository;

import com.almonium.lexicon.model.entity.Lexeme;
import java.math.BigDecimal;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface LexemeRepository extends JpaRepository<Lexeme, UUID> {
    List<Lexeme> findByLanguageAndHeadword(String language, String headword);

    @Query("""
            select l from Lexeme l where l.language = :language and l.headword = :headword
            and l.senses is not empty
            and exists (select 1 from EntryVersion v where v.language = l.language and v.headword = l.headword)
            order by l.position, l.homographNo, l.pos, l.lemma
            """)
    List<Lexeme> publishedEntry(String language, String headword);

    @Query("""
            select distinct l.headword from Lexeme l where l.language = :language and l.headword in :words
            and l.senses is not empty
            and exists (select 1 from EntryVersion v where v.language = l.language and v.headword = l.headword)
            """)
    Set<String> publishedHeadwords(String language, Collection<String> words);

    Optional<Lexeme> findByLanguageAndLemmaAndPosAndHomographNo(
            String language, String lemma, String pos, int homographNo);

    /**
     * Deletes the row and, through the database's cascades, everything under it, in one statement. Deleting the
     * entity instead would have Hibernate null the form of each pronunciation before removing it, and a pronunciation
     * with no form collides with the lexeme's own row for that variety.
     */
    @Modifying
    @Query("delete from Lexeme l where l.id = :id")
    void deleteTree(@Param("id") UUID id);

    /**
     * Words said exactly like the given lexemes: another lemma of the language whose own transcription in the same
     * variety is the same, slashes and syllable dots aside. Not a homophone: one of the lemma's own forms (French
     * arrivée of arriver), a word a relation derives it from or towards (its diminutive, its adverb; a confusable
     * may well be said alike and stays, and so does the verb it is conjugated like), or a spelling of the same word, which shares the glosses of one sense in
     * two reader languages or more (humour, humor; plain and plane share only German Ebene and stay). One row per lexeme asked about, homophone lexeme and variety. The candidates are
     * gathered first and each test looks one way, so every lookup stays on an index (one query with both ways in an
     * OR scanned whole tables).
     */
    @Query(nativeQuery = true, value = """
            with candidate as materialized (
                select distinct me.id as lexeme_id, me.language as language, lower(me.lemma) as said, o.lemma as lemma,
                       lower(o.lemma) as alike, o.pos as pos, p.variety as variety
                from lexicon.lexeme me
                join lexicon.pronunciation mp on mp.lexeme_id = me.id and mp.lexeme_form_id is null
                join lexicon.pronunciation p on p.variety = mp.variety and p.lexeme_form_id is null
                     and translate(p.phonemic, '/.', '') = translate(mp.phonemic, '/.', '')
                join lexicon.lexeme o on o.id = p.lexeme_id and o.language = me.language and lower(o.lemma) <> lower(me.lemma)
                where me.id in (:ids))
            select cast(c.lexeme_id as varchar) as lexeme, c.lemma as lemma, c.pos as pos, c.variety as variety
            from candidate c
            where not exists (
                    select 1 from lexicon.lexeme x join lexicon.lexeme_form f on f.lexeme_id = x.id
                    where x.language = c.language and lower(x.lemma) = c.said and f.normalized_form = c.alike)
              and not exists (
                    select 1 from lexicon.lexeme x join lexicon.lexeme_form f on f.lexeme_id = x.id
                    where x.language = c.language and lower(x.lemma) = c.alike and f.normalized_form = c.said)
              and not exists (
                    select 1 from lexicon.lexeme x join lexicon.lexeme_relation r on r.lexeme_id = x.id
                    where x.language = c.language and lower(x.lemma) = c.said and r.type not in ('confusable', 'inflects_like')
                      and lower(r.target_lemma) = c.alike)
              and not exists (
                    select 1 from lexicon.lexeme x join lexicon.lexeme_relation r on r.lexeme_id = x.id
                    where x.language = c.language and lower(x.lemma) = c.alike and r.type not in ('confusable', 'inflects_like')
                      and lower(r.target_lemma) = c.said)
              and not exists (
                    select 1
                    from lexicon.lexeme xa
                    join lexicon.sense sa on sa.lexeme_id = xa.id
                    join lexicon.sense_gloss ga on ga.sense_id = sa.id
                    join lexicon.lexeme xb on xb.language = c.language and lower(xb.lemma) = c.alike
                    join lexicon.sense sb on sb.lexeme_id = xb.id
                    join lexicon.sense_gloss gb on gb.sense_id = sb.id
                         and gb.fluent_language = ga.fluent_language and lower(gb.gloss) = lower(ga.gloss)
                    where xa.language = c.language and lower(xa.lemma) = c.said
                    group by sa.id, sb.id
                    having count(distinct ga.fluent_language) >= 2)
            order by c.lemma, c.pos, c.variety
            """)
    List<SpokenAlike> findSpokenAlike(@Param("ids") Collection<UUID> ids);

    /** A row of {@link #findSpokenAlike}: the lexeme asked about (its id as text), and a word said like it where. */
    interface SpokenAlike {
        String getLexeme();

        String getLemma();

        String getPos();

        String getVariety();
    }

    /** The lexemes a reader's word names directly: by headword or by lemma, case-insensitively. */
    @Query("""
            select l from Lexeme l
            where l.language = :language and (lower(l.headword) = :normalized or lower(l.lemma) = :normalized)
            order by l.lemma, l.position, l.pos, l.homographNo
            """)
    List<Lexeme> findByLanguageAndNormalizedWord(
            @Param("language") String language, @Param("normalized") String normalized);

    /**
     * The lexemes a reader's word names once accents, apostrophes and soft hyphens are set aside: cafe finds café,
     * a headword, a lemma or a spelling another entry answers for.
     */
    @Query(nativeQuery = true, value = """
            select l.* from lexicon.lexeme l
            where l.language = :language
              and (lexicon.fold(l.headword) = lexicon.fold(:text) or lexicon.fold(l.lemma) = lexicon.fold(:text)
                   or l.headword in (select a.headword from lexicon.entry_alias a
                                     where a.language = :language
                                       and lexicon.fold(a.normalized_alias) = lexicon.fold(:text)))
            order by l.lemma, l.position, l.pos, l.homograph_no
            """)
    List<Lexeme> findByLanguageAndFoldedWord(@Param("language") String language, @Param("text") String text);

    /**
     * The abbreviations a reader's word names once the points, the spaces and a slash are set aside: usw finds
     * usw., z.B and zb find z. B., EEUU finds EE. UU., tm finds t/m. A tap in a book sends a word without its last
     * point, and nobody types the spaces. Lexemes of kind abbreviation only, so that "in dem" does not find indem.
     */
    @Query(nativeQuery = true, value = """
            select l.* from lexicon.lexeme l
            where l.language = :language and l.kind = 'abbreviation'
              and lexicon.letters(l.lemma) = lexicon.letters(:text)
            order by l.lemma, l.position, l.pos, l.homograph_no
            """)
    List<Lexeme> findAbbreviationsByLetters(@Param("language") String language, @Param("text") String text);

    /** The lexemes of the language under any of these lemmas or headwords, each given lowercased. */
    @Query("""
            select l from Lexeme l
            where l.language = :language and (lower(l.headword) in :words or lower(l.lemma) in :words)
            order by l.lemma, l.position, l.pos, l.homographNo
            """)
    List<Lexeme> findByLanguageAndWordIn(@Param("language") String language, @Param("words") Collection<String> words);

    /** Keep the recorded capitalization of each alias, including those declared only on the entry. */
    @Query("""
            select l as lexeme, a.alias as spelling
            from EntryAlias a join Lexeme l on l.language = a.language and l.headword = a.headword
            where a.language = :language and a.normalizedAlias = :normalized
            order by l.lemma, l.position, l.pos, l.homographNo
            """)
    List<AliasMatch> findByLanguageAndAlias(@Param("language") String language, @Param("normalized") String normalized);

    interface AliasMatch {
        Lexeme getLexeme();

        String getSpelling();
    }

    /**
     * Other languages in the lexicon that answer for a normalised word, ordered by how directly they name it
     * (headword or lemma first, then an inflected form, then an alias, then a spelling known only to the index).
     */
    @Query(nativeQuery = true, value = """
            with hits as (
                select l.language as language, 0 as via, coalesce(l.zipf, 0) as zipf
                from lexicon.lexeme l
                where l.language <> :excluded and (lower(l.headword) = :normalized or lower(l.lemma) = :normalized)
                union all
                select f.language as language, 1 as via, coalesce(l.zipf, 0) as zipf
                from lexicon.lexeme_form f join lexicon.lexeme l on l.id = f.lexeme_id
                where f.language <> :excluded and f.normalized_form = :normalized
                union all
                select a.language as language, 2 as via, coalesce(l.zipf, 0) as zipf
                from lexicon.entry_alias a join lexicon.lexeme l on l.language = a.language and l.headword = a.headword
                where a.language <> :excluded and a.normalized_alias = :normalized
                union all
                select s.language, 3 as via, 0 as zipf
                from lexicon.spelling s
                where s.language <> :excluded and s.spelling = :normalized
                  and (s.unfit is null or s.unfit in ('alternative', 'marginal')
                       or (s.unfit = 'form' and s.flags !~ '[nN]' and s.lemmas <> '[]'))
            )
            select h.language as language
            from hits h
            group by h.language
            order by min(h.via), max(h.zipf) desc, h.language
            """)
    List<String> findMatchingLanguages(@Param("excluded") String excluded, @Param("normalized") String normalized);

    /**
     * Headwords beginning with a prefix, one row per headword, for a field being typed into. A headword that begins
     * with the prefix comes before one reached through an inflected form (ging finds gehen), then the more frequent
     * spelling, then the shorter. Of a headword's lexemes, the one with the most senses speaks for it. The prefix is
     * normalised and LIKE-escaped by the caller.
     */
    @Query(nativeQuery = true, value = """
            with matches as (
                select l.id, l.headword, l.pos, l.grammar, l.zipf, 0 as via_form, lower(l.headword) = :exact as exact_match
                from lexicon.lexeme l
                where l.language = :language and lower(l.headword) like :pattern
                  and (not :verbsOnly or l.pos in ('VERB','AUX'))
                union all
                select l.id, l.headword, l.pos, l.grammar, l.zipf, 1, f.normalized_form = :exact
                from lexicon.lexeme_form f join lexicon.lexeme l on l.id = f.lexeme_id
                where not :verbsOnly and f.language = :language and f.normalized_form like :pattern
                union all
                select l.id, l.headword, l.pos, l.grammar, l.zipf, 1, a.normalized_alias = :exact
                from lexicon.entry_alias a join lexicon.lexeme l on l.language = a.language and l.headword = a.headword
                where not :verbsOnly and a.language = :language and a.normalized_alias like :pattern
            ), best as (
                select distinct on (lower(m.headword)) m.*
                from matches m
                order by lower(m.headword), m.exact_match desc, m.via_form,
                         (select count(*) from lexicon.sense s where s.lexeme_id = m.id) desc
            ), phrases as materialized (
                select distinct on (u.normalized) u.normalized, u.phrase
                from lexicon.usage_phrase u
                where :includeUsage and u.language = :language and u.normalized like :pattern
                order by u.normalized
                limit :limit
            ), candidates as (
                select b.headword, b.id, b.pos, b.grammar ->> 'gender' as gender, b.zipf,
                       'SERVED_BY_LEXICON' as availability, b.via_form as tier, b.exact_match
                from best b
                union all
                select p.phrase, null, null, null, null, 'SERVED_BY_LEXICON', 2, p.normalized = :exact
                from phrases p
                where not exists (select 1 from best b where lower(b.headword) = p.normalized)
                  and not exists (select 1 from lexicon.lexeme_form f
                                  where f.language = :language and f.normalized_form = p.normalized)
                  and not exists (select 1 from lexicon.entry_alias a
                                  where a.language = :language and a.normalized_alias = p.normalized)
                union all
                select s.headword, null, null, null, s.zipf,
                       case when s.approved then 'APPROVED_UNWRITTEN' else 'INDEX_NOT_APPROVED' end,
                       case when s.approved then 3 else 4 end, s.normalized = :exact
                from lexicon.suggestion_word s
                where not :verbsOnly and s.language = :language and s.normalized like :pattern
                  and not exists (select 1 from phrases p where p.normalized = s.normalized)
                  and not exists (select 1 from best b where lower(b.headword) = s.normalized)
                  and not exists (select 1 from lexicon.lexeme_form f
                                  where f.language = s.language and f.normalized_form = s.normalized)
                  and not exists (select 1 from lexicon.entry_alias a
                                  where a.language = s.language and a.normalized_alias = s.normalized)
            ), shortlist as materialized (
                select c.*, lower(c.headword) as normalized, lexicon.fold(c.headword) as folded
                from candidates c
                order by c.exact_match desc, c.tier, c.zipf desc nulls last, length(c.headword), c.headword
                limit :limit
            )
            select c.headword as headword, c.pos as pos, c.gender as gender, c.zipf as zipf,
                   case when c.id is not null
                       or exists (select 1 from lexicon.lexeme l where l.language = :language
                                  and (lexicon.fold(l.headword) = c.folded or lexicon.fold(l.lemma) = c.folded))
                       or exists (select 1 from lexicon.lexeme_form f where f.language = :language
                                  and lexicon.fold(f.normalized_form) = c.folded)
                       or exists (select 1 from lexicon.entry_alias a join lexicon.lexeme l
                                  on l.language = a.language and l.headword = a.headword
                                  where a.language = :language and lexicon.fold(a.normalized_alias) = c.folded)
                       or exists (
                           select 1 from (
                               select sp.lemmas from lexicon.spelling sp where sp.language = :language and
                                 (sp.spelling in (c.normalized, c.folded) or
                                  (lexicon.fold(sp.spelling) = c.folded and lexicon.fold(sp.spelling) <> sp.spelling))
                               order by (sp.spelling = c.normalized) desc, sp.unfit nulls first, sp.spelling limit 8
                           ) spellings cross join lateral jsonb_array_elements_text(spellings.lemmas) target(word)
                           join lexicon.lexeme l on l.language = :language and
                               (lower(l.lemma) = lower(target.word) or lower(l.headword) = lower(target.word)))
                       then 'SERVED_BY_LEXICON' else c.availability end as availability,
                   (select g.gloss from lexicon.sense s join lexicon.sense_gloss g on g.sense_id = s.id
                    where s.lexeme_id = c.id and g.fluent_language = :fluent
                    order by s.position, g.rank limit 1) as gloss
            from shortlist c
            order by c.exact_match desc, c.tier, c.zipf desc nulls last, length(c.headword), c.headword
            """)
    List<SuggestionRow> suggest(
            @Param("language") String language,
            @Param("pattern") String pattern,
            @Param("exact") String exact,
            @Param("fluent") String fluent,
            @Param("limit") int limit,
            @Param("verbsOnly") boolean verbsOnly,
            @Param("includeUsage") boolean includeUsage);

    interface SuggestionRow {
        String getAvailability();

        String getHeadword();

        String getPos();

        String getGender();

        String getGloss();

        BigDecimal getZipf();
    }
}
