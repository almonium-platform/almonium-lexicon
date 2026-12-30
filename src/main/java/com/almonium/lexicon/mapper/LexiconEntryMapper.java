package com.almonium.lexicon.mapper;

import com.almonium.lexicon.dto.response.LexiconEntryResponse;
import com.almonium.lexicon.dto.response.LexiconEntryResponse.Capabilities;
import com.almonium.lexicon.dto.response.LexiconEntryResponse.ClipView;
import com.almonium.lexicon.dto.response.LexiconEntryResponse.CueView;
import com.almonium.lexicon.dto.response.LexiconEntryResponse.ExampleView;
import com.almonium.lexicon.dto.response.LexiconEntryResponse.FormView;
import com.almonium.lexicon.dto.response.LexiconEntryResponse.GlossView;
import com.almonium.lexicon.dto.response.LexiconEntryResponse.HomophoneView;
import com.almonium.lexicon.dto.response.LexiconEntryResponse.LexemeView;
import com.almonium.lexicon.dto.response.LexiconEntryResponse.PartView;
import com.almonium.lexicon.dto.response.LexiconEntryResponse.PronunciationView;
import com.almonium.lexicon.dto.response.LexiconEntryResponse.Provenance;
import com.almonium.lexicon.dto.response.LexiconEntryResponse.RelationView;
import com.almonium.lexicon.dto.response.LexiconEntryResponse.SenseView;
import com.almonium.lexicon.model.entity.AudioClip;
import com.almonium.lexicon.model.entity.Lexeme;
import com.almonium.lexicon.model.entity.LexemeForm;
import com.almonium.lexicon.model.entity.LexemePart;
import com.almonium.lexicon.model.entity.LexemeRelation;
import com.almonium.lexicon.model.entity.LexiconBuild;
import com.almonium.lexicon.model.entity.Pronunciation;
import com.almonium.lexicon.model.entity.Sense;
import com.almonium.lexicon.model.entity.SenseCue;
import com.almonium.lexicon.model.entity.SenseExample;
import com.almonium.lexicon.model.entity.SenseGloss;
import com.almonium.lexicon.model.enums.ClipStatus;
import com.almonium.lexicon.service.PronunciationGuide;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.springframework.stereotype.Component;

/** Shapes lexicon rows into the one entry every client reads. Written by hand: the graph is deep and computed. */
@Component
public class LexiconEntryMapper {
    /** Where {@code LexiconClipController} serves a clip, relative to the API base the client already knows. */
    static final String CLIP_PATH = "/public/lexicon/clips/";

    private static final Comparator<AudioClip> VERIFIED_FIRST = Comparator.comparing(
                    (AudioClip clip) -> clip.getStatus() != ClipStatus.VERIFIED)
            .thenComparing(AudioClip::getCreatedAt);

    /**
     * {@code matches} pairs each lexeme with the form the reader's word matched, or null when it named the lexeme;
     * {@code clips} holds every clip of these lexemes' pronunciations, by pronunciation id, fetched up front.
     */
    public LexiconEntryResponse toResponse(
            String language,
            String text,
            Map<Lexeme, LexemeForm> matches,
            Map<UUID, List<AudioClip>> clips,
            Map<UUID, List<HomophoneView>> homophones) {
        List<LexemeView> lexemes = new ArrayList<>();
        matches.forEach((lexeme, matched) -> lexemes.add(toView(
                lexeme, matched, clips, homophones.getOrDefault(lexeme.getId(), List.of()), lexeme.getSenses())));
        return new LexiconEntryResponse(language, text, lexemes, PronunciationGuide.of(language));
    }

    public LexiconEntryResponse usage(
            String language, String text, Map<Lexeme, List<Sense>> groups, Map<UUID, List<AudioClip>> clips) {
        List<LexemeView> lexemes = new ArrayList<>();
        groups.forEach((lexeme, senses) -> lexemes.add(toView(lexeme, null, clips, List.of(), senses)));
        return new LexiconEntryResponse(language, text, lexemes, PronunciationGuide.of(language), true);
    }

