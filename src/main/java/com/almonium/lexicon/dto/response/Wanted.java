package com.almonium.lexicon.dto.response;

import com.almonium.lexicon.model.enums.WantedState;

/**
 * A reader's request for an entry the dictionary lacks. {@code word} is the word the entry is written under (flânerie
 * for flâneries), null when the dictionary writes no entry for what was asked.
 */
public record Wanted(String word, WantedState state, String phase) {
    public Wanted(String word, WantedState state) {
        this(word, state, null);
    }
}
