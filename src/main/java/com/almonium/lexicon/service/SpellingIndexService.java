package com.almonium.lexicon.service;

import com.almonium.lexicon.dto.request.SpellingBatch;
import com.almonium.lexicon.dto.response.SpellingBatchResult;
import com.almonium.lexicon.repository.SpellingStore;
import com.almonium.lexicon.repository.SpellingStore.Spelling;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Loads the index of spellings, a batch at a time. A spelling is kept as the lookup normalises a reader's word. */
@Service
@RequiredArgsConstructor
public class SpellingIndexService {
    private final SpellingStore store;

    @Transactional
    public SpellingBatchResult take(SpellingBatch batch) {
        // two spellings of a batch may normalise to one; the statement that stores them takes each key once
        Map<String, Spelling> byKey = new LinkedHashMap<>();
        if (batch.spellings() != null) {
            for (SpellingBatch.Row row : batch.spellings()) {
                if (row.spelling() == null || row.spelling().isBlank()) {
                    continue;
                }
                String key = WordNormalizer.normalize(row.spelling());
                byKey.put(
                        key,
                        new Spelling(
                                key,
                                row.word(),
                                row.flags() == null ? "" : row.flags(),
                                row.lemmas() == null ? List.of() : row.lemmas(),
                                row.unfit()));
            }
        }
        List<Spelling> spellings = List.copyOf(byKey.values());
        if (!spellings.isEmpty()) {
            store.put(batch.language(), batch.build(), spellings);
        }
        int retired = batch.last() ? store.retireOlderThan(batch.language(), batch.build()) : 0;
        return new SpellingBatchResult(spellings.size(), retired);
    }
}
