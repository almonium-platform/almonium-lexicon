package com.almonium.lexicon.service;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class EditDistanceTest {
    @Test
    void twoNeighboursChangedAboutAreOneSlip() {
        assertThat(EditDistance.between("recieve", "receive")).isEqualTo(1);
        assertThat(EditDistance.between("recieve", "relieve")).isEqualTo(1);
        assertThat(EditDistance.between("progarm", "program")).isEqualTo(1);
    }

    @Test
    void aLetterLeftOutPutInOrMistakenIsOneSlipEach() {
        assertThat(EditDistance.between("antena", "antenna")).isEqualTo(1);
        assertThat(EditDistance.between("antennna", "antenna")).isEqualTo(1);
        assertThat(EditDistance.between("antanna", "antenna")).isEqualTo(1);
        assertThat(EditDistance.between("antenna", "antenna")).isZero();
        assertThat(EditDistance.between("", "ab")).isEqualTo(2);
    }
}
