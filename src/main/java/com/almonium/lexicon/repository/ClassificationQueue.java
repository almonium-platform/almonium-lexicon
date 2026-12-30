package com.almonium.lexicon.repository;

import com.almonium.lexicon.model.EntryDocument;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.json.JsonWriteFeature;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/** Enqueue with publication. Once dispatched, the numbered input must stay identical across retries. */
@Repository
@RequiredArgsConstructor
public class ClassificationQueue {
    private static final JsonMapper COMPACT = JsonMapper.builder()
            .disable(JsonWriteFeature.ESCAPE_FORWARD_SLASHES)
            .build();
    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;
    private final ClassificationStore decisions;

    public record Input(UUID key, List<String> fields, String sha, boolean needed) {}

    public record Work(UUID id, String language, List<Input> senses) {}

    public record Row(UUID key, String sha, List<String> topics, List<String> functions) {}

    /** Same SHA-256 of [fields, [[key, fields], ...]] as Studio's full classification pass. */
    private static byte[] digest(List<String> fields, List<List<Object>> siblings) {
        try {
            byte[] bytes = COMPACT.writeValueAsBytes(List.of(fields, siblings));
            return MessageDigest.getInstance("SHA-256").digest(bytes);
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    @Transactional
    public void published(EntryDocument entry) {
        String lang = entry.language(), word = entry.headword();
        var previous = jdbc.query(
                """
                select id, senses from lexicon.classification_work
                where language=? and headword=? and active for update
                """, (rs, i) -> new Pending(rs.getLong("id"), read(rs.getString("senses")), true), lang, word);
        var done = new HashMap<UUID, byte[]>();
        jdbc.query(
                """
                select c.sense_key,c.input_sha from lexicon.lexeme l
                join lexicon.sense s on s.lexeme_id=l.id
                join lexicon.sense_classification c on c.sense_key=s.sense_key
                where l.language=? and l.headword=?
                """,
                rs -> {
                    done.put(rs.getObject(1, UUID.class), rs.getBytes(2));
                },
                lang,
                word);
        var siblings = new LinkedHashMap<UUID, List<String>>();
        for (var lexeme : entry.lexemes()) {
            for (var s : lexeme.senses()) {
                var domain = s.labels() == null ? null : s.labels().get("domain");
                siblings.put(
                        s.id(),
                        List.of(
                                word,
                                lexeme.pos(),
                                Objects.toString(s.cefr(), ""),
                                s.definition(),
                                Objects.toString(s.example(), ""),
                                Objects.toString(domain, "")));
            }
        }
        var context = siblings.entrySet().stream()
                .map(e -> List.<Object>of(e.getKey().toString(), e.getValue()))
                .toList();
        var inputs = new ArrayList<Input>();
        siblings.forEach((key, fields) -> {
            byte[] sha = digest(fields, context);
            inputs.add(
                    new Input(key, fields, HexFormat.of().formatHex(sha), !MessageDigest.isEqual(sha, done.get(key))));
        });
        if (!previous.isEmpty()) {
            var old = previous.getFirst();
            if (old.inputs().equals(inputs)) return;
            jdbc.update("delete from lexicon.classification_work where id=? and batch is null", old.id());
            jdbc.update("update lexicon.classification_work set active=false where id=?", old.id());
        }
        if (inputs.stream().anyMatch(Input::needed)) {
            jdbc.update("""
                    insert into lexicon.classification_work(language,headword,senses) values(?,?,?::jsonb)
                    """, lang, word, mapper.writeValueAsString(inputs));
        }
    }

    private record Pending(long id, List<Input> inputs, boolean active) {}

    private List<Input> read(String json) {
        return List.of(mapper.readValue(json, Input[].class));
    }

    @Transactional
    public Work next() {
        record Head(String lang, UUID batch) {}
        var heads = jdbc.query("""
                select language,batch from lexicon.classification_work
                where due<=now() order by due,id limit 1 for update skip locked
                """, (rs, i) -> new Head(rs.getString(1), rs.getObject(2, UUID.class)));
        if (heads.isEmpty()) return null;
        var head = heads.getFirst();
        UUID id = head.batch();
        if (id == null) {
            id = UUID.randomUUID();
            // Keep a whole headword together even when it alone exceeds the usual request size.
            jdbc.update("""
                    with ready as (
                       select id,due,jsonb_array_length(senses) n from lexicon.classification_work
                       where language=? and batch is null and due<=now()
                       order by due,id limit 100 for update skip locked
                    ), page as (
                       select id,n,sum(n) over(order by due,id) as total from ready
                    )
                    update lexicon.classification_work set batch=?
                    where id in(select id from page where total<=100 or total=n)
                    """, head.lang(), id);
        }
        jdbc.update("update lexicon.classification_work set due=now()+interval '60 seconds' where batch=?", id);
        var pending = locked(id);
        if (pending.stream().noneMatch(Pending::active)) {
            clear(id);
            return null;
        }
        return new Work(
                id,
                head.lang(),
                pending.stream().flatMap(p -> p.inputs().stream()).toList());
    }

    private List<Pending> locked(UUID id) {
        return jdbc.query("""
                select id,senses,active from lexicon.classification_work where batch=? order by id for update
                """, (rs, i) -> new Pending(rs.getLong(1), read(rs.getString(2)), rs.getBoolean(3)), id);
    }

    /** A lost acknowledgement, stale revision or mismatched answer must never overwrite a newer decision. */
    @Transactional
    public boolean finish(UUID id, String fingerprint, String axes, List<Row> rows) {
        var pending = locked(id);
        if (pending.isEmpty()) return false;
        int index = 0;
        var live = new ArrayList<Row>();
        for (var word : pending) {
            for (var input : word.inputs()) {
                if (!input.needed()) continue;
                if (index >= rows.size()) return false;
                var row = rows.get(index++);
                if (!input.key().equals(row.key()) || !input.sha().equals(row.sha())) return false;
                if (word.active()) live.add(row);
            }
        }
        if (index != rows.size()) return false;
        if (!live.isEmpty()) decisions.publish(fingerprint, axes, mapper.writeValueAsString(live));
        clear(id);
        return true;
    }

    private void clear(UUID id) {
        jdbc.update("delete from lexicon.classification_work where batch=?", id);
    }
}
