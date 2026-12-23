package com.almonium.lexicon.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class EntrySchemaTest {
    @ParameterizedTest
    @CsvSource({"ar, ar-EG, كتاب", "sw, sw-KE, kitabu"})
    void acceptsRegionalPronunciationsOnlyForTheirLanguage(String language, String tag, String word) {
        var schema = new EntrySchema();
        var entry = """
                {"schema":"4","language":"%s","headword":"%s","source":{"writer":"test"},"lexemes":[
                 {"id":"1d41abd6-476a-5d4a-b8f7-6b966e79806e","homograph":1,"lemma":"%s","pos":"NOUN","kind":"word",
                  "pronunciations":[{"variety":"%s","reading":"%s"}],
                  "senses":[{"id":"6f900ca0-89af-50ea-a5ad-043ca90b0b0a",
                             "definition":"a bound set of pages","cefr":"A1","example":"I read a book."}]}]}
                """.formatted(language, word, word, tag, word);

        assertThat(schema.violations(entry.getBytes(StandardCharsets.UTF_8))).isEmpty();
        assertThat(schema.violations(entry.replace(tag, "en-GB").getBytes(StandardCharsets.UTF_8)))
                .hasValueSatisfying(message -> assertThat(message).contains("en-GB is not a variety of " + language));
    }
}
