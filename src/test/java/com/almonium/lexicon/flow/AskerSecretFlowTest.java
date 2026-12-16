package com.almonium.lexicon.flow;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.almonium.lexicon.config.PostgresContainer;
import com.almonium.lexicon.config.PublisherSignature;
import com.almonium.lexicon.controller.internal.DictionaryAskController;
import com.almonium.lexicon.controller.internal.LexiconPublicationController;
import com.almonium.lexicon.controller.internal.SenseCandidateController;
import com.almonium.lexicon.controller.internal.WantedWordController;
import com.almonium.lexicon.repository.SenseCandidateStore.SenseCandidate;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.HexFormat;
import java.util.UUID;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.context.ImportTestcontainers;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.server.ResponseStatusException;

/** The asker secret opens the questions and nothing that changes the dictionary. */
@SpringBootTest
@ImportTestcontainers(PostgresContainer.class)
class AskerSecretFlowTest {
    private static final String ASKER = "test-asker-secret";
    private static final String PUBLISHER = "test-publisher-secret";

    @Autowired
    DictionaryAskController asking;

    @Autowired
    SenseCandidateController candidates;

    @Autowired
    LexiconPublicationController publishing;

    @Autowired
    WantedWordController writer;

    @Autowired
    JdbcTemplate jdbc;

    final long now = Instant.now().getEpochSecond();

    @BeforeEach
    void noEntries() {
        jdbc.update("delete from lexicon.lexeme");
    }

    @Test
    void theAskerAsksAsThePublisherDoes() {
        byte[] body = bytes("{\"ask\":\"lemmas\",\"with\":[]}");
        assertThat(asking.ask(now, sign(ASKER, body), body).getStatusCode().is2xxSuccessful())
                .isTrue();
        assertThat(asking.ask(now, sign(PUBLISHER, body), body).getStatusCode().is2xxSuccessful())
                .isTrue();
        refused(() -> asking.ask(now, sign("another", body), body));
        refused(() -> asking.ask(now - 301, sign(ASKER, now - 301, body), body));
    }

    @Test
    void theAskerCannotPublishNorTakeTheWordsBeingWritten() {
        byte[] publication = bytes("{\"entries\":[]}");
        refused(() -> publishing.publish(now, sign(ASKER, publication), publication));
        byte[] take = bytes("{\"limit\":1}");
        refused(() -> writer.take(now, sign(ASKER, take), take));
    }

    @Test
    void withoutAnAskerSecretAnEmptyOneOpensNothing() {
        byte[] body = bytes("{}");
        refused(() -> new PublisherSignature(PUBLISHER, "").verifyAsker(now, sign(ASKER, body), body));
        refused(() -> new PublisherSignature(PUBLISHER, "").verifyAsker(now, "", body));
    }

    @Test
    void theSensesOfAWordAreFoundByItsHeadwordAndItsForms() {
        UUID lexeme = UUID.randomUUID();
        UUID sense = UUID.randomUUID();
        jdbc.update("""
                insert into lexicon.lexeme (id, language, headword, lemma, pos, homograph_no, kind, grammar,
                                            entry_version, status, created_at, updated_at)
                values (?, 'de', 'Haus', 'Haus', 'NOUN', 1, 'word', '{}'::jsonb, 1, 'published', now(), now())
                """, lexeme);
        jdbc.update("""
                insert into lexicon.sense (id, lexeme_id, sense_key, position, definition)
                values (?, ?, ?, 1, 'A building.')
                """, UUID.randomUUID(), lexeme, sense);
        jdbc.update("""
                insert into lexicon.lexeme_form (id, lexeme_id, language, position, form, normalized_form, features)
                values (?, ?, 'de', 1, 'Häuser', 'häuser', '[]'::jsonb)
                """, UUID.randomUUID(), lexeme);
        byte[] body = bytes("{\"language\":\"de\",\"words\":[\"haus\",\"häuser\",\"baum\"]}");

        assertThat(candidates.of(now, sign(ASKER, body), body).candidates())
                .containsExactlyInAnyOrder(
                        new SenseCandidate("haus", sense, "Haus", "NOUN", "A building.", "Haus"),
                        new SenseCandidate("häuser", sense, "Haus", "NOUN", "A building.", "Haus"));
        refused(() -> candidates.of(now, sign("another", body), body));
    }

    private static void refused(org.assertj.core.api.ThrowableAssert.ThrowingCallable call) {
        assertThatThrownBy(call)
                .isInstanceOfSatisfying(
                        ResponseStatusException.class,
                        thrown -> assertThat(thrown.getStatusCode().value()).isEqualTo(401));
    }

    private static byte[] bytes(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }

    private String sign(String secret, byte[] body) {
        return sign(secret, now, body);
    }

    private static String sign(String secret, long timestamp, byte[] body) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(bytes(secret), "HmacSHA256"));
            mac.update(bytes(timestamp + "."));
            return HexFormat.of().formatHex(mac.doFinal(body));
        } catch (Exception exception) {
            throw new IllegalStateException(exception);
        }
    }
}
