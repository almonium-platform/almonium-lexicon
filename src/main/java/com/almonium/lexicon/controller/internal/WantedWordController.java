package com.almonium.lexicon.controller.internal;

import com.almonium.lexicon.config.PublisherSignature;
import com.almonium.lexicon.repository.WantedWordStore.Taken;
import com.almonium.lexicon.service.WantedWords;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.ObjectMapper;

/**
 * Where the studio's writer fetches the words readers are waiting for, signed like a publication. It takes some,
 * publishes their entries the ordinary way (which closes each request), and says so here when it could not write
 * one.
 */
@RestController
@RequestMapping("/internal/lexicon/wanted")
@RequiredArgsConstructor
public class WantedWordController {
    private static final int MOST_AT_ONCE = 20;

    private final WantedWords wanted;
    private final PublisherSignature signature;
    private final ObjectMapper objectMapper;

    public record Take(Integer limit) {}

    public record TakenWords(List<Taken> words) {}

    public record Failure(UUID id, String reason) {}

    public record Recorded(boolean recorded) {}

    @PostMapping("/take")
    public TakenWords take(
            @RequestHeader("X-Almonium-Studio-Timestamp") long timestamp,
            @RequestHeader("X-Almonium-Studio-Signature") String signed,
            @RequestBody byte[] body) {
        signature.verify(timestamp, signed, body);
        Take take = read(body, Take.class);
        int limit = take.limit() == null ? 1 : take.limit();
        if (limit < 1 || limit > MOST_AT_ONCE) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Between 1 and " + MOST_AT_ONCE + " at once");
        }
        return new TakenWords(wanted.take(limit));
    }

    @PostMapping("/failed")
    public Recorded failed(
            @RequestHeader("X-Almonium-Studio-Timestamp") long timestamp,
            @RequestHeader("X-Almonium-Studio-Signature") String signed,
            @RequestBody byte[] body) {
        signature.verify(timestamp, signed, body);
        Failure failure = read(body, Failure.class);
        if (failure.id() == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "A failure names the word's id");
        }
        return new Recorded(wanted.failed(failure.id(), failure.reason()));
    }

    private <T> T read(byte[] body, Class<T> shape) {
        try {
            return objectMapper.readValue(body, shape);
        } catch (RuntimeException exception) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Malformed request", exception);
        }
    }
}
