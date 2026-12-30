package com.almonium.lexicon.repository;

import com.almonium.lexicon.model.entity.Sense;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

public interface UsageRepository extends Repository<Sense, UUID> {
    @Query(nativeQuery = true, value = """
            select s.* from lexicon.sense s join lexicon.lexeme l on l.id = s.lexeme_id
            where s.id in (select u.sense_id from lexicon.usage_phrase u
                           where u.language = :language and u.normalized = :normalized)
            order by case when starts_with(:normalized, lower(l.headword) || ' ') then length(l.headword) else 0 end desc,
                     l.zipf desc nulls last, l.headword, l.position, s.position, s.id
            """)
    List<Sense> matching(@Param("language") String language, @Param("normalized") String normalized);

    @Query(nativeQuery = true, value = """
            select exists (select from lexicon.usage_phrase
                           where language = :language and normalized = :normalized)
            """)
    boolean contains(@Param("language") String language, @Param("normalized") String normalized);
}
