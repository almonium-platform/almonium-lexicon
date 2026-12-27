package com.almonium.lexicon.service;

import com.almonium.lexicon.dto.response.AffixEntry;
import java.io.IOException;
import java.util.List;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

@Component
public class AffixCatalogue {
    private final List<AffixEntry> entries;

    public AffixCatalogue(ObjectMapper mapper) throws IOException {
        try (var source = new ClassPathResource("lexicon/affixes.json").getInputStream()) {
            entries = mapper.readerForListOf(AffixEntry.class).readValue(source);
        }
    }

    public List<AffixEntry> forLanguage(String language) {
        return entries.stream()
                .filter(entry -> entry.language().equalsIgnoreCase(language))
                .toList();
    }
}
