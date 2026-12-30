package com.almonium.lexicon.service;

import java.util.Map;
import java.util.Optional;

/** One standalone infinitive marker, never a letter prefix or a preposition guessed from another language. */
record Infinitive(String marker, String bare) {
    private static final Map<String, String> MARKERS =
            Map.of("en", "to", "de", "zu", "nl", "te", "sv", "att", "da", "at", "no", "å", "is", "að", "ro", "a");

    static Optional<Infinitive> parse(String language, String text) {
        String marker = MARKERS.get(language);
        if (marker == null) return Optional.empty();
        String written = java.text.Normalizer.normalize(text.strip(), java.text.Normalizer.Form.NFC);
        int end = marker.length();
        if (written.length() <= end
                || !written.regionMatches(true, 0, marker, 0, end)
                || !Character.isWhitespace(written.charAt(end))) return Optional.empty();
        return Optional.of(new Infinitive(marker, written.substring(end).stripLeading()));
    }
}
