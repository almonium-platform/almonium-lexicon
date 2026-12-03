package com.almonium.lexicon.dto.request;

import java.util.List;

/**
 * Some of one language's spellings, of one build of the index. {@code last} closes the build: what an older build
 * held and this one does not is removed.
 */
public record SpellingBatch(String language, String build, List<Row> spellings, boolean last) {

    /** One row of lexicon.spelling, as publish_spellings.py derives it from the gate's index. */
    public record Row(String spelling, String word, String flags, List<String> lemmas, String unfit) {}
}
