package com.almonium.lexicon.repository;

import static org.assertj.core.api.Assertions.assertThat;

import com.almonium.lexicon.config.PostgresContainer;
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

    void lexeme(String language, String lemma, String pos) {
        jdbc.update("""
                insert into lexicon.lexeme (id, language, headword, lemma, pos, homograph_no, kind, grammar,
                                            entry_version, status, created_at, updated_at)
                values (?, ?, ?, ?, ?, 0, 'word', '{}'::jsonb, 1, 'provisional', now(), now())
                """, UUID.randomUUID(), language, lemma, lemma, pos);
    }
}
