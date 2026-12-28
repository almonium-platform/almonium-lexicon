package com.almonium.lexicon.dto.response;

import java.util.List;

/** Each example names its base explicitly, including spelling changes. */
public record AffixEntry(
        String language,
        String form,
        String kind,
        List<AffixPattern> patterns,
        String caution,
        List<Variant> variants) {
    public record Variant(String form, String when) {}

    public record AffixPattern(
            String baseClass,
            String resultClass,
            String meaning,
            String productivity,
            List<AffixExample> examples,
            String level) {}

    public record AffixExample(String base, String word, String gloss, boolean baseAvailable, boolean wordAvailable) {}
}
