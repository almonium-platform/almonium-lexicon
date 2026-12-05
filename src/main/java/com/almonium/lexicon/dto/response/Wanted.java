package com.almonium.lexicon.dto.response;

import com.almonium.lexicon.model.enums.WantedState;
import java.util.List;

/**
 * A reader's request for an entry the dictionary lacks. {@code word} is the word the entry is written under (flânerie
 * for flâneries), null when the dictionary writes no entry for what was asked.
 */
public record Wanted(String word, WantedState state, String phase, Draft draft) {
    public Wanted(String word, WantedState state) {
        this(word, state, null);
    }

    public Wanted(String word, WantedState state, String phase) {
        this(word, state, phase, null);
    }

    public boolean matchesObservation(String after) {
        String current = phase == null ? state.name() : phase;
        return after.equals(draft == null ? current : current + "/" + draft.revision());
    }

    public record Draft(String revision, List<DraftSense> senses) {}

    public record DraftSense(String definition, String example) {}
}
