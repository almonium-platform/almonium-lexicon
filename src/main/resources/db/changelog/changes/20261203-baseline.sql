-- The dictionary as it stood when it left the application's database on 3 December 2026: the structure of the
-- lexicon schema there, taken with pg_dump, without the two tables that recorded what members did (their reports
-- and the comparisons written for them), which stayed with the accounts.

CREATE SCHEMA IF NOT EXISTS lexicon;

CREATE EXTENSION IF NOT EXISTS fuzzystrmatch;

CREATE FUNCTION lexicon.fold(word text) RETURNS text
    LANGUAGE sql IMMUTABLE STRICT PARALLEL SAFE
    RETURN replace(replace(replace(replace(regexp_replace(NORMALIZE(translate(lower(word), '’‘ʼ­'::text, ''''''''::text), NFD), '[̀-ͯ]'::text, ''::text, 'g'::text), 'ß'::text, 'ss'::text), 'æ'::text, 'ae'::text), 'œ'::text, 'oe'::text), 'ø'::text, 'o'::text);

CREATE TABLE lexicon.audio_clip (
    id uuid NOT NULL,
    pronunciation_id uuid NOT NULL,
    engine character varying(64) NOT NULL,
    voice character varying(64) NOT NULL,
    model character varying(64) NOT NULL,
    pace numeric(3,2) NOT NULL,
    format character varying(16) NOT NULL,
    object_key character varying(500) NOT NULL,
    byte_size integer NOT NULL,
    duration_ms integer NOT NULL,
    status character varying(16) NOT NULL,
    transcript character varying(200),
    character_cost numeric(8,2),
    created_at timestamp with time zone NOT NULL
);

CREATE TABLE lexicon.entry_alias (
    id uuid NOT NULL,
    language character varying(8) NOT NULL,
    headword character varying(200) NOT NULL,
    alias character varying(200) NOT NULL,
    normalized_alias character varying(200) NOT NULL
);

CREATE TABLE lexicon.entry_version (
    id uuid NOT NULL,
    language character varying(8) NOT NULL,
    headword character varying(200) NOT NULL,
    version integer NOT NULL,
    writer character varying(64),
    schema_version character varying(16),
    document jsonb NOT NULL,
    built_at timestamp with time zone NOT NULL
);

CREATE TABLE lexicon.lexeme (
    id uuid NOT NULL,
    language character varying(8) NOT NULL,
    headword character varying(200) NOT NULL,
    lemma character varying(200) NOT NULL,
    pos character varying(8) NOT NULL,
    homograph_no integer NOT NULL,
    kind character varying(16) NOT NULL,
    grammar jsonb NOT NULL,
    zipf numeric(4,2),
    entry_version integer NOT NULL,
    status character varying(16) NOT NULL,
    created_at timestamp with time zone NOT NULL,
    updated_at timestamp with time zone NOT NULL,
    spellings jsonb,
    components jsonb,
    separable boolean
);

CREATE TABLE lexicon.lexeme_form (
    id uuid NOT NULL,
    lexeme_id uuid NOT NULL,
    language character varying(8) NOT NULL,
    "position" integer NOT NULL,
    form character varying(200) NOT NULL,
    normalized_form character varying(200) NOT NULL,
    features jsonb NOT NULL,
    varieties jsonb,
    sense_keys jsonb,
    reading text,
    notation character varying(16),
    note character varying(120)
);

CREATE TABLE lexicon.lexeme_parts (
    id uuid NOT NULL,
    lexeme_id uuid NOT NULL,
    "position" integer NOT NULL,
    text character varying(200) NOT NULL,
    gloss text NOT NULL,
    role character varying(16) NOT NULL
);

CREATE TABLE lexicon.lexeme_relation (
    id uuid NOT NULL,
    lexeme_id uuid NOT NULL,
    "position" integer NOT NULL,
    type character varying(16) NOT NULL,
    target_lemma character varying(200) NOT NULL,
    target_pos character varying(8),
    target_lexeme_id uuid,
    evidence text,
    senses jsonb
);

