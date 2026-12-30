-- A frozen batch keeps superseded rows until the answer arrives, preserving the paid request.
create table lexicon.classification_work (
    id bigint generated always as identity primary key,
    language text not null,
    headword text not null,
    senses jsonb not null,
    active boolean not null default true,
    batch uuid,
    due timestamptz not null default now()
);
create unique index classification_current on lexicon.classification_work(language,headword) where active;
create index classification_due on lexicon.classification_work(due,id);
create index classification_batch on lexicon.classification_work(batch) where batch is not null;
