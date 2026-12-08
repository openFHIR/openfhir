package com.syntaric.openfhir.mapping.ips;

import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.nedap.archie.rm.composition.Composition;
import org.ehrbase.openehr.sdk.serialisation.flatencoding.std.umarshal.FlatJsonUnmarshaller;
import org.ehrbase.openehr.sdk.webtemplate.parser.OPTParser;
import org.hl7.fhir.r4.model.Bundle;
import org.hl7.fhir.r4.model.CodeableConcept;
import org.hl7.fhir.r4.model.Coding;
import org.hl7.fhir.r4.model.DateTimeType;
import org.hl7.fhir.r4.model.Enumeration;
import org.hl7.fhir.r4.model.Period;
import org.hl7.fhir.r4.model.Procedure;
import org.hl7.fhir.r4.model.Reference;
import org.junit.Assert;
import org.junit.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Runs the assertions of {@link IpsBidirectionalTest} against the IPS mappings that dispatch each section to its own
 * sub-context via slotContext (FHIRconnect-mapping-lib, one generic SECTION.adhoc.v1 model plus one sub-context
 * per section), using the template shipped with those mappings.
 */
public class IpsSlotContextBidirectionalTest extends IpsBidirectionalTest {

    private static final String PROCEDURES = "international_patient_summary/ips_history_of_procedures/";

    @Override
    protected String modelMappings() {
        return "/ips_slotcontext/";
    }

    @Override
    protected String contextMapping() {
        return "/ips_slotcontext/projects/org.openehr/IPS/IPS.context.yml";
    }

    /**
     * The template these mappings target names its sections "IPS ..." (freshEHR IPS template 1.0.0-alpha.26).
     */
    @Override
    protected String optLocation() {
        return "/ips_slotcontext/International Patient Summary.opt";
    }

    /**
     * ips.flat.json of the baseline, with the section ids of this template.
     */
    @Override
    protected String flatInput() {
        return "/ips_slotcontext/ips.flat.json";
    }

    /**
     * These mappings translate the DV_TEXT to the FHIR code instead of passing the text through.
     */
    @Override
    protected String expectedAllergyCategory() {
        return "food";
    }

    /**
     * Only these mappings cover the History of Procedures section.
     */
    @Override
    protected void assertFurtherSections(final org.hl7.fhir.r4.model.Composition composition, final Bundle bundle) {
        assertProcedures(composition, bundle);
    }

    /**
     * The procedure's ISM transition, time and indication as written back to openEHR.
     */
    @Override
    protected void assertFurtherFlat(final JsonObject flat) {
        final Map<String, String> values = withoutIndexes(flat);
        Assert.assertEquals("at0043", values.get(PROCEDURES + "procedure/ism_transition/careflow_step|code"));
        Assert.assertEquals("local", values.get(PROCEDURES + "procedure/ism_transition/careflow_step|terminology"));
        Assert.assertEquals("Completed", values.get(PROCEDURES + "procedure/ism_transition/careflow_step|value"));
        Assert.assertEquals("532", values.get(PROCEDURES + "procedure/ism_transition/current_state|code"));
        final String time = values.get(PROCEDURES + "procedure/time");
        Assert.assertTrue(time, time != null && time.startsWith("2021-05-06T07:08:09"));
        Assert.assertEquals("Acute appendicitis", values.get(PROCEDURES + "procedure/indication"));
    }

    /**
     * The template fixes the absence statement of the procedures section, whatever text emptyReason carries.
     */
    @Test
    public void procedureSectionAbsenceStatementIsTheTemplatesString() {
        final Composition compositionFromFlat = new FlatJsonUnmarshaller().unmarshal(
                getFlat(flatInput()), new OPTParser(operationaltemplate).parse());
        final Bundle bundle = (Bundle) toFhir.compositionsToFhir(context, List.of(compositionFromFlat), webTemplate);
        final org.hl7.fhir.r4.model.Composition composition =
                (org.hl7.fhir.r4.model.Composition) bundle.getEntryFirstRep().getResource();
        proceduresSection(composition).setEmptyReason(new CodeableConcept()
                .setText("Patient could not be asked")
                .addCoding(new Coding("http://terminology.hl7.org/CodeSystem/list-empty-reason",
                        "unavailable", "Unavailable")));

        final Map<String, String> values =
                withoutIndexes(toOpenEhr.fhirToFlatJsonObject(context, bundle, webTemplate));

        Assert.assertEquals("No information about past history of procedures",
                values.get(PROCEDURES + "absence_of_information/absence_statement"));
    }

