package com.almonium.lexicon.controller.internal;

import com.almonium.lexicon.config.PublisherSignature;
import com.almonium.lexicon.repository.ClassificationStore;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

@RestController
@RequiredArgsConstructor
public class ClassificationController {
    private final ClassificationStore store;
    private final PublisherSignature signature;
    private final ObjectMapper mapper;

    record Row(UUID key, String sha, List<String> topics, List<String> functions) {}

    record Taxonomy(int version, String sha) {}

    record Batch(String fingerprint, Taxonomy topic, Taxonomy function, List<Row> rows) {}

    @PostMapping("/internal/lexicon/classifications")
    public Map<String, Integer> publish(
            @RequestHeader("X-Almonium-Studio-Timestamp") long timestamp,
            @RequestHeader("X-Almonium-Studio-Signature") String signed,
            @RequestBody byte[] body) {
        signature.verify(timestamp, signed, body);
        Batch batch;
        try {
            batch = mapper.readValue(body, Batch.class);
        } catch (JacksonException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Malformed classification batch", e);
        }
        if (batch == null
                || !hash(batch.fingerprint)
                || !valid(batch.topic)
                || !valid(batch.function)
                || batch.rows == null
                || batch.rows.isEmpty()
                || batch.rows.size() > 5000
                || batch.rows.stream()
                        .anyMatch(r ->
                                r == null || r.key == null || !hash(r.sha) || !tags(r.topics) || !tags(r.functions))
                || batch.rows.stream().map(Row::key).distinct().count() != batch.rows.size()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid classification batch");
        }
        String axes = mapper.writeValueAsString(Map.of("topic", batch.topic, "function", batch.function));
        return Map.of("changed", store.publish(batch.fingerprint, axes, mapper.writeValueAsString(batch.rows)));
    }

    private static boolean valid(Taxonomy axis) {
        return axis != null && axis.version > 0 && hash(axis.sha);
    }

    private static boolean hash(String value) {
        return value != null && value.matches("[a-f0-9]{64}");
    }

    private static boolean tags(List<String> values) {
        return values != null
                && values.size() <= 3
                && values.stream().allMatch(v -> v != null && v.matches("[a-z_]{1,64}"));
    }
}
