package com.almonium.lexicon.service;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class PronunciationGuideTest {
    @Test
    void aLanguageSaysWhatTellsALearnerHowItsWordsAreSaid() {
        assertThat(PronunciationGuide.of("en")).isEqualTo("transcription");
        assertThat(PronunciationGuide.of("UK")).isEqualTo("stress");
        assertThat(PronunciationGuide.of("es")).isEqualTo("spelling");
        assertThat(PronunciationGuide.of("ja")).isEqualTo("reading");
        assertThat(PronunciationGuide.of("xx")).isNull();
        assertThat(PronunciationGuide.of(null)).isNull();
    }
}
