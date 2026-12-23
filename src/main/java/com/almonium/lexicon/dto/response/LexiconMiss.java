package com.almonium.lexicon.dto.response;

import com.almonium.lexicon.model.enums.LexiconMissKind;
import java.util.List;

/**
 * Why a reader's word has no entry. {@code word} is the word an entry would be written under when the kind is
 * {@code NOT_WRITTEN}: the spelling itself, or the word it is a form of (flâneries, flânerie). {@code suggestions}
 * are entries the dictionary does have that are spelled nearly alike, the likeliest first; they are offered and
 * never applied.
 */
public record LexiconMiss(
        LexiconMissKind kind,
        String word,
        List<LexiconSuggestion> suggestions,
        Generation generation,
        boolean suggestionIndexed) {
    public LexiconMiss(LexiconMissKind kind, String word, List<LexiconSuggestion> suggestions, Generation generation) {
        this(kind, word, suggestions, generation, generation != null);
    }

    public enum Generation {
        APPROVED,
        ON_DEMAND
    }

    public LexiconMiss(LexiconMissKind kind, String word, List<LexiconSuggestion> suggestions) {
        this(kind, word, suggestions, null);
    }
}
