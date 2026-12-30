package com.almonium.lexicon.flow;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

import com.almonium.lexicon.ask.Dictionary;
import com.almonium.lexicon.config.PostgresContainer;
import com.almonium.lexicon.controller.internal.ClassificationController;
import com.almonium.lexicon.controller.internal.DictionaryAskController;
import com.almonium.lexicon.controller.internal.FormationReviewController;
import com.almonium.lexicon.controller.internal.FormationReviewController.Decision;
import com.almonium.lexicon.controller.internal.LexiconPublicationController;
import com.almonium.lexicon.controller.internal.PronunciationClipController;
import com.almonium.lexicon.controller.open.LexiconClipController;
import com.almonium.lexicon.controller.open.LexiconOpenController;
import com.almonium.lexicon.dto.response.ClipSubmissionResult;
import com.almonium.lexicon.dto.response.EntryPublicationResult;
import com.almonium.lexicon.dto.response.LexiconEntryResponse;
import com.almonium.lexicon.dto.response.LexiconEntryResponse.ClipView;
import com.almonium.lexicon.dto.response.LexiconEntryResponse.FormView;
import com.almonium.lexicon.dto.response.LexiconEntryResponse.GlossView;
import com.almonium.lexicon.dto.response.LexiconEntryResponse.LexemeView;
import com.almonium.lexicon.dto.response.LexiconEntryResponse.PronunciationView;
import com.almonium.lexicon.dto.response.LexiconEntryResponse.SenseView;
import com.almonium.lexicon.dto.response.LexiconSuggestion;
import com.almonium.lexicon.dto.response.SenseVersion;
import com.almonium.lexicon.dto.response.UnvoicedPronunciation;
import com.almonium.lexicon.model.ClipObjectKey;
import com.almonium.lexicon.model.RegionScope;
import com.almonium.lexicon.repository.ClassificationQueue.Input;
import com.almonium.lexicon.repository.ClassificationQueue.Work;
import com.almonium.lexicon.repository.SenseCandidateStore;
import com.almonium.lexicon.repository.SenseCandidateStore.SenseCandidate;
import com.almonium.lexicon.service.LexiconLookupService;
import com.almonium.lexicon.service.SenseVersions;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Arrays;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.context.ImportTestcontainers;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Two real entries, as the ingest step publishes what the writer produced, go in through the signed endpoint and come back out through the
 * public one; then the same entries again, which must change nothing but the version and leave pronunciations
 * where they stand, since audio clips hang off them. Then a clip: listed as wanted, put once, read back with the
 * entry and by itself, and put again without a second write.
 */
@SpringBootTest
@ImportTestcontainers(PostgresContainer.class)
class LexiconPublicationFlowTest {
    @Test
    void newSensesAreQueuedOnceWithThePilotHashesAndEmptyAnswersCount() {
        var item = publication("antenna");
        assertThat(publishOne(item).accepted()).isTrue();
        var work = takeWork().getFirst();
        assertThat(work.senses())
                .extracting(Input::sha)
                .containsExactly(
                        "4dbf24556d14e4c621afd7bb45207203d63f1990d06c3b29c43affe5564480f1",
                        "f303e7afc6ef1419496287148f80fc86d479bc6508b1d39c16d063d1c6807cd7");
        assertThat(work.senses()).allMatch(Input::needed);
        publishBatch(item);
        assertThat(takeWork()).isEmpty();
        jdbc.update("update lexicon.classification_work set due=now()");
        assertThat(takeWork()).containsExactly(work);
        assertThat(complete(work, work.senses().subList(0, 1))).isFalse();
        assertThat(complete(work, work.senses())).isTrue();
        assertThat(complete(work, work.senses())).isFalse();
        publishBatch(item);
        assertThat(takeWork()).isEmpty();
        jdbc.update("delete from lexicon.sense_classification where sense_key=?", INSECT_SENSE);
        publishBatch(item);
        assertThat(takeWork().getFirst().senses()).extracting(Input::needed).containsExactly(false, true);
    }

    @Test
    void aRewriteInFlightDiscardsOnlyTheSupersededResults() {
        var item = publication("antenna");
        publishBatch(item, publication("program"));
        var first = takeWork().getFirst();
        assertThat(first.senses().size()).isGreaterThan(2);
        ((ObjectNode) item.path("entry").path("lexemes").get(0).path("senses").get(1))
                .put("example", "A beetle uses its antennae.");
        assertThat(publishOne(item).accepted()).isTrue();
        var fresh = takeWork().getFirst();
        assertThat(fresh.senses()).hasSize(2);
        assertThat(fresh.senses().getFirst().sha())
                .isNotEqualTo(first.senses().getFirst().sha());
        assertThat(complete(fresh, first.senses().subList(0, 2))).isFalse();
        assertThat(complete(fresh, fresh.senses())).isTrue();
        assertThat(complete(first, first.senses())).isTrue();
        assertThat(jdbc.queryForObject(
                        "select encode(input_sha,'hex') from lexicon.sense_classification where sense_key=?",
                        String.class,
                        RADIO_SENSE))
                .isEqualTo(fresh.senses().getFirst().sha());
        assertThat(jdbc.queryForObject("select count(*) from lexicon.sense_classification", Integer.class))
                .isEqualTo(first.senses().size());
        assertThat(takeWork()).isEmpty();
    }

    private List<Work> takeWork() {
        var body = objectMapper.writeValueAsBytes(Map.of("action", "take"));
        long ts = Instant.now().getEpochSecond();
        assertThatThrownBy(() -> classifications.take(ts, "invalid", body)).isInstanceOf(ResponseStatusException.class);
        return classifications.take(ts, sign(ts, body), body);
    }

    private boolean complete(Work work, List<Input> inputs) {
        var hash = "a".repeat(64);
        var axis = Map.of("version", 1, "sha", hash);
        var rows = inputs.stream()
                .map(s -> Map.of("key", s.key(), "sha", s.sha(), "topics", List.of(), "functions", List.of()))
                .toList();
        var body = objectMapper.writeValueAsBytes(
                Map.of("fingerprint", hash, "topic", axis, "function", axis, "rows", rows));
        long ts = Instant.now().getEpochSecond();
        return classifications.finish(work.id(), ts, sign(ts, body), body).get("accepted");
    }

    @Autowired
    ClassificationController classifications;

    @Test
    void decksFollowKeysAcrossPublicationAndCombineFacetsOnOneMeaning() {
        publishBatch(publication("antenna"));
        var hash = "a".repeat(64);
        var axis = Map.of("version", 1, "sha", hash);
        byte[] body = objectMapper.writeValueAsBytes(Map.of(
                "fingerprint",
                hash,
                "topic",
                axis,
                "function",
                axis,
                "rows",
                List.of(Map.of(
                        "key", RADIO_SENSE, "sha", hash, "topics", List.of("devices"), "functions", List.of()))));
        long ts = Instant.now().getEpochSecond();
        assertThatThrownBy(() -> classifications.publish(ts, "wrong", body))
                .isInstanceOf(ResponseStatusException.class);
        assertThat(classifications.publish(ts, sign(ts, body), body)).containsEntry("changed", 1);
        assertThat(classifications.publish(ts, sign(ts, body), body)).containsEntry("changed", 0);
        publishBatch(publication("antenna"));
        var rules =
                Map.of("topic", List.of("devices", "animals"), "pos", List.of("NOUN"), "level", List.of("A1", "B2"));
        var found = ask("deck", List.of("en", "uk", rules, 0, 10));
        assertThat(found.path("total").asInt()).isOne();
        assertThat(found.path("items").get(0).path("key").asString()).isEqualTo(RADIO_SENSE.toString());
        assertThat(found.path("items").get(0).path("example").asString()).contains("roof");
        assertThat(ask("deck", List.of("de", "uk", rules, 0, 10)).path("total").asInt())
                .isZero();
        assertThat(ask("deck", List.of("en", "uk", Map.of("level", List.of("C1"), "topic", List.of("devices")), 0, 10))
                        .path("total")
                        .asInt())
                .isZero();
        var filtered = ask("deckCount", List.of("en", rules));
        assertThat(filtered.path("words").asInt()).isOne();
        assertThat(filtered.path("meanings")).isEqualTo(found.path("total"));
        assertThat(ask("deckCount", List.of("de", rules)).path("words").asInt()).isZero();
        var all = ask("deckCount", List.of("en", Map.of("kind", List.of("word"))));
        assertThat(all.path("words").asInt()).isOne();
        assertThat(all.path("meanings").asInt()).isEqualTo(2);
        var second = ask("deck", List.of("en", "uk", Map.of("kind", List.of("word")), 1, 1));
        assertThat(second.path("total").asInt()).isEqualTo(2);
        assertThat(second.path("items").get(0).path("key").asString()).isEqualTo(INSECT_SENSE.toString());
    }

    private static final String SECRET = "test-publisher-secret";
    private static final String WRITER = "cc-claude-opus-5-5-v4";
    private static final UUID RADIO_SENSE = UUID.fromString("6f900ca0-89af-50ea-a5ad-043ca90b0b0a");
    private static final UUID INSECT_SENSE = UUID.fromString("5fab857a-efa5-50c7-9e0c-e07956b5dc27");
    private static final Instant BUILT_AT = Instant.parse("2026-10-12T10:00:00Z");

    @Autowired
    FormationReviewController formationReview;

    @Autowired
    LexiconPublicationController publishing;

    @Autowired
    LexiconOpenController reading;

    @Autowired
    PronunciationClipController voicing;

    @Autowired
    LexiconClipController listening;

    @Autowired
    ObjectMapper objectMapper;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    SenseVersions senseVersions;

    @Autowired
    DictionaryAskController asking;

    @Autowired
    SenseCandidateStore senseCandidates;

    @Autowired
    LexiconLookupService lookups;

    @BeforeEach
    void emptyLexicon() {
        jdbc.update("delete from lexicon.classification_work");
        jdbc.update("delete from lexicon.sense_classification");
        jdbc.update("delete from lexicon.formation");
        jdbc.update("delete from lexicon.lexeme");
        jdbc.update("delete from lexicon.rejected_headword");
        jdbc.update("delete from lexicon.entry_version");
        jdbc.update("delete from lexicon.entry_alias");
        jdbc.update("delete from lexicon.suggestion_word");
        jdbc.update("delete from lexicon.spelling");
    }

