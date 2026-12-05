package com.almonium.lexicon.controller.internal;

import com.almonium.lexicon.config.PublisherSignature;
import com.almonium.lexicon.repository.SuggestionIndexStore;
import java.io.IOException;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequiredArgsConstructor
public class SuggestionIndexController {
    private final PublisherSignature signature;
    private final SuggestionIndexStore store;

    @PutMapping("/internal/lexicon/suggestion-index")
    public int replace(
            @RequestHeader("X-Almonium-Studio-Timestamp") long timestamp,
            @RequestHeader("X-Almonium-Studio-Signature") String signed,
            @RequestBody byte[] body) {
        signature.verify(timestamp, signed, body);
        try {
            return store.replace(body);
        } catch (IOException | IllegalArgumentException ex) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid suggestion index", ex);
        }
    }
}
