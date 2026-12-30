package com.almonium.lexicon.repository;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
@RequiredArgsConstructor
public class ClassificationStore {
    private final JdbcTemplate jdbc;

    @Transactional
    public int publish(String fingerprint, String taxonomies, String rows) {
        jdbc.update("""
                insert into lexicon.classifier(fingerprint,taxonomies) values (?,?::jsonb)
                on conflict do nothing
                """, fingerprint, taxonomies);
        Integer classifier = jdbc.queryForObject(
                "select id from lexicon.classifier where fingerprint=? and taxonomies=?::jsonb",
                Integer.class,
                fingerprint,
                taxonomies);
        return jdbc.update("""
                insert into lexicon.sense_classification as old (sense_key,classifier,input_sha,topics,functions)
                select r.key, ?, decode(r.sha,'hex'), r.topics, r.functions
                from jsonb_to_recordset(?::jsonb) r(key uuid, sha text, topics text[], functions text[])
                on conflict (sense_key) do update set classifier=excluded.classifier, input_sha=excluded.input_sha,
                    topics=excluded.topics, functions=excluded.functions
                where (old.classifier,old.input_sha,old.topics,old.functions) is distinct from
                      (excluded.classifier,excluded.input_sha,excluded.topics,excluded.functions)
                """, classifier, rows);
    }
}
