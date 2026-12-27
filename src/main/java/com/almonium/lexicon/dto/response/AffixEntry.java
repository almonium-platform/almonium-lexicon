package com.almonium.lexicon.dto.response;

import java.util.List;

/** An editorial pattern for making words. Each example names its base explicitly, including spelling changes. */
public record AffixEntry(String language, String form, String kind, List<AffixPattern> patterns, String caution) {
    public record AffixPattern(
            String baseClass, String resultClass, String meaning, String productivity, List<AffixExample> examples) {}

    public record AffixExample(String base, String word, String gloss) {}
}
