package com.almonium.lexicon.model.entity;

import static lombok.AccessLevel.PRIVATE;

import com.almonium.lexicon.util.UuidV7;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import java.util.UUID;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import lombok.experimental.FieldDefaults;

/**
 * A sense rendered in a language the reader knows: one of the entry's translations of the sense, the most usual of a
 * language first ({@code rank}). {@code usedWhen} says, in the reader's language, when this one is the one to use,
 * where the translations of the sense are not interchangeable. {@code exact} is false when the writer could only
 * approximate; {@code collidesWith} names another sense this gloss would be mistaken for, when known. Nothing
 * fills those two today.
 */
@Entity
@Getter
@Setter
@NoArgsConstructor
@FieldDefaults(level = PRIVATE)
@EqualsAndHashCode(of = {"id"})
@Table(schema = "lexicon", name = "sense_gloss")
public class SenseGloss {
    @Id
    @UuidV7
    UUID id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "sense_id")
    Sense sense;

    String fluentLanguage;
    String gloss;
    int rank;
    String usedWhen;
    Boolean exact;
    String collidesWith;
}