    /**
     * openEHR -> FHIR: the procedure's performer comes from the ACTION's other participations.
     */
    @Test
    public void procedurePerformerIsReadFromTheAction() {
        final JsonObject flatIn = new Gson().fromJson(getFlat(flatInput()), JsonObject.class);
        flatIn.addProperty(PROCEDURES + "procedure/_other_participation:0|function", "performer");
        flatIn.addProperty(PROCEDURES + "procedure/_other_participation:0|name", "Dr. Other");
        flatIn.addProperty(PROCEDURES + "procedure/_other_participation:0|id", "surgeon-1");
        flatIn.addProperty(PROCEDURES + "procedure/_other_participation:0|id_scheme", "Practitioner");
        flatIn.addProperty(PROCEDURES + "procedure/_other_participation:0|id_namespace", "http://hl7.org/fhir");
        final Composition compositionFromFlat = new FlatJsonUnmarshaller().unmarshal(
                flatIn.toString(), new OPTParser(operationaltemplate).parse());

        final Procedure procedure = firstProcedure(
                (Bundle) toFhir.compositionsToFhir(context, List.of(compositionFromFlat), webTemplate));

        Assert.assertTrue(procedure.getPerformer().stream().map(p -> p.getActor().getDisplay()).toList().toString(),
                procedure.getPerformer().stream().anyMatch(p -> "Dr. Other".equals(p.getActor().getDisplay())
                        && "surgeon-1".equals(p.getActor().getIdentifier().getValue())));
    }

    /**
     * A procedure's performer must not become a participation or the provider of the IPS composition that holds every
     * section, and the composition must still unmarshal. The IPS mappings do not write it to openEHR at all.
     */
    @Test
    public void procedurePerformerIsNotWrittenToTheIpsComposition() {
        final Composition compositionFromFlat = new FlatJsonUnmarshaller().unmarshal(
                getFlat(flatInput()), new OPTParser(operationaltemplate).parse());
        final Bundle bundle = (Bundle) toFhir.compositionsToFhir(context, List.of(compositionFromFlat), webTemplate);
        final org.hl7.fhir.r4.model.Composition composition =
                (org.hl7.fhir.r4.model.Composition) bundle.getEntryFirstRep().getResource();
        final Procedure procedure = (Procedure) getBundleEntry(bundle,
                proceduresSection(composition).getEntryFirstRep().getReference());
        procedure.getPerformer().clear();
        procedure.addPerformer().setActor(new Reference("Practitioner/surgeon-1").setDisplay("Dr. Surgeon"));

        final JsonObject flat = toOpenEhr.fhirToFlatJsonObject(context, bundle, webTemplate);

        Assert.assertTrue("procedure not mapped: " + flat,
                flat.has(PROCEDURES + "procedure/procedure_name"));
        Assert.assertFalse(flat.toString(), flat.keySet().stream()
                .anyMatch(k -> k.startsWith("international_patient_summary/context/participations")
                        || k.startsWith("international_patient_summary/provider")));
        Assert.assertFalse(flat.toString(), flat.entrySet().stream()
                .anyMatch(e -> e.getValue().toString().contains("surgeon-1")
                        || e.getValue().toString().contains("Dr. Surgeon")));
        new FlatJsonUnmarshaller().unmarshal(flat.toString(), new OPTParser(operationaltemplate).parse());
    }

