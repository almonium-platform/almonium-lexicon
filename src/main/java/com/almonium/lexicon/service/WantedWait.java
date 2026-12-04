package com.almonium.lexicon.service;

import com.almonium.lexicon.dto.response.Wanted;
import com.almonium.lexicon.model.enums.WantedState;
import com.almonium.lexicon.repository.WantedWordStore.Taken;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.Semaphore;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

/**
 * Holds a request open until what it asks about happens: a writer's until a word is wanted, a reader's until the
 * word it waits for is written. No transaction is open while it waits, so no database connection is held.
 */
@Service
@RequiredArgsConstructor
public class WantedWait {
    /** The longest one request is held; whoever waits longer asks again. */
    public static final Duration LONGEST = Duration.ofSeconds(25);

    /** Requests held at once; past it a question is answered as it stands, and its asker asks again. */
    private static final int HELD_AT_ONCE = 100;

    private final WantedWords words;
    private final WantedSignal signal;
    private final Semaphore held = new Semaphore(HELD_AT_ONCE);

    /** The oldest wanted words, waited for up to {@code atMost} when none is wanted now. */
    public List<Taken> take(int limit, Duration atMost) {
        long until = System.nanoTime() + shorter(atMost).toNanos();
        long seen = signal.seen();
        List<Taken> taken = words.take(limit);
        while (taken.isEmpty()
                && until - System.nanoTime() > 0
                && !Thread.currentThread().isInterrupted()) {
            seen = signal.after(seen, Duration.ofNanos(until - System.nanoTime()));
            taken = words.take(limit);
        }
        return taken;
    }

    /** How the request for {@code text}'s entry stands, waited on up to {@code atMost} while it is not settled. */
    public Wanted standing(String language, String text, Duration atMost) {
        long until = System.nanoTime() + shorter(atMost).toNanos();
        long seen = signal.seen();
        Wanted wanted = words.standing(language, text);
        if (!unsettled(wanted) || until - System.nanoTime() <= 0 || !held.tryAcquire()) {
            return wanted;
        }
        try {
            while (unsettled(wanted)
                    && until - System.nanoTime() > 0
                    && !Thread.currentThread().isInterrupted()) {
                seen = signal.after(seen, Duration.ofNanos(until - System.nanoTime()));
                wanted = words.standing(language, text);
            }
            return wanted;
        } finally {
            held.release();
        }
    }

    private static boolean unsettled(Wanted wanted) {
        return wanted.state() == WantedState.QUEUED || wanted.state() == WantedState.WRITING;
    }

    private static Duration shorter(Duration atMost) {
        if (atMost == null || atMost.isNegative()) {
            return Duration.ZERO;
        }
        return atMost.compareTo(LONGEST) > 0 ? LONGEST : atMost;
    }
}