CREATE TABLE lexicon.lexicon_build (
    id uuid NOT NULL,
    lexeme_id uuid NOT NULL,
    writer character varying(64) NOT NULL,
    model character varying(64),
    prompt_version character varying(16),
    register_version character varying(16),
    schema_version character varying(16) NOT NULL,
    effort character varying(16),
    list_cost_usd numeric(10,6),
    relabel_cost_usd numeric(10,6),
    input_tokens integer,
    output_tokens integer,
    cache_read_tokens integer,
    cache_write_tokens integer,
    verdicts jsonb,
    meta jsonb,
    built_at timestamp with time zone NOT NULL
);

CREATE TABLE lexicon.pronunciation (
    id uuid NOT NULL,
    lexeme_id uuid NOT NULL,
    lexeme_form_id uuid,
    variety character varying(8) NOT NULL,
    phonemic character varying(200),
    reading text,
    engine_input text,
    status character varying(16) NOT NULL,
    source character varying(64) NOT NULL,
    rank integer DEFAULT 1 NOT NULL,
    note character varying(16),
    notation character varying(16),
    accent integer,
    spelling character varying(200)
);

CREATE TABLE lexicon.rejected_headword (
    id uuid NOT NULL,
    language character varying(8) NOT NULL,
    headword character varying(200) NOT NULL,
    reason text NOT NULL,
    writer character varying(64) NOT NULL,
    model character varying(64),
    prompt_version character varying(16),
    rejected_at timestamp with time zone NOT NULL
);

CREATE TABLE lexicon.sense (
    id uuid NOT NULL,
    lexeme_id uuid NOT NULL,
    "position" integer NOT NULL,
    definition text NOT NULL,
    cefr character varying(2),
    cefr_source character varying(16),
    grammar jsonb,
    regions jsonb,
    sense_key uuid DEFAULT gen_random_uuid() NOT NULL,
    cited jsonb,
    labels jsonb,
    frames jsonb,
    patterns jsonb,
    collocations jsonb,
    antonyms jsonb,
    spellings jsonb,
    standard_alternative character varying(200)
);

CREATE TABLE lexicon.sense_cue (
    id uuid NOT NULL,
    sense_id uuid NOT NULL,
    "position" integer NOT NULL,
    kind character varying(16) NOT NULL,
    text text NOT NULL,
    difficulty character varying(16)
);

CREATE TABLE lexicon.sense_example (
    id uuid NOT NULL,
    sense_id uuid NOT NULL,
    "position" integer NOT NULL,
    text text NOT NULL,
    origin character varying(16) NOT NULL,
    translation jsonb
);

CREATE TABLE lexicon.sense_gloss (
    id uuid NOT NULL,
    sense_id uuid NOT NULL,
    fluent_language character varying(8) NOT NULL,
    gloss text NOT NULL,
    rank integer NOT NULL,
    exact boolean,
    collides_with text
);

CREATE TABLE lexicon.spelling (
    language character varying(8) NOT NULL,
    spelling character varying(200) NOT NULL,
    word character varying(200),
    flags character varying(16) NOT NULL,
    lemmas jsonb NOT NULL,
    unfit character varying(16),
    build character varying(40) NOT NULL
);

ALTER TABLE ONLY lexicon.audio_clip
    ADD CONSTRAINT audio_clip_pkey PRIMARY KEY (id);

ALTER TABLE ONLY lexicon.entry_alias
    ADD CONSTRAINT entry_alias_pkey PRIMARY KEY (id);

ALTER TABLE ONLY lexicon.entry_version
    ADD CONSTRAINT entry_version_pkey PRIMARY KEY (id);

ALTER TABLE ONLY lexicon.lexeme_form
    ADD CONSTRAINT lexeme_form_pkey PRIMARY KEY (id);

ALTER TABLE ONLY lexicon.lexeme_parts
    ADD CONSTRAINT lexeme_parts_pkey PRIMARY KEY (id);

ALTER TABLE ONLY lexicon.lexeme
    ADD CONSTRAINT lexeme_pkey PRIMARY KEY (id);

ALTER TABLE ONLY lexicon.lexeme_relation
    ADD CONSTRAINT lexeme_relation_pkey PRIMARY KEY (id);

ALTER TABLE ONLY lexicon.lexicon_build
    ADD CONSTRAINT lexicon_build_pkey PRIMARY KEY (id);

