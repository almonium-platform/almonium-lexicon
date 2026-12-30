# almonium-lexicon

The Almonium dictionary: entries, pronunciation clips and the index of spellings, served to the Almonium backends
and published into by the entry writers. See `AGENTS.md` for what it holds, who talks to it and how to run it.

## Word formation

The dictionary indexes the examples in `lexicon/affixes.json` together with
`lexicon/formations.tsv` at startup. Each UTF-8 row has a language, exact
headword, base and canonical marked guide form, separated by tabs. The first
export adds 90,440 distinct links approved by Opus and Astra High from Studio's
relationship-backed candidates, excluding 20 already present in the guides.
Keep only joint approvals and deduplicate against published examples on export.
A link applies to the whole guide. It makes no claim about a particular sense.

Newly published headwords can also carry private `meta.formation_candidates`
from Studio. The publication transaction keeps proposals separately in
`lexicon.formation`. A full catalogue refresh does not enrol old entries.
Republishing a tracked word retires missing pairs and reuses the decisions
for identical ones. An active pair joins the reader's results only when
both Opus and Astra have said yes and the guide still exists.

Only the publisher can POST to `/internal/lexicon/formations/take` and
`/internal/lexicon/formations/finish`. Take returns at most eight batches
of up to 100 rows, with a five-minute hold. Batch membership and order stay
fixed for retries. Finish checks the batch, stage and exact entries before
applying one-based approvals. Only Opus approvals go to the Astra stage.
The Studio planner owns model calls and can be offline without holding up a word.
