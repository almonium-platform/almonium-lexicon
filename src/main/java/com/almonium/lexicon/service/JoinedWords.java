package com.almonium.lexicon.service;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Two words written as one, which no list of spellings can hold in full: a German infinitive around its zu
 * (einzusteigen) and a French or Italian word behind a shortened one (l'homme, all'iniziativa). It only says which
 * word is inside; whether that word exists is for the caller to look up.
 */
final class JoinedWords {
    private static final String ZU = "zu";
    private static final int SHORTEST_PARTICLE = 2;
    private static final int SHORTEST_VERB = 3;

    /**
     * What stands before the apostrophe, and the word it is short for where that word says more than a pronoun, an
     * article or "is" behind it (lorsqu'ils is looked up as lorsque), or "" where it never does. A closed list: the
     * name O'Brien and the English don't are no French or Italian words joined.
     */
    private static final Map<String, Map<String, String>> SHORTENED = Map.of(
            "fr",
            Map.ofEntries(
                    Map.entry("l", ""),
                    Map.entry("d", ""),
                    Map.entry("j", ""),
                    Map.entry("m", ""),
                    Map.entry("t", ""),
                    Map.entry("s", ""),
                    Map.entry("c", ""),
                    Map.entry("n", ""),
                    Map.entry("qu", "que"),
                    Map.entry("jusqu", "jusque"),
                    Map.entry("lorsqu", "lorsque"),
                    Map.entry("puisqu", "puisque"),
                    Map.entry("quoiqu", "quoique")),
            "it",
            Map.ofEntries(
                    Map.entry("l", ""),
                    Map.entry("un", ""),
                    Map.entry("d", ""),
                    Map.entry("c", ""),
                    Map.entry("m", ""),
                    Map.entry("t", ""),
                    Map.entry("s", ""),
                    Map.entry("v", ""),
                    Map.entry("n", ""),
                    Map.entry("gl", ""),
                    Map.entry("all", ""),
                    Map.entry("dall", ""),
                    Map.entry("dell", ""),
                    Map.entry("nell", ""),
                    Map.entry("sull", ""),
                    Map.entry("coll", ""),
                    Map.entry("quell", ""),
                    Map.entry("quest", ""),
                    Map.entry("bell", ""),
                    Map.entry("sant", ""),
                    Map.entry("nessun", ""),
                    Map.entry("tutt", ""),
                    Map.entry("anch", "anche"),
                    Map.entry("com", "come"),
                    Map.entry("cos", "cosa"),
                    Map.entry("dov", "dove"),
                    Map.entry("quand", "quando"),
                    Map.entry("quant", "quanto"),
                    Map.entry("senz", "senza")));

    private static final Map<String, Set<String>> SAYS_LITTLE = Map.of(
            "fr", Set.of("il", "ils", "elle", "elles", "on", "un", "une", "en", "y", "à", "a", "au", "aux"),
            "it",
                    Set.of(
                            "è", "era", "erano", "io", "egli", "ella", "esso", "essa", "essi", "esse", "un", "una",
                            "uno"));

    private JoinedWords() {}

    /** The word to look up for one with an apostrophe in it, or nothing when it is not two words joined. */
    static Optional<String> mainWord(String language, String normalized) {
        String plain =
                normalized.replace('\u2019', '\'').replace('\u2018', '\'').replace('\u02bc', '\'');
        int apostrophe = plain.indexOf('\'');
        if (apostrophe < 1 || apostrophe == plain.length() - 1) {
            return Optional.empty();
        }
        String shortened = SHORTENED.getOrDefault(language, Map.of()).get(plain.substring(0, apostrophe));
        if (shortened == null) {
            return Optional.empty();
        }
        String behind = plain.substring(apostrophe + 1);
        boolean saysLittle = SAYS_LITTLE.get(language).contains(behind);
        return Optional.of(saysLittle && !shortened.isEmpty() ? shortened : behind);
    }

    /** What is left of a German word when a zu inside it is taken out, once for each zu: einsteigen of einzusteigen. */
    static List<String> infinitivesAroundZu(String language, String normalized) {
        List<String> infinitives = new ArrayList<>();
        if (!"de".equals(language) || !normalized.endsWith("n")) {
            return infinitives;
        }
        for (int at = normalized.indexOf(ZU, SHORTEST_PARTICLE); at >= 0; at = normalized.indexOf(ZU, at + 1)) {
            String verb = normalized.substring(at + ZU.length());
            if (verb.length() >= SHORTEST_VERB) {
                infinitives.add(normalized.substring(0, at) + verb);
            }
        }
        return infinitives;
    }
}
