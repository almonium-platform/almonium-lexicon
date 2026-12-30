package com.almonium.lexicon.repository;

import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
@RequiredArgsConstructor
public class FormationStore {
    private final JdbcTemplate jdbc;

    public record Split(String word, String base, String form) {}

    public record Batch(UUID id, String language, String reviewer, List<Split> entries) {}

    public List<Split> approved(String language, String word) {
        return jdbc.query("""
                select base, form from lexicon.formation where language=? and word=?
                  and active and opus and astra order by id
                """, (rs, i) -> new Split(word, rs.getString(1), rs.getString(2)), language, word);
    }

    public void replace(String language, String word, List<Split> proposals, boolean first) {
        if (!first
                && !Boolean.TRUE.equals(jdbc.queryForObject(
                        "select exists(select 1 from lexicon.formation where language=? and word=?)",
                        Boolean.class,
                        language,
                        word))) return;
        jdbc.update("update lexicon.formation set active=false where language=? and word=? and active", language, word);
        for (var split : proposals) {
            jdbc.update("""
                    insert into lexicon.formation (language, word, base, form) values (?, ?, ?, ?)
                    on conflict (language, word, base, form) do update set active=true
                    """, language, word, split.base(), split.form());
        }
    }

    /** Freeze membership on first dispatch. A lost answer or an exhausted plan reuses the same request. */
    @Transactional
    public Batch next() {
        record Head(String language, UUID batch, boolean second) {}
        var heads =
                jdbc.query("""
                select language,batch,opus is true from lexicon.formation
                where due <= now() and (active or batch is not null)
                order by due,id limit 1 for update skip locked
                """, (rs, i) -> new Head(rs.getString(1), rs.getObject(2, UUID.class), rs.getBoolean(3)));
        if (heads.isEmpty()) return null;
        var head = heads.getFirst();
        var id = head.batch();
        if (id == null) {
            id = UUID.randomUUID();
            jdbc.update("""
                    update lexicon.formation set batch=? where id in
                    (select id from lexicon.formation where batch is null and language=? and active and due<=now()
                    order by due,id limit 100 for update skip locked)
                    """, id, head.language());
        }
        jdbc.update(
                "update lexicon.formation set due=now()+interval '5 minutes' where batch=? and due is not null", id);
        return new Batch(id, head.language(), head.second() ? "astra" : "opus", rows(id));
    }

    private List<Split> rows(UUID id) {
        return jdbc.query("""
                select word,base,form from lexicon.formation where batch=? and due is not null order by id
                """, (rs, i) -> new Split(rs.getString(1), rs.getString(2), rs.getString(3)), id);
    }

    @Transactional
    public boolean finish(Batch batch, List<Integer> approved) {
        var id = batch.id();
        var stages = jdbc.query("""
                select opus is true from lexicon.formation where batch=? and language=? and due is not null order by id for update
                """, (rs, i) -> rs.getBoolean(1), id, batch.language());
        if (stages.isEmpty()
                || !(stages.getFirst() ? "astra" : "opus").equals(batch.reviewer())
                || !rows(id).equals(batch.entries())) return false;
        boolean second = stages.getFirst();
        var sql = second ? """
                update lexicon.formation set astra=?,due=null where batch=? and word=? and base=? and form=?
                """ : """
                update lexicon.formation set opus=?,due=case when ? then now() end where batch=? and word=? and base=? and form=?
                """;
        for (int i = 0; i < batch.entries().size(); i++) {
            var row = batch.entries().get(i);
            var yes = approved.contains(i + 1);
            if (second) jdbc.update(sql, yes, id, row.word(), row.base(), row.form());
            else jdbc.update(sql, yes, yes, id, row.word(), row.base(), row.form());
        }
        return true;
    }
}
