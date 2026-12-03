package com.almonium.lexicon.repository;

import com.almonium.lexicon.model.entity.LexemeForm;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface LexemeFormRepository extends JpaRepository<LexemeForm, UUID> {
    List<LexemeForm> findByLanguageAndNormalizedFormOrderByPosition(String language, String normalizedForm);

    /** The forms that are the reader's word once accents, apostrophes and soft hyphens are set aside. */
    @Query(nativeQuery = true, value = """
            select f.* from lexicon.lexeme_form f
            where f.language = :language and lexicon.fold(f.normalized_form) = lexicon.fold(:text)
            order by f.position
            """)
    List<LexemeForm> findByLanguageAndFoldedForm(@Param("language") String language, @Param("text") String text);
}