    private LexemeView toView(
            Lexeme lexeme,
            LexemeForm matched,
            Map<UUID, List<AudioClip>> clips,
            List<HomophoneView> homophones,
            List<Sense> selected) {
        List<FormView> forms = lexeme.getForms().stream().map(this::toView).toList();
        List<PronunciationView> pronunciations = lexeme.getPronunciations().stream()
                .map(pronunciation -> toView(pronunciation, clips.getOrDefault(pronunciation.getId(), List.of())))
                .toList();
        List<SenseView> senses = selected.stream().map(this::toView).toList();
        List<RelationView> relations =
                lexeme.getRelations().stream().map(this::toView).toList();
        List<PartView> parts = lexeme.getParts().stream().map(this::toView).toList();
        return new LexemeView(
                lexeme.getId(),
                lexeme.getHeadword(),
                lexeme.getLemma(),
                lexeme.getPos(),
                lexeme.getHomographNo(),
                lexeme.getKind(),
                lexeme.getGrammar(),
                lexeme.getSpellings(),
                lexeme.getComponents(),
                lexeme.getSeparable(),
                lexeme.getZipf() == null ? null : lexeme.getZipf().doubleValue(),
                lexeme.getStatus().label(),
                matched == null ? null : toView(matched),
                forms,
                pronunciations,
                senses,
                relations,
                homophones,
                parts,
                new Capabilities(
                        !forms.isEmpty(),
                        senses.stream().anyMatch(sense -> sense.cefr() != null),
                        pronunciations.stream().anyMatch(pronunciation -> pronunciation.phonemic() != null),
                        pronunciations.stream()
                                .flatMap(pronunciation -> pronunciation.clips().stream())
                                .anyMatch(clip -> ClipStatus.VERIFIED.label().equals(clip.status())),
                        !parts.isEmpty(),
                        !relations.isEmpty()),
                provenance(lexeme));
    }

    private FormView toView(LexemeForm form) {
        return new FormView(
                form.getId(),
                form.getForm(),
                form.getFeatures(),
                form.getVarieties(),
                form.getSenseKeys(),
                form.getReading(),
                form.getNotation(),
                form.getNote(),
                form.getFrequency());
    }

    private PronunciationView toView(Pronunciation pronunciation, List<AudioClip> clips) {
        return new PronunciationView(
                pronunciation.getId(),
                pronunciation.getForm() == null ? null : pronunciation.getForm().getId(),
                pronunciation.getVariety(),
                pronunciation.getRank(),
                pronunciation.getPhonemic(),
                pronunciation.getReading(),
                pronunciation.getNotation(),
                pronunciation.getAccent(),
                pronunciation.getSpelling(),
                pronunciation.getNote(),
                pronunciation.getContext(),
                pronunciation.getBefore(),
                pronunciation.getWeak(),
                pronunciation.getStatus().label(),
                clips.stream().sorted(VERIFIED_FIRST).map(this::toView).toList());
    }

    private ClipView toView(AudioClip clip) {
        return new ClipView(
                clip.getId(),
                clip.getEngine(),
                clip.getVoice(),
                clip.getPace(),
                clip.getFormat(),
                clip.getDurationMs(),
                clip.getStatus().label(),
                CLIP_PATH + clip.getId());
    }

    private SenseView toView(Sense sense) {
        Map<String, List<GlossView>> glosses = new LinkedHashMap<>();
        for (SenseGloss gloss : sense.getGlosses()) {
            glosses.computeIfAbsent(gloss.getFluentLanguage(), language -> new ArrayList<>())
                    .add(new GlossView(
                            gloss.getGloss(), gloss.getExact(), gloss.getCollidesWith(), gloss.getUsedWhen()));
        }
        return new SenseView(
                sense.getId(),
                sense.getSenseKey(),
                sense.getPosition(),
                sense.getDefinition(),
                sense.getCefr(),
                sense.getCefrSource(),
                sense.getLabels(),
                sense.getGrammar(),
                sense.getFrames(),
                sense.getPatterns(),
                sense.getCollocations(),
                sense.getAntonyms(),
                sense.getSpellings(),
                sense.getStandardAlternative(),
                sense.getRegions(),
                glosses,
                sense.getExamples().stream().map(this::toView).toList(),
                sense.getCues().stream().map(this::toView).toList(),
                sense.getNoWord() == null ? Map.of() : sense.getNoWord());
    }

    private ExampleView toView(SenseExample example) {
        return new ExampleView(example.getText(), example.getOrigin(), example.getTranslation());
    }

    private CueView toView(SenseCue cue) {
        return new CueView(cue.getKind(), cue.getText(), cue.getDifficulty());
    }

    private RelationView toView(LexemeRelation relation) {
        return new RelationView(
                relation.getType(),
                relation.getTargetLemma(),
                relation.getTargetPos(),
                relation.getResolvedTargetId(),
                relation.getEvidence(),
                relation.getSenses(),
                relation.getFeatures());
    }

    private PartView toView(LexemePart part) {
        return new PartView(part.getText(), part.getGloss(), part.getRole());
    }

    private Provenance provenance(Lexeme lexeme) {
        LexiconBuild build = lexeme.latestBuild();
        if (build == null) {
            return null;
        }
        return new Provenance(
                build.getWriter(),
                build.getModel(),
                build.getPromptVersion(),
                build.getRegisterVersion(),
                build.getSchemaVersion(),
                lexeme.getEntryVersion(),
                Objects.requireNonNull(build.getBuiltAt()));
    }
}
