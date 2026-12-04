-- The words readers looked up that the dictionary could have an entry for and has none: one row a word, asked
-- for by any backend. The studio's writer takes them in the order they were first asked for, and the row is
-- written the moment the word's entry is published.

CREATE TABLE lexicon.wanted_word (
    id uuid NOT NULL,
    language character varying(8) NOT NULL,
    word character varying(200) NOT NULL,
    normalized_word character varying(200) NOT NULL,
    state character varying(16) NOT NULL,
    asked integer NOT NULL,
    attempts integer NOT NULL,
    first_asked_at timestamp with time zone NOT NULL,
    last_asked_at timestamp with time zone NOT NULL,
    taken_at timestamp with time zone,
    finished_at timestamp with time zone,
    failure character varying(500),
    CONSTRAINT wanted_word_pkey PRIMARY KEY (id),
    CONSTRAINT uq_wanted_word UNIQUE (language, normalized_word),
    CONSTRAINT ck_wanted_word_state CHECK (state IN ('waiting', 'writing', 'written', 'failed'))
);

CREATE INDEX ix_wanted_word_state ON lexicon.wanted_word (state, first_asked_at);
CREATE INDEX ix_wanted_word_taken ON lexicon.wanted_word (taken_at);
