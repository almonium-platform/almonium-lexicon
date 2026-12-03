package com.almonium.lexicon.repository;

import static org.assertj.core.api.Assertions.assertThat;

import com.almonium.lexicon.ask.Dictionary.Reported;
import com.almonium.lexicon.ask.Dictionary.Standing;
import com.almonium.lexicon.config.PostgresContainer;
import com.almonium.lexicon.repository.ReportedWordStore.Target;
import java.math.BigDecimal;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.testcontainers.context.ImportTestcontainers;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;

/** What a report points at, against the real schema: the lexeme it attaches to and how the word stands now. */
@DataJpaTest
@ImportTestcontainers(PostgresContainer.class)
class ReportedWordStoreTest {
    @Autowired
    JdbcTemplate jdbc;

    ReportedWordStore store;

    @BeforeEach
    void setUp() {
        store = new ReportedWordStore(new NamedParameterJdbcTemplate(jdbc));
    }

    @Test
    void attachesTheLexemeAndEntryVersionOfAFlaggedSense() {
        UUID lexeme = lexeme("de", "Bank", "Bank", "4.80", 3);
        UUID key = sense(lexeme, 2, "a place that keeps money");

        assertThat(store.senseTarget("de", key)).contains(new Target(lexeme, "Bank", 3));
        assertThat(store.senseTarget("fr", key)).isEmpty();
    }

    @Test
    void attachesTheMostCommonLexemeOfAFlaggedWordFoundByLemmaToo() {
        lexeme("en", "bow", "bow", "3.10", 1);
        UUID common = lexeme("en", "bow", "bow", "4.20", 2);
        lexeme("en", "running", "run", "5.00", 1);

        assertThat(store.wordTarget("en", "bow")).contains(new Target(common, "bow", 2));
        assertThat(store.wordTarget("en", "run")).map(Target::headword).contains("running");
        assertThat(store.wordTarget("en", "nope")).isEmpty();
    }

    @Test
    void aReportedSenseThatIsGoneStandsWithoutADefinitionAtTheVersionOfItsWord() {
        lexeme("de", "Haus", "Haus", "5.50", 4);

        assertThat(store.standing(new Reported("de", "Haus", UUID.randomUUID())))
                .isEqualTo(new Standing(null, new BigDecimal("5.50"), 4));
        assertThat(store.standing(new Reported("de", "Weg", null))).isEqualTo(new Standing(null, null, 0));
    }

    UUID lexeme(String language, String headword, String lemma, String zipf, int version) {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                insert into lexicon.lexeme (id, language, headword, lemma, pos, homograph_no, kind, grammar, zipf,
                                            entry_version, status, created_at, updated_at)
                values (?, ?, ?, ?, 'NOUN', (select count(*) from lexicon.lexeme where lemma = ?), 'word',
                        '{}'::jsonb, ?, ?, 'provisional', now(), now())
                """, id, language, headword, lemma, lemma, new BigDecimal(zipf), version);
        return id;
    }

    UUID sense(UUID lexeme, int position, String definition) {
        UUID key = UUID.randomUUID();
        jdbc.update("""
                insert into lexicon.sense (id, lexeme_id, sense_key, position, definition)
                values (?, ?, ?, ?, ?)
                """, UUID.randomUUID(), lexeme, key, position, definition);
        return key;
    }
}
