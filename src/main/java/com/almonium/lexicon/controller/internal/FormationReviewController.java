package com.almonium.lexicon.controller.internal;

import com.almonium.lexicon.config.PublisherSignature;
import com.almonium.lexicon.repository.FormationStore;
import com.almonium.lexicon.repository.FormationStore.Batch;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.ObjectMapper;

@RestController
@RequestMapping("/internal/lexicon/formations")
@RequiredArgsConstructor
public class FormationReviewController {
    private final PublisherSignature signature;
    private final FormationStore store;
    private final ObjectMapper mapper;

    @PostMapping("/take")
    public List<Batch> take(
            @RequestHeader("X-Almonium-Studio-Timestamp") long timestamp,
            @RequestHeader("X-Almonium-Studio-Signature") String signed,
            @RequestBody byte[] body) {
        signature.verify(timestamp, signed, body);
        if (!"take".equals(mapper.readTree(body).path("action").asString("")))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        var batches = new ArrayList<Batch>();
        for (int i = 0; i < 8; i++) {
            var batch = store.next();
            if (batch == null) break;
            batches.add(batch);
        }
        return batches;
    }

    public record Decision(Batch batch, List<Integer> approved) {}

    @PostMapping("/finish")
    public Map<String, Boolean> finish(
            @RequestHeader("X-Almonium-Studio-Timestamp") long timestamp,
            @RequestHeader("X-Almonium-Studio-Signature") String signed,
            @RequestBody byte[] body) {
        signature.verify(timestamp, signed, body);
        var decision = mapper.readValue(body, Decision.class);
        var batch = decision.batch();
        var yes = decision.approved();
        if (batch == null
                || batch.entries() == null
                || yes == null
                || yes.stream().distinct().count() != yes.size()
                || yes.stream()
                        .anyMatch(i -> i == null || i < 1 || i > batch.entries().size()))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        return Map.of("accepted", store.finish(batch, yes));
    }
}
