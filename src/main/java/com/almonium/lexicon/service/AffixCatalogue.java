package com.almonium.lexicon.service;

import com.almonium.lexicon.dto.request.EntryPublication;
import com.almonium.lexicon.dto.response.AffixEntry;
import com.almonium.lexicon.dto.response.AffixEntry.AffixExample;
import com.almonium.lexicon.dto.response.AffixEntry.AffixPattern;
import com.almonium.lexicon.dto.response.WordFormation;
import com.almonium.lexicon.repository.FormationStore;
import com.almonium.lexicon.repository.FormationStore.Split;
import com.almonium.lexicon.repository.LexemeRepository;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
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

    private record Part(String form, String kind, String base) {}

    private final Map<String, Map<String, List<Part>>> byWord = new HashMap<>();
    private final LexemeRepository lexemes;
    private final FormationStore reviews;
    private final Map<String, Map<String, AffixEntry>> guides;

    public AffixCatalogue(ObjectMapper mapper, LexemeRepository lexemes, FormationStore reviews) throws IOException {
        this.reviews = reviews;
        this.lexemes = lexemes;
        try (var source = new ClassPathResource("lexicon/affixes.json").getInputStream()) {
            List<AffixEntry> all = mapper.readerForListOf(AffixEntry.class)
                    .without(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES)
                    .readValue(source);
            entries = all.stream().collect(Collectors.groupingBy(AffixEntry::language));
            for (var guide : all) {
                for (var pattern : guide.patterns()) {
                    for (var example : pattern.examples()) {
                        add(guide, example.word(), example.base());
                    }
                }
            }
        }
        guides = entries.entrySet().stream()
                .collect(Collectors.toMap(
                        Map.Entry::getKey,
                        e -> e.getValue().stream().collect(Collectors.toMap(AffixEntry::form, guide -> guide))));
        try (var input = new ClassPathResource("lexicon/formations.tsv").getInputStream();
                var reader = new BufferedReader(new InputStreamReader(input, StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                var row = line.split("\t", -1);
                if (row.length != 4 || row[1].isBlank() || row[2].isBlank() || row[1].equals(row[2])) {
                    throw new IOException("Invalid formation: " + line);
                }
                var guide = guides.getOrDefault(row[0], Map.of()).get(row[3]);
                if (guide == null) throw new IOException("Unknown formation guide: " + line);
                add(guide, row[1], row[2]);
            }
        }
    }

    public record GuideCounts(long prefixes, long suffixes, int words) {}

    public Map<String, GuideCounts> coverage() {
        Map<String, GuideCounts> counts = new HashMap<>();
        entries.forEach((language, guides) -> counts.put(
                language,
                new GuideCounts(
                        guides.stream().filter(g -> "prefix".equals(g.kind())).count(),
                        guides.stream().filter(g -> "suffix".equals(g.kind())).count(),
                        byWord.getOrDefault(language, Map.of()).size())));
        return counts;
    }

    private void add(AffixEntry guide, String word, String base) {
        var parts = byWord.computeIfAbsent(guide.language(), ignored -> new HashMap<>())
                .computeIfAbsent(word, ignored -> new ArrayList<>(1));
        var part = new Part(guide.form(), guide.kind(), base);
        if (!parts.contains(part)) parts.add(part);
    }

    /** Only proposals tied to this accepted word's explicit bases can enter the review queue. */
    public void propose(EntryPublication publication, boolean first) {
        if (!(publication.meta().get("formation_candidates") instanceof List<?> candidates)) return;
        var entry = publication.entry();
        var word = entry.headword();
        var language = entry.language();
        var bases = entry.lexemes().stream()
                .filter(x -> "word".equals(x.kind())
                        && word.equals(x.lemma())
                        && !"PROPN".equals(x.pos())
                        && !x.senses().isEmpty())
                .flatMap(x -> x.relations().stream())
                .map(r -> r.lemma())
                .collect(Collectors.toSet());
        var known = byWord.getOrDefault(language, Map.of()).getOrDefault(word, List.of());
        var proposals = new ArrayList<Split>();
        for (var candidate : candidates) {
            if (!(candidate instanceof Map<?, ?> row)
                    || !(row.get("base") instanceof String base)
                    || !(row.get("form") instanceof String form)
                    || !bases.contains(base)
                    || base.isBlank()
                    || base.equalsIgnoreCase(word)) continue;
            var guide = guides.getOrDefault(language, Map.of()).get(form);
            if (guide != null && !known.contains(new Part(form, guide.kind(), base))) {
                proposals.add(new Split(word, base, form));
            }
        }
        reviews.replace(language, word, proposals, first);
    }

    /** Exact spelling and case only. A missing base stays readable without a dead link. */
    public List<WordFormation> formations(String language, String word) {
        var code = language.toLowerCase(Locale.ROOT);
        var parts = new ArrayList<>(byWord.getOrDefault(code, Map.of()).getOrDefault(word, List.of()));
        for (var split : reviews.approved(code, word)) {
            var guide = guides.getOrDefault(code, Map.of()).get(split.form());
            if (guide == null) continue;
            var part = new Part(split.form(), guide.kind(), split.base());
            if (!parts.contains(part)) parts.add(part);
        }
        if (parts.isEmpty()) return List.of();
        var published =
                lexemes.publishedHeadwords(code, parts.stream().map(Part::base).toList());
        return parts.stream()
                .map(p -> new WordFormation(p.form(), p.kind(), p.base(), published.contains(p.base())))
                .toList();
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