    @Test
    void recognizesACompleteVerbPhraseAfterAShortSubjectOrModifier() {
        publishBatch(publication("program"), publication("antenna"));
        jdbc.update("""
                update lexicon.sense set collocations = '["program an antenna", "programmed the radio", "program the radio"]'
                where sense_key = ?
                """, RADIO_SENSE);
        for (String text : List.of(
                "program an antenna.",
                "She programmed an antenna",
                "My sister programmed an antenna.",
                "They program an antenna",
                "She has already programmed an antenna!")) {
            assertThat(lookups.recognizes("en", text)).as(text).isTrue();
            var match = lookup("en", text);
            assertThat(match.text()).isEqualTo("program an antenna");
            assertThat(match.lexemes()).extracting(LexemeView::headword).containsExactly("antenna");
        }
        assertThat(lookup("en", "She programmed the radio").text()).isEqualTo("programmed the radio");
        assertThat(lookup("en", "They program sth to do sth").text()).isEqualTo("program sth to do sth");
        assertThat(suggestions("en", "My sister programmed an", "uk"))
                .containsExactly(new LexiconSuggestion("My sister programmed an antenna", null, null, null, null));
        assertThat(suggestions("en", "She programmed the", "uk")).hasSize(1);
        for (String text : List.of(
                "She programmed",
                "She programmed an antenna today",
                "She saw an antenna",
                "Stop. She programmed an antenna",
                "My sister says she programmed an antenna")) {
            assertThat(lookups.recognizes("en", text)).as(text).isFalse();
            assertThat(lookups.search("en", text)).as(text).isEmpty();
        }
    }

    @Test
    void matchesAnInflectedOpeningVerbFromListedFormsOrSpellingsOnlyWhenTheRestMatches() {
        publishBatch(publication("program"), publication("antenna"));
        jdbc.update("""
                update lexicon.sense set collocations = '["program an antenna", "program the radio", "programmed the radio", "antenna on TV"]'
                where sense_key = ?
                """, RADIO_SENSE);
        jdbc.update("""
                insert into lexicon.spelling (language, spelling, flags, lemmas, build) values
                ('en', 'programs', 'F', '["program"]', 'test'),
                ('en', 'antennas', 'F', '["antenna"]', 'test')
                """);
        for (String form : List.of("programmed", "programming", "programs")) {
            String phrase = form + " an antenna";
            var match = lookup("en", phrase);
            assertThat(match.text()).isEqualTo("program an antenna");
            assertThat(match.usageMatch()).isTrue();
            assertThat(match.lexemes()).extracting(LexemeView::headword).containsExactly("antenna");
            assertThat(lookups.recognizes("en", phrase)).isTrue();
            assertThat(lookups.publishedEntry("en", phrase)).isEmpty();
            assertThat(suggestions("en", form + " an", "uk"))
                    .containsExactly(new LexiconSuggestion(phrase, null, null, null, null));
        }
        assertThat(lookup("en", "PROGRAMMED sth to do sth").text()).isEqualTo("program sth to do sth");
        assertThat(lookup("en", "programmed the radio").text()).isEqualTo("programmed the radio");
        assertThat(suggestions("en", "programmed the", "uk")).hasSize(1);
        assertThat(suggestions("en", "programmed _n", "uk")).isEmpty();
        for (String miss : List.of("antennas on TV", "programmed an aerial", "to programmed an antenna")) {
            assertThat(lookups.search("en", miss)).as(miss).isEmpty();
            assertThat(lookups.recognizes("en", miss)).as(miss).isFalse();
        }
    }

    @Test
    void acceptsAnInfinitiveMarkerOnlyBeforeVerbsAndTheirExactUsages() {
        publishBatch(publication("program"), publication("antenna"));
        jdbc.update("""
                update lexicon.sense set collocations = '["program an antenna", "to program a radio", "a radio antenna"]'
                where sense_key = ?
                """, RADIO_SENSE);
        assertThat(lookup("en", "TO program").lexemes())
                .extracting(LexemeView::pos)
                .containsExactly("VERB");
        assertThat(lookups.recognizes("en", "to program an antenna")).isTrue();
        var phrase = lookup("en", "to program an antenna");
        assertThat(phrase.usageMatch()).isTrue();
        assertThat(phrase.text()).isEqualTo("program an antenna");
        assertThat(phrase.lexemes()).extracting(LexemeView::headword).containsExactly("antenna");
        assertThat(lookup("en", "to program sth to do sth").usageMatch()).isTrue();
        assertThat(lookup("en", "to program a radio").text()).isEqualTo("to program a radio");
        for (String invalid : List.of(
                "to antenna",
                "to a radio antenna",
                "to programming",
                "to to program",
                "zu program",
                "to program something else")) {
            assertThat(lookups.search("en", invalid)).as(invalid).isEmpty();
            assertThat(lookups.recognizes("en", invalid)).as(invalid).isFalse();
        }
        assertThat(suggestions("en", "to program an", "uk"))
                .containsExactly(new LexiconSuggestion("to program an antenna", null, null, null, null));
        assertThat(suggestions("en", "to prog", "uk"))
                .anyMatch(row -> row.headword().equals("to program") && "VERB".equals(row.pos()));
        assertThat(suggestions("en", "to ant", "uk")).isEmpty();
        assertThat(lookups.publishedEntry("en", "to program")).isEmpty();
    }

    @Test
    void searchesLiteralUsageAcrossSensesWithoutTurningItIntoAnEntry() {
        publishBatch(publication("program"), publication("antenna"));
        jdbc.update(
                "insert into lexicon.suggestion_word(language, normalized, headword, approved) values ('en','a program on tv','a program on TV',true)");
        assertThat(suggestions("en", "a program on", "uk"))
                .containsExactly(new LexiconSuggestion("a program on TV", null, null, null, null));
        assertThat(lookups.recognizes("en", "A PROGRAM ON TV")).isTrue();
        assertThat(lookups.recognizes("fr", "a program on TV")).isFalse();
        assertThat(lookups.publishedEntry("en", "a program on TV")).isEmpty();
        var usage = lookup("en", "A program on tv");
        assertThat(usage.usageMatch()).isTrue();
        assertThat(lookup("en", "program").usageMatch()).isFalse();
        assertThat(usage.text()).isEqualTo("A program on tv");
        assertThat(usage.lexemes()).singleElement().satisfies(word -> {
            assertThat(word.headword()).isEqualTo("program");
            assertThat(word.senses())
                    .singleElement()
                    .satisfies(sense -> assertThat(sense.collocations()).contains("a program on TV"));
        });
        assertThat(lookup("en", "program sth to do sth").lexemes())
                .singleElement()
                .satisfies(word -> {
                    assertThat(word.pos()).isEqualTo("VERB");
                    assertThat(word.senses()).hasSize(1);
                });
        assertThat(lookups.recognizes("en", "a program about kittens")).isFalse();

        jdbc.update("""
                update lexicon.sense set collocations = '["a program on TV","program sth to do sth","program","programming"]'
                where sense_key = ?
                """, RADIO_SENSE);
        assertThat(lookup("en", "program sth to do sth").lexemes())
                .extracting(LexemeView::headword)
                .containsExactly("program", "antenna");
        assertThat(lookup("en", "a program on TV").lexemes())
                .extracting(LexemeView::headword)
                .containsExactlyInAnyOrder("antenna", "program");
        assertThat(lookup("en", "program").lexemes())
                .extracting(LexemeView::headword)
                .containsOnly("program");
        assertThat(lookup("en", "programming").lexemes())
                .extracting(LexemeView::headword)
                .containsOnly("program");
        assertThat(suggestions("en", "program", null))
                .extracting(LexiconSuggestion::headword)
                .containsExactly("program", "program sth to do sth");
        jdbc.update("delete from lexicon.lexeme");
        assertThat(lookups.search("en", "a program on TV")).isEmpty();
        assertThat(lookups.recognizes("en", "program sth to do sth")).isFalse();
    }

