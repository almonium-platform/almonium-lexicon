package com.almonium.lexicon.flow;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.doReturn;

import com.almonium.lexicon.ask.Dictionary;
import com.almonium.lexicon.config.PostgresContainer;
import com.almonium.lexicon.controller.internal.LexiconPublicationController;
import com.almonium.lexicon.controller.internal.SpellingIndexController;
import com.almonium.lexicon.controller.internal.WantedWordController;
import com.almonium.lexicon.dto.response.LexiconMiss;
import com.almonium.lexicon.dto.response.Wanted;
import com.almonium.lexicon.model.enums.LexiconMissKind;
import com.almonium.lexicon.model.enums.WantedState;
import com.almonium.lexicon.repository.WantedWordStore.Taken;
import com.almonium.lexicon.service.LexiconLookupService;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.context.ImportTestcontainers;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * A reader's word the dictionary would write and has not is put on a list when a backend asks for it, once however
 * often it is asked; the studio's writer takes the oldest, and publishing the word's entry closes the request. Two
 * words may leave in a day here, so the third waits for the next.
 */
@SpringBootTest
@ImportTestcontainers(PostgresContainer.class)
class WantedWordFlowTest {
    private static final String SECRET = "test-publisher-secret";

    @Autowired
    LexiconPublicationController publishing;

    @Autowired
    SpellingIndexController indexing;

    @Autowired
    WantedWordController writer;

    @Autowired
    Dictionary dictionary;

    @MockitoSpyBean
    LexiconLookupService lookups;

    @Autowired
    ObjectMapper objectMapper;

    @Autowired
    JdbcTemplate jdbc;

    @BeforeEach
    void anIndexAndNoEntries() {
        jdbc.update("delete from lexicon.lexeme");
        jdbc.update("delete from lexicon.entry_version");
        jdbc.update("delete from lexicon.entry_alias");
        jdbc.update("delete from lexicon.spelling");
        jdbc.update("delete from lexicon.wanted_word");
        jdbc.update("delete from lexicon.suggestion_word");
        jdbc.update("""
                insert into lexicon.suggestion_word(language, normalized, headword, approved)
                values ('en','antenna','antenna',true), ('en','program','program',true),
                       ('en','doomscroll','doomscroll',true), ('en','antennas','antennas',false),
                       ('en','look up','look up',true), ('en','and/or','and/or',true)
                """);
        index(
                row("antenna", "antenna", "L", List.of(), null),
                row("antennas", null, "F", List.of("antenna"), "form"),
                row("program", "program", "L", List.of(), null),
                row("doomscroll", "doomscroll", "L", List.of(), null),
                row("david", "David", "LMN", List.of(), "name"),
                row("progarm", null, "X", List.of(), "shortened"),
                row("thx", null, "X", List.of(), "shortened"),
                row("approx.", null, "X", List.of(), "shortened"));
    }

    @Test
    void onlyApprovedEntriesQueueAutomaticallyAndExplicitRequestsNeedIndexedWritableInput() {
        assertThat(dictionary.want("en", "antennas").state()).isEqualTo(WantedState.NOT_WANTED);
        assertThat(dictionary.requestEntry("en", "qqqzz").state()).isEqualTo(WantedState.NOT_WANTED);
        assertThat(rows()).isEmpty();
        assertThat(dictionary.requestEntry("en", "antennas").word()).isEqualTo("antenna");
        assertThat(dictionary.recognizes("en", "Look Up")).isTrue();
        assertThat(dictionary.recognizes("en", "look u")).isFalse();
        // a listed headword with a slash has no entry and no writer takes it: a reader's tap opens the word
        assertThat(dictionary.recognizes("en", "and/or")).isFalse();
        assertThat(dictionary.want("en", "LOOK UP").word()).isEqualTo("look up");
    }

    @Test
    void aWordAskedForIsWrittenOnceAndItsPublicationClosesTheRequest() {
        assertThat(dictionary.want("en", "Antenna")).isEqualTo(new Wanted("antenna", WantedState.QUEUED, "QUEUED"));
        assertThat(dictionary.want("en", "antenna")).isEqualTo(new Wanted("antenna", WantedState.QUEUED, "QUEUED"));
        assertThat(rows()).containsExactly("en antenna waiting asked 2");

        List<Taken> taken = take(5);
        assertThat(taken).extracting(Taken::language, Taken::word).containsExactly(tuple("en", "antenna"));
        assertThat(dictionary.want("en", "antenna")).isEqualTo(new Wanted("antenna", WantedState.WRITING, "PREPARING"));
        assertThat(take(5)).isEmpty();

        publish("antenna");

        assertThat(dictionary.want("en", "antennas")).isEqualTo(new Wanted("antennas", WantedState.WRITTEN));
        assertThat(rows()).containsExactly("en antenna written asked 3");
    }

