-- Index the wording readers see. A frame's slots are literal, never wildcards.
-- The old slot may still publish during a rollout, so maintain this in PostgreSQL.
CREATE FUNCTION lexicon.usage_phrases(collocations jsonb, frames jsonb, patterns jsonb)
RETURNS TABLE(phrase text) LANGUAGE sql IMMUTABLE PARALLEL SAFE AS $$
    SELECT btrim(value) FROM jsonb_array_elements_text(collocations)
    UNION
    SELECT btrim(value) FROM jsonb_array_elements_text(frames)
    UNION
    SELECT btrim(value->>'frame') FROM jsonb_array_elements(patterns)
$$;

CREATE TABLE lexicon.usage_phrase (
    sense_id uuid NOT NULL,
    language varchar(8) NOT NULL,
    phrase text NOT NULL,
    normalized text COLLATE "C" GENERATED ALWAYS AS (lower(normalize(phrase))) STORED
);

CREATE FUNCTION lexicon.index_usage() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF TG_OP = 'UPDATE' THEN
        DELETE FROM lexicon.usage_phrase WHERE sense_id = OLD.id;
    END IF;
    INSERT INTO lexicon.usage_phrase (sense_id, language, phrase)
    SELECT NEW.id, l.language, p.phrase
    FROM lexicon.lexeme l, lexicon.usage_phrases(NEW.collocations, NEW.frames, NEW.patterns) p
    WHERE l.id = NEW.lexeme_id AND p.phrase <> '';
    RETURN NEW;
END
$$;

-- Installing the trigger before the initial scan serializes publication with the build.
CREATE TRIGGER index_usage AFTER INSERT OR UPDATE OF collocations, frames, patterns, lexeme_id
ON lexicon.sense FOR EACH ROW EXECUTE FUNCTION lexicon.index_usage();

INSERT INTO lexicon.usage_phrase (sense_id, language, phrase)
SELECT s.id, l.language, p.phrase
FROM lexicon.sense s JOIN lexicon.lexeme l ON l.id = s.lexeme_id
CROSS JOIN LATERAL lexicon.usage_phrases(s.collocations, s.frames, s.patterns) p
WHERE p.phrase <> '';

CREATE INDEX ix_usage_prefix ON lexicon.usage_phrase (language, normalized);
CREATE INDEX ix_usage_sense ON lexicon.usage_phrase (sense_id);
ALTER TABLE lexicon.usage_phrase ADD FOREIGN KEY (sense_id) REFERENCES lexicon.sense(id) ON DELETE CASCADE;
