package com.almonium.lexicon.repository;

import static org.assertj.core.api.Assertions.assertThat;

import com.almonium.lexicon.config.PostgresContainer;
import com.almonium.lexicon.repository.SenseFactsStore.SenseFacts;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.testcontainers.context.ImportTestcontainers;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;

/** A sense's facts against the real schema. */
@DataJpaTest
@ImportTestcontainers(PostgresContainer.class)
class SenseFactsStoreTest {
    @Autowired
    JdbcTemplate jdbc;

    SenseFactsStore store;

    @BeforeEach
    void setUp() {
        store = new SenseFactsStore(new NamedParameterJdbcTemplate(jdbc));
    }

    @Test
    void readsASenseWithItsWordAndItsFirstExamples() {
        UUID lexeme = UUID.randomUUID();
        jdbc.update("""
                insert into lexicon.lexeme (id, language, headword, lemma, pos, homograph_no, kind, grammar,
                    entry_version, status, created_at, updated_at)
                values (?, 'en', 'big', 'big', 'ADJ', 1, 'word', '{"comparable": true}'::jsonb, 1, 'published',
                    now(), now())
                """, lexeme);
        UUID sense = UUID.randomUUID();
        UUID key = UUID.randomUUID();
        jdbc.update("""
                insert into lexicon.sense (id, lexeme_id, position, definition, cefr, sense_key, labels, collocations)
                values (?, ?, 1, 'large in size', 'A1', ?, '{"formality": "informal"}'::jsonb, '["big deal"]'::jsonb)
                """, sense, lexeme, key);
        for (int position = 1; position <= 3; position++) {
            jdbc.update(
                    "insert into lexicon.sense_example (id, sense_id, position, text, origin) values (?, ?, ?, ?, 'ai')",
                    UUID.randomUUID(),
                    sense,
                    position,
                    "Example " + position);
        }

        SenseFacts facts = store.facts(key).orElseThrow();

        assertThat(facts.headword()).isEqualTo("big");
        assertThat(facts.partOfSpeech()).isEqualTo("ADJ");
        assertThat(facts.wordGrammar()).contains("comparable");
        assertThat(facts.definition()).isEqualTo("large in size");
        assertThat(facts.labels()).contains("informal");
        assertThat(facts.collocations()).contains("big deal");
        assertThat(facts.frames()).isNull();
        assertThat(facts.examples()).containsExactly("Example 1", "Example 2");
        assertThat(store.facts(UUID.randomUUID())).isEmpty();
    }
}
