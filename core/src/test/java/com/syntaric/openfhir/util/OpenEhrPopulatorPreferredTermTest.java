package com.syntaric.openfhir.util;

import com.google.gson.JsonObject;
import com.syntaric.openfhir.fc.FhirConnectConst;
import com.syntaric.openfhir.fc.schema.Spec;
import com.syntaric.openfhir.fc.schema.terminology.Terminology;
import com.syntaric.openfhir.mapping.helpers.CodedTextPreferredTerms;
import com.syntaric.openfhir.mapping.helpers.MappingHelper;
import com.syntaric.openfhir.terminology.NoOpTerminologyTranslator;
import com.syntaric.openfhir.terminology.OfCoding;
import com.syntaric.openfhir.terminology.TerminologyTranslatorInterface;
import java.util.ArrayList;
import java.util.List;
import org.hl7.fhir.instance.model.api.IBase;
import org.hl7.fhir.r4.model.Coding;
import org.hl7.fhir.r4.model.StringType;
import org.junit.Assert;
import org.junit.Test;

/**
 * FHIR to openEHR for a DV_CODED_TEXT (spec, DV_CODED_TEXT): a CodeableConcept's first coding's {@code display} is
 * the defining code's preferred term, and the value is {@code text}, else that {@code display}, else its
 * {@code code}. A Coding's {@code display} is the value only. The flat format has no place for the preferred term,
 * so the populator holds it next to the flat json, per call. Checked on every FHIR version.
 */
public class OpenEhrPopulatorPreferredTermTest {

    private static final String PATH = "template/observation/coded";
    private static final String OTHER_PATH = "template/observation/other_coded";
    private static final String SNOMED = "http://snomed.info/sct";
    private static final String ICD10 = "http://hl7.org/fhir/sid/icd-10";
    private static final String CODE = "386661006";
    private static final String DISPLAY = "Fever (finding)";
    private static final String TEXT = "Fever";
    private static final Spec.Version[] VERSIONS = {Spec.Version.STU3, Spec.Version.R4, Spec.Version.R4B,
            Spec.Version.R5};

    /** What the populator's hook was told was written. */
    private static final class RecordingHook implements PrePostOpenEhrPopulatorInterface {
        private final List<String> paths = new ArrayList<>();
        private final List<String> values = new ArrayList<>();

        @Override
        public void prePopulateElement(final MappingHelper mappingHelper, final String openEhrPath,
                                       final IBase extractedValue, final String openEhrType,
                                       final JsonObject constructingFlat, final Terminology terminology,
                                       final List<OfCoding> availableCodings) {
        }

        @Override
        public void postPopulateElement(final MappingHelper mappingHelper, final String openEhrPath,
                                        final IBase extractedValue, final String openEhrType,
                                        final JsonObject constructingFlat, final Terminology terminology,
                                        final List<OfCoding> availableCodings, final List<String> addedFlatPaths,
                                        final List<String> addedValues) {
            paths.addAll(addedFlatPaths);
            values.addAll(addedValues);
        }
    }

    /**
     * Translates SNOMED 255604002 "Mild (qualifier value)" to the template's {@code local::at0047}, with the given
     * target display.
     */
    private static final class SeverityTranslator implements TerminologyTranslatorInterface {
        private final String targetDisplay;

        private SeverityTranslator(final String targetDisplay) {
            this.targetDisplay = targetDisplay;
        }

        @Override
        public Coding translateToFhir(final String code, final String system, final String desiredSystem,
                                      final Terminology terminology) {
            return null;
        }

        @Override
        public Coding translateToOpenEhr(final String code, final String system, final String desiredSystem,
                                         final Terminology terminology, final List<OfCoding> availableCodings) {
            return "255604002".equals(code) && SNOMED.equals(system) ? new Coding("local", "at0047", targetDisplay)
                    : null;
        }
    }

    /** The flat json and the preferred terms of one call. */
    private record Call(OpenEhrPopulator populator, JsonObject flat, CodedTextPreferredTerms terms) {

        Call write(final String path, final IBase value, final String rmType) {
            populator.setOpenEhrValue(null, path, value, rmType, false, flat, terminology(), null, terms);
            return this;
        }

        Call write(final IBase value) {
            return write(PATH, value, FhirConnectConst.DV_CODED_TEXT);
        }

        /** A write to an element that offers more than one type: the coded text is its {@code coded_text_value}. */
        Call writeChoice(final IBase value) {
            populator.setOpenEhrValue(null, PATH, value, FhirConnectConst.DV_CODED_TEXT, true, flat, terminology(),
                                      null, terms);
            return this;
        }

        String get(final String suffix) {
            return flat.has(PATH + suffix) ? flat.get(PATH + suffix).getAsString() : null;
        }

        String term() {
            return terms.get(PATH);
        }
    }

    private static Terminology terminology() {
        final Terminology terminology = new Terminology();
        terminology.setType("local");
        return terminology;
    }

