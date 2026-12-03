package com.almonium.lexicon.dto.response;

/** How many spellings a batch stored, and how many an older build's were removed when it closed the build. */
public record SpellingBatchResult(int stored, int retired) {}
