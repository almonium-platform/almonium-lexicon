package com.almonium.lexicon.dto.response;

import java.time.Instant;
import java.util.Map;

/**
 * One published version of an entry as far as one sense goes. {@code sense} is the sense as published there (with
 * its lexeme's lemma and pos), null when the version no longer had it; {@code retiredTowards} is set only on the
 * version that dropped it, and is "": an entry names no successor for a sense it retires.
 */
public record SenseVersion(
        String language,
        String headword,
        int version,
        String writer,
        Instant builtAt,
        Map<String, Object> sense,
        String retiredTowards) {}
