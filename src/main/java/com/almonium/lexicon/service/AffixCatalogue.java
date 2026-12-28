package com.almonium.lexicon.service;

import com.almonium.lexicon.dto.response.AffixEntry;
import com.almonium.lexicon.dto.response.AffixEntry.AffixExample;
import com.almonium.lexicon.dto.response.AffixEntry.AffixPattern;
import com.almonium.lexicon.repository.LexemeRepository;
import java.io.IOException;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.ObjectMapper;

@Component
public class AffixCatalogue {
    private final Map<String, List<AffixEntry>> entries;
    private final LexemeRepository lexemes;

    public AffixCatalogue(ObjectMapper mapper, LexemeRepository lexemes) throws IOException {
        this.lexemes = lexemes;
        try (var source = new ClassPathResource("lexicon/affixes.json").getInputStream()) {
            List<AffixEntry> all = mapper.readerForListOf(AffixEntry.class)
                    .without(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES)
                    .readValue(source);
            entries = all.stream().collect(Collectors.groupingBy(AffixEntry::language));
        }
    }

    /** Check the whole language in one read. Examples remain useful even before either page exists. */
    public List<AffixEntry> forLanguage(String language) {
        var code = language.toLowerCase(Locale.ROOT);
        var guides = entries.get(code);
        if (guides == null) return List.of();
        var words = new HashSet<String>();
        for (var guide : guides) {
            for (var pattern : guide.patterns()) {
                for (var pair : pattern.examples()) {
                    words.add(pair.base());
                    words.add(pair.word());
                }
            }
        }
        var published = lexemes.publishedHeadwords(code, words);
        return guides.stream()
                .map(entry -> new AffixEntry(
                        entry.language(),
                        entry.form(),
                        entry.kind(),
                        entry.patterns().stream()
                                .map(pattern -> withLinks(pattern, published))
                                .toList(),
                        entry.caution(),
                        entry.variants()))
                .toList();
    }

    private static AffixPattern withLinks(AffixPattern pattern, Set<String> published) {
        var examples = pattern.examples().stream()
                .map(pair -> new AffixExample(
                        pair.base(),
                        pair.word(),
                        pair.gloss(),
                        published.contains(pair.base()),
                        published.contains(pair.word())))
                .toList();
        return new AffixPattern(
                pattern.baseClass(),
                pattern.resultClass(),
                pattern.meaning(),
                pattern.productivity(),
                examples,
                pattern.level());
    }
}
