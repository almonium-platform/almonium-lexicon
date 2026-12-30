package com.almonium.lexicon.controller.internal;

import com.almonium.lexicon.config.PublisherSignature;
import com.almonium.lexicon.repository.ClassificationQueue;
import com.almonium.lexicon.repository.ClassificationQueue.Row;
import com.almonium.lexicon.repository.ClassificationStore;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PathVariable;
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

    private final ClassificationQueue queue;

    record Taxonomy(int version, String sha) {}

    record Batch(String fingerprint, Taxonomy topic, Taxonomy function, List<Row> rows) {}

    @PostMapping("/internal/lexicon/classifications")
    public Map<String, Integer> publish(
            @RequestHeader("X-Almonium-Studio-Timestamp") long timestamp,
            @RequestHeader("X-Almonium-Studio-Signature") String signed,
            @RequestBody byte[] body) {
        signature.verify(timestamp, signed, body);
        Batch batch = validated(body);
        return Map.of("changed", store.publish(batch.fingerprint, axes(batch), mapper.writeValueAsString(batch.rows)));
    }

    @PostMapping("/internal/lexicon/classifications/take")
    public List<ClassificationQueue.Work> take(
            @RequestHeader("X-Almonium-Studio-Timestamp") long timestamp,
            @RequestHeader("X-Almonium-Studio-Signature") String signed,
            @RequestBody byte[] body) {
        signature.verify(timestamp, signed, body);
        if (!"take".equals(mapper.readTree(body).path("action").asString("")))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        var work = new ArrayList<ClassificationQueue.Work>();
        for (int i = 0; i < 8; i++) {
            var batch = queue.next();
            if (batch == null) break;
            work.add(batch);
        }
        return work;
    }

    @PostMapping("/internal/lexicon/classifications/finish/{id}")
    public Map<String, Boolean> finish(
            @PathVariable UUID id,
            @RequestHeader("X-Almonium-Studio-Timestamp") long timestamp,
            @RequestHeader("X-Almonium-Studio-Signature") String signed,
            @RequestBody byte[] body) {
        signature.verify(timestamp, signed, body);
        Batch batch = validated(body);
        return Map.of("accepted", queue.finish(id, batch.fingerprint, axes(batch), batch.rows));
    }

    private String axes(Batch batch) {
        return mapper.writeValueAsString(Map.of("topic", batch.topic, "function", batch.function));
    }

    private Batch validated(byte[] body) {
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
                        .anyMatch(r -> r == null
                                || r.key() == null
                                || !hash(r.sha())
                                || !tags(r.topics())
                                || !tags(r.functions()))
                || batch.rows.stream().map(Row::key).distinct().count() != batch.rows.size()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid classification batch");
        }
        return batch;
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
