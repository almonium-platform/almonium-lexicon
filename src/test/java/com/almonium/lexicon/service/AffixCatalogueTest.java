package com.almonium.lexicon.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.almonium.lexicon.dto.response.AffixEntry.AffixPattern;
import java.io.IOException;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class AffixCatalogueTest {
    @Test
    void patternsKeepTheirExamplesAndDoNotLeakBetweenLanguages() throws IOException {
        var catalogue = new AffixCatalogue(new JsonMapper());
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
                .anyMatch(e -> e.base().equals("happy") && e.word().equals("happiness"));
        assertThat(catalogue.forLanguage("zz")).isEmpty();
    }
}