ALTER TABLE ONLY lexicon.spelling
    ADD CONSTRAINT pk_spelling PRIMARY KEY (language, spelling);

ALTER TABLE ONLY lexicon.pronunciation
    ADD CONSTRAINT pronunciation_pkey PRIMARY KEY (id);

ALTER TABLE ONLY lexicon.rejected_headword
    ADD CONSTRAINT rejected_headword_pkey PRIMARY KEY (id);

ALTER TABLE ONLY lexicon.sense_cue
    ADD CONSTRAINT sense_cue_pkey PRIMARY KEY (id);

ALTER TABLE ONLY lexicon.sense_example
    ADD CONSTRAINT sense_example_pkey PRIMARY KEY (id);

ALTER TABLE ONLY lexicon.sense_gloss
    ADD CONSTRAINT sense_gloss_pkey PRIMARY KEY (id);

ALTER TABLE ONLY lexicon.sense
    ADD CONSTRAINT sense_pkey PRIMARY KEY (id);

ALTER TABLE ONLY lexicon.audio_clip
    ADD CONSTRAINT uq_audio_clip_pronunciation_rendering UNIQUE (pronunciation_id, engine, voice, model, pace, format);

ALTER TABLE ONLY lexicon.entry_alias
    ADD CONSTRAINT uq_entry_alias UNIQUE (language, headword, alias);

ALTER TABLE ONLY lexicon.entry_version
    ADD CONSTRAINT uq_entry_version UNIQUE (language, headword, version);

ALTER TABLE ONLY lexicon.lexeme
    ADD CONSTRAINT uq_lexeme_language_lemma_pos_homograph UNIQUE (language, lemma, pos, homograph_no);

ALTER TABLE ONLY lexicon.pronunciation
    ADD CONSTRAINT uq_pronunciation_lexeme_form_variety_rank UNIQUE NULLS NOT DISTINCT (lexeme_id, lexeme_form_id, variety, rank);

ALTER TABLE ONLY lexicon.rejected_headword
    ADD CONSTRAINT uq_rejected_headword_language_headword UNIQUE (language, headword);

ALTER TABLE ONLY lexicon.sense_gloss
    ADD CONSTRAINT uq_sense_gloss_sense_language_rank UNIQUE (sense_id, fluent_language, rank);

ALTER TABLE ONLY lexicon.sense
    ADD CONSTRAINT uq_sense_key UNIQUE (sense_key);

ALTER TABLE ONLY lexicon.sense
    ADD CONSTRAINT uq_sense_lexeme_position UNIQUE (lexeme_id, "position");

CREATE INDEX ix_entry_alias_language_fold ON lexicon.entry_alias USING btree (language, lexicon.fold((normalized_alias)::text));

CREATE INDEX ix_entry_alias_language_normalized ON lexicon.entry_alias USING btree (language, normalized_alias);

CREATE INDEX ix_entry_alias_normalized ON lexicon.entry_alias USING btree (normalized_alias);

CREATE INDEX ix_entry_version_document ON lexicon.entry_version USING gin (document jsonb_path_ops);

CREATE INDEX ix_lexeme_form_language_fold ON lexicon.lexeme_form USING btree (language, lexicon.fold((normalized_form)::text));

CREATE INDEX ix_lexeme_form_language_normalized ON lexicon.lexeme_form USING btree (language, normalized_form);

CREATE INDEX ix_lexeme_form_lexeme ON lexicon.lexeme_form USING btree (lexeme_id);

CREATE INDEX ix_lexeme_form_normalized ON lexicon.lexeme_form USING btree (normalized_form);

CREATE INDEX ix_lexeme_language_fold_headword ON lexicon.lexeme USING btree (language, lexicon.fold((headword)::text));

CREATE INDEX ix_lexeme_language_fold_lemma ON lexicon.lexeme USING btree (language, lexicon.fold((lemma)::text));

CREATE INDEX ix_lexeme_language_headword ON lexicon.lexeme USING btree (language, headword);

CREATE INDEX ix_lexeme_language_lower_headword ON lexicon.lexeme USING btree (language, lower((headword)::text));

CREATE INDEX ix_lexeme_language_lower_lemma ON lexicon.lexeme USING btree (language, lower((lemma)::text));

