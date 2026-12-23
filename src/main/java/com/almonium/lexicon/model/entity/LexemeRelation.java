package com.almonium.lexicon.model.entity;

import static lombok.AccessLevel.PRIVATE;

import com.almonium.lexicon.util.UuidV7;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import lombok.experimental.FieldDefaults;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/**
 * A link from a lexeme to another lemma, by its type: what it derives from, its aspect partner, a look-alike. The
 * target is named by lemma and pos because the writer sees one headword at a time; {@code target} is resolved to a
 * lexeme when that lemma is in the lexicon, at publish time or when the target arrives later.
 */
@Entity
@Getter
@Setter
@NoArgsConstructor
@FieldDefaults(level = PRIVATE)
@EqualsAndHashCode(of = {"id"})
@Table(schema = "lexicon", name = "lexeme_relation")
public class LexemeRelation {
    @Id
    @UuidV7
    UUID id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "lexeme_id")
    Lexeme lexeme;

    int position;
    String type;
    String targetLemma;
    String targetPos;

    UUID targetKey;
    Integer targetHomograph;

    // Resolve against the current rows, including a target published after this relation.
    @org.hibernate.annotations.Formula("""
            (select t.id from lexicon.lexeme t
              where t.language = (select source.language from lexicon.lexeme source where source.id = lexeme_id)
                and t.lemma = target_lemma and t.pos = target_pos and t.homograph_no = target_homograph
                and (t.published_key = target_key or t.published_key is null))
            """)
    UUID resolvedTargetId;

    String evidence;

    /** The senses of this lexeme, counted from 1, that the relation holds for; null for all of them. */
    @JdbcTypeCode(SqlTypes.JSON)
    List<Integer> senses;

    /**
     * Only with form_of: which form of the target this lexeme is, in the values the form carries among the target's
     * forms (them of they: Case Acc, Number Plur, Person 3).
     */
    @JdbcTypeCode(SqlTypes.JSON)
    Map<String, Object> features;
}
