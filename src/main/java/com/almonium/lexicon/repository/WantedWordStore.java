package com.almonium.lexicon.repository;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

/** The words readers asked for that have no entry: {@code lexicon.wanted_word}, one row a word. */
@Repository
@RequiredArgsConstructor
public class WantedWordStore {
    public static final String WAITING = "waiting";
    public static final String WRITING = "writing";
    public static final String WRITTEN = "written";
    public static final String FAILED = "failed";

    private final NamedParameterJdbcTemplate jdbc;

    /** A word the writer has taken. */
    public record Taken(UUID id, String language, String word) {}

    /** Records one more asking for the word and answers the state its row is in. */
    public record Status(String state, String phase) {}

    public Status ask(String language, String word, String normalized, Instant now) {
        return jdbc.queryForObject(
                "insert into lexicon.wanted_word (id, language, word, normalized_word, state, asked, attempts,"
                        + " first_asked_at, last_asked_at) values (:id, :language, :word, :normalized, '" + WAITING
                        + "', 1, 0, :now, :now)"
                        + " on conflict (language, normalized_word) do update set asked = wanted_word.asked + 1,"
                        + " last_asked_at = excluded.last_asked_at returning state, phase",
                Map.of(
                        "id", UUID.randomUUID(),
                        "language", language,
                        "word", word,
                        "normalized", normalized,
                        "now", Timestamp.from(now)),
                (r, i) -> new Status(r.getString("state"), r.getString("phase")));
    }

    public Optional<Status> state(String language, String normalized) {
        return jdbc
                .query(
                        "select state, phase from lexicon.wanted_word where language = :language"
                                + " and normalized_word = :normalized",
                        Map.of("language", language, "normalized", normalized),
                        (r, i) -> new Status(r.getString("state"), r.getString("phase")))
                .stream()
                .findFirst();
    }

    private static final String READY =
            "(state = 'waiting' and (retry_at is null or retry_at <= now())) or (state = 'writing' and taken_at < :stale)";

    public boolean anyWaiting(Instant stale) {
        return Boolean.TRUE.equals(jdbc.queryForObject(
                "select exists (select 1 from lexicon.wanted_word where " + READY + ")",
                Map.of("stale", Timestamp.from(stale)),
                Boolean.class));
    }

    public Optional<Taken> defer(UUID id, String reason) {
        return updateClaim(
                "update lexicon.wanted_word set state = 'waiting', phase = 'RETRYING', failure = :reason,"
                        + " retry_at = now() + least(900, 15 * power(2, least(attempts - 1, 6))) * interval '1 second' where true",
                Map.of("id", id, "reason", reason));
    }

    public Optional<Taken> progress(UUID id, String phase) {
        // A timed-out HTTP report may arrive after the writer already reported a later stage.
        var earlier =
                switch (phase) {
                    case "GENERATING" -> List.of("PREPARING");
                    case "CHECKING" -> List.of("PREPARING", "GENERATING");
                    case "PUBLISHING" -> List.of("PREPARING", "GENERATING", "CHECKING");
                    default -> throw new IllegalArgumentException("Unknown writing phase");
                };
        return updateClaim(
                "update lexicon.wanted_word set phase = :phase where phase in (:earlier)",
                Map.of("id", id, "phase", phase, "earlier", earlier));
    }

    /**
     * Hands the writer the oldest requests: the waiting ones, and those taken before {@code stale} whose writer never
     * came back. Two writers asking at once get different words.
     */
    public List<Taken> take(int limit, Instant stale, Instant now) {
        return jdbc.query(
                "with taken as (update lexicon.wanted_word set state = '" + WRITING + "', taken_at = :now,"
                        + " phase = 'PREPARING', id = gen_random_uuid(), attempts = attempts + 1"
                        + " where id in (select id from lexicon.wanted_word where " + READY
                        + " order by coalesce(retry_at, taken_at, first_asked_at), id limit :limit for update skip locked)"
                        + " returning id, language, word, first_asked_at)"
                        + " select id, language, word from taken order by first_asked_at, id",
                Map.of("limit", limit, "stale", Timestamp.from(stale), "now", Timestamp.from(now)),
                (row, index) ->
                        new Taken(row.getObject("id", UUID.class), row.getString("language"), row.getString("word")));
    }

    public Optional<Taken> failed(UUID id, String failure, Instant now) {
        return updateClaim(
                "update lexicon.wanted_word set state = 'failed', phase = null, finished_at = :now, failure = :failure where true",
                Map.of("id", id, "failure", failure, "now", Timestamp.from(now)));
    }

    private Optional<Taken> updateClaim(String update, Map<String, ?> parameters) {
        return jdbc
                .query(
                        update + " and id = :id and state = 'writing' returning id, language, word",
                        parameters,
                        (row, i) -> new Taken(
                                row.getObject("id", UUID.class), row.getString("language"), row.getString("word")))
                .stream()
                .findFirst();
    }

    public void written(String language, String normalized, Instant now) {
        jdbc.update(
                "update lexicon.wanted_word set state = '" + WRITTEN + "', finished_at = :now, failure = null"
                        + " where language = :language and normalized_word = :normalized and state <> '" + WRITTEN
                        + "'",
                Map.of("language", language, "normalized", normalized, "now", Timestamp.from(now)));
    }
}
