package com.almonium.lexicon.service;

import com.almonium.lexicon.repository.LanguageCoverageStore;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import org.springframework.stereotype.Service;

@Service
public class LanguageCoverage {
    public record Coverage(
            Set<String> writers,
            Map<String, AffixCatalogue.GuideCounts> guides,
            List<Map<String, Object>> entries,
            List<Map<String, Object>> varieties,
            List<Map<String, Object>> meanings) {}

    private final Supplier<Coverage> coverage;
    private final Supplier<List<Map<String, Object>>> indexes;

    public LanguageCoverage(LanguageCoverageStore store, AffixCatalogue affixes) {
        coverage = shared(() -> new Coverage(
                LexiconLookupService.WRITER_LANGUAGES,
                affixes.coverage(),
                store.entries(),
                store.varieties(),
                store.meanings()));
        indexes = shared(store::indexes);
    }

    public Coverage coverage() {
        return coverage.get();
    }

    public List<Map<String, Object>> indexes() {
        return indexes.get();
    }

    /** Simultaneous visitors share the running query. Never keep a completed result. */
    private static <T> Supplier<T> shared(Supplier<T> read) {
        var running = new AtomicReference<CompletableFuture<T>>();
        return () -> {
            var next = new CompletableFuture<T>();
            var current = running.compareAndExchange(null, next);
            if (current != null) return current.join();
            try {
                next.complete(read.get());
            } catch (Throwable error) {
                next.completeExceptionally(error);
            } finally {
                running.set(null);
            }
            return next.join();
        };
    }
}
