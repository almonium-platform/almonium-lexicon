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
