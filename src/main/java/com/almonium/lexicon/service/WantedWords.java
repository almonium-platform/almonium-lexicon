package com.almonium.lexicon.service;

import com.almonium.lexicon.dto.response.LexiconMiss;
import com.almonium.lexicon.dto.response.Wanted;
import com.almonium.lexicon.model.enums.LexiconMissKind;
import com.almonium.lexicon.model.enums.WantedState;
import com.almonium.lexicon.repository.WantedWordStore;
import com.almonium.lexicon.repository.WantedWordStore.Taken;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The entries readers are waiting for. A word a reader looked up that the dictionary would write and has not is
 * put on a list, once however many readers and backends ask; the studio's writer takes the oldest, writes its
 * entry and publishes it, and the publication closes the request. No more than a day's allowance is handed out in a
 * day, so that a flood of lookups cannot spend without limit: the rest wait for the next day.
 */
@Service
@Transactional
public class WantedWords {
    /** A word handed out this many times without an entry or a refusal coming back is given up. */
    static final int ATTEMPTS = 3;

    private static final int FAILURE_LENGTH = 500;

    private final LexiconLookupService lookup;
    private final WantedWordStore store;
    private final WantedSignal signal;
    private final int dailyAllowance;
    private final Duration writingTime;

    public WantedWords(
            LexiconLookupService lookup,
            WantedWordStore store,
            WantedSignal signal,
            @Value("${app.lexicon.wanted.daily-allowance}") int dailyAllowance,
            @Value("${app.lexicon.wanted.writing-time}") Duration writingTime) {
        this.lookup = lookup;
        this.store = store;
        this.signal = signal;
        this.dailyAllowance = dailyAllowance;
        this.writingTime = writingTime;
    }

    /** Asks for the entry {@code text} lacks to be written and says how the request stands. */
    public Wanted want(String language, String text) {
        Instant now = Instant.now();
        if (lookup.lookup(language, text).isPresent()) {
            return new Wanted(text, WantedState.WRITTEN);
        }
        LexiconMiss miss = lookup.explain(language, text);
        if (miss.kind() != LexiconMissKind.NOT_WRITTEN || miss.word() == null) {
            return new Wanted(null, WantedState.NOT_WANTED);
        }
        String word = miss.word();
        String state = store.ask(language, word, WordNormalizer.normalize(word), now);
        if (WantedWordStore.WAITING.equals(state)) {
            signal.changed();
        }
        return told(language, text, word, state, now);
    }

    /** How the request for {@code text}'s entry stands, asking for nothing: a word never asked for is not wanted. */
    @Transactional(readOnly = true)
    public Wanted standing(String language, String text) {
        if (lookup.lookup(language, text).isPresent()) {
            return new Wanted(text, WantedState.WRITTEN);
        }
        LexiconMiss miss = lookup.explain(language, text);
        if (miss.kind() != LexiconMissKind.NOT_WRITTEN || miss.word() == null) {
            return new Wanted(null, WantedState.NOT_WANTED);
        }
        String word = miss.word();
        Instant now = Instant.now();
        return store.state(language, WordNormalizer.normalize(word))
                .map(state -> told(language, text, word, state, now))
                .orElseGet(() -> new Wanted(null, WantedState.NOT_WANTED));
    }

    /**
     * What a reader is told of a request in this state. The entry was looked for before the state was read, so a
     * word published between the two reads as written with no entry found: it is looked for once more before that
     * is believed (a reader woken by another word's publication met exactly this, 5 December 2026). The
     * publication and the state are one transaction, so the second look sees the entry.
     */
    private Wanted told(String language, String text, String word, String state, Instant now) {
        return switch (state) {
            case WantedWordStore.WRITING -> new Wanted(word, WantedState.WRITING);
            case WantedWordStore.FAILED -> new Wanted(word, WantedState.FAILED);
            case WantedWordStore.WRITTEN ->
                lookup.lookup(language, text).isPresent()
                        ? new Wanted(text, WantedState.WRITTEN)
                        // Its entry is published and this spelling still finds none: there is nothing to wait for.
                        : new Wanted(word, WantedState.FAILED);
            default -> new Wanted(word, leftToday(now) > 0 ? WantedState.QUEUED : WantedState.LATER);
        };
    }

    /** The oldest requests, for a writer that will publish their entries; no more than today's allowance leaves. */
    public List<Taken> take(int limit) {
        Instant now = Instant.now();
        Instant stale = now.minus(writingTime);
        store.giveUpStale(stale, ATTEMPTS, now);
        int allowed = Math.min(limit, leftToday(now));
        return allowed <= 0 ? List.of() : store.take(allowed, stale, now);
    }

    /** The writer could not write the word; false when it was not this writer's to refuse. */
    public boolean failed(UUID id, String reason) {
        String failure = reason == null || reason.isBlank() ? "no reason given" : reason.strip();
        boolean recorded = store.failed(
                id, failure.length() > FAILURE_LENGTH ? failure.substring(0, FAILURE_LENGTH) : failure, Instant.now());
        signal.changed();
        return recorded;
    }

    /** An entry was published under this headword: whoever waited for it has it. */
    public void written(String language, String headword) {
        store.written(language, WordNormalizer.normalize(headword), Instant.now());
        signal.changed();
    }

    private int leftToday(Instant now) {
        Instant midnight =
                LocalDate.ofInstant(now, ZoneOffset.UTC).atStartOfDay().toInstant(ZoneOffset.UTC);
        return Math.max(0, dailyAllowance - store.takenSince(midnight));
    }
}
