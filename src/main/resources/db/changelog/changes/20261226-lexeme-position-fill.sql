-- The place of every lexeme among those of its entry, read from the entry as it was last published: the order
-- its writer listed them in. Only entries of several lexemes are read; a lexeme alone is first already, and one
-- the published entry does not name stays first beside the others.
UPDATE lexicon.lexeme l
SET "position" = d.place
FROM (
    SELECT v.language, v.headword, x.place, x.lexeme
    FROM lexicon.entry_version v
    CROSS JOIN LATERAL jsonb_array_elements(v.document -> 'lexemes') WITH ORDINALITY AS x(lexeme, place)
    WHERE (v.language, v.headword) IN (
              SELECT o.language, o.headword FROM lexicon.lexeme o
              GROUP BY o.language, o.headword HAVING count(*) > 1)
      AND v.version = (
              SELECT max(n.version) FROM lexicon.entry_version n
              WHERE n.language = v.language AND n.headword = v.headword)
      AND jsonb_typeof(v.document -> 'lexemes') = 'array'
) d
WHERE l.language = d.language
  AND l.headword = d.headword
  AND l.lemma = d.lexeme ->> 'lemma'
  AND l.pos = d.lexeme ->> 'pos'
  AND l.homograph_no = coalesce((d.lexeme ->> 'homograph')::integer, 1);
