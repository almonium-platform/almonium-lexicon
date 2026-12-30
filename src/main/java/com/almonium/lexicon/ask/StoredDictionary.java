package com.almonium.lexicon.ask;

import com.almonium.lexicon.dto.response.AffixEntry;
import com.almonium.lexicon.dto.response.HigherLowerWord;
import com.almonium.lexicon.dto.response.LexiconEntryResponse;
import com.almonium.lexicon.dto.response.LexiconMiss;
import com.almonium.lexicon.dto.response.LexiconSuggestion;
import com.almonium.lexicon.dto.response.SenseVersion;
import com.almonium.lexicon.dto.response.Wanted;
import com.almonium.lexicon.dto.response.WordFormation;
import com.almonium.lexicon.repository.DeckSenseStore;
import com.almonium.lexicon.repository.HigherLowerWordStore;
import com.almonium.lexicon.repository.LemmaCountStore;
import com.almonium.lexicon.repository.LemmaCountStore.EntryCount;
import com.almonium.lexicon.repository.LemmaCountStore.LemmaCount;
import com.almonium.lexicon.repository.PublishedWordStore;
import com.almonium.lexicon.repository.ReportedWordStore;
import com.almonium.lexicon.repository.ReportedWordStore.Target;
import com.almonium.lexicon.repository.SenseFactsStore;
import com.almonium.lexicon.repository.SenseFactsStore.SenseFacts;
import com.almonium.lexicon.repository.SpellTheSoundStore;
import com.almonium.lexicon.repository.SpellTheSoundStore.Reading;
import com.almonium.lexicon.repository.SpellTheSoundStore.WordDetail;
import com.almonium.lexicon.service.AffixCatalogue;
import com.almonium.lexicon.service.LexiconLookupService;
import com.almonium.lexicon.service.SenseVersions;
import com.almonium.lexicon.service.WantedWait;
import com.almonium.lexicon.service.WantedWords;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/** The dictionary as its tables hold it: each question goes to the query that answers it. */
@Component
@RequiredArgsConstructor
public class StoredDictionary implements Dictionary {
    private final AffixCatalogue catalogue;
    private final LexiconLookupService lookupService;
    private final WantedWords wantedWords;
    private final WantedWait wantedWait;
    private final HigherLowerWordStore higherLowerWords;
    private final DeckSenseStore decks;

    @Override
    public DeckCount deckCount(String language, Map<String, List<String>> rules) {
        return decks.count(language, rules);
    }

    @Override
    public DeckPage deck(String language, String fluent, Map<String, List<String>> rules, int offset, int limit) {
        return decks.page(language, fluent, rules, offset, limit);
    }

    private final SpellTheSoundStore soundSpellings;
    private final LemmaCountStore sizes;
    private final PublishedWordStore publishedWords;
    private final ReportedWordStore reports;
    private final SenseFactsStore senseFacts;
    private final SenseVersions versions;

    @Override
    public List<WordFormation> formations(String language, String word) {
        return catalogue.formations(language, word);
    }

    @Override
    public List<AffixEntry> affixes(String language) {
        return catalogue.forLanguage(language);
    }

    @Override
    public Optional<LexiconEntryResponse> lookup(String language, String text) {
        return lookupService.search(language, text);
    }

    @Override
    public LexiconMiss explain(String language, String text) {
        return lookupService.explain(language, text);
    }

    @Override
    public Wanted want(String language, String text) {
        return wantedWords.want(language, text);
    }

    @Override
    public Wanted requestEntry(String language, String text) {
        return wantedWords.requestEntry(language, text);
    }

    @Override
    public boolean recognizes(String language, String text) {
        return lookupService.recognizes(language, text);
    }

    @Override
    public Wanted awaited(String language, String text, int seconds) {
        return wantedWait.standing(language, text, Duration.ofSeconds(Math.max(0, seconds)));
    }

    @Override
    public Wanted awaitedSince(String language, String text, int seconds, String phase) {
        return wantedWait.standing(language, text, Duration.ofSeconds(Math.max(0, seconds)), phase);
    }

    @Override
    public List<String> matchingLanguages(String excludedLanguage, String text) {
        return lookupService.matchingLanguages(excludedLanguage, text);
    }

    @Override
    public List<LexiconSuggestion> suggest(String language, String prefix, String fluent, int limit) {
        return lookupService.suggest(language, prefix, fluent, limit);
    }

    @Override
    public List<HigherLowerWord> sample(String language, String fluent, int perBand) {
        return higherLowerWords.sample(language, fluent, perBand);
    }

    @Override
    public List<Reading> readings(String language, String variety) {
        return soundSpellings.readings(language, variety);
    }

    @Override
    public Optional<WordDetail> detail(String language, String variety, String lemma, UUID senseKey) {
        return soundSpellings.detail(language, variety, lemma, senseKey);
    }

    @Override
    public Optional<String> definition(String language, String lemma) {
        return soundSpellings.definition(language, lemma);
    }

    @Override
    public List<LemmaCount> lemmas() {
        return sizes.lemmas();
    }

    @Override
    public List<EntryCount> entryCounts() {
        return sizes.entries();
    }

    @Override
    public Optional<LexiconEntryResponse> publishedEntry(String language, String headword) {
        return lookupService.publishedEntry(language, headword);
    }

    @Override
    public List<LanguageRevision> sitemapRevisions() {
        return publishedWords.revisions();
    }

    @Override
    public List<PublishedWord> sitemapWords(String language, String after, int limit) {
        return publishedWords.page(language, after, limit);
    }

    @Override
    public Optional<Target> senseTarget(String language, UUID senseKey) {
        return reports.senseTarget(language, senseKey);
    }

    @Override
    public Optional<Target> wordTarget(String language, String headword) {
        return reports.wordTarget(language, headword);
    }

    @Override
    public List<Standing> standing(List<Reported> reported) {
        return reported.stream().map(reports::standing).toList();
    }

    @Override
    public Map<UUID, List<String>> senseTranslations(String language, String fluent, List<UUID> keys) {
        return senseFacts.translations(language, fluent, keys);
    }

    @Override
    public Optional<SenseFacts> facts(UUID senseKey) {
        return senseFacts.facts(senseKey);
    }

    @Override
    public List<SenseVersion> senseVersions(UUID senseKey) {
        return versions.of(senseKey);
    }
}
