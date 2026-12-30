package com.almonium.lexicon.service;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class InfinitiveTest {
    @ParameterizedTest
    @CsvSource({
        "en,TO   marry into,marry into",
        "de,zu gehen,gehen",
        "nl,te werken,werken",
        "sv,att läsa,läsa",
        "da,at læse,læse",
        "no,å lese,lese",
        "is,að lesa,lesa",
        "ro,a citi,citi"
    })
    void removesOneStandaloneMarker(String language, String written, String bare) {
        assertThat(Infinitive.parse(language, written)).map(Infinitive::bare).contains(bare);
    }

    @ParameterizedTest
    @CsvSource({"en,today", "en,to", "de,zuhören", "de,to marry", "fr,à lire", "en,marry into"})
    void keepsPrefixesAndUnrelatedWords(String language, String written) {
        assertThat(Infinitive.parse(language, written)).isEmpty();
    }
}
