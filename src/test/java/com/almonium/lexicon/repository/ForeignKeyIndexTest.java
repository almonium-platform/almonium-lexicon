package com.almonium.lexicon.repository;

import static org.assertj.core.api.Assertions.assertThat;

import com.almonium.lexicon.config.PostgresContainer;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.testcontainers.context.ImportTestcontainers;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Publishing an entry again deletes the rows it replaces, and every delete makes the database look for the rows
 * that point at the deleted one. A foreign key whose column leads no index makes that a read of the whole child
 * table: 62 ms for each deleted form while {@code pronunciation.lexeme_form_id} had none.
 */
@DataJpaTest
@ImportTestcontainers(PostgresContainer.class)
class ForeignKeyIndexTest {
    @Autowired
    JdbcTemplate jdbc;

    @Test
    void theRowsThatPointAtADeletedRowAreFoundByAnIndex() {
        List<String> unindexed = jdbc.queryForList("""
                select c.conrelid::regclass || '.' || a.attname
                from pg_constraint c
                join pg_namespace n on n.oid = c.connamespace
                join pg_attribute a on a.attrelid = c.conrelid and a.attnum = c.conkey[1]
                where c.contype = 'f'
                  and n.nspname = 'lexicon'
                  and cardinality(c.conkey) = 1
                  and not exists (
                      select 1 from pg_index i
                      where i.indrelid = c.conrelid and i.indkey[0] = c.conkey[1])
                order by 1
                """, String.class);

        assertThat(unindexed).isEmpty();
    }
}