    @Test
    void aDraftWakesReadersAndItsClaimCannotChangeOrKeepItAfterPublication() throws Exception {
        dictionary.want("en", "antenna");
        UUID claim = take(1).getFirst().id();
        var partial = new Wanted.DraftSense("A first", "");
        var first = new Wanted.DraftSense("A first definition.", "The first example.");
        var second = new Wanted.DraftSense("A second definition.", "The second example.");
        assertThat(draft(claim, 1, List.of(partial))).isTrue();
        var before = dictionary.awaited("en", "antennas", 0);
        assertThat(before.draft().senses()).containsExactly(partial);
        var waiting = CompletableFuture.supplyAsync(() -> dictionary.awaitedSince(
                "en", "antennas", 10, "GENERATING/" + before.draft().revision()));
        assertThat(draft(claim, 2, List.of(first, second))).isTrue();
        assertThat(waiting.get(3, TimeUnit.SECONDS).draft().senses()).containsExactly(first, second);
        assertThat(draft(claim, 1, List.of(first))).isFalse();
        assertThat(draft(UUID.randomUUID(), 3, List.of())).isFalse();
        assertThat(draft(claim, 3, List.of())).isTrue();
        assertThat(dictionary.awaited("en", "antennas", 0).draft().senses()).isEmpty();

        publish("antenna");

        assertThat(dictionary.awaited("en", "antennas", 0).draft()).isNull();
        assertThat(draft(claim, 4, List.of(second))).isFalse();
    }

    private boolean draft(UUID claim, int sequence, List<Wanted.DraftSense> senses) {
        byte[] body = objectMapper.writeValueAsBytes(new WantedWordController.Draft(claim, sequence, senses));
        long timestamp = Instant.now().getEpochSecond();
        return writer.draft(timestamp, sign(timestamp, body), body).recorded();
    }

    @Test
    void anAbbreviationNoListHoldsCanBeAskedForByAReader() {
        // written with its point it is an abbreviation: a word not written yet, under the reader's own writing
        assertThat(dictionary.explain("en", "Approx."))
                .extracting(LexiconMiss::kind, LexiconMiss::word, LexiconMiss::generation)
                .containsExactly(LexiconMissKind.NOT_WRITTEN, "Approx.", LexiconMiss.Generation.ON_DEMAND);
        // a tap in a book sends it without the point: the entry is written under the spelling that has it
        assertThat(dictionary.explain("en", "approx"))
                .extracting(LexiconMiss::kind, LexiconMiss::word, LexiconMiss::generation)
                .containsExactly(LexiconMissKind.NOT_WRITTEN, "approx.", LexiconMiss.Generation.ON_DEMAND);
        // a few letters the index calls a shortening may be a misspelling: the miss keeps its name, and may be asked
        // for
        assertThat(dictionary.explain("en", "thx"))
                .extracting(LexiconMiss::kind, LexiconMiss::word, LexiconMiss::generation)
                .containsExactly(LexiconMissKind.SHORTENED_OR_MISSPELLED, "thx", LexiconMiss.Generation.ON_DEMAND);
        // what the index does not hold stays a word nothing knows, and may be asked for when it is written as an
        // abbreviation is
        assertThat(dictionary.explain("en", "km/h"))
                .extracting(LexiconMiss::kind, LexiconMiss::word, LexiconMiss::generation)
                .containsExactly(LexiconMissKind.UNKNOWN, "km/h", LexiconMiss.Generation.ON_DEMAND);
        assertThat(dictionary.explain("en", "z. Hd."))
                .extracting(LexiconMiss::kind, LexiconMiss::word, LexiconMiss::generation)
                .containsExactly(LexiconMissKind.UNKNOWN, "z. Hd.", LexiconMiss.Generation.ON_DEMAND);
        // a word before a full stop is no abbreviation, and neither is what nothing knows
        assertThat(dictionary.explain("en", "antenna.").generation()).isNull();
        assertThat(dictionary.explain("en", "qqqzz").generation()).isNull();
        // no writer takes a request in a language without one
        assertThat(dictionary.explain("ja", "km/h").generation()).isNull();
        // and one does in each language the studio writes, the second six among them
        for (String language : List.of("ru", "uk", "pl", "nl", "sv", "tr")) {
            assertThat(dictionary.explain(language, "km/h").generation())
                    .as(language)
                    .isEqualTo(LexiconMiss.Generation.ON_DEMAND);
        }

        // a lookup alone asks for none of them; a reader's request does, and its state can be read after
        assertThat(dictionary.want("en", "approx").state()).isEqualTo(WantedState.NOT_WANTED);
        assertThat(dictionary.want("en", "thx").state()).isEqualTo(WantedState.NOT_WANTED);
        assertThat(rows()).isEmpty();
        assertThat(dictionary.requestEntry("en", "approx"))
                .extracting(Wanted::word, Wanted::state)
                .containsExactly("approx.", WantedState.QUEUED);
        assertThat(dictionary.requestEntry("en", "thx"))
                .extracting(Wanted::word, Wanted::state)
                .containsExactly("thx", WantedState.QUEUED);
        assertThat(dictionary.awaited("en", "thx", 0).state()).isEqualTo(WantedState.QUEUED);
        assertThat(dictionary.requestEntry("en", "km/h"))
                .extracting(Wanted::word, Wanted::state)
                .containsExactly("km/h", WantedState.QUEUED);
        assertThat(dictionary.awaited("en", "km/h", 0).state()).isEqualTo(WantedState.QUEUED);
        assertThat(dictionary.awaited("en", "approx", 0).word()).isEqualTo("approx.");
    }

