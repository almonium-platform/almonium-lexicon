package com.almonium.lexicon.service;

import java.time.Duration;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Tells whoever waits that something on the list of wanted words changed: a word was asked for, an entry was
 * published, a writer gave one up. A writer's held request and a reader's held question wait on it, so neither
 * asks on a timer. It lives in this process: the dictionary is one instance, and during a rollout the waiter on
 * the other slot is only as late as its own time limit, after which it looks again.
 */
@Component
public class WantedSignal {
    private long changes;

    /** How many changes there have been; read before looking, so that a change during the look is not missed. */
    public synchronized long seen() {
        return changes;
    }

    /** Wakes the waiters once the change can be read: after the transaction that makes it, or at once. */
    public void changed() {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    wake();
                }
            });
        } else {
            wake();
        }
    }

    /**
     * Waits for a change after the {@code seen} one, no longer than {@code atMost}; returns the count to wait on
     * next. A waiter that is interrupted stops waiting and keeps its interruption.
     */
    public synchronized long after(long seen, Duration atMost) {
        long until = System.nanoTime() + atMost.toNanos();
        while (changes == seen) {
            long left = until - System.nanoTime();
            if (left <= 0) {
                break;
            }
            try {
                wait(Math.max(1, left / 1_000_000));
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        return changes;
    }

    private synchronized void wake() {
        changes++;
        notifyAll();
    }
}
