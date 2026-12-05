package com.almonium.lexicon.model.enums;

/** How a reader's request for an entry that is not written stands. */
public enum WantedState {
    /** Waiting for the writer, which takes the oldest request first. */
    QUEUED,
    /**
     * Not answered since 5 December 2026, when the daily allowance it stood for was removed. It stays in the
     * contract: the clients show its wording themselves when a wait outlasts their five minutes.
     */
    LATER,
    /** The writer has taken it; the entry is being written. */
    WRITING,
    /** Its entry is published. */
    WRITTEN,
    /** The writer tried and gave up; it waits for the ordinary writers. */
    FAILED,
    /** Not a word the dictionary writes: a name, a misspelling, a fragment, or nothing its sources know. */
    NOT_WANTED
}