    @Test
    void whatTheDictionaryWouldNotWriteIsNotPutOnTheList() {
        assertThat(dictionary.want("en", "David")).isEqualTo(new Wanted(null, WantedState.NOT_WANTED));
        assertThat(dictionary.want("en", "progarm")).isEqualTo(new Wanted(null, WantedState.NOT_WANTED));
        assertThat(dictionary.want("en", "qqqzz")).isEqualTo(new Wanted(null, WantedState.NOT_WANTED));
        assertThat(rows()).isEmpty();
    }

    @Test
    void everyWordWantedIsHandedToTheWriterHoweverManyTheDayHasSeen() {
        dictionary.want("en", "antenna");
        dictionary.want("en", "program");
        dictionary.want("en", "doomscroll");

        assertThat(take(2)).extracting(Taken::word).containsExactly("antenna", "program");
        assertThat(dictionary.want("en", "doomscroll"))
                .isEqualTo(new Wanted("doomscroll", WantedState.QUEUED, "QUEUED"));
        assertThat(take(5)).extracting(Taken::word).containsExactly("doomscroll");
    }

    @Test
    void anExpiredClaimIsRetriedAndOnlyItsCurrentWriterMayDeferOrRefuse() {
        dictionary.want("en", "antenna");
        UUID first = take(1).getFirst().id();
        longAgo();
        UUID second = take(1).getFirst().id();
        assertThat(second).isNotEqualTo(first);
        assertThat(failed(first, "late refusal")).isFalse();
        assertThat(words.defer(first, "late timeout")).isFalse();
        assertThat(words.progress(first, "PUBLISHING")).isFalse();
        assertThat(words.progress(second, "GENERATING")).isTrue();
        assertThat(dictionary.awaitedSince("en", "antennas", 20, "PREPARING").phase())
                .isEqualTo("GENERATING");
        assertThat(dictionary.awaited("en", "antennas", 0).phase()).isEqualTo("GENERATING");
        assertThat(words.progress(second, "PUBLISHING")).isTrue();
        assertThat(words.progress(second, "CHECKING")).isFalse();
        assertThat(words.defer(second, "plan paused")).isTrue();
        assertThat(take(1)).isEmpty();
        assertThat(dictionary.want("en", "antenna").state()).isEqualTo(WantedState.QUEUED);
        jdbc.update("update lexicon.wanted_word set retry_at = now(), attempts = 5");
        assertThat(take(1)).hasSize(1);
        longAgo();
        assertThat(take(1)).hasSize(1);
    }

    @Autowired
    com.almonium.lexicon.service.WantedWords words;

    @Test
    void theWriterSaysWhenItCouldNotWriteAWord() {
        dictionary.want("en", "doomscroll");
        UUID id = take(1).getFirst().id();

        assertThat(failed(id, "the writer answered with no entry")).isTrue();
        assertThat(failed(id, "again")).isFalse();
        assertThat(dictionary.want("en", "doomscroll")).isEqualTo(new Wanted("doomscroll", WantedState.FAILED));
        assertThat(take(1)).isEmpty();
    }