    @Test
    void publishesTwoRealEntriesAndReadsThemBackByHeadwordLemmaAndForm() {
        List<EntryPublicationResult> results = publishBatch(publication("antenna"), publication("program"));
        assertThat(results).extracting(EntryPublicationResult::message).containsOnlyNulls();
        assertThat(results).extracting(EntryPublicationResult::accepted).containsOnly(true);
        assertThat(results).extracting(EntryPublicationResult::lexemes).containsExactly(1, 2);

        LexiconEntryResponse antenna = lookup("en", "antenna");
        assertThat(antenna.lexemes()).hasSize(1);
        LexemeView noun = antenna.lexemes().getFirst();
        assertThat(noun.matchedForm()).isNull();
        assertThat(noun.pos()).isEqualTo("NOUN");
        assertThat(noun.homographNo()).isEqualTo(1);
        assertThat(noun.kind()).isEqualTo("word");
        assertThat(noun.grammar()).containsEntry("countability", "Count");
        assertThat(noun.spellings()).isNull();
        assertThat(noun.forms()).extracting(FormView::form).containsExactly("antennae");
        assertThat(noun.forms().getFirst().features()).containsEntry("Number", "Plur");
        assertThat(noun.forms().getFirst().senseKeys()).containsExactly(INSECT_SENSE);
        assertThat(noun.pronunciations()).hasSize(4);
        assertThat(noun.pronunciations().stream()
                        .filter(pronunciation -> pronunciation.formId() == null)
                        .map(pronunciation -> pronunciation.variety() + " " + pronunciation.phonemic()))
                .containsExactlyInAnyOrder("en-US /æn.ˈtɛn.ə/", "en-GB /æn.ˈten.ə/");
        assertThat(noun.pronunciations().stream()
                        .filter(pronunciation -> pronunciation.formId() != null)
                        .map(PronunciationView::phonemic))
                .containsExactlyInAnyOrder("/æn.ˈtɛn.iː/", "/æn.ˈten.iː/");
        assertThat(noun.pronunciations())
                .allSatisfy(pronunciation -> assertThat(pronunciation.status()).isEqualTo("provisional"));
        assertThat(noun.senses()).extracting(SenseView::key).containsExactly(RADIO_SENSE, INSECT_SENSE);
        SenseView sense = noun.senses().getFirst();
        assertThat(sense.definition()).startsWith("a metal rod or wire");
        assertThat(sense.cefr()).isEqualTo("B2");
        assertThat(sense.cefrSource()).isEqualTo("writer");
        assertThat(sense.labels()).isNull();
        assertThat(sense.regions()).isNull();
        assertThat(sense.glosses()).isEmpty();
        assertThat(sense.cues()).isEmpty();
        assertThat(sense.examples()).singleElement().satisfies(example -> {
            assertThat(example.origin()).isEqualTo("generated");
            assertThat(example.text()).isEqualTo("We put a new antenna on the roof to improve reception.");
        });
        assertThat(noun.relations()).isEmpty();
        assertThat(noun.capabilities().forms()).isTrue();
        assertThat(noun.capabilities().senseCefr()).isTrue();
        assertThat(noun.capabilities().ipa()).isTrue();
        assertThat(noun.capabilities().ipaAudio()).isFalse();
        assertThat(noun.capabilities().parts()).isFalse();
        assertThat(noun.capabilities().relations()).isFalse();
        assertThat(noun.provenance().writer()).isEqualTo(WRITER);
        assertThat(noun.provenance().model()).isEqualTo("claude-opus-5-5");
        assertThat(noun.provenance().promptVersion()).isEqualTo("v4");
        assertThat(noun.provenance().schemaVersion()).isEqualTo("4");
        assertThat(noun.provenance().entryVersion()).isEqualTo(1);
        assertThat(noun.provenance().builtAt()).isEqualTo(BUILT_AT);

        LexiconEntryResponse program = lookup("en", "Program");
        assertThat(program.lexemes()).extracting(LexemeView::pos).containsExactly("NOUN", "VERB");
        LexemeView programNoun = program.lexemes().get(0);
        LexemeView verb = program.lexemes().get(1);
        assertThat(programNoun.spellings())
                .extracting(spelling -> spelling.get("text") + " " + spelling.get("varieties"))
                .containsExactly("program [en-US, en-AU]", "programme [en-GB, en-IN]");
        assertThat(programNoun.spellings()).noneMatch(spelling -> spelling.containsKey("frequency"));
        assertThat(verb.spellings())
                .extracting(spelling -> spelling.get("text") + " " + spelling.get("frequency"))
                .containsExactly("program mainly", "programme null");
        assertThat(programNoun.spellings()).noneMatch(spelling -> spelling.containsKey("reformed"));
        assertThat(verb.spellings())
                .extracting(spelling -> spelling.get("text") + " " + spelling.get("reformed"))
                .containsExactly("program null", "programme true");
        SenseView broadcast = programNoun.senses().getFirst();
        assertThat(broadcast.frames()).containsExactly("a program about sth");
        assertThat(broadcast.collocations()).containsExactly("a program on TV");
        assertThat(broadcast.patterns()).singleElement().satisfies(pattern -> {
            assertThat(pattern).containsEntry("frame", "a program about sth");
            assertThat(pattern.get("parts"))
                    .isEqualTo(List.of(
                            Map.of("word", "a"),
                            Map.of("head", "program"),
                            Map.of("word", "about"),
                            Map.of("slot", List.of("thing"))));
        });
        assertThat(programNoun.senses().get(2).labels()).containsEntry("domain", "computing");
        assertThat(verb.forms()).extracting(FormView::form).containsExactly("programmed", "programming");
        assertThat(verb.forms().getFirst().features()).containsEntry("Tense", "Past");
        assertThat(verb.forms().getFirst().senseKeys()).isNull();
        assertThat(verb.pronunciations()).hasSize(6);
        assertThat(verb.senses().getFirst().grammar()).containsEntry("valency", "Both");
        assertThat(verb.senses().get(2).labels()).containsEntry("figurative", true);
        assertThat(verb.relations()).singleElement().satisfies(relation -> {
            assertThat(relation.type()).isEqualTo("derived_from");
            assertThat(relation.lexemeId()).isEqualTo(programNoun.id());
            assertThat(relation.senses()).isNull();
        });

        LexiconEntryResponse programming = lookup("en", "programming");
        assertThat(programming.lexemes()).hasSize(1);
        assertThat(programming.lexemes().getFirst().pos()).isEqualTo("VERB");
        assertThat(programming.lexemes().getFirst().matchedForm().form()).isEqualTo("programming");
        assertThat(programming.lexemes().getFirst().matchedForm().features()).containsEntry("Tense", "Pres");

        LexiconEntryResponse antennae = lookup("en", "ANTENNAE");
        assertThat(antennae.lexemes().getFirst().matchedForm().form()).isEqualTo("antennae");

        assertThat(reading.entries("en", "nonesuch").getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(reading.entries("de", "antenna").getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
    }

    @Test
    void theSensesOfAWordOfABookAreFoundByAnotherSpellingOfItsEntry() {
        publishOne(publication("program"));

        List<SenseCandidate> byHeadword = senseCandidates.of("en", List.of("program"));
        List<SenseCandidate> byOtherSpelling = senseCandidates.of("en", List.of("programme"));

        assertThat(byHeadword).isNotEmpty();
        assertThat(byOtherSpelling).extracting(SenseCandidate::word).containsOnly("programme");
        assertThat(byOtherSpelling).extracting(SenseCandidate::headword).containsOnly("program");
        assertThat(byOtherSpelling)
                .extracting(SenseCandidate::sense)
                .containsExactlyInAnyOrderElementsOf(
                        byHeadword.stream().map(SenseCandidate::sense).toList());
        assertThat(byOtherSpelling).extracting(SenseCandidate::pos).contains("NOUN", "VERB");
    }

    @Test
    void aSpellingTheEntryAnswersForFindsItAndGoesWhenTheEntryNoLongerListsIt() {
        ObjectNode entry = entry("program");
        ((ArrayNode) entry.get("aliases")).add("programs");
        publishOne(publication(entry, meta("program")));

        // Another spelling of the lexemes, and a form that was asked for as a headword and is not listed as a form.
        assertThat(lookup("en", "Programme").lexemes())
                .extracting(lexeme -> lexeme.headword() + " " + lexeme.pos())
                .containsExactly("program NOUN", "program VERB");
        assertThat(lookup("en", "programs").lexemes())
                .allSatisfy(lexeme -> assertThat(lexeme.matchedForm()).isNull());
        // A word that is a listed form is answered by that form's lexeme alone, though the entry lists it too.
        assertThat(lookup("en", "programmed").lexemes()).singleElement().satisfies(lexeme -> {
            assertThat(lexeme.pos()).isEqualTo("VERB");
            assertThat(lexeme.matchedForm().form()).isEqualTo("programmed");
        });
        assertThat(jdbc.queryForList(
                        "select alias from lexicon.entry_alias where headword = 'program' order by alias",
                        String.class))
                .containsExactly("programme", "programmed", "programs");

        publishOne(publication("program"));

        assertThat(reading.entries("en", "programs").getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(lookup("en", "programme").lexemes()).hasSize(2);
    }

    @Test
    void aMeasuredFrequencyIsKeptOnEveryLexemeAndRanksTheSuggestions() {
        ObjectNode antenna = publication("antenna");
        antenna.put("zipf", 3.1);
        ObjectNode program = publication("program");
        program.put("zipf", 3.456);
        assertThat(publishBatch(antenna, program))
                .extracting(EntryPublicationResult::accepted)
                .containsOnly(true);

        assertThat(lookup("en", "antenna").lexemes())
                .extracting(LexemeView::zipf)
                .containsExactly(3.1);
        assertThat(lookup("en", "program").lexemes())
                .extracting(LexemeView::zipf)
                .containsOnly(3.46);

        // An entry carries no glosses, so a suggestion has none until the gloss pass has run.
        assertThat(suggestions("en", "Ant", "uk"))
                .containsExactly(new LexiconSuggestion("antenna", "NOUN", null, null, 3.1));
        assertThat(suggestions("en", "program", null))
                .extracting(LexiconSuggestion::headword)
                .containsExactly("program", "program sth to do sth");
        assertThat(suggestions("en", "programmi", "uk"))
                .extracting(LexiconSuggestion::headword)
                .containsExactly("program");
        assertThat(suggestions("en", "%", "uk")).isEmpty();
        assertThat(suggestions("en", "_ntenna", "uk")).isEmpty();
    }

    @Test
    void keepsWhereAFormAndASenseAreUsedWhatKindOfWordASenseIsAndHowAVarietyReadsIt() {
        ObjectNode antenna = publication("antenna");
        ObjectNode lexeme = (ObjectNode) antenna.path("entry").path("lexemes").get(0);
        ((ObjectNode) lexeme.path("forms").get(0)).putArray("varieties").add("en-GB");
        ((ObjectNode) lexeme.path("forms").get(0)).put("note", "in the insect sense");
        ((ObjectNode) lexeme.path("forms").get(0)).put("frequency", "mainly");
        ObjectNode sense = (ObjectNode) lexeme.path("senses").get(0);
        // A region need not be a variety the product transcribes: Irish English, or English across the Caribbean.
        // A bare variety means only there.
        ArrayNode regions = sense.putArray("regions");
        regions.add("en-IE");
        regions.addObject().put("variety", "en-029").put("extent", "mainly");
        ObjectNode labels = sense.putObject("labels");
        labels.put("formality", "informal").put("domain", "technology");
        labels.putArray("attitude").add("humorous");
        sense.put("standard_alternative", "aerial");
        sense.putArray("antonyms").addObject().put("lemma", "receiver").put("pos", "NOUN");
        ((ArrayNode) lexeme.path("pronunciations"))
                .addObject()
                .put("variety", "en-GB")
                .put("ipa", "/æn.ˈtɛn.ə/")
                .put("reading", "anténna")
                .put("notation", "stress")
                .put("context", "in careful speech")
                .put("before", "Vowel")
                .put("weak", true)
                .put("note", "older");
        lexeme.putArray("relations")
                .addObject()
                .put("type", "derived_from")
                .put("lemma", "antenn")
                .put("pos", "NOUN")
                .putArray("senses")
                .add(2);
        ObjectNode formOf = ((ArrayNode) lexeme.get("relations")).addObject();
        formOf.put("type", "form_of").put("lemma", "antenn").put("pos", "NOUN");
        formOf.putObject("features").put("Number", "Plur").put("Case", "Acc");

        assertThat(publishBatch(antenna))
                .extracting(EntryPublicationResult::message)
                .containsOnlyNulls();

        LexemeView noun = lookup("en", "antenna").lexemes().getFirst();
        assertThat(noun.relations().getFirst().features()).isNull();
        assertThat(noun.relations().getLast().type()).isEqualTo("form_of");
        assertThat(noun.relations().getLast().features())
                .containsExactlyInAnyOrderEntriesOf(Map.of("Number", "Plur", "Case", "Acc"));
        assertThat(noun.forms().getFirst().varieties()).containsExactly("en-GB");
        assertThat(noun.forms().getFirst().note()).isEqualTo("in the insect sense");
        assertThat(noun.forms().getFirst().frequency()).isEqualTo("mainly");
        SenseView read = noun.senses().getFirst();
        assertThat(read.regions())
                .containsExactly(new RegionScope("en-IE", "only"), new RegionScope("en-029", "mainly"));
        assertThat(read.labels())
                .containsEntry("formality", "informal")
                .containsEntry("domain", "technology")
                .containsEntry("attitude", List.of("humorous"));
        assertThat(read.standardAlternative()).isEqualTo("aerial");
        assertThat(read.antonyms()).containsExactly(Map.of("lemma", "receiver", "pos", "NOUN"));
        assertThat(noun.relations().getFirst().senses()).containsExactly(2);
        assertThat(noun.pronunciations())
                .filteredOn(p -> p.rank() == 2)
                .extracting(PronunciationView::context, PronunciationView::before, PronunciationView::weak)
                .containsExactly(tuple("in careful speech", "Vowel", true));
        assertThat(noun.pronunciations())
                .filteredOn(p -> p.rank() == 1)
                .extracting(PronunciationView::before, PronunciationView::weak)
                .containsOnly(tuple(null, null));
        assertThat(noun.pronunciations().stream()
                        .filter(pronunciation -> pronunciation.formId() == null)
                        .map(pronunciation -> pronunciation.variety() + " " + pronunciation.rank() + " "
                                + pronunciation.note() + " " + pronunciation.reading() + " "
                                + pronunciation.notation()))
                .containsExactlyInAnyOrder(
                        "en-US 1 null null null", "en-GB 1 null null null", "en-GB 2 older anténna stress");
    }

    @Test
    void aWordWithAReadingAndNoTranscriptionIsPublishedAndTheSheetShowsItsSenses() {
        ObjectNode entry = entry("antenna");
        entry.put("language", "ja");
        entry.put("headword", "箸");
        ObjectNode lexeme = (ObjectNode) entry.get("lexemes").get(0);
        lexeme.put("lemma", "箸");
        lexeme.remove("forms");
        lexeme.putArray("pronunciations")
                .addObject()
                .put("variety", "ja-JP")
                .put("reading", "はし")
                .put("notation", "kana")
                .put("accent", 1);

        assertThat(publishBatch(publication(entry, meta("antenna"))))
                .extracting(EntryPublicationResult::message)
                .containsOnlyNulls();

        LexemeView noun = lookup("ja", "箸").lexemes().getFirst();
        assertThat(noun.pronunciations()).singleElement().satisfies(pronunciation -> {
            assertThat(pronunciation.variety()).isEqualTo("ja-JP");
            assertThat(pronunciation.phonemic()).isNull();
            assertThat(pronunciation.reading()).isEqualTo("はし");
            assertThat(pronunciation.notation()).isEqualTo("kana");
            assertThat(pronunciation.accent()).isEqualTo(1);
        });
        assertThat(noun.capabilities().ipa()).isFalse();
    }

    @Test
    void theTranslationsOfASenseAreItsGlossesInTheOrderTheEntryGivesThemAndGoWhenTheEntryNoLongerHasThem() {
        ObjectNode entry = entry("antenna");
        ObjectNode radio =
                (ObjectNode) entry.get("lexemes").get(0).get("senses").get(0);
        ObjectNode translations = radio.putObject("translations");
        translations.putArray("uk").addObject().put("text", "антена");
        ArrayNode german = translations.putArray("de");
        german.addObject().put("text", "Antenne");
        german.addObject().put("text", "Fühler").put("when", "bei Insekten");

        assertThat(publishBatch(publication(entry, meta("antenna"))))
                .extracting(EntryPublicationResult::message)
                .containsOnlyNulls();

        List<SenseView> senses = lookup("en", "antenna").lexemes().getFirst().senses();
        assertThat(senses.getFirst().glosses().keySet()).containsExactlyInAnyOrder("de", "uk");
        assertThat(senses.getFirst().glosses().get("de"))
                .extracting(GlossView::text, GlossView::when)
                .containsExactly(tuple("Antenne", null), tuple("Fühler", "bei Insekten"));
        assertThat(senses.getFirst().glosses().get("uk"))
                .extracting(GlossView::text)
                .containsExactly("антена");
        assertThat(senses.get(1).glosses()).isEmpty();
        assertThat(senses.getFirst().noWord()).isEmpty();

        var key = senses.getFirst().key();
        var keys = List.of(key, key, senses.get(1).key());
        var lines = ask("senseTranslations", List.of("en", "de", keys));
        assertThat(lines.size()).isOne();
        assertThat(lines.path(key.toString()).toString()).isEqualTo("[\"Antenne\",\"Fühler\"]");
        assertThat(ask("senseTranslations", List.of("fr", "de", keys)).size()).isZero();
        assertThat(ask("senseTranslations", List.of("en", "pl", keys)).size()).isZero();

        // a sense reworded loses its translations in the entry's file, and the dictionary follows the entry
        radio.remove("translations");
        assertThat(publishBatch(publication(entry, meta("antenna"))))
                .extracting(EntryPublicationResult::message)
                .containsOnlyNulls();
        assertThat(lookup("en", "antenna")
                        .lexemes()
                        .getFirst()
                        .senses()
                        .getFirst()
                        .glosses())
                .isEmpty();
    }

    @Test
    void aLanguageWithNoWordForASenseSaysWhatItDoesInsteadApartFromItsGlosses() {
        ObjectNode entry = entry("antenna");
        ObjectNode radio =
                (ObjectNode) entry.get("lexemes").get(0).get("senses").get(0);
        ObjectNode translations = radio.putObject("translations");
        translations.putArray("uk").addObject().put("no_word", "не перекладається");
        ArrayNode german = translations.putArray("de");
        german.addObject().put("no_word", "Dativ, ohne Präposition");
        german.addObject().put("text", "zu").put("when", "Richtung");

        assertThat(publishBatch(publication(entry, meta("antenna"))))
                .extracting(EntryPublicationResult::message)
                .containsOnlyNulls();

        SenseView sense = lookup("en", "antenna").lexemes().getFirst().senses().getFirst();
        assertThat(sense.noWord()).isEqualTo(Map.of("uk", "не перекладається", "de", "Dativ, ohne Präposition"));
        assertThat(sense.glosses().keySet()).containsExactly("de");
        assertThat(sense.glosses().get("de"))
                .extracting(GlossView::text, GlossView::when)
                .containsExactly(tuple("zu", "Richtung"));

        // an item says a word or says there is none, never both
        ((ObjectNode) german.get(0)).put("text", "zu");
        assertThat(publishBatch(publication(entry, meta("antenna"))))
                .extracting(EntryPublicationResult::message)
                .doesNotContainNull();
    }

    @Test
    void aTranslationWithoutItsTextOrUnderALanguagesNameIsRefused() {
        for (String language : List.of("de", "German")) {
            ObjectNode entry = entry("antenna");
            ObjectNode item = ((ObjectNode)
                            entry.get("lexemes").get(0).get("senses").get(0))
                    .putObject("translations")
                    .putArray(language)
                    .addObject();
            item.put(language.equals("de") ? "when" : "text", "Antenne");
            assertThat(publishBatch(publication(entry, meta("antenna"))))
                    .extracting(EntryPublicationResult::message)
                    .doesNotContainNull();
        }
    }

    /** A translation is written as a headword or a frame is, so that a program can read it. */
    @Test
    void aTranslationThatHoldsABracketOrASemicolonIsRefusedAndAPatternWithAnOpenPlaceIsNot() {
        for (String text : List.of("(nie tłumaczy się)", "Antenne; Fühler", "Antenne [Radio]")) {
            ObjectNode entry = entry("antenna");
            ((ObjectNode) entry.get("lexemes").get(0).get("senses").get(0))
                    .putObject("translations")
                    .putArray("de")
                    .addObject()
                    .put("text", text);
            assertThat(publishBatch(publication(entry, meta("antenna"))))
                    .extracting(EntryPublicationResult::message)
                    .doesNotContainNull();
        }
        ObjectNode entry = entry("antenna");
        ((ObjectNode) entry.get("lexemes").get(0).get("senses").get(0))
                .putObject("translations")
                .putArray("de")
                .addObject()
                .put("text", "jmdn./etw. suchen");
        assertThat(publishBatch(publication(entry, meta("antenna"))))
                .extracting(EntryPublicationResult::message)
                .containsOnlyNulls();
    }

    /** {@code from} was the evidence pipeline's note on a sense; ingest drops it and the published schema has no such key. */
    @Test
    void aSenseThatStillCarriesTheEvidencePipelinesFromIsRefused() {
        ObjectNode antenna = publication("antenna");
        ObjectNode sense = (ObjectNode)
                antenna.path("entry").path("lexemes").get(0).path("senses").get(0);
        sense.putArray("from").add("1.1").add("1.2");

        assertThat(publishBatch(antenna))
                .extracting(EntryPublicationResult::accepted)
                .containsOnly(false);
    }

    @Test
    void aVarietyTheCatalogueLacksForTheLanguageRefusesThePublication() {
        ObjectNode program = publication("program");
        ObjectNode lexeme = (ObjectNode) program.path("entry").path("lexemes").get(0);
        ((ObjectNode) lexeme.path("pronunciations").get(0)).put("variety", "en-NZ");
        ((ArrayNode) lexeme.path("spellings").get(1).path("varieties")).add("en-ZA");
        ObjectNode sense = (ObjectNode) lexeme.path("senses").get(0);
        sense.putArray("regions")
                .add("pt-BR")
                .addObject()
                .put("variety", "en-999")
                .put("extent", "only");

        assertThat(publishBatch(program)).singleElement().satisfies(result -> {
            assertThat(result.accepted()).isFalse();
            assertThat(result.message())
                    .contains("/lexemes/0/pronunciations/0: en-NZ is not a variety of en")
                    .contains("/lexemes/0/spellings/1/varieties/2: en-ZA is not a variety of en")
                    .contains("/lexemes/0/senses/0/regions/0: pt-BR is not en with a country or a UN region")
                    .contains("/lexemes/0/senses/0/regions/1: en-999 is not en with a country or a UN region");
        });
        assertThat(jdbc.queryForObject("select count(*) from lexicon.lexeme", Integer.class))
                .isZero();
    }

    @Test
    void anEntryAsAWriterReturnedItWithoutTheIdsIngestGivesIsRefused() {
        ObjectNode antenna = publication("antenna");
        ObjectNode lexeme = (ObjectNode) antenna.path("entry").path("lexemes").get(0);
        lexeme.remove("id");
        ((ObjectNode) lexeme.path("senses").get(0)).remove("id");

        assertThat(publishBatch(antenna)).singleElement().satisfies(result -> {
            assertThat(result.accepted()).isFalse();
            assertThat(result.message()).contains("id");
        });
    }

    @Test
    void aFrequencyOffTheZipfScaleRefusesThePublication() {
        ObjectNode antenna = publication("antenna");
        antenna.put("zipf", 12.0);
        assertThat(publishBatch(antenna)).singleElement().satisfies(result -> {
            assertThat(result.accepted()).isFalse();
            assertThat(result.message()).contains("zipf");
        });
    }

    @Test
    void publishingTheSameEntryAgainChangesOnlyTheVersionAndKeepsPronunciationsWhereTheyStand() {
        publishOne(publication("program"));
        Map<String, Integer> before = counts();
        Set<UUID> pronunciations = pronunciationIds();
        List<UUID> senseKeys = senseKeys(lookup("en", "program"));
        jdbc.update("update lexicon.pronunciation set status = 'verified'");

        publishOne(publication("program"));

        Map<String, Integer> after = counts();
        assertThat(after)
                .containsAllEntriesOf(Map.of(
                        "lexeme", before.get("lexeme"),
                        "lexeme_form", before.get("lexeme_form"),
                        "pronunciation", before.get("pronunciation"),
                        "sense", before.get("sense"),
                        "sense_example", before.get("sense_example"),
                        "lexeme_relation", before.get("lexeme_relation"),
                        "entry_alias", before.get("entry_alias")));
        assertThat(after.get("lexicon_build")).isEqualTo(before.get("lexicon_build") + 2);
        assertThat(pronunciationIds()).isEqualTo(pronunciations);
        assertThat(jdbc.queryForObject(
                        "select count(*) from lexicon.pronunciation where status = 'verified'", Integer.class))
                .isEqualTo(before.get("pronunciation"));
        assertThat(jdbc.queryForObject(
                        "select count(*) from lexicon.pronunciation p join lexicon.lexeme_form f on f.id = p.lexeme_form_id",
                        Integer.class))
                .isEqualTo(4);
        LexiconEntryResponse program = lookup("en", "program");
        assertThat(senseKeys(program)).isEqualTo(senseKeys);
        assertThat(program.lexemes())
                .allSatisfy(
                        lexeme -> assertThat(lexeme.provenance().entryVersion()).isEqualTo(2));
        assertThat(program.lexemes().get(1).relations().getFirst().lexemeId())
                .isEqualTo(program.lexemes().get(0).id());
    }

    @Test
    void aSenseIsKeyedByTheIdItsEntryGivesItAndItsHistoryShowsTheVersionThatDroppedIt() {
        publishOne(publication("program"));
        LexiconEntryResponse first = lookup("en", "program");
        UUID kept = first.lexemes().get(1).senses().get(0).key();
        UUID dropped = first.lexemes().get(1).senses().get(2).key();
        UUID ofNoun = first.lexemes().get(0).senses().get(0).key();
        assertThat(kept).isEqualTo(UUID.fromString("8d29cb55-410f-56dc-b5a1-60811045a1f4"));

        // As ingest writes a rewrite: the sense whose definition changed a little keeps its id, the one that is
        // gone is listed as retired, and the lexeme that is gone takes its senses with it.
        ObjectNode entry = entry("program");
        ObjectNode verb = (ObjectNode) entry.get("lexemes").get(1);
        ((ObjectNode) verb.get("senses").get(0)).put("definition", "to write the instructions a computer follows");
        ((ArrayNode) verb.get("senses")).remove(2);
        verb.putArray("retired").addObject().put("id", dropped.toString()).put("definition", "to make a person");
        ((ArrayNode) entry.get("lexemes")).remove(0);
        verb.putArray("relations");
        publishOne(publication(entry, meta("program")));

        LexemeView rewritten = lookup("en", "program").lexemes().getFirst();
        assertThat(rewritten.senses())
                .extracting(SenseView::key)
                .startsWith(kept)
                .doesNotContain(dropped);
        assertThat(jdbc.queryForList(
                        "select version from lexicon.entry_version where language = 'en' and headword = 'program'"
                                + " order by version",
                        Integer.class))
                .containsExactly(1, 2);

        List<SenseVersion> keptHistory = senseVersions.of(kept);
        assertThat(keptHistory).extracting(SenseVersion::version).containsExactly(1, 2);
        assertThat(keptHistory.get(1).sense())
                .containsEntry("pos", "VERB")
                .containsEntry("definition", "to write the instructions a computer follows");
        assertThat(keptHistory.get(1).retiredTowards()).isNull();
        for (UUID gone : List.of(dropped, ofNoun)) {
            List<SenseVersion> history = senseVersions.of(gone);
            assertThat(history).extracting(SenseVersion::version).containsExactly(1, 2);
            assertThat(history.get(0).sense()).containsKey("definition");
            assertThat(history.get(0).retiredTowards()).isNull();
            assertThat(history.get(1).sense()).isNull();
            assertThat(history.get(1).retiredTowards()).isEmpty();
        }
    }

    @Test
    void aWordSaidAlikeIsAHomophoneUnlessItIsTheSameWordSpelledAnotherWay() {
        publishOne(publication("antenna"));
        publishOne(publication(saidLikeAntenna("antenner"), meta("antenna")));
        publishOne(publication(saidLikeAntenna("antena"), meta("antenna")));
        // Glosses shared in two reader languages make it a spelling of antenna, not another word.
        for (String word : List.of("antenna", "antena")) {
            UUID sense = jdbc.queryForObject(
                    "select s.id from lexicon.sense s join lexicon.lexeme l on l.id = s.lexeme_id"
                            + " where l.lemma = ? and s.position = 1",
                    UUID.class,
                    word);
            for (String[] gloss : new String[][] {{"uk", "антена"}, {"de", "Antenne"}}) {
                jdbc.update(
                        "insert into lexicon.sense_gloss (id, sense_id, fluent_language, gloss, rank)"
                                + " values (gen_random_uuid(), ?, ?, ?, 1)",
                        sense,
                        gloss[0],
                        gloss[1]);
            }
        }

        LexiconEntryResponse antenna = lookup("en", "antenna");
        assertThat(antenna.lexemes().getFirst().homophones()).singleElement().satisfies(homophone -> {
            assertThat(homophone.lemma()).isEqualTo("antenner");
            assertThat(homophone.varieties()).containsExactly("en-GB", "en-US");
        });
        assertThat(lookup("en", "antennae").lexemes().getFirst().homophones())
                .as("reached through a form, so not said like the lemma")
                .isEmpty();
    }

    /** The antenna entry under another spelling, as an entry of its own: its own ids, and no forms of antenna. */
    private ObjectNode saidLikeAntenna(String spelling) {
        ObjectNode entry = entry("antenna");
        entry.put("headword", spelling);
        ObjectNode lexeme = (ObjectNode) entry.get("lexemes").get(0);
        lexeme.put("lemma", spelling);
        lexeme.put(
                "id",
                UUID.nameUUIDFromBytes(spelling.getBytes(StandardCharsets.UTF_8))
                        .toString());
        lexeme.remove("forms");
        int number = 0;
        for (JsonNode sense : lexeme.get("senses")) {
            ((ObjectNode) sense)
                    .put(
                            "id",
                            UUID.nameUUIDFromBytes((spelling + number++).getBytes(StandardCharsets.UTF_8))
                                    .toString());
        }
        return entry;
    }

    @Test
    void aFamilyLinkFollowsItsSelectedHomographEvenWhenPublishedFirst() {
        ObjectNode source = entry("program");
        ObjectNode relation =
                (ObjectNode) source.get("lexemes").get(1).get("relations").get(0);
        ObjectNode target = entry("antenna");
        ObjectNode other =
                (ObjectNode) saidLikeAntenna("another").get("lexemes").get(0);
        other.put("lemma", "antenna").put("homograph", 2);
        ((ArrayNode) target.get("lexemes")).add(other);
        relation.put("lemma", "antenna")
                .putObject("target")
                .put("id", other.get("id").asString())
                .put("homograph", 2);

        publishOne(publication(source, meta("program")));
        assertThat(lookup("en", "program")
                        .lexemes()
                        .get(1)
                        .relations()
                        .getFirst()
                        .lexemeId())
                .isNull();
        publishOne(publication(target, meta("antenna")));
        UUID chosen = lookup("en", "antenna").lexemes().stream()
                .filter(l -> l.homographNo() == 2)
                .findFirst()
                .orElseThrow()
                .id();
        assertThat(lookup("en", "program")
                        .lexemes()
                        .get(1)
                        .relations()
                        .getFirst()
                        .lexemeId())
                .isEqualTo(chosen);
        relation.remove("target");
        publishOne(publication(source, meta("program")));
        assertThat(lookup("en", "program")
                        .lexemes()
                        .get(1)
                        .relations()
                        .getFirst()
                        .lexemeId())
                .isNull();
    }

    @Test
    void aLexemeTheEntryNoLongerListsIsDeletedAndAChangedTranscriptionIsProvisionalAgain() {
        publishOne(publication("program"));
        jdbc.update("update lexicon.pronunciation set status = 'verified'");
        ObjectNode entry = entry("program");
        ((ArrayNode) entry.get("lexemes")).remove(0);
        ObjectNode verb = (ObjectNode) entry.get("lexemes").get(0);
        ((ObjectNode) verb.get("pronunciations").get(0)).put("ipa", "/ˈpɹoʊ.ɡɹəm/");
        // The transcription of "programming" is dropped, so its rows must go while the lexeme's own stay.
        ((ObjectNode) verb.get("forms").get(1)).remove("ipa");

        publishOne(publication(entry, meta("program")));

        LexiconEntryResponse program = lookup("en", "program");
        assertThat(program.lexemes()).extracting(LexemeView::pos).containsExactly("VERB");
        assertThat(program.lexemes().getFirst().relations().getFirst().lexemeId())
                .isNull();
        assertThat(program.lexemes().getFirst().pronunciations().stream()
                        .filter(pronunciation -> pronunciation.formId() == null)
                        .map(pronunciation -> pronunciation.variety() + " " + pronunciation.status()))
                .containsExactlyInAnyOrder("en-US provisional", "en-GB verified");
        assertThat(program.lexemes().getFirst().pronunciations()).hasSize(4);
        assertThat(counts().get("lexeme")).isEqualTo(1);
        assertThat(counts().get("pronunciation")).isEqualTo(4);
    }

    @Autowired
    com.almonium.lexicon.repository.LexemeRepository lexemes;

    @Test
    void linkOnlyPublishedHeadwordsInTheRequestedLanguage() {
        publishBatch(publication("antenna"), publication("program"));
        var candidates = List.of("antenna", "antennae", "program", "unknown");
        assertThat(lexemes.publishedHeadwords("en", candidates)).containsExactlyInAnyOrder("antenna", "program");
        assertThat(lexemes.publishedHeadwords("pl", candidates)).isEmpty();
    }

    @Test
    void publicPagesFollowPublicationRevisionAndWithdrawalWithoutResolvingAliases() {
        assertThat(ask("sitemapRevisions", List.of()).size()).isZero();
        publishBatch(publication("antenna"), publication("program"));
        var before = ask("sitemapRevisions", List.of());
        assertThat(before.get(0).get("language").asString()).isEqualTo("en");
        var first = ask("sitemapWords", List.of("en", "", 1));
        assertThat(first.size()).isOne();
        assertThat(first.get(0).get("headword").asString()).isEqualTo("antenna");
        var second = ask("sitemapWords", List.of("en", "antenna", 5));
        assertThat(second.size()).isOne();
        assertThat(second.get(0).get("headword").asString()).isEqualTo("program");
        assertThat(ask("publishedEntry", List.of("en", "program"))
                        .get("lexemes")
                        .size())
                .isEqualTo(2);
        assertThat(ask("publishedEntry", List.of("en", "antennae")).isNull()).isTrue();
        assertThat(ask("publishedEntry", List.of("en", "Antenna")).isNull()).isTrue();

        publishOne(publication("antenna"));
        var edited = ask("sitemapRevisions", List.of());
        assertThat(edited).isNotEqualTo(before);
        assertThat(ask("sitemapWords", List.of("en", "", 1)).get(0).get("modified"))
                .isNotEqualTo(first.get(0).get("modified"));
        ObjectNode withdrawn = entry("antenna");
        withdrawn.putArray("lexemes");
        withdrawn.put("reject", "withdrawn");
        assertThat(publishOne(publication(withdrawn, meta("antenna"))).accepted())
                .isTrue();
        assertThat(ask("publishedEntry", List.of("en", "antenna")).isNull()).isTrue();
        assertThat(ask("sitemapRevisions", List.of())).isNotEqualTo(edited);
        assertThat(ask("sitemapWords", List.of("en", "", 5))).isEqualTo(second);
    }

    @Test
    void aRejectedHeadwordIsRecordedUntilAnEntryWithLexemesArrives() {
        publishOne(publication("antenna"));
        ObjectNode rejection = objectMapper.createObjectNode();
        rejection.put("schema", "4");
        rejection.put("language", "en");
        rejection.put("headword", "antennae");
        rejection.putArray("lexemes");
        rejection.put("reject", "inflected form of antenna");
        rejection.set("source", entry("antenna").get("source"));

        EntryPublicationResult result = publishOne(publication(rejection, meta("antenna")));

        assertThat(result.accepted()).isTrue();
        assertThat(result.lexemes()).isZero();
        assertThat(jdbc.queryForObject(
                        "select reason from lexicon.rejected_headword where language = 'en' and headword = 'antennae'",
                        String.class))
                .isEqualTo("inflected form of antenna");
        assertThat(lookup("en", "antennae").lexemes().getFirst().lemma()).isEqualTo("antenna");

        ObjectNode entry = entry("antenna");
        entry.put("headword", "antennae");
        // The replacement has its own lexeme. It cannot take antenna's noun.
        ObjectNode noun = (ObjectNode) entry.path("lexemes").get(0);
        noun.put("lemma", "antennae").put("id", UUID.randomUUID().toString());
        noun.get("senses")
                .forEach(sense ->
                        ((ObjectNode) sense).put("id", UUID.randomUUID().toString()));
        assertThat(publishOne(publication(entry, meta("antenna"))).accepted()).isTrue();
        assertThat(jdbc.queryForObject("select count(*) from lexicon.rejected_headword", Integer.class))
                .isZero();
        assertThat(lookup("en", "antennae").lexemes().getFirst().headword()).isEqualTo("antennae");
        assertThat(lookup("en", "antenna").lexemes().getFirst().headword()).isEqualTo("antenna");
    }

    @Test
    void aCompetingHeadwordCannotTakeALexemeOrPartlyReplaceItsOwnEntry() {
        publishBatch(publication("antenna"), publication("program"));
        var before = lookup("en", "program");
        var owner = lookup("en", "antenna");
        ObjectNode conflict = entry("program");
        ((ArrayNode) conflict.path("lexemes"))
                .add(entry("antenna").path("lexemes").get(0));
        ObjectNode variant = entry("antenna");
        variant.put("headword", "Antenna");
        var results = publishBatch(publication(conflict, meta("program")), publication(variant, meta("antenna")));
        assertThat(results).hasSize(2).allSatisfy(result -> {
            assertThat(result.accepted()).isFalse();
            assertThat(result.message()).contains("already owned by antenna", "NOUN #1");
        });
        assertThat(lookup("en", "program")).isEqualTo(before);
        assertThat(lookup("en", "antenna")).isEqualTo(owner);
        assertThat(lookup("en", "programme").lexemes()).hasSize(2);
        assertThat(lookups.publishedEntry("en", "Antenna")).isEmpty();
    }

    @Test
    void anAbbreviationIsFoundWithoutItsPointsAndSpacesAndAnOrdinaryWordIsNot() {
        ObjectNode entry = entry("antenna");
        entry.put("headword", "e. g.");
        ObjectNode lexeme = (ObjectNode) entry.get("lexemes").get(0);
        lexeme.put("lemma", "e. g.").put("kind", "abbreviation");
        ((ObjectNode) lexeme.get("grammar")).put("read", "Letters");
        ((ObjectNode) lexeme.get("forms").get(0)).put("form", "ee. gg.");
        assertThat(publishOne(publication(entry, meta("antenna"))).message()).isNull();

        assertThat(lookup("en", "e. g.").lexemes().getFirst().kind()).isEqualTo("abbreviation");
        for (String written : List.of("e.g.", "e.g", "eg", "E.G", "e. g")) {
            assertThat(lookup("en", written).lexemes())
                    .as(written)
                    .singleElement()
                    .satisfies(found -> assertThat(found.lemma()).isEqualTo("e. g."));
        }

        assertThat(lookup("en", "ee. gg.").lexemes().getFirst().lemma()).isEqualTo("e. g.");
        for (String written : List.of("ee.gg", "eegg", "ee. gg")) {
            assertThat(lookup("en", written).lexemes())
                    .as(written)
                    .singleElement()
                    .satisfies(found -> assertThat(found.lemma()).isEqualTo("e. g."));
        }

        publishOne(publication("program"));
        assertThat(reading.entries("en", "pro.gram").getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(reading.entries("en", "pro gram").getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
    }

    @Test
    void anExactNameSpellingComesBeforeANounOrAFormWithoutBringingItsWholeEntry() {
        ObjectNode ordinary = entry("antenna");
        ordinary.put("headword", "Erika");
        ObjectNode noun = (ObjectNode) ordinary.path("lexemes").get(0);
        noun.put("lemma", "Erika");
        ((ObjectNode) noun.path("forms").get(0)).put("form", "morais");
        assertThat(publishOne(publication(ordinary, meta("antenna"))).accepted())
                .isTrue();

        ObjectNode names = entry("program");
        names.put("headword", "Erica");
        ObjectNode first = (ObjectNode) names.path("lexemes").get(0);
        first.put("lemma", "Erica").put("pos", "PROPN");
        first.putArray("spellings").addObject().put("text", "Erica");
        ((ArrayNode) first.get("spellings")).addObject().put("text", "Erika");
        ObjectNode other = (ObjectNode) names.path("lexemes").get(1);
        other.put("lemma", "Moraes").put("pos", "PROPN");
        other.putArray("spellings").addObject().put("text", "Moraes");
        ((ArrayNode) other.get("spellings")).addObject().put("text", "Morais");
        assertThat(publishOne(publication(names, meta("program"))).message()).isNull();

        assertThat(lookup("en", "Erika").lexemes())
                .extracting(LexemeView::lemma)
                .containsExactly("Erica", "Erika");
        assertThat(lookup("en", "erika").lexemes())
                .extracting(LexemeView::lemma)
                .containsExactly("Erika");
        var form = lookup("en", "Morais").lexemes();
        assertThat(form).extracting(LexemeView::lemma).containsExactly("Moraes", "Erika");
        assertThat(form.getLast().matchedForm().form()).isEqualTo("morais");

        noun.put("pos", "PROPN");
        assertThat(publishOne(publication(ordinary, meta("antenna"))).accepted())
                .isTrue();
        assertThat(lookup("en", "Erika").lexemes())
                .extracting(LexemeView::lemma)
                .containsExactly("Erika", "Erica");
    }

    @Test
    void capitalizedAliasesRankTheMatchingNameBeforeTheRestOfTheEntry() {
        ObjectNode entry = entry("program");
        entry.put("headword", "Per");
        ObjectNode noun = (ObjectNode) entry.path("lexemes").get(0);
        noun.put("lemma", "per");
        noun.remove("spellings");
        ObjectNode name = (ObjectNode) entry.path("lexemes").get(1);
        name.put("lemma", "Per").put("pos", "PROPN");
        name.putArray("spellings").addObject().put("text", "Per");
        ((ArrayNode) name.get("spellings")).addObject().put("text", "Pär");
        entry.putArray("aliases").add("Pehr").add("ordinary");
        assertThat(publishOne(publication(entry, meta("program"))).message()).isNull();

        for (String written : List.of("Pa\u0308r", "Pehr")) {
            assertThat(lookup("en", written).lexemes())
                    .as(written)
                    .extracting(LexemeView::lemma)
                    .containsExactly("Per", "per");
        }
        for (String written : List.of("pär", "Ordinary")) {
            assertThat(lookup("en", written).lexemes())
                    .as(written)
                    .extracting(LexemeView::lemma)
                    .containsExactly("per", "Per");
        }
    }

    @Test
    void anExactNameVariantWinsEvenWhenTheEntryUsesItAsItsHeadword() {
        publishHomonyms("Oxford", "Oksford", "oksford", "Oxford");
        assertThat(lookup("en", "Oxford").lexemes())
                .extracting(LexemeView::lemma)
                .containsExactly("Oksford", "oksford");
        assertThat(lookup("en", "oxford").lexemes())
                .extracting(LexemeView::lemma)
                .containsExactly("oksford", "Oksford");
    }

    @Test
    void aNameSpellingMayBeginWithALowercaseWord() {
        publishHomonyms("Mont-Blanc", "Mont-Blanc", "mont-blanc", "mont Blanc");
        assertThat(lookup("en", "mont Blanc").lexemes())
                .extracting(LexemeView::lemma)
                .containsExactly("Mont-Blanc", "mont-blanc");
        assertThat(lookup("en", "mont blanc").lexemes())
                .extracting(LexemeView::lemma)
                .containsExactly("mont-blanc", "Mont-Blanc");
    }

    @Test
    void aDottedCapitalIMatchesTheExactLemmaEvenWhenLowercasingDiffersInPostgres() {
        publishHomonyms("İskender", "İskender", "iskender", "Iskender");
        assertThat(lookup("en", "İskender").lexemes())
                .extracting(LexemeView::lemma)
                .containsExactly("İskender", "iskender");
        assertThat(lookup("en", "iskender").lexemes().getFirst().lemma()).isEqualTo("iskender");
    }

    private void publishHomonyms(String headword, String lemma, String ordinary, String spelling) {
        ObjectNode entry = entry("program");
        entry.put("headword", headword);
        ObjectNode noun = (ObjectNode) entry.path("lexemes").get(0);
        noun.put("lemma", ordinary);
        noun.remove("spellings");
        ObjectNode name = (ObjectNode) entry.path("lexemes").get(1);
        name.put("lemma", lemma).put("pos", "PROPN");
        ArrayNode variants = name.putArray("spellings");
        variants.addObject().put("text", lemma);
        variants.addObject().put("text", spelling);
        assertThat(publishOne(publication(entry, meta("program"))).message()).isNull();
    }

    @Test
    void ofTwoLexemesThatDifferByTheirCapitalsTheOneWrittenAsTheReaderWroteItIsFirst() {
        publishOne(publication("antenna"));
        ObjectNode entry = entry("antenna");
        entry.put("headword", "ANTENNA");
        ObjectNode lexeme = (ObjectNode) entry.get("lexemes").get(0);
        lexeme.put("lemma", "ANTENNA")
                .put("kind", "abbreviation")
                .put("id", UUID.randomUUID().toString());
        lexeme.get("senses")
                .forEach(sense ->
                        ((ObjectNode) sense).put("id", UUID.randomUUID().toString()));
        ((ObjectNode) lexeme.get("grammar")).put("read", "Letters");
        assertThat(publishOne(publication(entry, meta("antenna"))).message()).isNull();

        assertThat(lookup("en", "ANTENNA").lexemes())
                .extracting(LexemeView::lemma)
                .containsExactly("ANTENNA", "antenna");
        for (String written : List.of("antenna", "Antenna")) {
            assertThat(lookup("en", written).lexemes())
                    .as(written)
                    .extracting(LexemeView::lemma)
                    .containsExactly("antenna", "ANTENNA");
        }
    }

    @Test
    void thePartsOfSpeechOfAWordStandInTheOrderItsWriterListedThem() throws IOException {
        // the verb before the noun: not the alphabetical order of their codes
        ObjectNode entry = entry("program");
        ArrayNode lexemes = (ArrayNode) entry.get("lexemes");
        lexemes.add(lexemes.remove(0));
        assertThat(publishOne(publication(entry, meta("program"))).message()).isNull();

        assertThat(lookup("en", "program").lexemes())
                .extracting(LexemeView::pos)
                .containsExactly("VERB", "NOUN");
        assertThat(lookups.publishedEntry("en", "program").orElseThrow().lexemes())
                .extracting(LexemeView::pos)
                .containsExactly("VERB", "NOUN");

        // an entry published before the place was kept gets it from the document last published
        jdbc.update("update lexicon.lexeme set position = 1");
        jdbc.execute(new ClassPathResource("db/changelog/changes/20261226-lexeme-position-fill.sql")
                .getContentAsString(StandardCharsets.UTF_8));
        assertThat(lookup("en", "program").lexemes())
                .extracting(LexemeView::pos)
                .containsExactly("VERB", "NOUN");

        // and the entry as it is written again moves them
        assertThat(publishOne(publication("program")).message()).isNull();
        assertThat(lookup("en", "program").lexemes())
                .extracting(LexemeView::pos)
                .containsExactly("NOUN", "VERB");
    }

    @Test
    void aWordWithAPointThatIsAlsoAnAbbreviationShowsTheWordAndThenTheAbbreviation() {
        publishOne(publication("antenna"));
        publishOne(publication("program"));
        publishOne(publication(abbreviation("antenna."), meta("antenna")));
        publishOne(publication(abbreviation("Program."), meta("antenna")));

        // the point may end the sentence or belong to the abbreviation: the word first, the abbreviation after it
        for (String written : List.of("antenna.", "Antenna.")) {
            assertThat(lookup("en", written).lexemes())
                    .as(written)
                    .extracting(LexemeView::lemma)
                    .containsExactly("antenna", "antenna.");
            assertThat(lookups.recognizes("en", written)).as(written).isTrue();
        }
        assertThat(lookup("en", "Program.").lexemes())
                .extracting(LexemeView::lemma)
                .containsExactly("program", "program", "Program.");
        assertThat(lookups.recognizes("en", "Program.")).isTrue();

        // an abbreviation written with a capital is not meant by small letters before a full stop
        assertThat(lookups.recognizes("en", "program.")).isFalse();
        // and the word without the point is the word alone
        assertThat(lookup("en", "antenna").lexemes())
                .extracting(LexemeView::lemma)
                .containsExactly("antenna");
        // a point after a word that is no abbreviation is nothing to open
        assertThat(lookups.recognizes("en", "antennae.")).isFalse();
    }

    @Test
    void anAbbreviationWithASlashIsFoundByItsLetters() {
        publishOne(publication(abbreviation("t/m"), meta("antenna")));
        publishOne(publication("program"));
        publishOne(publication(abbreviation("pro/gram"), meta("antenna")));

        for (String written : List.of("t/m", "tm", "TM", "t.m.")) {
            assertThat(lookup("en", written).lexemes())
                    .as(written)
                    .extracting(LexemeView::lemma)
                    .containsExactly("t/m");
        }
        // a word with an entry of its own is that word, and the abbreviation only as it is written
        assertThat(lookup("en", "program").lexemes())
                .extracting(LexemeView::lemma)
                .containsExactly("program", "program");
        assertThat(lookup("en", "pro/gram").lexemes())
                .extracting(LexemeView::lemma)
                .containsExactly("pro/gram");
    }

    /** The antenna fixture as an abbreviation of its own, written as given. */
    private ObjectNode abbreviation(String written) {
        ObjectNode entry = entry("antenna");
        entry.put("headword", written);
        ObjectNode lexeme = (ObjectNode) entry.get("lexemes").get(0);
        lexeme.put("lemma", written)
                .put("kind", "abbreviation")
                .put("id", UUID.randomUUID().toString());
        lexeme.get("senses")
                .forEach(sense ->
                        ((ObjectNode) sense).put("id", UUID.randomUUID().toString()));
        ((ObjectNode) lexeme.get("grammar")).put("read", "Full");
        return entry;
    }

    @Test
    void aVarietyThatSaysAWordTwoWaysKeepsBothRankedAndInPlace() {
        ObjectNode entry = entry("antenna");
        ArrayNode spoken = (ArrayNode) entry.get("lexemes").get(0).get("pronunciations");
        spoken.insert(1, objectMapper.createObjectNode().put("variety", "en-US").put("ipa", "/æn.ˈtæn.ə/"));
        publishOne(publication(entry, meta("antenna")));
        Set<UUID> pronunciations = pronunciationIds();

        publishOne(publication(entry, meta("antenna")));

        LexemeView antenna = lookup("en", "antenna").lexemes().getFirst();
        assertThat(antenna.pronunciations().stream()
                        .filter(pronunciation -> pronunciation.formId() == null)
                        .map(pronunciation ->
                                pronunciation.variety() + "#" + pronunciation.rank() + " " + pronunciation.phonemic()))
                .containsExactly("en-GB#1 /æn.ˈten.ə/", "en-US#1 /æn.ˈtɛn.ə/", "en-US#2 /æn.ˈtæn.ə/");
        assertThat(pronunciationIds()).isEqualTo(pronunciations);
    }

    @Test
    void aClipIsStoredOnceServedForeverAndShowsUpOnItsPronunciation() {
        publishOne(publication("antenna"));
        List<UnvoicedPronunciation> unvoiced = withoutClips("en");
        assertThat(unvoiced).hasSize(4);
        assertThat(unvoiced).allSatisfy(pronunciation -> {
            assertThat(pronunciation.headword()).isEqualTo("antenna");
            assertThat(pronunciation.lemma()).isEqualTo("antenna");
            assertThat(pronunciation.pos()).isEqualTo("NOUN");
        });
        assertThat(unvoiced.stream().filter(pronunciation -> pronunciation.formId() != null))
                .extracting(UnvoicedPronunciation::form)
                .containsOnly("antennae");
        UnvoicedPronunciation british = unvoiced.stream()
                .filter(pronunciation -> pronunciation.formId() == null
                        && pronunciation.variety().equals("en-GB"))
                .findFirst()
                .orElseThrow();
        assertThat(british.phonemic()).isEqualTo("/æn.ˈten.ə/");
        assertThat(british.engineInput()).isNull();
        byte[] mp3 = {(byte) 0xFF, (byte) 0xFB, (byte) 0x90, 0x64, 1, 2, 3};

        // An unverified take first: it is kept, with what was heard, but gives the lexeme no audio capability.
        ClipSubmissionResult doubtful = putClip(british.id(), clip(mp3, "Puck", "unverified", "broke"));
        assertThat(doubtful.stored()).isTrue();
        assertThat(lookup("en", "antenna").lexemes().getFirst().capabilities().ipaAudio())
                .isFalse();

        ClipSubmissionResult first = putClip(british.id(), clip(mp3, "Charon", "verified", null));
        assertThat(first.stored()).isTrue();
        assertThat(first.objectKey()).startsWith("audio/en-GB/Charon/").endsWith(".mp3");
        assertThat(first.clipId()).isNotEqualTo(doubtful.clipId());

        LexemeView antenna = lookup("en", "antenna").lexemes().getFirst();
        PronunciationView spoken = antenna.pronunciations().stream()
                .filter(pronunciation -> pronunciation.id().equals(british.id()))
                .findFirst()
                .orElseThrow();
        assertThat(spoken.clips()).extracting(ClipView::status).containsExactly("verified", "unverified");
        ClipView clip = spoken.clips().getFirst();
        assertThat(clip.id()).isEqualTo(first.clipId());
        assertThat(clip.engine()).isEqualTo("google");
        assertThat(clip.voice()).isEqualTo("Charon");
        assertThat(clip.pace()).isEqualByComparingTo("1.00");
        assertThat(clip.format()).isEqualTo("mp3_44100_128");
        assertThat(clip.durationMs()).isEqualTo(640);
        assertThat(clip.url()).isEqualTo("/public/lexicon/clips/" + first.clipId());
        assertThat(antenna.capabilities().ipaAudio()).isTrue();
        assertThat(antenna.pronunciations().stream()
                        .filter(pronunciation -> !pronunciation.id().equals(british.id())))
                .allSatisfy(pronunciation -> assertThat(pronunciation.clips()).isEmpty());
        assertThat(jdbc.queryForObject(
                        "select engine_input from lexicon.pronunciation where id = ?", String.class, british.id()))
                .isEqualTo("bloke");
        assertThat(jdbc.queryForObject(
                        "select transcript from lexicon.audio_clip where id = ?", String.class, doubtful.clipId()))
                .isEqualTo("broke");

        ResponseEntity<byte[]> served = listening.clip(first.clipId());
        assertThat(served.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(served.getBody()).isEqualTo(mp3);
        assertThat(served.getHeaders().getContentType()).hasToString("audio/mpeg");
        assertThat(served.getHeaders().getContentLength()).isEqualTo(mp3.length);
        assertThat(served.getHeaders().getCacheControl()).isEqualTo("public, max-age=31536000, immutable");
        assertThat(served.getHeaders().getETag()).isEqualTo("\"" + ClipObjectKey.hashOf(first.objectKey()) + "\"");
        assertThat(listening.clip(UUID.randomUUID()).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);

        // The same rendering again: nothing is written, and the row keeps its id.
        ClipSubmissionResult again = putClip(british.id(), clip(mp3, "Charon", "verified", null));
        assertThat(again.stored()).isFalse();
        assertThat(again.clipId()).isEqualTo(first.clipId());
        assertThat(again.objectKey()).isEqualTo(first.objectKey());
        assertThat(jdbc.queryForObject("select count(*) from lexicon.audio_clip", Integer.class))
                .isEqualTo(2);
        assertThat(withoutClips("en"))
                .hasSize(3)
                .noneMatch(pronunciation -> pronunciation.id().equals(british.id()));

        ObjectNode wav = clip(mp3, "Charon", "verified", null).put("format", "wav_44100");
        assertThatThrownBy(() -> putClip(british.id(), wav))
                .isInstanceOfSatisfying(
                        ResponseStatusException.class,
                        exception -> assertThat(exception.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST));
        ObjectNode orphan = clip(mp3, "Charon", "verified", null);
        assertThatThrownBy(() -> putClip(UUID.randomUUID(), orphan))
                .isInstanceOfSatisfying(
                        ResponseStatusException.class,
                        exception -> assertThat(exception.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND));
    }

    private List<UnvoicedPronunciation> withoutClips(String language) {
        long timestamp = System.currentTimeMillis() / 1000;
        return voicing.list(timestamp, sign(timestamp, new byte[0]), language, "clip", 500, 0);
    }

    private ClipSubmissionResult putClip(UUID pronunciationId, ObjectNode submission) {
        byte[] body = objectMapper.writeValueAsBytes(submission);
        long timestamp = System.currentTimeMillis() / 1000;
        return voicing.put(timestamp, sign(timestamp, body), pronunciationId, body);
    }

    private ObjectNode clip(byte[] mp3, String voice, String status, String transcript) {
        ObjectNode submission = objectMapper.createObjectNode();
        submission.put("engine", "google");
        submission.put("voice", voice);
        submission.put("model", "chirp3-hd");
        submission.put("pace", 1.0);
        submission.put("format", "mp3_44100_128");
        submission.put("engine_input", "bloke");
        submission.put("status", status);
        submission.put("duration_ms", 640);
        submission.put("transcript", transcript);
        submission.put("character_cost", 5.0);
        submission.put("audio_base64", Base64.getEncoder().encodeToString(mp3));
        return submission;
    }

    private List<LexiconSuggestion> suggestions(String language, String prefix, String fluent) {
        ResponseEntity<List<LexiconSuggestion>> response = reading.suggestions(language, prefix, fluent, 6);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        return response.getBody();
    }

    private LexiconEntryResponse lookup(String language, String text) {
        ResponseEntity<LexiconEntryResponse> response = reading.entries(language, text);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        return response.getBody();
    }

    @Test
    void aBackendThatAsksIsAnsweredOnEveryQuestionOfTheDictionary() {
        publishBatch(publication("antenna"), publication("program"));

        Map<String, List<Object>> questions = new LinkedHashMap<>();
        questions.put("affixes", List.of("en"));
        questions.put("formations", List.of("en", "programmer"));
        questions.put("lookup", List.of("en", "antennae"));
        questions.put("explain", List.of("en", "antena"));
        questions.put("recognizes", List.of("en", "antennae"));
        questions.put("requestEntry", List.of("en", "antena"));
        questions.put("want", List.of("en", "antena"));
        questions.put("awaitedSince", List.of("en", "antena", 0, "PREPARING"));
        questions.put("awaited", List.of("en", "antena", 0));
        questions.put("matchingLanguages", List.of("fr", "antenna"));
        questions.put("suggest", Arrays.asList("en", "ant", null, 5));
        questions.put("sample", List.of("en", "uk", 5));
        questions.put("deckCount", List.of("en", Map.of("level", List.of("B2"))));
        questions.put("deck", List.of("en", "de", Map.of("level", List.of("B2")), 0, 20));
        questions.put("readings", List.of("en", "en-GB"));
        questions.put("detail", Arrays.asList("en", "en-GB", "antenna", null));
        questions.put("definition", List.of("en", "antenna"));
        questions.put("lemmas", List.of());
        questions.put("entryCounts", List.of());
        questions.put("publishedEntry", List.of("en", "antenna"));
        questions.put("sitemapRevisions", List.of());
        questions.put("sitemapWords", List.of("en", "", 5));
        questions.put("senseTarget", List.of("en", RADIO_SENSE));
        questions.put("senseTranslations", List.of("en", "de", List.of(RADIO_SENSE)));
        questions.put("wordTarget", List.of("en", "antenna"));
        questions.put(
                "standing", List.of(List.of(Map.of("language", "en", "headword", "antenna", "senseKey", RADIO_SENSE))));
        questions.put("facts", List.of(RADIO_SENSE));
        questions.put("senseVersions", List.of(RADIO_SENSE));
        assertThat(questions.keySet())
                .as("a question added to the dictionary is asked here too")
                .containsExactlyInAnyOrderElementsOf(Arrays.stream(Dictionary.class.getMethods())
                        .map(Method::getName)
                        .collect(Collectors.toSet()));
        Map<String, JsonNode> answers = new LinkedHashMap<>();
        questions.forEach((question, with) -> answers.put(question, ask(question, with)));

        assertThat(answers.get("affixes").isEmpty()).isFalse();
        var part = answers.get("formations").get(0);
        assertThat(part.path("base").asString()).isEqualTo("program");
        assertThat(part.path("form").asString()).isEqualTo("-er");
        assertThat(part.path("baseAvailable").asBoolean()).isTrue();
        assertThat(answers.get("lookup").path("lexemes").get(0).path("headword").asString())
                .isEqualTo("antenna");
        assertThat(answers.get("explain")
                        .path("suggestions")
                        .get(0)
                        .path("headword")
                        .asString())
                .isEqualTo("antenna");
        assertThat(answers.get("recognizes").asBoolean()).isTrue();
        assertThat(answers.get("requestEntry").path("state").asString()).isEqualTo("NOT_WANTED");
        assertThat(answers.get("want").path("state").asString()).isEqualTo("NOT_WANTED");
        assertThat(answers.get("awaited").path("state").asString()).isEqualTo("NOT_WANTED");
        assertThat(answers.get("matchingLanguages")).hasSize(1);
        assertThat(answers.get("lemmas").get(0).path("language").asString()).isEqualTo("EN");
        assertThat(answers.get("entryCounts").get(0).path("entries").asLong()).isPositive();
        assertThat(answers.get("senseTarget").path("headword").asString()).isEqualTo("antenna");
        assertThat(answers.get("wordTarget").path("entryVersion").asInt()).isEqualTo(1);
        assertThat(answers.get("standing").get(0).path("currentVersion").asInt())
                .isEqualTo(1);
        assertThat(answers.get("facts").path("headword").asString()).isEqualTo("antenna");
        assertThat(answers.get("senseVersions")).hasSize(1);
        // Nothing found is null, which the asking side reads as nothing.
        assertThat(ask("lookup", List.of("en", "qqqzz")).isNull()).isTrue();

        byte[] body = objectMapper.writeValueAsBytes(Map.of("ask", "lemmas", "with", List.of()));
        long timestamp = System.currentTimeMillis() / 1000;
        assertThatThrownBy(() -> asking.ask(timestamp, "0".repeat(64), body))
                .isInstanceOfSatisfying(
                        ResponseStatusException.class,
                        exception -> assertThat(exception.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED));
        assertThatThrownBy(() -> ask("hashCode", List.of()))
                .isInstanceOfSatisfying(
                        ResponseStatusException.class,
                        exception -> assertThat(exception.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST));
    }

    @Test
    void automaticFormationsRequireTwoIndependentDecisionsAndSurviveRetries() {
        var item = publication("program");
        var lexeme = (ObjectNode) item.path("entry").path("lexemes").get(0);
        lexeme.putArray("relations")
                .addObject()
                .put("type", "derived_from")
                .put("lemma", "gram")
                .put("pos", "NOUN");
        var proposals = ((ObjectNode) item.path("meta")).putArray("formation_candidates");
        proposals.addObject().put("base", "gram").put("form", "pro-");
        proposals.addObject().put("base", "gram").put("form", "un-");
        proposals.addObject().put("base", "unknown").put("form", "un-");
        assertThat(publishOne(item).accepted()).isTrue();
        var body = objectMapper.writeValueAsBytes(Map.of("action", "take"));
        long ts = Instant.now().getEpochSecond();
        assertThatThrownBy(() -> formationReview.take(ts, "invalid", body)).isInstanceOf(ResponseStatusException.class);
        var first = formationReview.take(ts, sign(ts, body), body).getFirst();
        assertThat(first.entries()).hasSize(2);
        assertThat(first.reviewer()).isEqualTo("opus");
        assertThat(formationReview.take(ts, sign(ts, body), body)).isEmpty();
        jdbc.update("update lexicon.formation set due=now()");
        assertThat(formationReview.take(ts, sign(ts, body), body)).containsExactly(first);
        assertThat(finish(new Decision(first, List.of(1)))).isTrue();
        assertThat(finish(new Decision(first, List.of(2)))).isFalse();
        assertThat(ask("formations", List.of("en", "program")).isEmpty()).isTrue();
        var second = formationReview.take(ts, sign(ts, body), body).getFirst();
        assertThat(second.reviewer()).isEqualTo("astra");
        assertThat(second.entries()).containsExactly(first.entries().getFirst());
        assertThatThrownBy(() -> finish(new Decision(second, List.of(2)))).isInstanceOf(ResponseStatusException.class);
        assertThat(finish(new Decision(second, List.of(1)))).isTrue();
        assertThat(publishOne(item).accepted()).isTrue();
        assertThat(formationReview.take(ts, sign(ts, body), body)).isEmpty();
        var links = ask("formations", List.of("en", "program"));
        assertThat(links.size()).isOne();
        assertThat(links.get(0).path("form").asString()).isEqualTo("pro-");
        proposals.removeAll();
        assertThat(publishOne(item).accepted()).isTrue();
        assertThat(ask("formations", List.of("en", "program")).isEmpty()).isTrue();
    }

    private boolean finish(Decision decision) {
        var body = objectMapper.writeValueAsBytes(decision);
        long ts = Instant.now().getEpochSecond();
        return formationReview.finish(ts, sign(ts, body), body).get("accepted");
    }

    private JsonNode ask(String question, List<Object> with) {
        byte[] body = objectMapper.writeValueAsBytes(Map.of("ask", question, "with", with));
        long timestamp = System.currentTimeMillis() / 1000;
        ResponseEntity<byte[]> answer = asking.ask(timestamp, sign(timestamp, body), body);
        assertThat(answer.getStatusCode()).as(question).isEqualTo(HttpStatus.OK);
        return objectMapper.readTree(answer.getBody());
    }

    private EntryPublicationResult publishOne(ObjectNode publication) {
        byte[] body = objectMapper.writeValueAsBytes(publication);
        long timestamp = System.currentTimeMillis() / 1000;
        ResponseEntity<?> response = publishing.publish(timestamp, sign(timestamp, body), body);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        return (EntryPublicationResult) response.getBody();
    }

    @SuppressWarnings("unchecked")
    private List<EntryPublicationResult> publishBatch(ObjectNode... publications) {
        ArrayNode batch = objectMapper.createArrayNode();
        for (ObjectNode publication : publications) {
            batch.add(publication);
        }
        byte[] body = objectMapper.writeValueAsBytes(batch);
        long timestamp = System.currentTimeMillis() / 1000;
        ResponseEntity<?> response = publishing.publish(timestamp, sign(timestamp, body), body);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        return (List<EntryPublicationResult>) response.getBody();
    }

    private ObjectNode publication(String headword) {
        return publication(entry(headword), meta(headword));
    }

    private ObjectNode publication(JsonNode entry, JsonNode meta) {
        ObjectNode publication = objectMapper.createObjectNode();
        publication.put("writer", WRITER);
        publication.set("entry", entry);
        publication.set("meta", meta);
        publication.put("built_at", BUILT_AT.toString());
        return publication;
    }

    private ObjectNode entry(String headword) {
        return (ObjectNode) read("lexicon/" + headword + ".json");
    }

    private JsonNode meta(String headword) {
        return read("lexicon/" + headword + ".meta.json");
    }

    private JsonNode read(String resource) {
        try {
            return objectMapper.readTree(new ClassPathResource(resource).getContentAsByteArray());
        } catch (IOException exception) {
            throw new UncheckedIOException(exception);
        }
    }

    private Map<String, Integer> counts() {
        return List.of(
                        "lexeme",
                        "lexeme_form",
                        "pronunciation",
                        "sense",
                        "sense_example",
                        "lexeme_relation",
                        "entry_alias",
                        "lexicon_build")
                .stream()
                .collect(Collectors.toMap(
                        table -> table,
                        table -> jdbc.queryForObject("select count(*) from lexicon." + table, Integer.class)));
    }

    private static List<UUID> senseKeys(LexiconEntryResponse entry) {
        return entry.lexemes().stream()
                .flatMap(lexeme -> lexeme.senses().stream())
                .map(SenseView::key)
                .toList();
    }

    private Set<UUID> pronunciationIds() {
        return Set.copyOf(jdbc.queryForList("select id from lexicon.pronunciation", UUID.class));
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
