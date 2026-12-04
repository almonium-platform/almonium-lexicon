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
    public String ask(String language, String word, String normalized, Instant now) {
        return jdbc.queryForObject(
                "insert into lexicon.wanted_word (id, language, word, normalized_word, state, asked, attempts,"
                        + " first_asked_at, last_asked_at) values (:id, :language, :word, :normalized, '" + WAITING
                        + "', 1, 0, :now, :now)"
                        + " on conflict (language, normalized_word) do update set asked = wanted_word.asked + 1,"
                        + " last_asked_at = excluded.last_asked_at returning state",
                Map.of(
                        "id", UUID.randomUUID(),
                        "language", language,
                        "word", word,
                        "normalized", normalized,
                        "now", Timestamp.from(now)),
                String.class);
    }

    public Optional<String> state(String language, String normalized) {
        return jdbc
                .queryForList(
                        "select state from lexicon.wanted_word where language = :language"
                                + " and normalized_word = :normalized",
                        Map.of("language", language, "normalized", normalized),
                        String.class)
                .stream()
                .findFirst();
    }

    /** How many words the writer has taken since {@code since}; a word taken twice counts once. */
    public int takenSince(Instant since) {
        Integer taken = jdbc.queryForObject(
                "select count(*) from lexicon.wanted_word where taken_at >= :since",
                Map.of("since", Timestamp.from(since)),
                Integer.class);
        return taken == null ? 0 : taken;
    }

    /** A word taken before {@code stale} and never finished is given up after {@code attempts} takings. */
    public void giveUpStale(Instant stale, int attempts, Instant now) {
        jdbc.update(
                "update lexicon.wanted_word set state = '" + FAILED + "', finished_at = :now,"
                        + " failure = 'taken ' || attempts || ' times and never finished'"
                        + " where state = '" + WRITING + "' and taken_at < :stale and attempts >= :attempts",
                Map.of("stale", Timestamp.from(stale), "attempts", attempts, "now", Timestamp.from(now)));
    }

    /**
     * Hands the writer the oldest requests: the waiting ones, and those taken before {@code stale} whose writer never
     * came back. Two writers asking at once get different words.
     */
    public List<Taken> take(int limit, Instant stale, Instant now) {
        return jdbc.query(
                "with taken as (update lexicon.wanted_word set state = '" + WRITING + "', taken_at = :now,"
                        + " attempts = attempts + 1"
                        + " where id in (select id from lexicon.wanted_word where state = '" + WAITING + "'"
                        + " or (state = '" + WRITING + "' and taken_at < :stale)"
                        + " order by first_asked_at, id limit :limit for update skip locked)"
                        + " returning id, language, word, first_asked_at)"
                        + " select id, language, word from taken order by first_asked_at, id",
                Map.of("limit", limit, "stale", Timestamp.from(stale), "now", Timestamp.from(now)),
                (row, index) ->
                        new Taken(row.getObject("id", UUID.class), row.getString("language"), row.getString("word")));
    }

    public boolean failed(UUID id, String failure, Instant now) {
        return jdbc.update(
                        "update lexicon.wanted_word set state = '" + FAILED + "', finished_at = :now,"
                                + " failure = :failure where id = :id and state = '" + WRITING + "'",
                        Map.of("id", id, "failure", failure, "now", Timestamp.from(now)))
                > 0;
    }

    public void written(String language, String normalized, Instant now) {
        jdbc.update(
                "update lexicon.wanted_word set state = '" + WRITTEN + "', finished_at = :now, failure = null"
                        + " where language = :language and normalized_word = :normalized and state <> '" + WRITTEN
                        + "'",
                Map.of("language", language, "normalized", normalized, "now", Timestamp.from(now)));
    }
}
