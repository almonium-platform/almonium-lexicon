package com.almonium.lexicon.model.enums;

/** How a reader's request for an entry that is not written stands. */
public enum WantedState {
    /** Waiting for the writer, which takes the oldest request first. */
    QUEUED,
    /** Waiting, and today's allowance of written requests is used up: it is written on a later day. */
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
