package com.almonium.lexicon.controller.internal;

import com.almonium.lexicon.config.PublisherSignature;
import com.almonium.lexicon.dto.request.SpellingBatch;
import com.almonium.lexicon.dto.response.SpellingBatchResult;
import com.almonium.lexicon.service.SpellingIndexService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.ObjectMapper;

/**
 * Where the index of spellings is loaded, signed like an entry publication. A language arrives as batches of one
 * build; the batch marked last removes what an older build held and this one does not.
 */
@RestController
@RequestMapping("/internal/lexicon/spellings")
@RequiredArgsConstructor
public class SpellingIndexController {
    private final SpellingIndexService service;
    private final PublisherSignature signature;
    private final ObjectMapper objectMapper;

    @PutMapping
    public SpellingBatchResult put(
            @RequestHeader("X-Almonium-Studio-Timestamp") long timestamp,
            @RequestHeader("X-Almonium-Studio-Signature") String signed,
            @RequestBody byte[] body) {
        signature.verify(timestamp, signed, body);
        SpellingBatch batch;
        try {
            batch = objectMapper.readValue(body, SpellingBatch.class);
        } catch (RuntimeException exception) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Malformed spelling batch", exception);
        }
        if (batch.language() == null || !batch.language().matches("[a-z]{2}") || isBlank(batch.build())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "A batch names its language and its build");
        }
        return service.take(batch);
    }

    private static boolean isBlank(String text) {
        return text == null || text.isBlank();
    }
}
