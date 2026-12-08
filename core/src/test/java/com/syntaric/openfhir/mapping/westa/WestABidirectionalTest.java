package com.syntaric.openfhir.mapping.westa;

import com.google.gson.JsonObject;
import org.hl7.fhir.r4.model.Bundle;
import org.hl7.fhir.r4.model.CodeableConcept;
import org.hl7.fhir.r4.model.Coding;
import org.hl7.fhir.r4.model.Extension;
import org.hl7.fhir.r4.model.IntegerType;
import org.hl7.fhir.r4.model.Observation;
import org.junit.Assert;
import org.junit.Test;

import java.util.List;

/**
 * What the WEST-A mappings claim, asserted in both directions on the hand-authored compositions.
 * <p>
 * The counts are exact on purpose: a model mapping whose {@code metadata.name} is not in
 * {@code context.archetypes} is skipped silently, and the only symptom is a short Bundle.
 */
public class WestABidirectionalTest extends WestATestSupport {

    private static final String RED = WestATemplates.SYNTHETIC + "deteriorating_red.flat.json";
    private static final String GREEN = WestATemplates.SYNTHETIC + "well_green_scale2.flat.json";

    // ---------------------------------------------------------------- forward

    @Test
    public void deterioratingPatientMapsToThreeObservations() {
        prepareWest();
        final Bundle bundle = toFhirBundle(unmarshalFlat(readResource(RED)));

        // NEWS2 + one screening event + triage. The screening EVENT is 0..*, and this composition has one.
        Assert.assertEquals("entry count", 3, bundle.getEntry().size());
        WestAFhirAssertions.assertFhirSide("deteriorating_red", bundle);

        final Observation news2 = singleObservationWithCode(bundle, WestATemplates.NEWS2_TOTAL);
        Assert.assertEquals("final", news2.getStatus().toCode());
        Assert.assertEquals("survey", firstCoding(news2.getCategoryFirstRep()).getCode());
        Assert.assertEquals(WestATemplates.SCT, firstCoding(news2.getCode()).getSystem());
        Assert.assertEquals("NEWS2 total", 14, news2.getValueIntegerType().getValue().intValue());
        Assert.assertEquals("2026-11-19T08:40:00+01:00",
                            news2.getEffectiveDateTimeType().getValueAsString());

        // the eight sub-scores: value is the score (the profile types it integer), the band travels in the
        // project extension because the profile has nowhere for it (README gap N1)
        assertSubScore(news2, WestATemplates.RESPIRATION_RATE, 3, "at0064", "≥25");
        assertSubScore(news2, WestATemplates.SPO2_SCALE_1, 2, "at0032", "92-93");
        assertSubScore(news2, WestATemplates.AIR_OR_OXYGEN, 2, "at0037", "Oxygen");
        assertSubScore(news2, WestATemplates.SYSTOLIC_BP, 2, "at0016", "91-100");
        assertSubScore(news2, WestATemplates.PULSE, 2, "at0011", "111-130");
        assertSubScore(news2, WestATemplates.CONSCIOUSNESS, 3, "at0025", "C, V, P or U");
        assertSubScore(news2, WestATemplates.TEMPERATURE, 0, "at0022", "36.1-38.0");
        // this composition uses SpO2 scale 1, so scale 2 must not be emitted at all
        Assert.assertNull("SpO2 scale 2 must be absent when the source has none",
                          component(news2, WestATemplates.SPO2_SCALE_2));

        // the clinical risk category has no home in the profile either (README gap N2)
        final Extension risk = news2.getExtensionByUrl(WestATemplates.RISK_CATEGORY_EXTENSION);
        Assert.assertNotNull("clinical risk category extension", risk);
        Assert.assertEquals("high", firstCoding((CodeableConcept) risk.getValue()).getCode());
        Assert.assertEquals("http://openfhir.com/westa/fhir/CodeSystem/news2-clinical-risk",
                            firstCoding((CodeableConcept) risk.getValue()).getSystem());

        // triage: the DV_TEXT 'Red' becomes the IG's required coded priority
        final Observation triage = singleObservationWithCode(bundle, WestATemplates.TRIAGE);
        final Coding priority = firstCoding(triage.getValueCodeableConcept());
        Assert.assertEquals(WestATemplates.TRIAGE_PRIORITY_CS, priority.getSystem());
        Assert.assertEquals("1", priority.getCode());
        Assert.assertEquals("Röd", priority.getDisplay());
        // effective comes from the composition: ADMIN_ENTRY.triage.v0 has no time of its own (decision T2)
        Assert.assertEquals("2026-11-19T08:40:00+01:00", triage.getEffectiveDateTimeType().getValueAsString());

        // warning symptoms: two present, two absent, each discriminated by its own local code
        final Observation screening = singleObservationWithCode(bundle, WestATemplates.DYSPNOEA_SCREENING);
        Assert.assertEquals("exam", firstCoding(screening.getCategoryFirstRep()).getCode());
        Assert.assertEquals("4 symptoms screened", 4, screening.getComponent().size());
        assertPresence(screening, "pulmonary-oedema", "373066001");
        assertPresence(screening, "acute-dyspnoea", "373066001");
        assertPresence(screening, "st-elevation", "373067005");
        assertPresence(screening, "new-ecg-changes", "373067005");
    }

