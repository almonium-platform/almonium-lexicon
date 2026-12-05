package com.almonium.lexicon.controller.internal;

import com.almonium.lexicon.config.PublisherSignature;
import com.almonium.lexicon.dto.response.Wanted.DraftSense;
import com.almonium.lexicon.repository.WantedWordStore.Taken;
import com.almonium.lexicon.service.WantedWait;
import com.almonium.lexicon.service.WantedWords;
import java.time.Duration;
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
 * Where the studio's writer fetches the words readers are waiting for, signed like a publication. It waits here
 * until one is wanted, takes some,
 * publishes their entries the ordinary way (which closes each request), and says so here when it could not write
 * one.
 */
@RestController
@RequestMapping("/internal/lexicon/wanted")
@RequiredArgsConstructor
public class WantedWordController {
    private static final int MOST_AT_ONCE = 20;

    private final WantedWords wanted;
    private final WantedWait waiting;
    private final PublisherSignature signature;
    private final ObjectMapper objectMapper;

    public record Take(Integer limit) {}

    /** {@code hold}: seconds the request is held while no word waits, answered the moment one does. */
    public record Hold(Integer hold) {}

    public record Waiting(boolean waiting) {}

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

    /**
     * Held until a word waits for a writer, and hands out none: the writer that is told one waits takes it with a
     * request of its own, so a word is only ever handed to a writer that has just asked.
     */
    @PostMapping("/wait")
    public Waiting waitForOne(
            @RequestHeader("X-Almonium-Studio-Timestamp") long timestamp,
            @RequestHeader("X-Almonium-Studio-Signature") String signed,
            @RequestBody byte[] body) {
        signature.verify(timestamp, signed, body);
        Hold hold = read(body, Hold.class);
        int seconds = hold.hold() == null ? 0 : Math.max(0, hold.hold());
        return new Waiting(waiting.wanted(Duration.ofSeconds(seconds)));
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

    @PostMapping("/defer")
    public Recorded defer(
            @RequestHeader("X-Almonium-Studio-Timestamp") long timestamp,
            @RequestHeader("X-Almonium-Studio-Signature") String signed,
            @RequestBody byte[] body) {
        signature.verify(timestamp, signed, body);
        Failure failure = read(body, Failure.class);
        if (failure.id() == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "A failure names the word's id");
        }
        return new Recorded(wanted.defer(failure.id(), failure.reason()));
    }

    public enum WritingPhase {
        GENERATING,
        CHECKING,
        PUBLISHING
    }

    public record Progress(UUID id, WritingPhase phase) {}

    public record Draft(UUID id, int sequence, List<DraftSense> senses) {}

    @PostMapping("/progress")
    public Recorded progress(
            @RequestHeader("X-Almonium-Studio-Timestamp") long timestamp,
            @RequestHeader("X-Almonium-Studio-Signature") String signed,
            @RequestBody byte[] body) {
        signature.verify(timestamp, signed, body);
        Progress progress = read(body, Progress.class);
        if (progress.id() == null || progress.phase() == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Progress requires a claim and phase");
        }
        return new Recorded(wanted.progress(progress.id(), progress.phase().name()));
    }

    @PostMapping("/draft")
    public Recorded draft(
            @RequestHeader("X-Almonium-Studio-Timestamp") long timestamp,
            @RequestHeader("X-Almonium-Studio-Signature") String signed,
            @RequestBody byte[] body) {
        signature.verify(timestamp, signed, body);
        Draft draft = read(body, Draft.class);
        if (draft.id() == null
                || draft.sequence() < 1
                || draft.senses() == null
                || draft.senses().size() > 32
                || draft.senses().stream()
                        .anyMatch(sense -> sense == null
                                || invalidDraftText(sense.definition())
                                || invalidDraftText(sense.example())
                                || (sense.definition().isBlank()
                                        && sense.example().isBlank()))) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid entry draft");
        }
        return new Recorded(wanted.draft(draft.id(), draft.sequence(), draft.senses()));
    }

    private static boolean invalidDraftText(String text) {
        return text == null || text.codePointCount(0, text.length()) > 2000 || text.indexOf('\0') >= 0;
    }

    private <T> T read(byte[] body, Class<T> shape) {
        try {
            return objectMapper.readValue(body, shape);
        } catch (RuntimeException exception) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Malformed request", exception);
        }
    }
}