    private static Call call(final TerminologyTranslatorInterface translator,
                             final PrePostOpenEhrPopulatorInterface hook) {
        return new Call(new OpenEhrPopulator(new OpenFhirMapperUtils(), translator, hook, new OpenFhirStringUtils()),
                        new JsonObject(), new CodedTextPreferredTerms());
    }

    private static Call call() {
        return call(new NoOpTerminologyTranslator(), new NoOpPrePostOpenEhrPopulator());
    }

    private static IBase concept(final Spec.Version version, final String system, final String code,
                                 final String display, final String text) {
        return switch (version) {
            case STU3 -> new org.hl7.fhir.dstu3.model.CodeableConcept()
                    .addCoding(new org.hl7.fhir.dstu3.model.Coding(system, code, display)).setText(text);
            case R4 -> new org.hl7.fhir.r4.model.CodeableConcept()
                    .addCoding(new org.hl7.fhir.r4.model.Coding(system, code, display)).setText(text);
            case R4B -> new org.hl7.fhir.r4b.model.CodeableConcept()
                    .addCoding(new org.hl7.fhir.r4b.model.Coding(system, code, display)).setText(text);
            case R5 -> new org.hl7.fhir.r5.model.CodeableConcept()
                    .addCoding(new org.hl7.fhir.r5.model.Coding(system, code, display)).setText(text);
        };
    }

    private static IBase concept(final Spec.Version version, final String display, final String text) {
        return concept(version, SNOMED, CODE, display, text);
    }

    private static IBase coding(final Spec.Version version, final String system, final String code,
                                final String display) {
        return switch (version) {
            case STU3 -> new org.hl7.fhir.dstu3.model.Coding(system, code, display);
            case R4 -> new org.hl7.fhir.r4.model.Coding(system, code, display);
            case R4B -> new org.hl7.fhir.r4b.model.Coding(system, code, display);
            case R5 -> new org.hl7.fhir.r5.model.Coding(system, code, display);
        };
    }

    private static IBase string(final Spec.Version version, final String value) {
        return switch (version) {
            case STU3 -> new org.hl7.fhir.dstu3.model.StringType(value);
            case R4 -> new StringType(value);
            case R4B -> new org.hl7.fhir.r4b.model.StringType(value);
            case R5 -> new org.hl7.fhir.r5.model.StringType(value);
        };
    }

    @Test
    public void codeableConceptDisplayIsThePreferredTermAndTextTheValue() {
        for (final Spec.Version version : VERSIONS) {
            final Call call = call().write(concept(version, DISPLAY, TEXT));

            Assert.assertEquals(version.name(), CODE, call.get("|code"));
            Assert.assertEquals(version.name(), TEXT, call.get("|value"));
            Assert.assertEquals(version.name(), DISPLAY, call.term());
        }
    }

    @Test
    public void valueFallsBackFromTextToDisplayToCode() {
        for (final Spec.Version version : VERSIONS) {
            final Call displayOnly = call().write(concept(version, DISPLAY, null));
            Assert.assertEquals(version.name(), DISPLAY, displayOnly.get("|value"));
            Assert.assertEquals(version.name(), DISPLAY, displayOnly.term());

            final Call codeOnly = call().write(concept(version, null, null));
            Assert.assertEquals(version.name(), CODE, codeOnly.get("|value"));
            Assert.assertNull("no display, no preferred term (" + version + ")", codeOnly.term());
        }
    }

    @Test
    public void codingDisplayIsTheValueOnly() {
        for (final Spec.Version version : VERSIONS) {
            final Call call = call().write(coding(version, SNOMED, CODE, DISPLAY));

            Assert.assertEquals(version.name(), CODE, call.get("|code"));
            Assert.assertEquals(version.name(), DISPLAY, call.get("|value"));
            Assert.assertTrue(version.name(), call.terms().isEmpty());
        }
    }

    /** The term is not written to the flat json, so neither the flat json nor the hook ever sees it. */
    @Test
    public void preferredTermNeverReachesTheFlatOrTheHook() {
        for (final Spec.Version version : VERSIONS) {
            final RecordingHook hook = new RecordingHook();
            final Call call = call(new NoOpTerminologyTranslator(), hook).write(concept(version, DISPLAY, TEXT));

            Assert.assertEquals(version.name(), DISPLAY, call.term());
            Assert.assertTrue(version.name(), hook.paths.contains(PATH + "|code"));
            Assert.assertTrue(version + ": " + hook.paths,
                              hook.paths.stream().noneMatch(path -> path.contains("preferred_term")));
            Assert.assertFalse(version + ": " + hook.values, hook.values.contains(DISPLAY));
            Assert.assertEquals(version.name(), call.flat().keySet(), new java.util.HashSet<>(hook.paths));
            Assert.assertTrue(version.name(), call.flat().entrySet().stream()
                    .noneMatch(entry -> DISPLAY.equals(entry.getValue().getAsString())));
        }
    }

