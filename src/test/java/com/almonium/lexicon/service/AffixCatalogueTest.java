package com.almonium.lexicon.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import com.almonium.lexicon.dto.response.AffixEntry.AffixPattern;
import com.almonium.lexicon.dto.response.WordFormation;
import com.almonium.lexicon.repository.FormationStore;
import com.almonium.lexicon.repository.LexemeRepository;
import java.io.IOException;
import java.util.Set;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class AffixCatalogueTest {
    @Test
    void reviewedSplitsAndExamplesLinkToWholeGuidesOnlyForExactWords() throws IOException {
        var lexemes = mock(LexemeRepository.class);
        when(lexemes.publishedHeadwords(eq("en"), anyCollection())).thenReturn(Set.of("kind", "happy"));
        var catalogue = new AffixCatalogue(new JsonMapper(), lexemes, mock(FormationStore.class));
        assertThat(catalogue.formations("EN", "unkind"))
                .containsExactly(new WordFormation("un-", "prefix", "kind", true));
        assertThat(catalogue.formations("en", "happiness"))
                .contains(new WordFormation("-ness", "suffix", "happy", true));
        assertThat(catalogue.formations("de", "Urenkelin"))
                .containsExactlyInAnyOrder(
                        new WordFormation("ur-", "prefix", "Enkelin", false),
                        new WordFormation("-in", "suffix", "Urenkel", false));
        assertThat(catalogue.formations("de", "urenkelin")).isEmpty();
        assertThat(catalogue.formations("en", "butter")).isEmpty();
        assertThat(catalogue.formations("fr", "unkind")).isEmpty();
    }

    @Test
    void patternsKeepTheirExamplesAndDoNotLeakBetweenLanguages() throws IOException {
        var lexemes = mock(LexemeRepository.class);
        when(lexemes.publishedHeadwords(eq("en"), anyCollection())).thenReturn(Set.of("happy"));
        var catalogue = new AffixCatalogue(new JsonMapper(), lexemes, mock(FormationStore.class));
        var entries = catalogue.forLanguage("EN");
        assertThat(entries).isNotEmpty().allMatch(e -> e.language().equals("en"));
        var un =
                entries.stream().filter(e -> e.form().equals("un-")).findFirst().orElseThrow();
        assertThat(un.patterns()).extracting(AffixPattern::baseClass).contains("adjective", "verb");
        var ness = entries.stream()
                .filter(e -> e.form().equals("-ness"))
                .findFirst()
                .orElseThrow();
        assertThat(ness.patterns().getFirst().examples())
                .anyMatch(e -> e.base().equals("happy")
                        && e.word().equals("happiness")
                        && e.baseAvailable()
                        && !e.wordAvailable());
        assertThat(catalogue.forLanguage("zz")).isEmpty();
        verify(lexemes).publishedHeadwords(eq("en"), anyCollection());
        verifyNoMoreInteractions(lexemes);
        assertThat(catalogue.forLanguage("de"))
                .anyMatch(e -> e.kind().equals("circumfix")
                        && e.form().equals("ge-...-t")
                        && e.patterns().getFirst().level() != null);
        assertThat(catalogue.forLanguage("tr"))
                .anyMatch(e -> e.variants().stream()
                        .anyMatch(v -> v.form().equals("-lık") && !v.when().isBlank()));
    }
}
