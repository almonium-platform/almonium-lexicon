package com.almonium.lexicon.flow;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.groups.Tuple.tuple;

import com.almonium.lexicon.ask.Dictionary;
import com.almonium.lexicon.config.PostgresContainer;
import com.almonium.lexicon.controller.internal.LexiconPublicationController;
import com.almonium.lexicon.controller.internal.SpellingIndexController;
import com.almonium.lexicon.controller.internal.SuggestionIndexController;
import com.almonium.lexicon.controller.open.LexiconOpenController;
import com.almonium.lexicon.dto.response.LexiconEntryResponse;
import com.almonium.lexicon.dto.response.LexiconMiss;
import com.almonium.lexicon.dto.response.LexiconSuggestion;
import com.almonium.lexicon.dto.response.SpellingBatchResult;
import com.almonium.lexicon.model.enums.LexiconMissKind;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.zip.GZIPOutputStream;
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
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * A reader's word that is no headword, no listed form and no spelling an entry answers for. With its accents set
 * aside it may still be an entry; the index of spellings, loaded through its signed endpoint, may know it as a form
 * of a word that has one; and when nothing is found the dictionary says what the word is: one not written yet,
 * a name, a misspelling with the entries spelled nearly like it.
 */
@SpringBootTest
@ImportTestcontainers(PostgresContainer.class)
class LexiconMissFlowTest {
    private static final String SECRET = "test-publisher-secret";

    @Autowired
    LexiconPublicationController publishing;

    @Autowired
    SpellingIndexController indexing;

    @Autowired
    LexiconOpenController reading;

    @Autowired
    Dictionary dictionary;

    @Autowired
    ObjectMapper objectMapper;

    @Autowired
    JdbcTemplate jdbc;

    @BeforeEach
    void emptyLexicon() {
        jdbc.update("delete from lexicon.lexeme");
        jdbc.update("delete from lexicon.entry_version");
        jdbc.update("delete from lexicon.entry_alias");
        jdbc.update("delete from lexicon.spelling");
        jdbc.update("delete from lexicon.suggestion_word");
    }

    @Autowired
    SuggestionIndexController suggestions;

    @Test
    void autocompleteCombinesPublishedApprovedAndIndexedWordsAndReplacesOneLanguage() throws IOException {
        publish(entry("antenna"));
        replaceSuggestions(
                "en",
                "[[\"antenna\",\"antenna\",3.0,true],[\"ant\",\"ant\",2.1,false],[\"ante up\",\"ante up\",4,true]]");
        replaceSuggestions("fil", "[[\"antigo\",\"antigo\",3.2,false]]");
        var indexed = dictionary.explain("fil", "antigo");
        assertThat(indexed.kind()).isEqualTo(LexiconMissKind.UNKNOWN);
        assertThat(indexed.generation()).isNull();
        assertThat(indexed.suggestionIndexed()).isTrue();
        assertThat(dictionary.explain("fil", "antigoo").suggestionIndexed()).isFalse();
        assertThat(dictionary.suggest("en", "ant", "en", 6))
                .extracting(LexiconSuggestion::headword, LexiconSuggestion::availability)
                .containsExactly(
                        tuple("ant", "INDEX_NOT_APPROVED"),
                        tuple("antenna", "SERVED_BY_LEXICON"),
                        tuple("ante up", "APPROVED_UNWRITTEN"));
        replaceSuggestions("en", "[[\"antenná\",\"antenná\",2.1,false]]");
        assertThat(dictionary.suggest("en", "antenná", null, 6))
                .extracting(LexiconSuggestion::availability)
                .containsExactly("SERVED_BY_LEXICON");
        index("en", "build-1", true, row("antennae", null, "F", List.of("antenna"), "form"));
        replaceSuggestions("en", "[[\"antennae\",\"antennae\",2.1,false]]");
        assertThat(dictionary.suggest("en", "antennae", null, 6))
                .extracting(LexiconSuggestion::availability)
                .containsExactly("SERVED_BY_LEXICON");
        replaceSuggestions("en", "[]");
        assertThat(dictionary.suggest("en", "ant", null, 6))
                .extracting(LexiconSuggestion::headword)
                .containsExactly("antenna");
        assertThat(dictionary.suggest("fil", "ant", null, 6))
                .extracting(LexiconSuggestion::headword)
                .containsExactly("antigo");
    }

