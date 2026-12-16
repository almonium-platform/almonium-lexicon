# Almonium Lexicon Agent Guide

This repository is the Almonium dictionary as a service of its own: Java 25,
Spring Boot, PostgreSQL. It was taken out of `../almonium-be` on 3 December 2026
so that the dictionary exists once. Production's and staging's backends both ask
it, and the paid API will be served from it.

## Answer first, then build

When the owner's message asks a question, answer it before doing anything
else. The answers come first in the reply, in plain words, one for each
question asked, and only then does the work start. A message that both asks
and tells ("why three? put it in one place") gets its answers first and the
change second. Do not answer by pointing at a change you are about to make,
and do not leave a question for the summary at the end of the work. (The
owner, 5 December 2026: five questions went unanswered while an
implementation ran.)

## What it holds and who talks to it

- The `lexicon` schema of its own database (`almonium_lexicon` when deployed):
  entries, senses, forms, pronunciations and their audio clips, the published
  versions of every entry, the index of spellings.
- **Publishers** (the entry writers' publish program, the audio and spelling
  loaders) send signed requests to `/internal/lexicon/entries`,
  `/internal/lexicon/pronunciations` and `/internal/lexicon/spellings`.
- **Backends** ask `POST /internal/lexicon/ask` with
  `{"ask": "<question>", "with": [arguments]}`, signed the same way. The
  questions are the methods of `ask/Dictionary.java`; the backend keeps a copy
  of that interface and reads the answers into the same shapes.
- **Wanted words** (`lexicon.wanted_word`, `service/WantedWords.java`): the
  question `want` lists a word a reader looked up that the dictionary would
  write and has not, one row a word however many readers ask. The studio's
  `lexicon/answer_wanted.py` takes the oldest with the signed
  `POST /internal/lexicon/wanted/take`, writes and publishes the entry, and the
  publication closes the request; `POST /internal/lexicon/wanted/failed` says
  a word cannot be written. A word taken and not finished in
  `WANTED_WRITING_TIME` (15 minutes) is handed out again with a fresh claim id. Only the current claim may refuse or defer a word.
  A transient failure uses the signed /defer endpoint and retries after 15 seconds, doubling to 15 minutes. Readers are signalled by language and canonical headword.
  Nothing limits how many are written in a day: the daily allowance of 300
  was removed on 5 December 2026 at the owner's word, and `LATER` is no
  longer answered.
  Nobody asks on a timer: the writer's `POST /internal/lexicon/wanted/wait`
  with `"hold": seconds` is held open until a word waits, and the question
  `awaited` is held until the word a reader waits for is published or given
  up (`WantedWait`, woken by `WantedSignal`, 25 seconds at most, 100 readers
  held at once). The held `wait` hands out nothing and `take` answers at
  once: until 5 December 2026 `take` itself was held, and a writer restarted
  while its `take` was open left a request that outlived it and was handed
  the next word, which then sat as `writing` with nobody writing it. The
  signal is in this process; while two slots run during a rollout a waiter
  is at worst as late as its own hold.
- **Anyone** may read `/public/lexicon/**`: an entry, suggestions, a clip, the
  entry schema.
- A front door for API customers (keys, quotas) is not built yet.

It keeps nothing about members. Reports on entries, comparisons bought by a
member and cards live in the backend, which names words and senses here by id
and key without a constraint.

## Rules

- The signature is HMAC-SHA256 of `"{timestamp}."` and the raw body under
  `LEXICON_PUBLISHER_SECRET`, in the headers `X-Almonium-Studio-Timestamp` and
  `X-Almonium-Studio-Signature`, no older than five minutes. The secret is the
  backends' publisher secret; it lives in the infra vault, never here.
- A second secret, `LEXICON_ASKER_SECRET` (since 16 December 2026), signs the
  same way and only asks: `/internal/lexicon/ask`, `want` and `requestEntry`
  included, and `/internal/lexicon/sense-candidates`. Publishing, clips,
  spellings and the writer's `/wanted/*` refuse it. It is for a machine that
  reads this dictionary without being trusted to change it: the owner's laptop,
  whose app and studio ask `lexicon.almonium.com` and keep no copy. A new
  internal endpoint takes `verify`; `verifyAsker` only where nothing is written.
- `ask/Dictionary.java` is a contract with `../almonium-be`
  (`learning/lexicon/door/Dictionary.java`): the same questions, and answers of
  the same shapes. `DictionaryContractTest` writes the interface out as text
  and compares it with `src/test/resources/lexicon/dictionary-contract.txt`,
  and the backend's test of the same name compares its copy with the same
  file. After a change, copy `target/dictionary-contract.txt` over that file in
  both repositories. Add, do not change: this service is released first and
  serves backends that have not been released yet, so a new question or a new
  field of an answer is safe and a renamed or removed one is not.
- The entry schema (`src/main/resources/lexicon/entry.schema.json` and its
  public copy) is derived in `../almonium-studio/lexicon`; read
  `../almonium-studio/docs/LEXICON.md` before changing what an entry may contain.
- Liquibase change sets in `src/main/resources/db/changelog/changes` are
  immutable once committed, and only add: the service is replaced slot by slot
  and the studio reads the schema directly with a read-only login.
- One instance serves production and staging. There is no staging copy: a
  change is tried locally and by the tests.
- Keep controllers thin, persistence in repositories, mapping in mappers.
- Stage files by explicit path, review `git diff --cached`, make focused
  commits, never amend.
- Push when done. After a verified commit, push it to `main` without asking
  first: the owner wants finished work deployed, and a commit left local slows
  everyone down. A push also carries any other unpushed commits on `main`;
  that is expected. If the remote moved, rebase onto it and push. Stop to ask
  only when you know the push would ship something broken or half-done. Never
  force-push a shared branch.

## Local run

The local app asks the deployed service, so this one runs on a laptop only
while it is being changed. It starts on request, empty, on a PostgreSQL in
memory, and everything in it is gone when it stops:

```bash
./mvnw -Dmaven.test.skip=true package
docker compose -f ../almonium-be/docker-compose.local.yaml --profile lexicon up -d --build almonium-lexicon
```

`../almonium-be/docs/LOCAL_DEVELOPMENT.md`, "The dictionary", says how to point
the app at it, put entries in it and stop it.

`.env.template` lists the settings for running the jar by hand.

## Verification

```bash
./mvnw verify
```

Integration tests start PostgreSQL with Testcontainers and need a Docker
daemon. Spotless checks formatting during the build; run `spotless:apply` when
formatting changes are intended.

## Deployment

A push to `main` builds a `linux/arm64` image tagged by commit and runs
`playbook-deploy-almonium-lexicon.yaml` from `../almonium-infra`, which swaps
two slots behind `lexicon.almonium.com`. Dispatch the workflow with an image
digest to put an earlier image back. Do not deploy by hand over SSH.