    /**
     * The template's "On hold" careflow step requires current_state 527 (postponed), not the 530 (suspended) the
     * vanilla procedure model writes for on-hold.
     */
    @Test
    public void procedureOnHoldIsTheTemplatesPostponedState() {
        final Composition compositionFromFlat = new FlatJsonUnmarshaller().unmarshal(
                getFlat(flatInput()), new OPTParser(operationaltemplate).parse());
        final Bundle bundle = (Bundle) toFhir.compositionsToFhir(context, List.of(compositionFromFlat), webTemplate);
        final org.hl7.fhir.r4.model.Composition composition =
                (org.hl7.fhir.r4.model.Composition) bundle.getEntryFirstRep().getResource();
        final Procedure procedure = (Procedure) getBundleEntry(bundle,
                proceduresSection(composition).getEntryFirstRep().getReference());
        // a new element: the engine-built status Enumeration has no enum factory, so setStatus(..) would throw
        procedure.setStatusElement(new Enumeration<>(new Procedure.ProcedureStatusEnumFactory(),
                Procedure.ProcedureStatus.ONHOLD));

        final Map<String, String> values =
                withoutIndexes(toOpenEhr.fhirToFlatJsonObject(context, bundle, webTemplate));

        Assert.assertEquals("527", values.get(PROCEDURES + "procedure/ism_transition/current_state|code"));
        Assert.assertEquals("at0038", values.get(PROCEDURES + "procedure/ism_transition/careflow_step|code"));
        Assert.assertEquals("On hold", values.get(PROCEDURES + "procedure/ism_transition/careflow_step|value"));
    }

    /**
     * FHIR -> openEHR: a Period's start goes to Start datetime (at0073) and its end to the ACTION's time; with no end,
     * the start goes to time too, which the RM requires.
     */
    @Test
    public void procedurePerformedPeriodGoesToStartDatetimeAndTime() {
        final Map<String, String> startAndEnd = withoutIndexes(toOpenEhrWithPerformed(new Period()
                .setStartElement(new DateTimeType("2021-05-06T07:00:00"))
                .setEndElement(new DateTimeType("2021-05-06T09:30:00"))));
        assertStartsWith(startAndEnd, PROCEDURES + "procedure/start_datetime", "2021-05-06T07:00:00");
        assertStartsWith(startAndEnd, PROCEDURES + "procedure/time", "2021-05-06T09:30:00");
        assertIpsContextTimesUntouched(startAndEnd);

        final Map<String, String> startOnly = withoutIndexes(toOpenEhrWithPerformed(new Period()
                .setStartElement(new DateTimeType("2021-05-06T07:00:00"))));
        assertStartsWith(startOnly, PROCEDURES + "procedure/start_datetime", "2021-05-06T07:00:00");
        assertStartsWith(startOnly, PROCEDURES + "procedure/time", "2021-05-06T07:00:00");
        assertIpsContextTimesUntouched(startOnly);
    }

    /**
     * A procedure's Period belongs to the procedure: the IPS composition keeps its own context start time, and the
     * Period's times reach no other context time.
     */
    private static void assertIpsContextTimesUntouched(final Map<String, String> values) {
        assertStartsWith(values, "international_patient_summary/context/start_time", "2022-02-03T04:05:06");
        Assert.assertFalse(values.toString(), values.entrySet().stream()
                .anyMatch(e -> e.getKey().startsWith("international_patient_summary/context/")
                        && e.getValue().startsWith("2021-05-06")));
    }

    private static void assertStartsWith(final Map<String, String> values, final String key, final String expected) {
        final String actual = values.get(key);
        Assert.assertTrue(key + " is " + actual, actual != null && actual.startsWith(expected));
    }

    private JsonObject toOpenEhrWithPerformed(final Period performed) {
        final Composition compositionFromFlat = new FlatJsonUnmarshaller().unmarshal(
                getFlat(flatInput()), new OPTParser(operationaltemplate).parse());
        final Bundle bundle = (Bundle) toFhir.compositionsToFhir(context, List.of(compositionFromFlat), webTemplate);
        firstProcedure(bundle).setPerformed(performed);
        final JsonObject flat = toOpenEhr.fhirToFlatJsonObject(context, bundle, webTemplate);
        new FlatJsonUnmarshaller().unmarshal(flat.toString(), new OPTParser(operationaltemplate).parse());
        return flat;
    }