    @Test
    void retainsEachAttestedWrittenStandardOnTheSuggestion() throws IOException {
        replaceSuggestions("no", """
                [["ord","ord",null,false,["nb","nn"]],["hei","hei",null,false]]
                """.strip());
        assertThat(jdbc.queryForObject(
                        "select source_varieties = '[\"nb\",\"nn\"]'::jsonb from lexicon.suggestion_word where language='no' and normalized='ord'",
                        Boolean.class))
                .isTrue();
        assertThat(jdbc.queryForObject(
                        "select source_varieties is null from lexicon.suggestion_word where language='no' and normalized='hei'",
                        Boolean.class))
                .isTrue();
    }

    private void replaceSuggestions(String language, String rows) throws IOException {
        var bytes = new ByteArrayOutputStream();
        try (var zip = new GZIPOutputStream(bytes)) {
            zip.write((language + "\n" + rows + "\n").getBytes(StandardCharsets.UTF_8));
        }
        byte[] body = bytes.toByteArray();
        long timestamp = System.currentTimeMillis() / 1000;
        suggestions.replace(timestamp, sign(timestamp, body), body);
    }

    @Test
    void aWordTypedWithoutItsAccentsOrWithACurlyApostropheFindsItsEntry() {
        publish(entry("antenna"), respelled("antenné"), respelled("o'clock"));

        assertThat(lookup("en", "Antenne").lexemes())
                .extracting(LexiconEntryResponse.LexemeView::headword)
                .containsExactly("antenné");
        assertThat(lookup("en", "o’clock").lexemes())
                .extracting(LexiconEntryResponse.LexemeView::headword)
                .containsExactly("o'clock");
        // The spelling as typed wins when it is an entry itself: accents are set aside only for a word found nowhere.
        assertThat(lookup("en", "antenna").lexemes())
                .extracting(LexiconEntryResponse.LexemeView::headword)
                .containsExactly("antenna");
    }

    @Test
    void aFormNoEntryListsIsShownAsItsWordOnceTheIndexKnowsIt() {
        publish(entry("antenna"), entry("program"));
        assertThat(reading.entries("en", "antennas").getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);

        index(
                "en",
                "build-1",
                true,
                row("antennas", null, "F", List.of("antenna"), "form"),
                row("antennes", "antennes", "A", List.of(), "alternative"),
                row("anténnes", null, "F", List.of("antenna"), "form"));

        assertThat(lookup("en", "Antennas").lexemes()).singleElement().satisfies(lexeme -> {
            assertThat(lexeme.headword()).isEqualTo("antenna");
            assertThat(lexeme.matchedForm().form()).isEqualTo("antennas");
            assertThat(lexeme.matchedForm().id()).isNull();
        });
        // The spelling as typed leads nowhere, and the one that differs from it by an accent is a form of antenna.
        assertThat(lookup("en", "antennes").lexemes())
                .singleElement()
                .satisfies(lexeme -> assertThat(lexeme.matchedForm().form()).isEqualTo("anténnes"));
    }

