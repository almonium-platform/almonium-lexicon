package com.almonium.lexicon.model.enums;

/** Why the dictionary shows nothing for a reader's word. */
public enum LexiconMissKind {
    /** A word of the language, or a form of one, that has no entry yet. */
    NOT_WRITTEN,
    /** The name of a person, a place or a firm; the dictionary holds none. */
    NAME,
    /** An abbreviation or a misspelling of another word. */
    SHORTENED_OR_MISSPELLED,
    /** A letter, a sign or a piece of a word. */
    FRAGMENT,
    /** Nothing the dictionary or its sources know. */
    UNKNOWN
}
