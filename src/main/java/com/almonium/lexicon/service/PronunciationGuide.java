package com.almonium.lexicon.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.Map;
import org.springframework.core.io.ClassPathResource;

/**
 * What tells a learner how a word of a language is said, for a learner who knows its letters and reading rules:
 * {@code transcription} (the spelling does not say it: English, French), {@code stress} (the spelling says all but
 * where the stress falls, so the word with its stress marked is enough: Ukrainian, Italian), {@code spelling} (the
 * spelling says it: Spanish, Polish) or {@code reading} (the word is read in another script: kana, pinyin).
 *
 * <p>The table is the writers' ({@code prompting.PRONUNCIATION_GUIDE} of the studio, almonium-studio): the same one
 * decides whether a listed form is written with a transcription. {@code lexicon/published_schema.py} there writes
 * this copy, and its test fails when the copy is stale. Every answer names its language's value, so that an app
 * leads with the right thing without keeping a list of languages of its own.
 */
public final class PronunciationGuide {
    private static final String LOCATION = "lexicon/pronunciation-guide.json";
    private static final Map<String, String> BY_LANGUAGE = read();

    private PronunciationGuide() {}

    /** Null for a language the table does not name. */
    public static String of(String language) {
        return language == null ? null : BY_LANGUAGE.get(language.toLowerCase());
    }

    private static Map<String, String> read() {
        try (InputStream source = new ClassPathResource(LOCATION).getInputStream()) {
            return Map.copyOf(new ObjectMapper().readValue(source, new TypeReference<Map<String, String>>() {}));
        } catch (IOException exception) {
            throw new UncheckedIOException("Cannot read " + LOCATION, exception);
        }
    }
}