    @Test
    void aListedFormOfOneWordAlsoLeadsToTheWordThatListsNoForms() {
        ObjectNode partire = word("it", "partire", "VERB");
        ObjectNode form =
                ((ObjectNode) partire.get("lexemes").get(0)).putArray("forms").addObject();
        form.put("form", "parti").put("reading", "pàrti");
        form.putObject("features").put("Person", "2").put("Number", "Sing");
        ObjectNode er = word("de", "er", "PRON");
        ObjectNode dative =
                ((ObjectNode) er.get("lexemes").get(0)).putArray("forms").addObject();
        dative.put("form", "ihm");
        dative.putObject("features").put("Case", "Dat");
        publish(
                partire,
                word("it", "parte", "NOUN"),
                word("it", "abito", "NOUN"),
                word("it", "abitare", "VERB"),
                er,
                word("de", "ich", "PRON"));
        index(
                "it",
                "build-1",
                true,
                row("parti", null, "F", List.of("parte", "partire"), "form"),
                row("abito", "abito", "FL", List.of("abitare"), null));
        index("de", "build-1", true, row("ihm", null, "F", List.of("er", "ich"), "form"));

        // parti: the form partire lists, and the plural parte does not list.
        assertThat(lookup("it", "parti").lexemes())
                .extracting(
                        lexeme -> lexeme.headword() + " " + lexeme.matchedForm().reading())
                .containsExactly("partire pàrti", "parte null");
        // A form a closed-class word lists is left to the entries: ihm is filed under ich too, and is not its form.
        assertThat(lookup("de", "ihm").lexemes())
                .extracting(LexiconEntryResponse.LexemeView::headword)
                .containsExactly("er");
        // A spelling that names a lexeme is left to the entries: the index is not asked.
        assertThat(lookup("it", "abito").lexemes())
                .extracting(LexiconEntryResponse.LexemeView::headword)
                .containsExactly("abito");
    }

    @Test
    void aFormOfAFormLeadsToTheWordBehindBoth() {
        publish(word("fr", "opérer", "VERB"), word("de", "spielen", "VERB"));
        index(
                "fr",
                "build-1",
                true,
                row("opérée", null, "F", List.of("opéré"), "form"),
                row("opéré", null, "F", List.of("opérer"), "form"),
                row("ciblée", null, "F", List.of("ciblé"), "form"),
                row("ciblé", null, "F", List.of("cibler"), "form"),
                row("cibler", "cibler", "L", List.of(), null));
        index(
                "de",
                "build-1",
                true,
                row("spielern", null, "F", List.of("Spieler"), "form"),
                row("spieler", null, "F", List.of("spielen"), "form"));

        assertThat(lookup("fr", "Opérée").lexemes()).singleElement().satisfies(lexeme -> {
            assertThat(lexeme.headword()).isEqualTo("opérer");
            assertThat(lexeme.matchedForm().form()).isEqualTo("opérée");
        });
        assertThat(dictionary.lookup("fr", "ciblée")).isEmpty();
        assertThat(dictionary.explain("fr", "ciblée").word()).isEqualTo("cibler");
        // A noun is no form of the verb it is made from.
        assertThat(dictionary.lookup("de", "Spielern")).isEmpty();
    }

    @Test
    void aGermanInfinitiveAroundItsZuLeadsToTheVerb() {
        publish(
                word("de", "einsteigen", "VERB"),
                word("de", "abdrucken", "VERB"),
                word("de", "abdrücken", "VERB"),
                word("de", "anstoßen", "VERB"),
                word("de", "Nutngen", "NOUN"));

        assertThat(lookup("de", "einzusteigen").lexemes()).singleElement().satisfies(lexeme -> {
            assertThat(lexeme.headword()).isEqualTo("einsteigen");
            assertThat(lexeme.matchedForm().form()).isEqualTo("einzusteigen");
        });
        assertThat(headwords("de", "abzudrucken")).containsExactly("abdrucken");
        assertThat(headwords("de", "anzustossen")).containsExactly("anstoßen");
        assertThat(dictionary.lookup("de", "nutzungen")).isEmpty();

        index("de", "build-1", true, row("einbinden", "einbinden", "L", List.of(), null));
        assertThat(dictionary.lookup("de", "einzubinden")).isEmpty();
        assertThat(dictionary.explain("de", "einzubinden").word()).isEqualTo("einbinden");
    }

