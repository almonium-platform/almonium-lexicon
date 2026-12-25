package com.almonium.lexicon.service;

import com.almonium.lexicon.dto.response.LexiconMiss;
import com.almonium.lexicon.dto.response.Wanted;
import com.almonium.lexicon.model.enums.WantedState;
import com.almonium.lexicon.repository.WantedWordStore;
import com.almonium.lexicon.repository.WantedWordStore.Taken;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The entries readers are waiting for. A word a reader looked up that the dictionary would write and has not is
 * put on a list, once however many readers and backends ask; the studio's writer takes the oldest, writes its
 * entry and publishes it, and the publication closes the request. Nothing here limits how many are written in a
 * day (the owner had the daily allowance removed on 5 December 2026): every word on the list is one the dictionary
 * would write in its list's turn anyway, and the writer's own places and the studio's gateway are what hold it.
 */
@Service
@Transactional
public class WantedWords {
    private static final int FAILURE_LENGTH = 500;

    private final LexiconLookupService lookup;
    private final WantedWordStore store;
    private final WantedSignal signal;
    private final Duration writingTime;

    public WantedWords(
            LexiconLookupService lookup,
            WantedWordStore store,
            WantedSignal signal,
            @Value("${app.lexicon.wanted.writing-time}") Duration writingTime) {
        this.lookup = lookup;
        this.store = store;
        this.signal = signal;
        this.writingTime = writingTime;
    }

    /** Asks for the entry {@code text} lacks to be written and says how the request stands. */
    public Wanted want(String language, String text) {
        return request(language, text, false);
    }

    public Wanted requestEntry(String language, String text) {
        return request(language, text, true);
    }

    private Wanted request(String language, String text, boolean explicit) {
        Instant now = Instant.now();
        if (lookup.lookup(language, text).isPresent()) {
            return new Wanted(text, WantedState.WRITTEN);
        }
        LexiconMiss miss = lookup.explain(language, text);
        if (miss.generation() != LexiconMiss.Generation.APPROVED
                && !(explicit && miss.generation() == LexiconMiss.Generation.ON_DEMAND)) {
            return new Wanted(null, WantedState.NOT_WANTED);
        }
        String word = miss.word();
        var state = store.ask(language, word, WordNormalizer.normalize(word), now);
        if (WantedWordStore.WAITING.equals(state.state()) && state.phase() == null) {
            signal.workAvailable();
        }
        return told(language, text, word, state);
    }

    /** How the request for {@code text}'s entry stands, asking for nothing: a word never asked for is not wanted. */
    @Transactional(readOnly = true)
    public Wanted standing(String language, String text) {
        if (lookup.lookup(language, text).isPresent()) {
            return new Wanted(text, WantedState.WRITTEN);
        }
        LexiconMiss miss = lookup.explain(language, text);
        // a word to write, or an abbreviation a reader may ask for, has the word its entry would be written under
        if (miss.word() == null) {
            return new Wanted(null, WantedState.NOT_WANTED);
        }
        String word = miss.word();
        return store.state(language, WordNormalizer.normalize(word))
                .map(state -> told(language, text, word, state))
                .orElseGet(() -> new Wanted(null, WantedState.NOT_WANTED));
    }

    /**
     * What a reader is told of a request in this state. The entry was looked for before the state was read, so a
     * word published between the two reads as written with no entry found: it is looked for once more before that
     * is believed (a reader woken by another word's publication met exactly this, 5 December 2026). The
     * publication and the state are one transaction, so the second look sees the entry.
     */
    private Wanted told(String language, String text, String word, WantedWordStore.Status state) {
        return switch (state.state()) {
            case WantedWordStore.WRITING -> new Wanted(word, WantedState.WRITING, state.phase(), state.draft());
            case WantedWordStore.FAILED -> new Wanted(word, WantedState.FAILED);
            case WantedWordStore.WRITTEN ->
                lookup.lookup(language, text).isPresent()
                        ? new Wanted(text, WantedState.WRITTEN)
                        // Its entry is published and this spelling still finds none: there is nothing to wait for.
                        : new Wanted(word, WantedState.FAILED);
            default -> new Wanted(word, WantedState.QUEUED, state.phase() == null ? "QUEUED" : state.phase());
        };
    }

    /** Whether any word waits for a writer. */
    @Transactional(readOnly = true)
    public boolean anyWaiting() {
        return store.anyWaiting(Instant.now().minus(writingTime));
    }

    /** The oldest requests, for a writer that will publish their entries. */
    public List<Taken> take(int limit) {
        Instant now = Instant.now();
        Instant stale = now.minus(writingTime);
        var taken = store.take(limit, stale, now);
        taken.forEach(word -> signal.wordChanged(word.language(), word.word()));
        return taken;
    }

    /** The writer could not write the word; false when it was not this writer's to refuse. */
    public boolean failed(UUID id, String reason) {
        String failure = reason == null || reason.isBlank() ? "no reason given" : reason.strip();
        var recorded =
                store.failed(id, failure.substring(0, Math.min(FAILURE_LENGTH, failure.length())), Instant.now());
        recorded.ifPresent(word -> signal.wordChanged(word.language(), word.word()));
        return recorded.isPresent();
    }

    public boolean defer(UUID id, String reason) {
        String why = reason == null ? "" : reason;
        var recorded = store.defer(id, why.substring(0, Math.min(FAILURE_LENGTH, why.length())));
        recorded.ifPresent(word -> signal.wordChanged(word.language(), word.word()));
        return recorded.isPresent();
    }

    public boolean progress(UUID id, String phase) {
        var recorded = store.progress(id, phase);
        recorded.ifPresent(word -> signal.wordChanged(word.language(), word.word()));
        return recorded.isPresent();
    }

    public boolean draft(UUID id, int sequence, List<Wanted.DraftSense> senses) {
        var recorded = store.draft(id, sequence, senses);
        recorded.ifPresent(word -> signal.wordChanged(word.language(), word.word()));
        return recorded.isPresent();
    }

    /** An entry was published under this headword: whoever waited for it has it. */
    public void written(String language, String headword) {
        store.written(language, WordNormalizer.normalize(headword), Instant.now());
        signal.wordChanged(language, headword);
    }
}
