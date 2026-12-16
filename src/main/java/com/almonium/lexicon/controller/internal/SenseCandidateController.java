package com.almonium.lexicon.controller.internal;

import com.almonium.lexicon.config.PublisherSignature;
import com.almonium.lexicon.repository.SenseCandidateStore;
import com.almonium.lexicon.repository.SenseCandidateStore.SenseCandidate;
import java.util.List;
import java.util.Objects;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

/** Where a studio without a login to this database asks which senses the words of a book may have. */
@RestController
@RequiredArgsConstructor
public class SenseCandidateController {
    static final int MOST_WORDS = 1000;

    private final SenseCandidateStore senses;
    private final PublisherSignature signature;
    private final ObjectMapper objectMapper;

    public record Asked(String language, List<String> words) {}

    public record Candidates(List<SenseCandidate> candidates) {}

    @PostMapping("/internal/lexicon/sense-candidates")
    public Candidates of(
            @RequestHeader("X-Almonium-Studio-Timestamp") long timestamp,
            @RequestHeader("X-Almonium-Studio-Signature") String signed,
            @RequestBody byte[] body) {
        signature.verifyAsker(timestamp, signed, body);
        Asked asked;
        try {
            asked = objectMapper.readValue(body, Asked.class);
        } catch (JacksonException exception) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Malformed question", exception);
        }
        if (asked.language() == null
                || asked.words() == null
                || asked.words().size() > MOST_WORDS
                || asked.words().stream().anyMatch(Objects::isNull)) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST, "A language and at most " + MOST_WORDS + " words");
        }
        return new Candidates(senses.of(asked.language(), asked.words()));
    }
}