    @Test
    void aWordBehindAnApostropheIsOpenedUnlessTheJoinedSpellingHasOrAwaitsAnEntry() throws IOException {
        publish(
                word("fr", "homme", "NOUN"),
                word("fr", "hui", "NOUN"),
                word("fr", "aujourd'hui", "ADV"),
                word("fr", "lorsque", "SCONJ"),
                word("it", "acqua", "NOUN"),
                word("it", "estero", "NOUN"));
        index("fr", "build-1", true, row("amour", "amour", "L", List.of(), null));
        index(
                "it",
                "build-1",
                true,
                row("dell'acqua", "Dell'Acqua", "N", List.of(), "name"),
                row("all'estero", "all'estero", "L", List.of(), null));
        // The writers' list was cut from corpus tokens, so being on it does not make a joined spelling a word.
        replaceSuggestions(
                "it",
                "[[\"all'estero\",\"all'estero\",4.0,true],[\"dell'estero\",\"dell'estero\",4.0,true],[\"dell'acqua\",\"dell'acqua\",4.0,true]]");
        replaceSuggestions("fr", "[[\"d'amour\",\"d'amour\",4.0,true],[\"amour\",\"amour\",4.0,true]]");

        assertThat(lookup("fr", "L’homme").lexemes()).singleElement().satisfies(lexeme -> {
            assertThat(lexeme.headword()).isEqualTo("homme");
            assertThat(lexeme.matchedForm()).isNull();
        });
        assertThat(headwords("fr", "aujourd’hui")).containsExactly("aujourd'hui");
        assertThat(headwords("fr", "d'aujourd'hui")).containsExactly("aujourd'hui");
        assertThat(headwords("fr", "lorsqu'ils")).containsExactly("lorsque");
        assertThat(headwords("it", "dell'acqua")).containsExactly("acqua");
        assertThat(headwords("it", "dell'estero")).containsExactly("estero");
        assertThat(dictionary.lookup("it", "all'estero")).isEmpty();
        assertThat(dictionary.explain("it", "all'estero").word()).isEqualTo("all'estero");
        // What is asked for is the word inside, not a writer's time on the joined spelling.
        assertThat(dictionary.want("fr", "d'amour").word()).isEqualTo("amour");
        assertThat(dictionary.lookup("fr", "o'homme")).isEmpty();
    }

    @Test
    void aWordWithNoEntryIsSaidToBeUnwrittenANameOrAMisspelling() {
        publish(entry("antenna"), entry("program"));
        index(
                "en",
                "build-1",
                true,
                row("doomscroll", "doomscroll", "L", List.of(), null),
                row("flaneries", null, "F", List.of("flanerie"), "form"),
                row("flanerie", "flanerie", "L", List.of(), null),
                row("paris", null, "Fn", List.of("pari"), "form"),
                row("pari", "pari", "A", List.of(), "alternative"),
                row("david", "David", "LMN", List.of(), "name"),
                row("progarm", null, "X", List.of(), "shortened"),
                row("-ness", null, "P", List.of(), "fragment"));

        assertThat(miss("doomscroll")).isEqualTo(new LexiconMiss(LexiconMissKind.NOT_WRITTEN, "doomscroll", List.of()));
        assertThat(miss("flaneries")).isEqualTo(new LexiconMiss(LexiconMissKind.NOT_WRITTEN, "flanerie", List.of()));
        assertThat(miss("Paris").kind()).isEqualTo(LexiconMissKind.NAME);
        assertThat(miss("david").kind()).isEqualTo(LexiconMissKind.NAME);
        assertThat(miss("-ness").kind()).isEqualTo(LexiconMissKind.FRAGMENT);

        // Two letters changed about are one slip, so program is offered for progarm; it is offered, not applied.
        LexiconMiss shortened = miss("progarm");
        assertThat(shortened.kind()).isEqualTo(LexiconMissKind.SHORTENED_OR_MISSPELLED);
        assertThat(shortened.suggestions())
                .extracting(LexiconSuggestion::headword)
                .containsExactly("program");

        // A spelling nothing knows is offered what is spelled nearly like it; a short one is near too much to offer.
        LexiconMiss unknown = miss("antena");
        assertThat(unknown.kind()).isEqualTo(LexiconMissKind.UNKNOWN);
        assertThat(unknown.suggestions())
                .extracting(LexiconSuggestion::headword)
                .containsExactly("antenna");
        assertThat(miss("qqqzz")).isEqualTo(new LexiconMiss(LexiconMissKind.UNKNOWN, null, List.of()));
        assertThat(miss("ant").suggestions()).isEmpty();
    }

