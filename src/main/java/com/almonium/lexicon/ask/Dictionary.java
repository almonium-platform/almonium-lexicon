package com.almonium.lexicon.ask;

import com.almonium.lexicon.dto.response.AffixEntry;
import com.almonium.lexicon.dto.response.HigherLowerWord;
import com.almonium.lexicon.dto.response.LexiconEntryResponse;
import com.almonium.lexicon.dto.response.LexiconMiss;
import com.almonium.lexicon.dto.response.LexiconSuggestion;
import com.almonium.lexicon.dto.response.SenseVersion;
import com.almonium.lexicon.dto.response.Wanted;
import com.almonium.lexicon.dto.response.WordFormation;
import com.almonium.lexicon.repository.LemmaCountStore.EntryCount;
import com.almonium.lexicon.repository.LemmaCountStore.LemmaCount;
import com.almonium.lexicon.repository.ReportedWordStore.Target;
import com.almonium.lexicon.repository.SenseFactsStore.SenseFacts;
import com.almonium.lexicon.repository.SpellTheSoundStore.Reading;
import com.almonium.lexicon.repository.SpellTheSoundStore.WordDetail;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Every question a backend may ask the dictionary: the back door. A backend sends the name of a method here with
 * its arguments to {@code POST /internal/lexicon/ask} and reads the answer back into the same shapes; its own copy
 * of this interface must list the same methods. Languages are lower-case, as the lexicon spells them.
 */
public interface Dictionary {
    /** Page through live dictionary meanings, in level and frequency order. */
    DeckCount deckCount(String language, Map<String, List<String>> rules);

    record DeckCount(long words, long meanings) {}

    DeckPage deck(String language, String fluent, Map<String, List<String>> rules, int offset, int limit);

    record DeckPage(long total, List<DeckSense> items) {}

    record DeckSense(
            UUID key, String word, String pos, String level, String definition, String example, String translation) {}

    List<AffixEntry> affixes(String language);

    List<WordFormation> formations(String language, String word);

    Optional<LexiconEntryResponse> lookup(String language, String text);

    /** What a reader's word is when {@link #lookup} has nothing under it. */
    LexiconMiss explain(String language, String text);

    /**
     * Asks for the entry a reader's word lacks to be written, and says how that request stands. It is put on the
     * list only when {@link #explain} would call it not written; asking again is how a reader waits.
     */
    Wanted want(String language, String text);

    /** Explicit member request; the backend checks entitlement before making this call. */
    Wanted requestEntry(String language, String text);

    /** Exact indexed spelling or a spelling served by a published entry. Read-only. */
    boolean recognizes(String language, String text);

    /**
     * How the request for the entry {@code text} lacks stands, asking for nothing: a word no reader asked for is
     * not wanted. While the word is in line or being written the answer is held for up to {@code seconds} and
     * given the moment the entry is published or given up, so a reader's screen waits on it and not on a timer.
     */
    Wanted awaited(String language, String text, int seconds);

    Wanted awaitedSince(String language, String text, int seconds, String phase);

    List<String> matchingLanguages(String excludedLanguage, String text);

    List<LexiconSuggestion> suggest(String language, String prefix, String fluent, int limit);

    /** Words for Higher or Lower. */
    List<HigherLowerWord> sample(String language, String fluent, int perBand);

    /** Spell the Sound: every one-word lemma of the language with a reading in the variety. */
    List<Reading> readings(String language, String variety);

    Optional<WordDetail> detail(String language, String variety, String lemma, UUID senseKey);

    Optional<String> definition(String language, String lemma);

    /** How many lemmas each language has, upper-case language codes. */
    List<LemmaCount> lemmas();

    /**
     * How many published entries a reader can open in each language, the largest first, upper-case language codes.
     * Fewer than {@link #lemmas}: words kept from the old format and never published again are not counted.
     */
    List<EntryCount> entryCounts();

    /** Only published headwords, never a spelling fallback or a request to the writers. */
    Optional<LexiconEntryResponse> publishedEntry(String language, String headword);

    List<LanguageRevision> sitemapRevisions();

    /** In database order, strictly after the previous page's last headword. Start with the empty string. */
    List<PublishedWord> sitemapWords(String language, String after, int limit);

    record LanguageRevision(String language, String revision) {}

    record PublishedWord(String headword, java.time.Instant modified) {}

    /** The lexeme a report on a sense is about. */
    Optional<Target> senseTarget(String language, UUID senseKey);

    /** The lexeme a report on a whole word is about. */
    Optional<Target> wordTarget(String language, String headword);

    /** How each reported word or sense stands now, in the order asked. */
    List<Standing> standing(List<Reported> reported);

    /** Published translations keyed by exact sense, in display order. */
    Map<UUID, List<String>> senseTranslations(String language, String fluent, List<UUID> keys);

    Optional<SenseFacts> facts(UUID senseKey);

    /** Every published version of its entry that had the sense, and the one that dropped it. */
    List<SenseVersion> senseVersions(UUID senseKey);

    /** A word, or one of its senses when {@code senseKey} is given, that members have reported. */
    record Reported(String language, String headword, UUID senseKey) {}

    /**
     * {@code definition} is the sense as it reads now, null for a whole word or a sense a rewrite dropped;
     * {@code zipf} how common the word is, null when unknown; {@code currentVersion} the version of its entry, 0 when
     * the word is gone.
     */
    record Standing(String definition, BigDecimal zipf, int currentVersion) {}
}