    @Test
    void aWriterThatWaitsIsToldTheMomentAWordIsWantedAndHandedNothing() throws Exception {
        CompletableFuture<Boolean> waiting = CompletableFuture.supplyAsync(() -> waitForOne(20));
        Thread.sleep(300);
        assertThat(waiting).isNotDone();

        dictionary.want("en", "antenna");

        assertThat(waiting.get(5, TimeUnit.SECONDS)).isTrue();
        assertThat(rows()).containsExactly("en antenna waiting asked 1");
        assertThat(take(1)).extracting(Taken::word).containsExactly("antenna");
    }

    @Test
    void aWriterThatIsGoneWhileItsWaitIsHeldLosesNoWord() throws Exception {
        CompletableFuture<Boolean> gone = CompletableFuture.supplyAsync(() -> waitForOne(20));
        Thread.sleep(300);

        dictionary.want("en", "antenna");
        gone.get(5, TimeUnit.SECONDS);

        assertThat(take(1)).extracting(Taken::word).containsExactly("antenna");
    }

    @Test
    void aWriterIsNotKeptWaitingWhileAWordWaits() {
        dictionary.want("en", "antenna");
        long began = System.nanoTime();

        assertThat(waitForOne(20)).isTrue();

        assertThat(Duration.ofNanos(System.nanoTime() - began)).isLessThan(Duration.ofSeconds(5));
    }

    @Test
    void aWriterThatWaitsForNothingIsAnsweredWhenItsTimeIsUp() {
        long began = System.nanoTime();

        assertThat(waitForOne(1)).isFalse();

        assertThat(Duration.ofNanos(System.nanoTime() - began))
                .isBetween(Duration.ofMillis(900), Duration.ofSeconds(5));
    }

    @Autowired
    com.almonium.lexicon.service.WantedSignal signal;

    @Test
    void aPublicationOnlySignalsReadersOfItsLanguageAndCanonicalWord() {
        var same = signal.subscribe("en", "Antenna");
        var other = signal.subscribe("en", "program");
        var otherLanguage = signal.subscribe("it", "antenna");
        try {
            publish("antenna");
            assertThat(same.getCount()).isZero();
            assertThat(other.getCount()).isOne();
            assertThat(otherLanguage.getCount()).isOne();
        } finally {
            signal.unsubscribe("en", "antenna", same);
            signal.unsubscribe("en", "program", other);
            signal.unsubscribe("it", "antenna", otherLanguage);
        }
    }

    @Test
    void aReaderThatWaitsIsToldTheMomentTheEntryIsPublished() throws Exception {
        dictionary.want("en", "antenna");
        take(1);
        CompletableFuture<Wanted> waiting =
                CompletableFuture.supplyAsync(() -> dictionary.awaited("en", "antennas", 20));
        Thread.sleep(300);
        assertThat(waiting).isNotDone();

        publish("antenna");

        assertThat(waiting.get(5, TimeUnit.SECONDS)).isEqualTo(new Wanted("antennas", WantedState.WRITTEN));
    }

    @Test
    void aReaderThatWaitsIsToldTheMomentTheWriterGivesTheWordUp() throws Exception {
        dictionary.want("en", "doomscroll");
        Taken taken = take(1).getFirst();
        CompletableFuture<Wanted> waiting =
                CompletableFuture.supplyAsync(() -> dictionary.awaited("en", "doomscroll", 20));
        Thread.sleep(300);

        failed(taken.id(), "the writers' gate stops it");

        assertThat(waiting.get(5, TimeUnit.SECONDS)).isEqualTo(new Wanted("doomscroll", WantedState.FAILED));
    }

    @Test
    void anEntryPublishedBetweenTheTwoLooksIsNotTakenForOneThatCouldNotBeWritten() {
        dictionary.want("en", "antenna");
        take(1);
        publish("antenna");
        // the reader's request looked for the entry a moment before the publication, and read the state after it
        doReturn(Optional.empty()).doCallRealMethod().when(lookups).lookup("en", "antenna");

        assertThat(dictionary.awaited("en", "antenna", 0)).isEqualTo(new Wanted("antenna", WantedState.WRITTEN));
    }