    @Test
    void findsTheLanguageAndHeadwordOfAnUnwrittenExpression() {
        index(
                "en",
                "build-1",
                true,
                row("lose the plot", "lose the plot", "L", List.of(), null),
                row("lost the plot", null, "F", List.of("lose the plot"), "form"));

        assertThat(dictionary.matchingLanguages("it", "lose the plot")).containsExactly("en");
        assertThat(dictionary.matchingLanguages("it", "lost the plot")).containsExactly("en");
        assertThat(dictionary.matchingLanguages("en", "lost the plot")).isEmpty();
        assertThat(miss("lost the plot").word()).isEqualTo("lose the plot");
    }

    @Test
    void aNewBuildOfTheIndexReplacesTheOlderOne() {
        index(
                "en",
                "build-1",
                true,
                row("walked", null, "F", List.of("walk"), "form"),
                row("gone", null, "F", List.of("go"), "form"));
        SpellingBatchResult first = index("en", "build-2", false, row("Walked", null, "F", List.of("walk"), "form"));
        assertThat(first).isEqualTo(new SpellingBatchResult(1, 0));
        assertThat(spellings()).containsExactly("gone build-1", "walked build-2");

        SpellingBatchResult last = index("en", "build-2", true, row("went", null, "F", List.of("go"), "form"));
        assertThat(last).isEqualTo(new SpellingBatchResult(1, 1));
        assertThat(spellings()).containsExactly("walked build-2", "went build-2");
    }

    private List<String> spellings() {
        return jdbc.queryForList(
                "select spelling || ' ' || build from lexicon.spelling order by spelling", String.class);
    }

    private List<String> headwords(String language, String text) {
        return lookup(language, text).lexemes().stream()
                .map(LexiconEntryResponse.LexemeView::headword)
                .toList();
    }

    /** The antenna entry as another word of another language: enough of an entry to be found. */
    private ObjectNode word(String language, String headword, String pos) {
        ObjectNode entry = respelled(headword);
        entry.put("language", language);
        ObjectNode lexeme = (ObjectNode) entry.get("lexemes").get(0);
        lexeme.put("pos", pos);
        lexeme.remove("grammar");
        lexeme.putArray("pronunciations")
                .addObject()
                .put(
                        "variety",
                        Map.of("de", "de-DE", "fr", "fr-FR", "it", "it-IT").get(language))
                .put("ipa", "/a/");
        return entry;
    }

    private LexiconMiss miss(String word) {
        assertThat(dictionary.lookup("en", word)).isEmpty();
        return dictionary.explain("en", word);
    }

    private LexiconEntryResponse lookup(String language, String text) {
        ResponseEntity<LexiconEntryResponse> response = reading.entries(language, text);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        return response.getBody();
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

    private SpellingBatchResult index(String language, String build, boolean last, ObjectNode... rows) {
        ObjectNode batch = objectMapper.createObjectNode();
        batch.put("language", language);
        batch.put("build", build);
        batch.put("last", last);
        ArrayNode spellings = batch.putArray("spellings");
        for (ObjectNode row : rows) {
            spellings.add(row);
        }
        byte[] body = objectMapper.writeValueAsBytes(batch);
        long timestamp = System.currentTimeMillis() / 1000;
        return indexing.put(timestamp, sign(timestamp, body), body);
    }

    private void publish(ObjectNode... entries) {
        ArrayNode batch = objectMapper.createArrayNode();
        for (ObjectNode entry : entries) {
            ObjectNode publication = batch.addObject();
            publication.put("writer", "cc-claude-opus-5-5-v4");
            publication.set("entry", entry);
            publication.put("built_at", "2026-10-12T10:00:00Z");
        }
        byte[] body = objectMapper.writeValueAsBytes(batch);
        long timestamp = System.currentTimeMillis() / 1000;
        ResponseEntity<?> response = publishing.publish(timestamp, sign(timestamp, body), body);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody().toString()).doesNotContain("accepted=false");
    }

    private ObjectNode entry(String headword) {
        try {
            return (ObjectNode) objectMapper.readTree(
                    new ClassPathResource("lexicon/" + headword + ".json").getContentAsByteArray());
        } catch (IOException exception) {
            throw new UncheckedIOException(exception);
        }
    }

    /** The antenna entry under another spelling, as an entry of its own: its own ids, and no forms of antenna. */
    private ObjectNode respelled(String spelling) {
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
