package com.almonium.lexicon.service;

import com.almonium.lexicon.repository.UsageRepository;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/** A possible verb phrase extending to the end of a short query, longest first. */
record VerbPhrase(String lead, String verb, String phrase) {
    private static final int MAX_LEAD_WORDS = 3;
    private static final Pattern WORD = Pattern.compile("[\\p{L}\\p{M}’'-]+");

    private static final Pattern FINAL_MARK = Pattern.compile("[.!?…。！？]$");

    static String withoutFinalMark(String text) {
        return FINAL_MARK.matcher(text).replaceFirst("");
    }

    /** Consider a short subject or modifier, without searching across punctuation or dropping the object. */
    static Stream<VerbPhrase> candidates(UsageRepository usage, String language, String query) {
        String text = withoutFinalMark(query);
        record Start(int from, int end, String word) {}
        List<Start> starts = new ArrayList<>();
        int from = 0;
        for (int i = 0; i <= MAX_LEAD_WORDS; i++) {
            int end = text.indexOf(' ', from);
            if (end <= from) break;
            String word = WordNormalizer.normalize(text.substring(from, end));
            if (!WORD.matcher(word).matches()) break;
            starts.add(new Start(from, end, word));
            from = end + 1;
        }
        if (starts.isEmpty()) return Stream.empty();
        var bases = usage.verbBases(
                language, starts.stream().map(Start::word).distinct().toList());
        return starts.stream().flatMap(start -> {
            var verbs = bases.stream()
                    .filter(row -> row.getWord().equals(start.word()))
                    .map(UsageRepository.VerbBase::getBase)
                    .toList();
            if (verbs.isEmpty()) return Stream.empty();
            // Only skip the original spelling if the whole query was already tried in that form.
            var spellings = start.from() == 0 && text.equals(query)
                    ? verbs.stream().filter(base -> !base.equals(start.word()))
                    : Stream.concat(Stream.of(start.word()), verbs.stream()).distinct();
            return spellings.map(base -> new VerbPhrase(
                    text.substring(0, start.from()),
                    text.substring(start.from(), start.end()),
                    base + text.substring(start.end())));
        });
    }

    String completion(String match) {
        return lead + verb + match.substring(match.indexOf(' '));
    }
}
