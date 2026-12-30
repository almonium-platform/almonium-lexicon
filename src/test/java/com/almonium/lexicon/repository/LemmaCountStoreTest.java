package com.almonium.lexicon.repository;

import static org.assertj.core.api.Assertions.assertThat;

import com.almonium.lexicon.config.PostgresContainer;
import com.almonium.lexicon.repository.LemmaCountStore.EntryCount;
import com.almonium.lexicon.repository.LemmaCountStore.LemmaCount;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.testcontainers.context.ImportTestcontainers;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;

/** The size of the dictionary against the real schema. */
@DataJpaTest
@ImportTestcontainers(PostgresContainer.class)
class LemmaCountStoreTest {
    @Autowired
    JdbcTemplate jdbc;

    @Test
    void countsLemmasPerLanguageOnceAcrossPartsOfSpeech() {
        lexeme("fr", "clair", "ADJ");
        lexeme("fr", "clair", "VERB");
        lexeme("it", "casa", "NOUN");

        assertThat(new LemmaCountStore(new NamedParameterJdbcTemplate(jdbc)).lemmas())
                .contains(new LemmaCount("FR", 1), new LemmaCount("IT", 1));
    }

    @Test
    void countsAnEntryOnceAndOnlyWhenItStandsAndWasPublished() {
        lexeme("sv", "hus", "NOUN");
        lexeme("sv", "hus", "VERB");
        version("sv", "hus", 1);
        version("sv", "hus", 2);
        lexeme("sv", "gammal", "ADJ"); // never published in the current format
        version("sv", "borta", 1); // withdrawn

        assertThat(new LemmaCountStore(new NamedParameterJdbcTemplate(jdbc)).entries())
                .contains(new EntryCount("SV", 1));
    }

    @Test
    void publishedCoverageCountsSensesOncePerTargetAndKeepsExplanationsSeparate() {
        var store = new LanguageCoverageStore(jdbc);
        lexeme("sv", "hus", "NOUN");
        lexeme("sv", "annan", "ADJ");
        version("sv", "hus", 1);
        version("sv", "hus", 2);
        jdbc.update("""
                insert into lexicon.sense (id,lexeme_id,position,definition,cefr,no_word)
                select gen_random_uuid(),id,1,'definition','A2','{"uk":"explanation"}' from lexicon.lexeme
                """);
        jdbc.update("""
                insert into lexicon.sense_gloss(id,sense_id,fluent_language,gloss,rank)
                select gen_random_uuid(),id,'en','house',n from lexicon.sense cross join generate_series(1,2) n
                """);
        assertThat(store.entries()).singleElement().satisfies(r -> assertThat(r).containsEntry("entries", 1L));
        assertThat(store.meanings())
                .hasSize(3)
                .anySatisfy(r -> assertThat(r).containsEntry("target", "en").containsEntry("senses", 1L))
                .anySatisfy(r -> assertThat(r).containsEntry("target", "uk").containsEntry("notes", 1L));
        assertThat(store.indexes()).isEmpty();
        assertThat(store.varieties()).isEmpty();
    }

    void version(String language, String headword, int version) {
        jdbc.update("""
                insert into lexicon.entry_version (id, language, headword, version, document, built_at)
                values (?, ?, ?, ?, '{}'::jsonb, now())
                """, UUID.randomUUID(), language, headword, version);
    }

    void lexeme(String language, String lemma, String pos) {
        jdbc.update("""
                insert into lexicon.lexeme (id, language, headword, lemma, pos, homograph_no, kind, grammar,
                                            entry_version, status, created_at, updated_at)
                values (?, ?, ?, ?, ?, 0, 'word', '{}'::jsonb, 1, 'provisional', now(), now())
                """, UUID.randomUUID(), language, lemma, lemma, pos);
    }
}
