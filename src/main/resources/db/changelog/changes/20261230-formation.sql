-- One row per exact proposal. Keeping rejected rows makes republishing idempotent.
CREATE TABLE lexicon.formation (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    language text NOT NULL,
    word text NOT NULL,
    base text NOT NULL,
    form text NOT NULL,
    active boolean NOT NULL DEFAULT true,
    batch uuid,
    opus boolean,
    astra boolean,
    due timestamptz DEFAULT now(),
    UNIQUE (language, word, base, form),
    CHECK (astra IS NULL OR opus IS TRUE)
);
CREATE INDEX formation_due ON lexicon.formation (due, id) WHERE due IS NOT NULL;
CREATE INDEX formation_batch ON lexicon.formation (batch) WHERE batch IS NOT NULL;