    @Test
    void askingHowARequestStandsAsksForNothing() {
        assertThat(dictionary.awaited("en", "program", 0)).isEqualTo(new Wanted(null, WantedState.NOT_WANTED));
        assertThat(dictionary.awaited("en", "David", 20)).isEqualTo(new Wanted(null, WantedState.NOT_WANTED));
        assertThat(rows()).isEmpty();

        dictionary.want("en", "program");

        assertThat(dictionary.awaited("en", "program", 0))
                .isEqualTo(new Wanted("program", WantedState.QUEUED, "QUEUED"));
        assertThat(rows()).containsExactly("en program waiting asked 1");
    }

    @Test
    void onlyASignedCallTakesWords() {
        byte[] body = "{\"limit\":1}".getBytes(StandardCharsets.UTF_8);
        assertThatThrownBy(() -> writer.take(System.currentTimeMillis() / 1000, "not-a-signature", body))
                .isInstanceOfSatisfying(
                        ResponseStatusException.class,
                        refused -> assertThat(refused.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED));
    }

    private static org.assertj.core.groups.Tuple tuple(Object... values) {
        return org.assertj.core.groups.Tuple.tuple(values);
    }

    private List<String> rows() {
        return jdbc.queryForList(
                "select language || ' ' || word || ' ' || state || ' asked ' || asked from lexicon.wanted_word"
                        + " order by first_asked_at",
                String.class);
    }

    private void longAgo() {
        jdbc.update("update lexicon.wanted_word set taken_at = taken_at - interval '16 minutes'"
                + " where state = 'writing'");
    }

    private boolean waitForOne(int hold) {
        byte[] body = ("{\"hold\":" + hold + "}").getBytes(StandardCharsets.UTF_8);
        long timestamp = System.currentTimeMillis() / 1000;
        return writer.waitForOne(timestamp, sign(timestamp, body), body).waiting();
    }

    private List<Taken> take(int limit) {
        byte[] body = ("{\"limit\":" + limit + "}").getBytes(StandardCharsets.UTF_8);
        long timestamp = System.currentTimeMillis() / 1000;
        return objectMapper
                .convertValue(writer.take(timestamp, sign(timestamp, body), body), TakenWords.class)
                .words();
    }

    private record TakenWords(List<Taken> words) {}

    private boolean failed(UUID id, String reason) {
        ObjectNode failure = objectMapper.createObjectNode();
        failure.put("id", id.toString());
        failure.put("reason", reason);
        byte[] body = objectMapper.writeValueAsBytes(failure);
        long timestamp = System.currentTimeMillis() / 1000;
        return objectMapper
                .valueToTree(writer.failed(timestamp, sign(timestamp, body), body))
                .get("recorded")
                .asBoolean();
    }

    private ObjectNode row(String spelling, String word, String flags, List<String> lemmas, String unfit) {
        ObjectNode row = objectMapper.createObjectNode();
        row.put("spelling", spelling);
        row.put("word", word);
        row.put("flags", flags);
        ArrayNode of = row.putArray("lemmas");
        lemmas.forEach(of::add);
        row.put("unfit", unfit);
        return row;
    }

    private void index(ObjectNode... rows) {
        ObjectNode batch = objectMapper.createObjectNode();
        batch.put("language", "en");
        batch.put("build", "build-1");
        batch.put("last", true);
        ArrayNode spellings = batch.putArray("spellings");
        for (ObjectNode row : rows) {
            spellings.add(row);
        }
        byte[] body = objectMapper.writeValueAsBytes(batch);
        long timestamp = System.currentTimeMillis() / 1000;
        indexing.put(timestamp, sign(timestamp, body), body);
    }

    private void publish(String headword) {
        ArrayNode batch = objectMapper.createArrayNode();
        ObjectNode publication = batch.addObject();
        publication.put("writer", "cc-claude-opus-5-5-v4");
        try {
            publication.set(
                    "entry",
                    objectMapper.readTree(
                            new ClassPathResource("lexicon/" + headword + ".json").getContentAsByteArray()));
        } catch (IOException exception) {
            throw new UncheckedIOException(exception);
        }
        publication.put("built_at", "2026-10-12T10:00:00Z");
        byte[] body = objectMapper.writeValueAsBytes(batch);
        long timestamp = System.currentTimeMillis() / 1000;
        assertThat(publishing
                        .publish(timestamp, sign(timestamp, body), body)
                        .getBody()
                        .toString())
                .doesNotContain("accepted=false");
    }

    private static String sign(long timestamp, byte[] body) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(SECRET.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            mac.update((timestamp + ".").getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(mac.doFinal(body));
        } catch (Exception exception) {
            throw new IllegalStateException(exception);
        }
    }
}