CREATE INDEX ix_lexeme_lower_headword ON lexicon.lexeme USING btree (lower((headword)::text));

CREATE INDEX ix_lexeme_lower_lemma ON lexicon.lexeme USING btree (lower((lemma)::text));

CREATE INDEX ix_lexeme_parts_lexeme ON lexicon.lexeme_parts USING btree (lexeme_id);

CREATE INDEX ix_lexeme_relation_lexeme ON lexicon.lexeme_relation USING btree (lexeme_id);

CREATE INDEX ix_lexeme_relation_target ON lexicon.lexeme_relation USING btree (target_lemma, target_pos);

CREATE INDEX ix_lexicon_build_lexeme_built ON lexicon.lexicon_build USING btree (lexeme_id, built_at);

CREATE INDEX ix_pronunciation_spoken ON lexicon.pronunciation USING btree (variety, translate((phonemic)::text, '/.'::text, ''::text)) WHERE (lexeme_form_id IS NULL);

CREATE INDEX ix_sense_cue_sense ON lexicon.sense_cue USING btree (sense_id);

CREATE INDEX ix_sense_example_sense ON lexicon.sense_example USING btree (sense_id);

CREATE INDEX ix_spelling_language_fold ON lexicon.spelling USING btree (language, lexicon.fold((spelling)::text)) WHERE (lexicon.fold((spelling)::text) <> (spelling)::text);

ALTER TABLE ONLY lexicon.audio_clip
    ADD CONSTRAINT fk_audio_clip_pronunciation FOREIGN KEY (pronunciation_id) REFERENCES lexicon.pronunciation(id) ON DELETE CASCADE;

ALTER TABLE ONLY lexicon.lexeme_form
    ADD CONSTRAINT fk_lexeme_form_lexeme FOREIGN KEY (lexeme_id) REFERENCES lexicon.lexeme(id) ON DELETE CASCADE;

ALTER TABLE ONLY lexicon.lexeme_parts
    ADD CONSTRAINT fk_lexeme_parts_lexeme FOREIGN KEY (lexeme_id) REFERENCES lexicon.lexeme(id) ON DELETE CASCADE;

ALTER TABLE ONLY lexicon.lexeme_relation
    ADD CONSTRAINT fk_lexeme_relation_lexeme FOREIGN KEY (lexeme_id) REFERENCES lexicon.lexeme(id) ON DELETE CASCADE;

ALTER TABLE ONLY lexicon.lexeme_relation
    ADD CONSTRAINT fk_lexeme_relation_target FOREIGN KEY (target_lexeme_id) REFERENCES lexicon.lexeme(id) ON DELETE SET NULL;

ALTER TABLE ONLY lexicon.lexicon_build
    ADD CONSTRAINT fk_lexicon_build_lexeme FOREIGN KEY (lexeme_id) REFERENCES lexicon.lexeme(id) ON DELETE CASCADE;

ALTER TABLE ONLY lexicon.pronunciation
    ADD CONSTRAINT fk_pronunciation_lexeme FOREIGN KEY (lexeme_id) REFERENCES lexicon.lexeme(id) ON DELETE CASCADE;

ALTER TABLE ONLY lexicon.pronunciation
    ADD CONSTRAINT fk_pronunciation_lexeme_form FOREIGN KEY (lexeme_form_id) REFERENCES lexicon.lexeme_form(id) ON DELETE CASCADE;

ALTER TABLE ONLY lexicon.sense_cue
    ADD CONSTRAINT fk_sense_cue_sense FOREIGN KEY (sense_id) REFERENCES lexicon.sense(id) ON DELETE CASCADE;

ALTER TABLE ONLY lexicon.sense_example
    ADD CONSTRAINT fk_sense_example_sense FOREIGN KEY (sense_id) REFERENCES lexicon.sense(id) ON DELETE CASCADE;

ALTER TABLE ONLY lexicon.sense_gloss
    ADD CONSTRAINT fk_sense_gloss_sense FOREIGN KEY (sense_id) REFERENCES lexicon.sense(id) ON DELETE CASCADE;

ALTER TABLE ONLY lexicon.sense
    ADD CONSTRAINT fk_sense_lexeme FOREIGN KEY (lexeme_id) REFERENCES lexicon.lexeme(id) ON DELETE CASCADE;