    private Procedure firstProcedure(final Bundle bundle) {
        final org.hl7.fhir.r4.model.Composition composition =
                (org.hl7.fhir.r4.model.Composition) bundle.getEntryFirstRep().getResource();
        return (Procedure) getBundleEntry(bundle, proceduresSection(composition).getEntryFirstRep().getReference());
    }

    private void assertProcedures(final org.hl7.fhir.r4.model.Composition composition, final Bundle bundle) {
        final org.hl7.fhir.r4.model.Composition.SectionComponent section = proceduresSection(composition);
        Assert.assertEquals("History of Procedures", section.getTitle());

        final Coding coding = section.getCode().getCoding().stream()
                .filter(c -> "http://loinc.org".equals(c.getSystem()))
                .findFirst()
                .orElseThrow(() -> new AssertionError("LOINC coding not found in History of Procedures section"));
        Assert.assertEquals("47519-4", coding.getCode());
        Assert.assertEquals("History of Procedures Document", coding.getDisplay());

        Assert.assertEquals("No known procedures", section.getEmptyReason().getText());
        Assert.assertEquals("nilknown", section.getEmptyReason().getCodingFirstRep().getCode());

        Assert.assertEquals("generated", section.getText().getStatusAsString());
        Assert.assertTrue(section.getText().getDivAsString(), section.getText().getDivAsString().startsWith(
                "<div xmlns=\"http://www.w3.org/1999/xhtml\"><h5>Procedures</h5><table class=\"hapiPropertyTable\"><thead><tr><th>Procedure</th><th>Status</th><th>Body Site</th><th>Performed</th><th>Outcome</th><th>Notes</th></tr></thead><tbody><tr>"));

        Assert.assertEquals(1, section.getEntry().size());
        final Procedure procedure = (Procedure) getBundleEntry(bundle, section.getEntryFirstRep().getReference());

        Assert.assertEquals("Appendectomy", procedure.getCode().getText());
        Assert.assertEquals("completed", procedure.getStatusElement().getValueAsString());
        Assert.assertEquals("Acute appendicitis", procedure.getReasonCodeFirstRep().getText());
        Assert.assertEquals("Appendix", procedure.getBodySiteFirstRep().getText());
        // the procedure's own time, not the context time of the IPS composition (2022-02-03T04:05:06)
        Assert.assertTrue("performed is " + procedure.getPerformed(), procedure.hasPerformedDateTimeType());
        Assert.assertTrue(procedure.getPerformedDateTimeType().getValueAsString(),
                procedure.getPerformedDateTimeType().getValueAsString().startsWith("2021-05-06T07:08:09"));
    }

    private org.hl7.fhir.r4.model.Composition.SectionComponent proceduresSection(
            final org.hl7.fhir.r4.model.Composition composition) {
        return composition.getSection().stream()
                .filter(s -> s.getCode().getCoding().stream()
                        .anyMatch(c -> "http://loinc.org".equals(c.getSystem()) && "47519-4".equals(c.getCode())))
                .findFirst()
                .orElseThrow(() -> new AssertionError("History of Procedures section not found"));
    }

    /**
     * The flat paths with their ":0" indexes removed; fails if that makes two paths one.
     */
    private static Map<String, String> withoutIndexes(final JsonObject flat) {
        final Map<String, String> values = new HashMap<>();
        for (final Map.Entry<String, JsonElement> entry : flat.entrySet()) {
            if (entry.getValue().isJsonPrimitive()) {
                final String key = entry.getKey().replaceAll(":0(?=/|\\||$)", "");
                Assert.assertNull("more than one value for " + key + ": " + flat,
                        values.put(key, entry.getValue().getAsString()));
            }
        }
        return values;
    }
}
