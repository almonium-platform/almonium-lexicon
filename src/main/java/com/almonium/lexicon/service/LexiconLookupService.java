package com.almonium.lexicon.service;

import com.almonium.lexicon.dto.response.LexiconEntryResponse;
import com.almonium.lexicon.dto.response.LexiconEntryResponse.HomophoneView;
import com.almonium.lexicon.dto.response.LexiconMiss;
import com.almonium.lexicon.dto.response.LexiconSuggestion;
import com.almonium.lexicon.mapper.LexiconEntryMapper;
import com.almonium.lexicon.model.entity.AudioClip;
import com.almonium.lexicon.model.entity.Lexeme;
import com.almonium.lexicon.model.entity.LexemeForm;
import com.almonium.lexicon.model.entity.Sense;
import com.almonium.lexicon.model.enums.LexiconMissKind;
import com.almonium.lexicon.repository.AudioClipRepository;
import com.almonium.lexicon.repository.LexemeFormRepository;
import com.almonium.lexicon.repository.LexemeRepository;
import com.almonium.lexicon.repository.LexemeRepository.AliasMatch;
import com.almonium.lexicon.repository.SpellingStore;
import com.almonium.lexicon.repository.SpellingStore.Near;
import com.almonium.lexicon.repository.SpellingStore.Spelling;
import com.almonium.lexicon.repository.SuggestionIndexStore;
import com.almonium.lexicon.repository.UsageRepository;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Resolves a reader's word to its lexemes: those it names directly, by headword or lemma, come first; then those it
 * is an inflected form of, each remembering which form matched, and where it names none, the words the index of
 * spellings knows it as a form of besides. An exact capitalized spelling of a name also competes with those
 * readings (Erika under Erica alongside erika). A word that is neither is looked for among the
 * spellings other entries answer for (colour under color, signed under sign), then with its accents set aside (cafe
 * under café), and last in the index of spellings, which knows the forms no entry lists (walked under walk) and the
 * forms of those forms (opérée under opéré under opérer). What even the index does not lead anywhere may be two words
 * written as one: a German infinitive around its zu, a French or Italian word behind an apostrophe
 * ({@link JoinedWords}). When all of that finds nothing, {@link #explain} says what the word is: one not written yet,
 * a name, a misspelling.
 *
 * <p>One text leads to two things at once: a word with a point after it, where the word names an entry and an
 * abbreviation is written exactly so (No., Art., в.). The point may end the sentence or belong to the abbreviation,
 * and the page does not say which, so the word comes first and the abbreviation after it ({@link #wordAndPoint}).
 */
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class LexiconLookupService {
    /** The closed classes of Universal Dependencies: words with a few fixed forms, all of which the entry lists. */
    private static final Set<String> CLOSED_CLASSES =
            Set.of("ADP", "AUX", "CCONJ", "DET", "NUM", "PART", "PRON", "SCONJ");

    /** A word shorter than this is offered no near spellings: every short word is near a dozen others. */
    private static final int SHORTEST_CORRECTED = 4;

    /** A spelling the index itself calls a misspelling is offered them one letter sooner (teh, the). */
    private static final int SHORTEST_MISSPELLING = 3;

    /** From this length on a word may be two edits from what was meant, below it one. */
    private static final int TWO_EDITS_FROM = 6;

    /**
     * The languages a member may ask for an entry in: those the studio's writers write (its
     * {@code prompting.TARGET_LANGUAGES}). The second six since 26 December 2026, on the owner's word.
     */
    private static final Set<String> WRITER_LANGUAGES =
            Set.of("de", "en", "es", "fr", "it", "pt", "nl", "pl", "ru", "sv", "tr", "uk");

    private static final int SUGGESTIONS = 3;
    private static final String VERB = "VERB";
    private static final Set<String> WRITABLE_AS_IT_IS = Set.of("marginal", "alternative");
    private static final String ABBREVIATION = "abbreviation";

    /** Letters and the point after them, up to four times, with at most a space between: bzgl., z. Hd., S.p.A. */
    private static final Pattern PARTS_WITH_POINTS = Pattern.compile("^(?:\\p{L}{1,6}\\.[ \\u00a0]?){1,4}$");

    /** Letters on both sides of a slash, or before one: km/h, w/o, c/ */
    private static final Pattern LETTERS_AROUND_A_SLASH = Pattern.compile("^\\p{L}{1,4}/\\p{L}{0,4}$");

    /** A few letters and nothing else, as a tap in a book sends an abbreviation: without its point. */
    private static final Pattern A_FEW_LETTERS = Pattern.compile("^\\p{L}{1,6}$");

    /** One word and the point after it: No., Art., в. */
    private static final Pattern A_WORD_AND_A_POINT = Pattern.compile("^\\p{L}+\\.$");

    private final LexemeRepository lexemeRepository;
    private final LexemeFormRepository formRepository;
    private final AudioClipRepository clipRepository;
    private final SpellingStore spellingStore;
    private final SuggestionIndexStore suggestionIndex;

    private final UsageRepository usage;
    private final LexiconEntryMapper mapper;

    /**
     * Whether the dictionary knows the text. A word with a point after it, where the word alone names an entry, is
     * known only as an abbreviation written so: a reader's tap on "no" before a full stop is not a tap on No. A text
     * with a slash is known only by its entry (c/o, N/A): the list of headwords holds and/or and he/she, which no
     * writer takes a request for, and a tap on "and" there should open and.
     */
    public boolean recognizes(String language, String text) {
        Optional<WordAndPoint> found = wordAndPoint(language, asWritten(text));
        if (found.isPresent()) {
            return !found.get().abbreviations().isEmpty();
        }
        if (usage.contains(language, WordNormalizer.normalize(text))) return true;
        return (text.indexOf('/') < 0
                        && suggestionIndex
                                .exact(language, WordNormalizer.normalize(text))
                                .isPresent())
                || lookup(language, text).isPresent()
                || verbPhrase(language, text).isPresent();
    }

    /** What a word names and the abbreviations written as the word with its point. */
    private record WordAndPoint(Map<Lexeme, LexemeForm> word, List<Lexeme> abbreviations) {}

    /**
     * For a word with a point after it whose word alone names an entry: what the word names, and the abbreviations
     * written as the text is, capitals included. An abbreviation in small letters also stands for a text that
     * begins with a capital, as at the head of a sentence or a caption (fig. for "Fig. 3"); one written with a
     * capital is not meant by small letters ("no." is not No.). Empty for any other text, and where the word alone
     * names nothing: Dr. and etc. are found as they always were.
     */
    private Optional<WordAndPoint> wordAndPoint(String language, String written) {
        if (!A_WORD_AND_A_POINT.matcher(written).matches()) {
            return Optional.empty();
        }
        String word = written.substring(0, written.length() - 1);
        Map<Lexeme, LexemeForm> named = named(language, WordNormalizer.normalize(word), word);
        if (named.isEmpty()) {
            return Optional.empty();
        }
        int first = written.offsetByCodePoints(0, 1);
        String inSmallLetters = written.substring(0, first).toLowerCase(Locale.ROOT) + written.substring(first);
        List<Lexeme> abbreviations =
                lexemeRepository.findByLanguageAndNormalizedWord(language, WordNormalizer.normalize(written)).stream()
                        .filter(lexeme -> ABBREVIATION.equals(lexeme.getKind()))
                        .filter(lexeme -> lexeme.getLemma().equals(written)
                                || lexeme.getLemma().equals(inSmallLetters))
                        .toList();
        return Optional.of(new WordAndPoint(named, abbreviations));
    }

    /** The word with its capitals as the reader wrote them, in the form the lemmas are compared in. */
    private static String asWritten(String text) {
        return Normalizer.normalize(text.trim(), Normalizer.Form.NFC);
    }

    /** A dictionary page has one exact spelling and does not include matches on forms of other entries. */
    public Optional<LexiconEntryResponse> publishedEntry(String language, String headword) {
        Map<Lexeme, LexemeForm> matches = new LinkedHashMap<>();
        lexemeRepository.publishedEntry(language, headword).forEach(lexeme -> matches.put(lexeme, null));
        if (matches.isEmpty()) return Optional.empty();
        return Optional.of(
                mapper.toResponse(language, headword, matches, clipsOf(matches.keySet()), homophonesOf(matches)));
    }

    /** Search can also open a usage under its parent. WantedWords still checks for an entry of its own. */
    public Optional<LexiconEntryResponse> search(String language, String text) {
        return lookup(language, text).or(() -> usageOf(language, text)).or(() -> verbPhrase(language, text));
    }

    private Optional<LexiconEntryResponse> usageOf(String language, String text) {
        var senses = usage.matching(language, WordNormalizer.normalize(text));
        if (senses.isEmpty()) return Optional.empty();
        var groups = senses.stream()
                .collect(Collectors.groupingBy(Sense::getLexeme, LinkedHashMap::new, Collectors.toList()));
        return Optional.of(mapper.usage(language, text, groups, clipsOf(groups.keySet())));
    }

    private Optional<LexiconEntryResponse> verbPhrase(String language, String text) {
        var parsed = Infinitive.parse(language, text);
        if (parsed.isPresent()) {
            String bare = parsed.get().bare();
            Map<Lexeme, LexemeForm> verbs = new LinkedHashMap<>();
            baseVerbs(language, bare).forEach(verb -> verbs.put(verb, null));
            if (!verbs.isEmpty()) {
                return Optional.of(
                        mapper.toResponse(language, bare, verbs, clipsOf(verbs.keySet()), homophonesOf(verbs)));
            }
            return startsWithVerb(language, bare) ? usageOf(language, bare) : Optional.empty();
        }
        return basePhrases(language, text)
                .map(phrase -> usageOf(language, phrase))
                .flatMap(Optional::stream)
                .findFirst();
    }

    /** Change just the opening verb. Everything after it must still match an indexed phrase. */
    private Stream<String> basePhrases(String language, String text) {
        String written = asWritten(text);
        int space = written.indexOf(' ');
        if (space <= 0) return Stream.empty();
        String first = WordNormalizer.normalize(written.substring(0, space));
        String rest = written.substring(space);
        return usage.verbBases(language, first).stream().map(base -> base + rest);
    }

    // A usage may be filed only under its noun, as in "marry into the royal family".
    private boolean startsWithVerb(String language, String text) {
        int space = text.indexOf(' ');
        return space > 0
                && baseVerbs(language, text.substring(0, space)).findAny().isPresent();
    }

    private Stream<Lexeme> baseVerbs(String language, String text) {
        String normalized = WordNormalizer.normalize(text);
        Map<Lexeme, LexemeForm> direct = new LinkedHashMap<>();
        lexemeRepository.findByLanguageAndNormalizedWord(language, normalized).forEach(word -> direct.put(word, null));
        return withAliases(language, normalized, text, direct).keySet().stream()
                .filter(word -> VERB.equals(word.getPos()) || "AUX".equals(word.getPos()));
    }

    public Optional<LexiconEntryResponse> lookup(String language, String text) {
        String written = asWritten(text);
        Map<Lexeme, LexemeForm> matches = wordAndPoint(language, written)
                .filter(found -> !found.abbreviations().isEmpty())
                .map(found -> {
                    String word = written.substring(0, written.length() - 1);
                    Map<Lexeme, LexemeForm> both =
                            withAliases(language, WordNormalizer.normalize(word), word, found.word());
                    found.abbreviations().forEach(lexeme -> both.putIfAbsent(lexeme, null));
                    return both;
                })
                .orElseGet(() -> matchesOf(language, WordNormalizer.normalize(text), written));
        if (matches.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(
                mapper.toResponse(language, text, matches, clipsOf(matches.keySet()), homophonesOf(matches)));
    }

    /**
     * The lexemes the word leads to, each with the form of it the word is, or null where it names the lexeme. Where
     * capitals alone tell two lexemes apart, the one written as the reader wrote the word is first: US before us for
     * "US", us before US for "us", and for "Us", which begins a sentence, the word in small letters.
     */
    private Map<Lexeme, LexemeForm> matchesOf(String language, String normalized, String written) {
        Map<Lexeme, LexemeForm> matches =
                withAliases(language, normalized, written, named(language, normalized, written));
        if (matches.isEmpty()) {
            lexemeRepository.findByLanguageAndFoldedWord(language, normalized).stream()
                    .sorted(spellingOrder(written, normalized))
                    .forEach(lexeme -> matches.put(lexeme, null));
            for (LexemeForm form : formRepository.findByLanguageAndFoldedForm(language, normalized)) {
                matches.putIfAbsent(form.getLexeme(), form);
            }
        }
        if (matches.isEmpty()) {
            for (Lexeme lexeme : lexemeRepository.findAbbreviationsByLetters(language, normalized)) {
                matches.put(lexeme, null);
            }
            for (LexemeForm form : formRepository.findAbbreviationFormsByLetters(language, normalized)) {
                matches.putIfAbsent(form.getLexeme(), form);
            }
        }
        if (matches.isEmpty()) {
            for (Spelling spelling : spellingStore.find(language, normalized)) {
                entriesBehind(language, spelling)
                        .forEach(lexeme -> matches.put(lexeme, formNoEntryLists(lexeme, spelling.spelling())));
                if (!matches.isEmpty()) {
                    break;
                }
            }
        }
        if (matches.isEmpty()) {
            matches.putAll(zuInfinitive(language, normalized));
        }
        if (matches.isEmpty() && !awaitsAnEntryOfItsOwn(language, normalized)) {
            JoinedWords.mainWord(language, normalized)
                    .ifPresent(word -> matches.putAll(matchesOf(language, word, word)));
        }
        return matches;
    }

    /**
     * A spelling belongs to one lexeme, whereas an alias points to its whole entry. Where a word or form
     * already matched, add only a name that explicitly lists the spelling the reader used. This keeps
     * unrelated senses of Erica and the preposition under Per out of Erika and Pär.
     *
     * With no direct match, keep the whole alias answer. An entry may give the only evidence for a name
     * (Rouen under ruão), so use its capitalization if no lexeme claims the spelling.
     */
    private Map<Lexeme, LexemeForm> withAliases(
            String language, String normalized, String written, Map<Lexeme, LexemeForm> direct) {
        boolean capitalized = written.codePoints().anyMatch(Character::isUpperCase);
        if (!direct.isEmpty() && !capitalized) return direct;
        List<AliasMatch> aliases = lexemeRepository.findByLanguageAndAlias(language, normalized);
        if (aliases.isEmpty()) return direct;

        Map<Lexeme, LexemeForm> result = new LinkedHashMap<>();
        if (capitalized) {
            // Keep a name written exactly as its lemma ahead of alternate spellings of other names.
            direct.keySet().stream()
                    .filter(l -> "PROPN".equals(l.getPos()) && written.equals(l.getLemma()))
                    .forEach(l -> result.put(l, null));
            boolean entryOnly =
                    direct.isEmpty() && aliases.stream().noneMatch(a -> listsSpelling(a.getLexeme(), written));
            for (AliasMatch alias : aliases) {
                Lexeme lexeme = alias.getLexeme();
                if ("PROPN".equals(lexeme.getPos())
                        && written.equals(alias.getSpelling())
                        && (entryOnly || listsSpelling(lexeme, written))) {
                    result.put(lexeme, null);
                }
            }
        }
        if (direct.isEmpty()) {
            aliases.forEach(alias -> result.put(alias.getLexeme(), null));
        } else {
            result.putAll(direct);
        }
        return result;
    }

    private static boolean listsSpelling(Lexeme lexeme, String written) {
        return lexeme.getSpellings() != null
                && lexeme.getSpellings().stream().anyMatch(s -> written.equals(s.get("text")));
    }

    /**
     * A variant used as the entry headword (Oxford under Oksford) has no alias row. Check the
     * spelling on the lexeme itself. Keep the same order after folding, since lowercasing İ in Java
     * can produce a combining dot that PostgreSQL's lower() omits.
     */
    private static Comparator<Lexeme> spellingOrder(String written, String normalized) {
        return Comparator.comparingInt(lexeme -> {
            if (lexeme.getLemma().equals(written)) return 0;
            if ("PROPN".equals(lexeme.getPos()) && listsSpelling(lexeme, written)) return 1;
            return lexeme.getLemma().equals(normalized) ? 2 : 3;
        });
    }

    /**
     * What the word names without a second guess: its lexemes by headword or lemma, then those it is a listed form
     * of, and the forms no entry lists beside them.
     */
    private Map<Lexeme, LexemeForm> named(String language, String normalized, String written) {
        Map<Lexeme, LexemeForm> matches = new LinkedHashMap<>();
        lexemeRepository.findByLanguageAndNormalizedWord(language, normalized).stream()
                .sorted(spellingOrder(written, normalized))
                .forEach(lexeme -> matches.put(lexeme, null));
        for (LexemeForm form : formRepository.findByLanguageAndNormalizedFormOrderByPosition(language, normalized)) {
            if (!matches.containsKey(form.getLexeme())) {
                matches.put(form.getLexeme(), form);
            }
        }
        if (!matches.isEmpty()
                && !matches.containsValue(null)
                && matches.keySet().stream().noneMatch(lexeme -> CLOSED_CLASSES.contains(lexeme.getPos()))) {
            alsoTheFormsNoEntryLists(language, normalized, matches);
        }
        return matches;
    }

    /**
     * A spelling that is nobody's headword and a listed form of one word may be a form of another that lists none:
     * parti is the second person of partire, which lists it for its stress, and the plural of parte, which is regular.
     * The index knows both, so its words are added to those the entries gave. A spelling that names a lexeme is left
     * to the entries alone, as before, and so is a form that a closed-class word lists: such a word has a few forms
     * and its entry lists every one, while the source of the index prints the whole family on each member's page
     * (ihm, the dative of er and es, is filed under ich, du and wir too).
     */
    private void alsoTheFormsNoEntryLists(String language, String normalized, Map<Lexeme, LexemeForm> matches) {
        for (Spelling spelling : spellingStore.find(language, normalized)) {
            if (!spelling.spelling().equals(normalized)) {
                continue;
            }
            for (Lexeme lexeme : entriesOf(language, spelling.lemmas())) {
                matches.putIfAbsent(lexeme, formNoEntryLists(lexeme, spelling.spelling()));
            }
        }
    }

    /** The verbs a German infinitive with zu inside belongs to: einzusteigen is a form of einsteigen. */
    private Map<Lexeme, LexemeForm> zuInfinitive(String language, String normalized) {
        Map<Lexeme, LexemeForm> verbs = new LinkedHashMap<>();
        for (String infinitive : JoinedWords.infinitivesAroundZu(language, normalized)) {
            List<Lexeme> named = lexemeRepository.findByLanguageAndNormalizedWord(language, infinitive);
            if (named.isEmpty()) {
                named = lexemeRepository.findByLanguageAndFoldedWord(language, infinitive);
            }
            for (Lexeme lexeme : named) {
                if (VERB.equals(lexeme.getPos())) {
                    verbs.put(lexeme, formNoEntryLists(lexeme, normalized));
                }
            }
        }
        return verbs;
    }

    /**
     * A joined spelling that is a word of its own and on the writers' list (all'estero) is left a miss, so that asking
     * for it has it written. The list alone does not say so: it was cut from corpus tokens and holds dell'altezza.
     */
    private boolean awaitsAnEntryOfItsOwn(String language, String normalized) {
        return suggestionIndex
                        .exact(language, normalized)
                        .filter(SuggestionIndexStore.Candidate::approved)
                        .isPresent()
                && spellingStore.find(language, normalized).stream()
                        .anyMatch(found -> found.spelling().equals(normalized) && found.isAWordOfItsOwn());
    }

    /**
     * The entries of the words a spelling is a form of. Where a word has none and is itself only a form, those of
     * the words behind it: the index gives opérée as a form of opéré, and opéré as one of opérer. A second step is
     * enough for every such chain among the 60,000 most frequent spellings of each language.
     */
    private List<Lexeme> entriesBehind(String language, Spelling spelling) {
        List<Lexeme> entries = entriesOf(language, spelling.lemmas());
        if (!entries.isEmpty()) {
            return entries;
        }
        for (String lemma : spelling.lemmas()) {
            entries = lexemeRepository.findByLanguageAndAlias(language, WordNormalizer.normalize(lemma)).stream()
                    .map(AliasMatch::getLexeme)
                    .distinct()
                    .toList();
            if (entries.isEmpty()) {
                entries = entriesOf(language, wordsBehind(language, lemma));
            }
            if (!entries.isEmpty()) {
                return entries;
            }
        }
        return List.of();
    }

    /**
     * What a word is itself a form of, empty when it is a word of its own. A word with a capital is not stepped over:
     * the index files the German Spieler under spielen and Spielerin, and Spielern is a form of neither.
     */
    private List<String> wordsBehind(String language, String lemma) {
        if (startsWithACapital(lemma)) {
            return List.of();
        }
        String normalized = WordNormalizer.normalize(lemma);
        return spellingStore.find(language, normalized).stream()
                .filter(found -> found.spelling().equals(normalized))
                .filter(found -> SpellingStore.UNFIT_FORM.equals(found.unfit()))
                .flatMap(found -> found.lemmas().stream())
                .toList();
    }

    private static boolean startsWithACapital(String word) {
        return !word.isEmpty() && Character.isUpperCase(word.codePointAt(0));
    }

    /**
     * What a word {@link #lookup} found nothing for is, as far as the index of spellings can tell. A form is traced
     * to its word (flâneries to flânerie) so that the answer names the entry to write; a spelling the index calls a
     * shortening or does not know at all comes with the entries spelled nearly like it.
     */
    public LexiconMiss explain(String language, String text) {
        String normalized = WordNormalizer.normalize(text);
        if (!awaitsAnEntryOfItsOwn(language, normalized)) {
            Optional<String> inside = JoinedWords.mainWord(language, normalized);
            if (inside.isPresent()) {
                return explain(language, inside.get());
            }
        }
        var candidate = suggestionIndex.exact(language, normalized);
        if (candidate.isPresent() && candidate.get().approved()) {
            return new LexiconMiss(
                    LexiconMissKind.NOT_WRITTEN,
                    candidate.get().headword(),
                    List.of(),
                    LexiconMiss.Generation.APPROVED);
        }
        LexiconMiss miss = explainSpelling(language, normalized);
        if (miss.kind() != LexiconMissKind.NOT_WRITTEN) {
            for (String infinitive : JoinedWords.infinitivesAroundZu(language, normalized)) {
                LexiconMiss verb = explain(language, infinitive);
                if (verb.kind() == LexiconMissKind.NOT_WRITTEN && !startsWithACapital(verb.word())) {
                    return verb;
                }
            }
        }
        if (candidate.isPresent()
                && miss.kind() == LexiconMissKind.NOT_WRITTEN
                && WRITER_LANGUAGES.contains(language)) {
            return new LexiconMiss(miss.kind(), miss.word(), miss.suggestions(), LexiconMiss.Generation.ON_DEMAND);
        }
        Optional<LexiconMiss> abbreviation = anAbbreviationToWrite(language, asWritten(text), miss);
        if (abbreviation.isPresent()) {
            return abbreviation.get();
        }
        return candidate.isPresent()
                ? new LexiconMiss(miss.kind(), miss.word(), miss.suggestions(), miss.generation(), true)
                : miss;
    }

    /**
     * An abbreviation no list of headwords holds can be asked for, in the languages the writers take requests in
     * (the owner, 26 December 2026). The index of spellings calls an abbreviation and a misspelling by one name, so
     * what tells them apart is how the text is written:
     *
     * <ul>
     *   <li>with its points (bzgl., z. Hd.) or around a slash (km/h) it is an abbreviation: no misspelling is
     *       written so. Where the index has the spelling it is a word not written yet; where it does not, the miss
     *       stays "no word we know of", since a reader can type anything with a point after it. Either way the
     *       entry is written under the reader's own writing of it. One part that the index does not have, after a
     *       word it does have, is that word before a full stop (Hause.) and is left alone;
     *   <li>a few letters that the index has with a point after them (a tap in a book sends bzgl for bzgl.) are
     *       that abbreviation, and the entry is written under the spelling with the point;
     *   <li>a few letters the index calls a shortening and has no other way (thx, govt, and a misspelling as short) may be
     *       either. The miss keeps its name and its near spellings, and the reader, who sees the word in its
     *       sentence, may ask for the entry; the writer refuses a misspelling.
     * </ul>
     */
    private Optional<LexiconMiss> anAbbreviationToWrite(String language, String written, LexiconMiss miss) {
        boolean undecided = miss.kind() == LexiconMissKind.SHORTENED_OR_MISSPELLED
                || miss.kind() == LexiconMissKind.UNKNOWN
                || miss.kind() == LexiconMissKind.NOT_WRITTEN;
        if (!WRITER_LANGUAGES.contains(language) || miss.generation() != null || !undecided) {
            return Optional.empty();
        }
        String word = miss.word() == null ? written : miss.word();
        LexiconMissKind shaped =
                miss.kind() == LexiconMissKind.UNKNOWN ? LexiconMissKind.UNKNOWN : LexiconMissKind.NOT_WRITTEN;
        List<LexiconSuggestion> near = shaped == LexiconMissKind.UNKNOWN ? miss.suggestions() : List.of();
        if (LETTERS_AROUND_A_SLASH.matcher(written).matches()) {
            return Optional.of(toWrite(shaped, word, near));
        }
        if (PARTS_WITH_POINTS.matcher(written).matches()) {
            boolean aWordBeforeAFullStop = miss.kind() == LexiconMissKind.UNKNOWN
                    && A_WORD_AND_A_POINT.matcher(written).matches()
                    && inTheIndex(language, written.substring(0, written.length() - 1));
            return aWordBeforeAFullStop ? Optional.empty() : Optional.of(toWrite(shaped, word, near));
        }
        if (A_FEW_LETTERS.matcher(written).matches() && miss.kind() != LexiconMissKind.NOT_WRITTEN) {
            if (inTheIndex(language, written + ".")) {
                return Optional.of(toWrite(LexiconMissKind.NOT_WRITTEN, written + ".", List.of()));
            }
            if (miss.kind() == LexiconMissKind.SHORTENED_OR_MISSPELLED) {
                return Optional.of(toWrite(miss.kind(), written, miss.suggestions()));
            }
        }
        return Optional.empty();
    }

    private static LexiconMiss toWrite(LexiconMissKind kind, String word, List<LexiconSuggestion> suggestions) {
        return new LexiconMiss(kind, word, suggestions, LexiconMiss.Generation.ON_DEMAND);
    }

    /** Whether the index of spellings has exactly this spelling, whatever it calls it. */
    private boolean inTheIndex(String language, String spelling) {
        String normalized = WordNormalizer.normalize(spelling);
        return spellingStore.find(language, normalized).stream()
                .anyMatch(found -> found.spelling().equals(normalized));
    }

    private LexiconMiss explainSpelling(String language, String normalized) {
        Optional<Spelling> found =
                spellingStore.find(language, normalized).stream().findFirst();
        if (found.isEmpty()) {
            return new LexiconMiss(LexiconMissKind.UNKNOWN, null, near(language, normalized, SHORTEST_CORRECTED));
        }
        Spelling spelling = found.get();
        String unfit = spelling.unfit();
        if (unfit == null || WRITABLE_AS_IT_IS.contains(unfit)) {
            return notWritten(spelling.word() == null ? spelling.spelling() : spelling.word());
        }
        return switch (unfit) {
            case SpellingStore.UNFIT_FORM -> ofAForm(language, spelling);
            case SpellingStore.UNFIT_NAME -> new LexiconMiss(LexiconMissKind.NAME, null, List.of());
            case SpellingStore.UNFIT_SHORTENED ->
                new LexiconMiss(
                        LexiconMissKind.SHORTENED_OR_MISSPELLED,
                        null,
                        near(language, normalized, SHORTEST_MISSPELLING));
            case SpellingStore.UNFIT_FRAGMENT -> new LexiconMiss(LexiconMissKind.FRAGMENT, null, List.of());
            default -> notWritten(spelling.spelling());
        };
    }

    /**
     * A form whose word has no entry. The dictionary holds the frequent words, so when the same letters with a
     * capital are a name (paris, a form of the rare pari; alpes), the reader meant the name. Otherwise the first of
     * its words worth an entry is the word to write.
     */
    private LexiconMiss ofAForm(String language, Spelling form) {
        if (form.nameWithACapital()) {
            return new LexiconMiss(LexiconMissKind.NAME, null, List.of());
        }
        boolean ofAName = false;
        List<String> words = form.lemmas().stream()
                .flatMap(lemma -> {
                    List<String> behind = wordsBehind(language, lemma);
                    return behind.isEmpty() ? Stream.of(lemma) : behind.stream();
                })
                .toList();
        for (String lemma : words) {
            String unfit = spellingStore.find(language, WordNormalizer.normalize(lemma)).stream()
                    .findFirst()
                    .map(Spelling::unfit)
                    .orElse(null);
            if (unfit == null || WRITABLE_AS_IT_IS.contains(unfit)) {
                return notWritten(lemma);
            }
            ofAName |= SpellingStore.UNFIT_NAME.equals(unfit);
        }
        return ofAName
                ? new LexiconMiss(LexiconMissKind.NAME, null, List.of())
                : new LexiconMiss(
                        LexiconMissKind.UNKNOWN,
                        null,
                        near(language, WordNormalizer.normalize(form.spelling()), SHORTEST_CORRECTED));
    }

    private static LexiconMiss notWritten(String word) {
        return new LexiconMiss(LexiconMissKind.NOT_WRITTEN, word, List.of());
    }

    /**
     * The entries spelled nearly like the word: those the fewest edits away and no others, the commoner word first.
     * Two letters changed about count as one edit, as a typing hand makes them (recieve, receive). A word shorter
     * than {@code shortest} is offered none.
     */
    private List<LexiconSuggestion> near(String language, String normalized, int shortest) {
        int length = normalized.codePointCount(0, normalized.length());
        if (length < shortest || normalized.chars().anyMatch(Character::isWhitespace)) {
            return List.of();
        }
        int allowed = length >= TWO_EDITS_FROM ? 2 : 1;
        record Scored(Near near, int edits) {}
        List<Scored> scored = spellingStore.near(language, normalized, 2).stream()
                .map(near ->
                        new Scored(near, EditDistance.between(normalized, WordNormalizer.normalize(near.headword()))))
                .filter(candidate -> candidate.edits() > 0 && candidate.edits() <= allowed)
                .toList();
        int fewest = scored.stream().mapToInt(Scored::edits).min().orElse(0);
        return scored.stream()
                .filter(candidate -> candidate.edits() == fewest)
                .sorted(Comparator.comparing(
                        candidate -> candidate.near().zipf(), Comparator.nullsLast(Comparator.reverseOrder())))
                .limit(SUGGESTIONS)
                .map(candidate -> new LexiconSuggestion(
                        candidate.near().headword(),
                        candidate.near().pos(),
                        null,
                        null,
                        candidate.near().zipf() == null
                                ? null
                                : candidate.near().zipf().doubleValue()))
                .toList();
    }

    private List<Lexeme> entriesOf(String language, List<String> lemmas) {
        if (lemmas.isEmpty()) {
            return List.of();
        }
        return lexemeRepository.findByLanguageAndWordIn(
                language, lemmas.stream().map(WordNormalizer::normalize).toList());
    }

    /** The reader's word as a form of the lexeme, for a form the entry does not list; it is never stored. */
    private static LexemeForm formNoEntryLists(Lexeme lexeme, String spelling) {
        LexemeForm form = new LexemeForm();
        form.setLexeme(lexeme);
        form.setLanguage(lexeme.getLanguage());
        form.setForm(spelling);
        form.setNormalizedForm(spelling);
        return form;
    }

    /** Languages other than {@code excludedLanguage} whose lexicon answers for {@code text}, best match first. */
    public List<String> matchingLanguages(String excludedLanguage, String text) {
        String normalized = WordNormalizer.normalize(text);
        if (normalized.isEmpty()) {
            return List.of();
        }
        return lexemeRepository.findMatchingLanguages(excludedLanguage, normalized);
    }

    /** Up to {@code limit} headwords beginning with {@code prefix}, glossed in {@code fluent} where the entry can. */
    public List<LexiconSuggestion> suggest(String language, String prefix, String fluent, int limit) {
        var direct = suggestions(language, prefix, fluent, limit, false, true);
        var parsed = Infinitive.parse(language, prefix);
        List<LexiconSuggestion> alternatives;
        if (parsed.isPresent()) {
            var infinitive = parsed.get();
            String bare = infinitive.bare();
            if (bare.length() < 2) return direct;
            alternatives = suggestions(language, bare, fluent, limit, true, startsWithVerb(language, bare)).stream()
                    .map(verb -> new LexiconSuggestion(
                            infinitive.marker() + " " + verb.headword(),
                            verb.pos(),
                            verb.gender(),
                            verb.gloss(),
                            verb.zipf()))
                    .toList();
        } else {
            String written = asWritten(prefix);
            int space = written.indexOf(' ');
            if (space <= 0) return direct;
            String first = written.substring(0, space);
            alternatives = basePhrases(language, written)
                    .flatMap(base -> usage.completions(language, prefixPattern(base), limit).stream())
                    .map(phrase -> new LexiconSuggestion(
                            first + phrase.substring(phrase.indexOf(' ')), null, null, null, null))
                    .distinct()
                    .limit(limit)
                    .toList();
        }
        if (alternatives.isEmpty()) return direct;
        Map<String, LexiconSuggestion> rows = new LinkedHashMap<>();
        direct.forEach(row -> rows.put(WordNormalizer.normalize(row.headword()), row));
        for (var verb : alternatives) {
            rows.merge(
                    WordNormalizer.normalize(verb.headword()),
                    verb,
                    (existing, fallback) -> "SERVED_BY_LEXICON".equals(existing.availability()) ? existing : fallback);
        }
        String exact = WordNormalizer.normalize(prefix);
        return rows.entrySet().stream()
                .sorted(Comparator.comparing(row -> !row.getKey().equals(exact)))
                .limit(limit)
                .map(Map.Entry::getValue)
                .toList();
    }

    private static String prefixPattern(String prefix) {
        return WordNormalizer.normalize(prefix).replaceAll("([\\\\%_])", "\\\\$1") + "%";
    }

    private List<LexiconSuggestion> suggestions(
            String language, String prefix, String fluent, int limit, boolean verbsOnly, boolean includeUsage) {
        return lexemeRepository
                .suggest(
                        language,
                        prefixPattern(prefix),
                        WordNormalizer.normalize(prefix),
                        fluent,
                        limit,
                        verbsOnly,
                        includeUsage)
                .stream()
                .map(row -> new LexiconSuggestion(
                        row.getHeadword(),
                        row.getPos(),
                        row.getGender(),
                        row.getGloss(),
                        row.getZipf() == null ? null : row.getZipf().doubleValue(),
                        row.getAvailability()))
                .toList();
    }

    /** Every clip of these lexemes in one query, by pronunciation, so the mapper never asks per pronunciation. */
    /**
     * Words said like the lexemes the reader's word names directly, by lexeme, with the varieties that say them
     * alike. A lexeme reached through one of its forms gets none: saw sounds like nothing see does.
     */
    private Map<UUID, List<HomophoneView>> homophonesOf(Map<Lexeme, LexemeForm> matches) {
        List<UUID> named = matches.entrySet().stream()
                .filter(match -> match.getValue() == null)
                .map(match -> match.getKey().getId())
                .toList();
        if (named.isEmpty()) {
            return Map.of();
        }
        record Word(String lexeme, String lemma, String pos) {}
        Map<Word, List<String>> varieties = new LinkedHashMap<>();
        for (LexemeRepository.SpokenAlike row : lexemeRepository.findSpokenAlike(named)) {
            varieties
                    .computeIfAbsent(new Word(row.getLexeme(), row.getLemma(), row.getPos()), word -> new ArrayList<>())
                    .add(row.getVariety());
        }
        Map<UUID, List<HomophoneView>> homophones = new LinkedHashMap<>();
        varieties.forEach((word, said) -> homophones
                .computeIfAbsent(UUID.fromString(word.lexeme()), lexeme -> new ArrayList<>())
                .add(new HomophoneView(word.lemma(), word.pos(), List.copyOf(said))));
        return homophones;
    }

    private Map<UUID, List<AudioClip>> clipsOf(Collection<Lexeme> lexemes) {
        List<UUID> ids = lexemes.stream().map(Lexeme::getId).toList();
        return clipRepository.findByLexemeIds(ids).stream()
                .collect(Collectors.groupingBy(clip -> clip.getPronunciation().getId()));
    }
}
