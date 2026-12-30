-- Republish replaces physical sense rows. The ingest key survives and retired keys no longer join.
CREATE TABLE lexicon.classifier (
    id integer GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    fingerprint text UNIQUE NOT NULL,
    taxonomies jsonb NOT NULL
);
CREATE TABLE lexicon.sense_classification (
    sense_key uuid PRIMARY KEY,
    classifier integer NOT NULL REFERENCES lexicon.classifier,
    input_sha bytea NOT NULL,
    topics text[] NOT NULL,
    functions text[] NOT NULL
);
CREATE INDEX ix_sense_topics ON lexicon.sense_classification USING gin (topics);
CREATE INDEX ix_sense_functions ON lexicon.sense_classification USING gin (functions);
CREATE INDEX ix_classification_classifier ON lexicon.sense_classification (classifier);
