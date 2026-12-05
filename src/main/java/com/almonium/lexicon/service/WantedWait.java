package com.almonium.lexicon.service;

import com.almonium.lexicon.dto.response.Wanted;
import com.almonium.lexicon.model.enums.WantedState;
import java.time.Duration;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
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

    /**
     * Whether a word waits for a writer, waited for up to {@code atMost} when none does. It hands out nothing: a
     * request held for seconds can outlive whoever sent it, and a word handed to a writer that is gone is written
     * by nobody until its taking goes stale (a writer restarted twenty seconds before a reader's word met exactly
     * this, 5 December 2026). The writer takes its words in a request of their own, answered at once.
     */
    public boolean wanted(Duration atMost) {
        long until = System.nanoTime() + shorter(atMost).toNanos();
        long seen = signal.seen();
        boolean waiting = words.anyWaiting();
        while (!waiting
                && until - System.nanoTime() > 0
                && !Thread.currentThread().isInterrupted()) {
            seen = signal.after(seen, Duration.ofNanos(until - System.nanoTime()));
            waiting = words.anyWaiting();
        }
        return waiting;
    }

    /** How the request for {@code text}'s entry stands, waited on up to {@code atMost} while it is not settled. */
    public Wanted standing(String language, String text, Duration atMost) {
        return standing(language, text, atMost, null);
    }

    public Wanted standing(String language, String text, Duration atMost, String phase) {
        long until = System.nanoTime() + shorter(atMost).toNanos();
        Wanted wanted = words.standing(language, text);
        if (phase != null
                && !phase.equals(wanted.phase() == null ? wanted.state().name() : wanted.phase())) return wanted;
        if (!unsettled(wanted) || until - System.nanoTime() <= 0 || !held.tryAcquire()) return wanted;
        String word = wanted.word();
        var latch = signal.subscribe(language, word);
        try {
            // Close the race between resolving the canonical headword and subscribing.
            var previous = wanted;
            wanted = words.standing(language, text);
            if (unsettled(wanted)
                    && previous.equals(wanted)
                    && latch.await(Math.max(0, until - System.nanoTime()), TimeUnit.NANOSECONDS)) {
                return words.standing(language, text);
            }
            return wanted;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return wanted;
        } finally {
            signal.unsubscribe(language, word, latch);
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