    @Test
    public void wellPatientUsesScaleTwoAndOmitsTheScreeningSection() {
        prepareWest();
        final Bundle bundle = toFhirBundle(unmarshalFlat(readResource(GREEN)));

        // the 'Warning symptoms' SECTION is 0..1 and this composition has none
        Assert.assertEquals("entry count", 2, bundle.getEntry().size());
        Assert.assertTrue("no screening Observation expected",
                          observationsWithCode(bundle, WestATemplates.DYSPNOEA_SCREENING).isEmpty());
        WestAFhirAssertions.assertFhirSide("well_green_scale2", bundle);

        final Observation news2 = singleObservationWithCode(bundle, WestATemplates.NEWS2_TOTAL);
        Assert.assertEquals("NEWS2 total", 0, news2.getValueIntegerType().getValue().intValue());
        // scale 2 is populated here and scale 1 is not — the two slices must not be confused
        assertSubScore(news2, WestATemplates.SPO2_SCALE_2, 0, "at0048", "88-92 or ≥93 on air");
        Assert.assertNull("SpO2 scale 1 must be absent", component(news2, WestATemplates.SPO2_SCALE_1));
        // a zero score must survive: it is a real value, not an absent one
        assertSubScore(news2, WestATemplates.AIR_OR_OXYGEN, 0, "at0036", "Air");

        final Observation triage = singleObservationWithCode(bundle, WestATemplates.TRIAGE);
        Assert.assertEquals("4", firstCoding(triage.getValueCodeableConcept()).getCode());
        Assert.assertEquals("Grön", firstCoding(triage.getValueCodeableConcept()).getDisplay());
    }

    // ----------------------------------------------------------------- return

    @Test
    public void deterioratingPatientComesBack() {
        prepareWest();
        final JsonObject flat = backToOpenEhr(toFhirBundle(unmarshalFlat(readResource(RED))));

        Assert.assertEquals(14, flat.get("west/news2/national_early_warning_score_2_news2/total_score").getAsInt());
        // all three DV_ORDINAL parts must return, or the composition is invalid against the OPT
        assertFlat(flat, "west/news2/national_early_warning_score_2_news2/respiration_rate|code", "at0064");
        assertFlat(flat, "west/news2/national_early_warning_score_2_news2/respiration_rate|ordinal", "3");
        assertFlat(flat, "west/news2/national_early_warning_score_2_news2/respiration_rate|value", "≥25");
        // at0064 and at0021 both score 3; the band is what tells them apart, so this asserts the
        // extension really is what carries it back
        assertFlat(flat, "west/news2/national_early_warning_score_2_news2/consciousness|code", "at0025");
        assertFlat(flat, "west/news2/national_early_warning_score_2_news2/clinical_risk_category|code", "at0060");
        assertFlat(flat, "west/news2/national_early_warning_score_2_news2/clinical_risk_category|terminology", "local");
        // the DV_TEXT severity level comes back as the template's English value, not the Swedish display
        assertFlat(flat, "west/west_severity_level/triage/west_severity_level", "Red");

        assertValidComposition(flat);
    }