    /** A Coding written over the coded text replaces its defining code: the old code's term goes with it. */
    @Test
    public void codingWrittenOverTheCodedTextDropsItsTerm() {
        for (final Spec.Version version : VERSIONS) {
            final Call call = call().write(concept(version, DISPLAY, TEXT))
                    .write(coding(version, ICD10, "R50.9", "Fever, unspecified"));

            Assert.assertEquals(version.name(), "R50.9", call.get("|code"));
            Assert.assertNull(version.name(), call.term());
        }
    }

    /** The write names the element; the coded text, and its term, sit under it at its coded_text_value. */
    @Test
    public void codingWrittenOverAChoicesCodedTextDropsItsTerm() {
        for (final Spec.Version version : VERSIONS) {
            final Call call = call().writeChoice(concept(version, DISPLAY, TEXT));
            final String codedText = PATH + "/" + FhirConnectConst.LEAF_TYPE_CODED_TEXT_VALUE;
            Assert.assertEquals(version.name(), DISPLAY, call.terms().get(codedText));

            call.writeChoice(coding(version, ICD10, "R50.9", null));

            Assert.assertEquals(version.name(), "R50.9", call.flat().get(codedText + "|code").getAsString());
            Assert.assertNull(version.name(), call.terms().get(codedText));
        }
    }

    @Test
    public void codePhraseWrittenOverTheCodedTextDropsItsTerm() {
        for (final Spec.Version version : VERSIONS) {
            final Call call = call().write(concept(version, DISPLAY, TEXT))
                    .write(PATH, coding(version, ICD10, "R50.9", null), FhirConnectConst.CODE_PHRASE);

            Assert.assertEquals(version.name(), "R50.9", call.get("|code"));
            Assert.assertNull(version.name(), call.term());
        }
    }

    @Test
    public void pinnedCodeWrittenOverTheCodedTextDropsItsTerm() {
        for (final Spec.Version version : VERSIONS) {
            final Call call = call().write(concept(version, DISPLAY, TEXT))
                    .write(PATH + "|code", string(version, "R50.9"), FhirConnectConst.DV_CODED_TEXT);

            Assert.assertEquals(version.name(), "R50.9", call.get("|code"));
            Assert.assertNull(version.name(), call.term());
        }
    }

    @Test
    public void codeableConceptWithoutDisplayWrittenOverTheCodedTextDropsItsTerm() {
        for (final Spec.Version version : VERSIONS) {
            final Call call = call().write(concept(version, DISPLAY, TEXT)).write(concept(version, null, TEXT));

            Assert.assertNull(version.name(), call.term());
        }
    }

    @Test
    public void codeableConceptWrittenOverTheCodedTextTakesItsOwnTerm() {
        for (final Spec.Version version : VERSIONS) {
            final Call call = call().write(concept(version, DISPLAY, TEXT))
                    .write(concept(version, ICD10, "R50.9", "Fever, unspecified", null));

            Assert.assertEquals(version.name(), "R50.9", call.get("|code"));
            Assert.assertEquals(version.name(), "Fever, unspecified", call.term());
        }
    }

    /** The preferred term belongs to the defining code; a write of the value alone leaves the code, and its term. */
    @Test
    public void valueWrittenOverTheCodedTextKeepsItsTerm() {
        for (final Spec.Version version : VERSIONS) {
            final Call call = call().write(concept(version, DISPLAY, TEXT))
                    .write(PATH + "|value", string(version, "High temperature"), FhirConnectConst.DV_CODED_TEXT);

            Assert.assertEquals(version.name(), "High temperature", call.get("|value"));
            Assert.assertEquals(version.name(), DISPLAY, call.term());
        }
    }

    @Test
    public void aWriteElsewhereKeepsTheTerm() {
        for (final Spec.Version version : VERSIONS) {
            final Call call = call().write(concept(version, DISPLAY, TEXT))
                    .write(OTHER_PATH, coding(version, ICD10, "R50.9", null), FhirConnectConst.DV_CODED_TEXT);

            Assert.assertEquals(version.name(), DISPLAY, call.term());
        }
    }

    /** A translated code takes its target's display as the term; the source display names the source code. */
    @Test
    public void translatedCodeTakesTheTargetsDisplay() {
        for (final Spec.Version version : VERSIONS) {
            final Call call = call(new SeverityTranslator("Mild"), new NoOpPrePostOpenEhrPopulator())
                    .write(concept(version, SNOMED, "255604002", "Mild (qualifier value)", null));

            Assert.assertEquals(version.name(), "at0047", call.get("|code"));
            Assert.assertEquals(version.name(), "local", call.get("|terminology"));
            Assert.assertEquals(version.name(), "Mild", call.term());
        }
    }

    @Test
    public void translatedCodeWithoutTargetDisplayHasNoTerm() {
        for (final Spec.Version version : VERSIONS) {
            final Call call = call(new SeverityTranslator(null), new NoOpPrePostOpenEhrPopulator())
                    .write(concept(version, SNOMED, "255604002", "Mild (qualifier value)", null));

            Assert.assertEquals(version.name(), "at0047", call.get("|code"));
            Assert.assertNull(version.name(), call.term());
        }
    }
}