    @Test
    public void wellPatientComesBack() {
        prepareWest();
        final JsonObject flat = backToOpenEhr(toFhirBundle(unmarshalFlat(readResource(GREEN))));

        Assert.assertEquals(0, flat.get("west/news2/national_early_warning_score_2_news2/total_score").getAsInt());
        assertFlat(flat, "west/news2/national_early_warning_score_2_news2/spo_scale_2|code", "at0048");
        assertFlat(flat, "west/news2/national_early_warning_score_2_news2/spo_scale_2|ordinal", "0");
        Assert.assertFalse("scale 1 must not appear",
                           flat.has("west/news2/national_early_warning_score_2_news2/spo_scale_1|code"));
        assertFlat(flat, "west/west_severity_level/triage/west_severity_level", "Green");

        assertValidComposition(flat);
    }

    @Test
    public void generatedFixtureRoundTripsAndValidates() {
        prepareWest();
        final Bundle bundle = toFhirBundle(unmarshalFlat(readResource(RESOURCES + WestATemplates.WEST_FLAT)));
        // the generator writes three repetitions of the 0..* screening EVENT
        Assert.assertEquals("one NEWS2, three screenings, one triage", 5, bundle.getEntry().size());
        Assert.assertEquals(3, observationsWithCode(bundle, WestATemplates.DYSPNOEA_SCREENING).size());
        WestAFhirAssertions.assertFhirSide("west.flat", bundle);
        assertValidComposition(backToOpenEhr(bundle));
    }

    // ---------------------------------------------------------------- helpers

    /** The sub-score component carries the score as its value and the openEHR band in the project extension. */
    private static void assertSubScore(final Observation news2, final String code, final int score,
                                       final String bandCode, final String bandDisplay) {
        final Observation.ObservationComponentComponent comp = requireComponent(news2, code);
        Assert.assertEquals("component " + code + " system",
                            WestATemplates.SCT, firstCoding(comp.getCode()).getSystem());
        Assert.assertTrue("component " + code + " must carry an integer value",
                          comp.getValue() instanceof IntegerType);
        Assert.assertEquals("component " + code + " score",
                            score, ((IntegerType) comp.getValue()).getValue().intValue());
        final List<Extension> bands = comp.getExtensionsByUrl(
                "http://openfhir.com/westa/fhir/StructureDefinition/news2-sub-score-band");
        Assert.assertEquals("component " + code + " band extension", 1, bands.size());
        final Coding band = (Coding) bands.get(0).getValue();
        Assert.assertEquals("component " + code + " band system",
                            "http://openehr.org/ckm/archetypes/openEHR-EHR-OBSERVATION.news2.v1", band.getSystem());
        Assert.assertEquals("component " + code + " band code", bandCode, band.getCode());
        Assert.assertEquals("component " + code + " band display", bandDisplay, band.getDisplay());
    }

    private static void assertPresence(final Observation screening, final String symptom, final String answer) {
        final Observation.ObservationComponentComponent comp = requireComponent(screening, symptom);
        Assert.assertEquals(WestATemplates.WARNING_SYMPTOM_CS, firstCoding(comp.getCode()).getSystem());
        final Coding value = firstCoding(comp.getValueCodeableConcept());
        Assert.assertEquals("symptom " + symptom + " answer system", WestATemplates.SCT, value.getSystem());
        Assert.assertEquals("symptom " + symptom + " answer", answer, value.getCode());
    }

    private static void assertFlat(final JsonObject flat, final String path, final String expected) {
        Assert.assertTrue("missing flat path " + path, flat.has(path));
        Assert.assertEquals(path, expected, flat.get(path).getAsString());
    }
}
