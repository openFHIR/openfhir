package com.syntaric.openfhir.mapping.ips;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.nedap.archie.rm.composition.Composition;
import com.syntaric.openfhir.mapping.GenericTest;
import lombok.SneakyThrows;
import org.apache.commons.io.IOUtils;
import org.ehrbase.openehr.sdk.serialisation.flatencoding.std.umarshal.FlatJsonUnmarshaller;
import org.ehrbase.openehr.sdk.webtemplate.parser.OPTParser;
import org.hl7.fhir.r4.model.*;
import org.junit.Assert;
import org.junit.Ignore;
import org.junit.Test;

import java.util.List;

public class IpsBidirectionalTest extends GenericTest {

    /**
     * Directory holding the model mappings; overridden to run the same assertions against another set of mappings.
     */
    protected String modelMappings() {
        return "/ips/";
    }

    protected String contextMapping() {
        return "/ips/ips.context.yml";
    }

    /**
     * AllergyIntolerance.category as mapped from the "Food" DV_TEXT of the input.
     */
    protected String expectedAllergyCategory() {
        return "Food";
    }

    /**
     * Operational template the mappings are written against.
     */
    protected String optLocation() {
        return HELPER_LOCATION + OPT;
    }

    /**
     * Flat composition of {@link #optLocation()} that is mapped to FHIR and back.
     */
    protected String flatInput() {
        return HELPER_LOCATION + FLAT_TEXT_VALUE;
    }

    final String HELPER_LOCATION = "/ips/";
    final String OPT = "International Patient Summary.opt";
    final String FLAT_TEXT_VALUE = "ips.flat.json";
    final String REAL_FLAT_TEXT_VALUE = "ips.real.json";


    @SneakyThrows
    @Override
    protected void prepareState() {
        context = getContext(contextMapping());
        operationaltemplateSerialized = IOUtils.toString(this.getClass().getResourceAsStream(optLocation()));
        operationaltemplate = getOperationalTemplate();
        repo.initRepository(context, operationaltemplate, getClass().getResource(modelMappings()).getFile());
        webTemplate = new OPTParser(operationaltemplate).parse();
    }

    @Test
    public void toFhirToOpenEhrToFhir() {
        // openEHR to FHIR
        final Composition compositionFromFlat = new FlatJsonUnmarshaller().unmarshal(
                getFlat(flatInput()), new OPTParser(operationaltemplate).parse());
        final Bundle bundle = (Bundle) toFhir.compositionsToFhir(context, List.of(compositionFromFlat), webTemplate);

        Assert.assertEquals(org.hl7.fhir.r4.model.Bundle.BundleType.DOCUMENT, bundle.getType());

        final org.hl7.fhir.r4.model.Composition composition = (org.hl7.fhir.r4.model.Composition) bundle.getEntryFirstRep().getResource();
        Assert.assertEquals("http://hl7.org/fhir/uv/ips/StructureDefinition/Composition-uv-ips", composition.getMeta().getProfile().get(0).getValueAsString());
        Assert.assertEquals("60591-5", composition.getType().getCodingFirstRep().getCode());
        Assert.assertEquals("http://loinc.org", composition.getType().getCodingFirstRep().getSystem());
        Assert.assertEquals("Patient summary Document", composition.getType().getCodingFirstRep().getDisplay());
        Assert.assertEquals("Patient Summary", composition.getTitle());
        Assert.assertEquals("final", composition.getStatusElement().getValueAsString());

        assertProblemList(composition, bundle);
        assertAllergies(composition, bundle);
        assertMedicalDevices(composition, bundle);
        assertFurtherSections(composition, bundle);

        JsonObject jsonObject = toOpenEhr.fhirToFlatJsonObject(context, bundle, webTemplate);
        assertFurtherFlat(jsonObject);

        final Composition roundTwoCompositionFromFlat = new FlatJsonUnmarshaller().unmarshal(
                new Gson().toJson(jsonObject), new OPTParser(operationaltemplate).parse());
        final Bundle roundTwoBundle = (Bundle) toFhir.compositionsToFhir(context, List.of(roundTwoCompositionFromFlat), webTemplate);

        Assert.assertEquals(org.hl7.fhir.r4.model.Bundle.BundleType.DOCUMENT, roundTwoBundle.getType());

        final org.hl7.fhir.r4.model.Composition roundTwoComposition = (org.hl7.fhir.r4.model.Composition) roundTwoBundle.getEntryFirstRep().getResource();

        assertProblemList(roundTwoComposition, roundTwoBundle);
        assertAllergies(roundTwoComposition, roundTwoBundle);
        assertMedicalDevices(roundTwoComposition, roundTwoBundle);
        assertFurtherSections(roundTwoComposition, roundTwoBundle);
    }

    /**
     * Sections only some of the mapping sets cover; asserted in both rounds of {@link #toFhirToOpenEhrToFhir()}.
     */
    protected void assertFurtherSections(final org.hl7.fhir.r4.model.Composition composition, final Bundle bundle) {
    }

    /**
     * The flat composition mapped from the first round's bundle in {@link #toFhirToOpenEhrToFhir()}.
     */
    protected void assertFurtherFlat(final JsonObject flat) {
    }

    @Test
    @Ignore
    public void toFhirToOpenEhrToFhirIpsReal() {
        // openEHR to FHIR
        final Composition compositionFromFlat = new FlatJsonUnmarshaller().unmarshal(
                getFlat(HELPER_LOCATION + REAL_FLAT_TEXT_VALUE), new OPTParser(operationaltemplate).parse());
        final Bundle bundle = (Bundle) toFhir.compositionsToFhir(context, List.of(compositionFromFlat), webTemplate);

        final org.hl7.fhir.r4.model.Composition composition = (org.hl7.fhir.r4.model.Composition) bundle.getEntryFirstRep().getResource();
        Assert.assertEquals("http://hl7.org/fhir/uv/ips/StructureDefinition/Composition-uv-ips", composition.getMeta().getProfile().get(0).getValueAsString());
        Assert.assertEquals("60591-5", composition.getType().getCodingFirstRep().getCode());
        Assert.assertEquals("http://loinc.org", composition.getType().getCodingFirstRep().getSystem());
        Assert.assertEquals("Patient summary Document", composition.getType().getCodingFirstRep().getDisplay());
        Assert.assertEquals("Patient Summary", composition.getTitle());
        Assert.assertEquals("final", composition.getStatusElement().getValueAsString());

        assertProblemList(composition, bundle);
        assertAllergies(composition, bundle);

        JsonObject jsonObject = toOpenEhr.fhirToFlatJsonObject(context, bundle, webTemplate);

        final Composition roundTwoCompositionFromFlat = new FlatJsonUnmarshaller().unmarshal(
                new Gson().toJson(jsonObject), new OPTParser(operationaltemplate).parse());
        final Bundle roundTwoBundle = (Bundle) toFhir.compositionsToFhir(context, List.of(roundTwoCompositionFromFlat), webTemplate);

        final org.hl7.fhir.r4.model.Composition roundTwoComposition = (org.hl7.fhir.r4.model.Composition) roundTwoBundle.getEntryFirstRep().getResource();

        assertProblemList(roundTwoComposition, bundle);
        assertAllergies(roundTwoComposition, bundle);
    }

    private void assertAllergies(org.hl7.fhir.r4.model.Composition composition,
                                 final Bundle bundle) {
        final org.hl7.fhir.r4.model.Composition.SectionComponent section = composition.getSection().stream()
                .filter(s -> s.getCode().getCoding().stream()
                        .anyMatch(c -> "http://loinc.org".equals(c.getSystem()) && "48765-2".equals(c.getCode())))
                .findFirst()
                .orElseThrow(() -> new AssertionError("Active Allergies and Intolerances section not found"));
        Assert.assertEquals("Active Allergies and Intolerances", section.getTitle());

        Assert.assertEquals("generated", section.getText().getStatusAsString());
        Assert.assertTrue(section.getText().getDivAsString().startsWith("<div xmlns=\"http://www.w3.org/1999/xhtml\"><h5>Allergies and Intolerances</h5><table class=\"hapiPropertyTable\"><thead><tr><th>Substance</th><th>Clinical Status</th><th>Verification Status</th><th>Type</th><th>Category</th><th>Criticality</th><th>Reactions</th><th>Notes</th></tr></thead><tbody><tr>  <!-- Substance (code): prefer text, fall back to first coding display --><td><span>No example for termínology"));

        Assert.assertEquals("No known allergies", section.getEmptyReason().getText());
        Assert.assertEquals("http://terminology.hl7.org/CodeSystem/list-empty-reason", section.getEmptyReason().getCodingFirstRep().getSystem());
        Assert.assertEquals("nilknown", section.getEmptyReason().getCodingFirstRep().getCode());

        final org.hl7.fhir.r4.model.Coding coding = section.getCode().getCoding().stream()
                .filter(c -> "http://loinc.org".equals(c.getSystem()))
                .findFirst()
                .orElseThrow(() -> new AssertionError("LOINC coding not found in Active Allergies section"));
        Assert.assertEquals("48765-2", coding.getCode());
        Assert.assertEquals("Allergies and Intolerances", coding.getDisplay());

        final AllergyIntolerance allergy = (AllergyIntolerance) getBundleEntry(bundle, section.getEntryFirstRep().getReference());

        Assert.assertEquals("inactive", allergy.getClinicalStatus().getCodingFirstRep().getCode());
        Assert.assertEquals("Inactive", allergy.getClinicalStatus().getCodingFirstRep().getDisplay());
        Assert.assertEquals("http://terminology.hl7.org/CodeSystem/allergyintolerance-clinical", allergy.getClinicalStatus().getCodingFirstRep().getSystem());
        Assert.assertEquals("confirmed", allergy.getVerificationStatus().getCodingFirstRep().getCode());
        Assert.assertEquals("Confirmed", allergy.getVerificationStatus().getCodingFirstRep().getDisplay());
        Assert.assertEquals("http://terminology.hl7.org/CodeSystem/allergyintolerance-verification", allergy.getVerificationStatus().getCodingFirstRep().getSystem());

        Assert.assertEquals("high", allergy.getCriticalityElement().getValueAsString());
        Assert.assertEquals(expectedAllergyCategory(), allergy.getCategory().get(0).getValueAsString());

        Assert.assertEquals("2022-02-03T04:05:07", allergy.getOnsetDateTimeType().getValueAsString());


        AllergyIntolerance.AllergyIntoleranceReactionComponent reactionFirstRep = allergy.getReactionFirstRep();
        Assert.assertEquals("Lorem ipsum Specific Substance", reactionFirstRep.getSubstance().getText());
        Assert.assertEquals("manifestation thing", reactionFirstRep.getManifestationFirstRep().getText());
        Assert.assertEquals("reaction description", reactionFirstRep.getDescription());
        Assert.assertEquals("2027-02-03T04:05:06", reactionFirstRep.getOnsetElement().getValueAsString());
        Assert.assertEquals("moderate", reactionFirstRep.getSeverityElement().getValueAsString());
        Assert.assertEquals("Exposure Lorem ipsum", reactionFirstRep.getExposureRoute().getText());
        Assert.assertEquals("Reaction text", reactionFirstRep.getNoteFirstRep().getText());

        jsonParser.encodeResourceToString(allergy);
    }

    private void assertProblemList(org.hl7.fhir.r4.model.Composition composition,
                                   final Bundle bundle) {
        final org.hl7.fhir.r4.model.Composition.SectionComponent section = composition.getSection().stream()
                .filter(s -> s.getCode().getCoding().stream()
                        .anyMatch(c -> "http://loinc.org".equals(c.getSystem()) && "11450-4".equals(c.getCode())))
                .findFirst()
                .orElseThrow(() -> new AssertionError("Active Problems section not found"));
        Assert.assertEquals("Active Problems", section.getTitle());

        Assert.assertEquals("No information about current problems", section.getEmptyReason().getText());
        Assert.assertEquals("http://terminology.hl7.org/CodeSystem/list-empty-reason", section.getEmptyReason().getCodingFirstRep().getSystem());
        Assert.assertEquals("unavailable", section.getEmptyReason().getCodingFirstRep().getCode());

        final org.hl7.fhir.r4.model.Coding coding = section.getCode().getCoding().stream()
                .filter(c -> "http://loinc.org".equals(c.getSystem()))
                .findFirst()
                .orElseThrow(() -> new AssertionError("LOINC coding not found in Active Problems section"));
        Assert.assertEquals("11450-4", coding.getCode());
        Assert.assertEquals("Problem list Reported", coding.getDisplay());

        Assert.assertEquals("generated", section.getText().getStatusAsString());
        Assert.assertTrue(section.getText().getDivAsString().startsWith("<div xmlns=\"http://www.w3.org/1999/xhtml\"><h5>Problem List</h5><table class=\"hapiPropertyTable\"><thead><tr><th>Condition</th><th>Clinical Status</th><th>Verification Status</th><th>Severity</th><th>Onset</th><th>Abatement</th><th>Notes</th></tr></thead><tbody><tr>"));

        final Condition condition = (Condition) getBundleEntry(bundle, section.getEntry().get(0).getReference());

        final Condition condition2 = (Condition) getBundleEntry(bundle, section.getEntry().get(1).getReference());

        final org.hl7.fhir.r4.model.Coding verificationCoding = condition.getVerificationStatus().getCoding().stream()
                .filter(c -> "http://terminology.hl7.org/CodeSystem/condition-ver-status".equals(c.getSystem()))
                .findFirst()
                .orElseThrow(() -> new AssertionError("verificationStatus coding not found"));
        Assert.assertEquals("http://terminology.hl7.org/CodeSystem/condition-ver-status", verificationCoding.getSystem());
        Assert.assertEquals("confirmed", verificationCoding.getCode());
        Assert.assertEquals("Confirmed", verificationCoding.getDisplay());

        final List<org.hl7.fhir.r4.model.Coding> clinicalStatuses = condition.getClinicalStatus().getCoding().stream()
                .filter(c -> "http://terminology.hl7.org/CodeSystem/condition-clinical".equals(c.getSystem()))
                .toList();
        Assert.assertEquals("active", clinicalStatuses.get(0).getCode());
        Assert.assertEquals("Active", clinicalStatuses.get(0).getDisplay());

        Assert.assertEquals("resolved", clinicalStatuses.get(1).getCode());
        Assert.assertEquals("Resolved", clinicalStatuses.get(1).getDisplay());

        Assert.assertEquals("remission", clinicalStatuses.get(2).getCode());
        Assert.assertEquals("Remission", clinicalStatuses.get(2).getDisplay());

        Assert.assertEquals("recurrence", clinicalStatuses.get(3).getCode());
        Assert.assertEquals("Recurrence", clinicalStatuses.get(3).getDisplay());

        final org.hl7.fhir.r4.model.Coding severityCoding = condition.getSeverity().getCoding().stream()
                .filter(c -> "local".equals(c.getSystem()))
                .findFirst()
                .orElseThrow(() -> new AssertionError("severity coding not found"));
        Assert.assertEquals("at0047", severityCoding.getCode());
        Assert.assertEquals("Mild", severityCoding.getDisplay());
        Assert.assertEquals("Mild", condition.getSeverity().getText());

        final org.hl7.fhir.r4.model.Coding codeCoding = condition.getCode().getCoding().stream()
                .filter(c -> "//fhir.hl7.org/ValueSet/$expand?url=http://hl7.org/fhir/uv/ips/ValueSet/problems-uv-ips".equals(c.getSystem()))
                .findFirst()
                .orElseThrow(() -> new AssertionError("code coding not found"));
        Assert.assertEquals("42", codeCoding.getCode());
        Assert.assertEquals("No example for termínology '//fhir.hl7.org/ValueSet/$expand?url=http://hl7.org/fhir/uv/ips/ValueSet/problems-uv-ips' available", codeCoding.getDisplay());
        Assert.assertEquals("No example for termínology '//fhir.hl7.org/ValueSet/$expand?url=http://hl7.org/fhir/uv/ips/ValueSet/problems-uv-ips' available", condition.getCode().getText());

        Assert.assertEquals("2022-02-03T04:05:06", condition.getOnsetDateTimeType().getValueAsString());
        Assert.assertEquals("2022-02-03T04:05:06", condition.getAbatementDateTimeType().getValueAsString());
        Assert.assertEquals("2022-02-03T04:05:06", condition.getRecordedDateElement().getValueAsString());

        final Condition.ConditionStageComponent stage = condition.getStage().stream()
                .filter(s -> "Lorem ipsum".equals(s.getType().getText()))
                .findFirst()
                .orElseThrow(() -> new AssertionError("stage not found"));
        Assert.assertEquals("Lorem ipsum", stage.getType().getText());

        condition.getNote().stream()
                .filter(n -> "Lorem ipsum".equals(n.getText()))
                .findFirst()
                .orElseThrow(() -> new AssertionError("note not found"));


        Assert.assertTrue(condition2.getVerificationStatus().isEmpty());

        final org.hl7.fhir.r4.model.Coding severityCoding2 = condition2.getSeverity().getCoding().stream()
                .filter(c -> "local".equals(c.getSystem()))
                .findFirst()
                .orElseThrow(() -> new AssertionError("severity coding not found for condition2"));
        Assert.assertEquals("at0048", severityCoding2.getCode());
        Assert.assertEquals("Moderate", severityCoding2.getDisplay());
        Assert.assertEquals("Moderate", condition2.getSeverity().getText());


        final List<org.hl7.fhir.r4.model.Coding> clinicalStatuses2 = condition2.getClinicalStatus().getCoding().stream()
                .filter(c -> "http://terminology.hl7.org/CodeSystem/condition-clinical".equals(c.getSystem()))
                .toList();
        Assert.assertEquals("inactive", clinicalStatuses2.get(0).getCode());
        Assert.assertEquals("Inactive", clinicalStatuses2.get(0).getDisplay());

        Assert.assertEquals("relapse", clinicalStatuses2.get(1).getCode());
        Assert.assertEquals("Relapse", clinicalStatuses2.get(1).getDisplay());

        final org.hl7.fhir.r4.model.Coding codeCoding2 = condition2.getCode().getCoding().stream()
                .filter(c -> "http://snomed.info/sct".equals(c.getSystem()))
                .findFirst()
                .orElseThrow(() -> new AssertionError("code coding not found for condition2"));
        Assert.assertEquals("161891005", codeCoding2.getCode());
        Assert.assertEquals("Chronic back pain", codeCoding2.getDisplay());
        Assert.assertEquals("Chronic back pain", condition2.getCode().getText());

        Assert.assertEquals("2020-06-15T10:00:00", condition2.getOnsetDateTimeType().getValueAsString());
        Assert.assertEquals("2024-01-01T00:00:00", condition2.getAbatementDateTimeType().getValueAsString());

        final Condition.ConditionStageComponent stage2 = condition2.getStage().stream()
                .filter(s -> "MRI confirmed".equals(s.getType().getText()))
                .findFirst()
                .orElseThrow(() -> new AssertionError("stage not found for condition2"));
        Assert.assertEquals("MRI confirmed", stage2.getType().getText());

        condition2.getNote().stream()
                .filter(n -> "Managed with physiotherapy".equals(n.getText()))
                .findFirst()
                .orElseThrow(() -> new AssertionError("note not found for condition2"));
    }

    private void assertMedicalDevices(org.hl7.fhir.r4.model.Composition composition,
                                      final Bundle bundle) {
        final org.hl7.fhir.r4.model.Composition.SectionComponent section = composition.getSection().stream()
                .filter(s -> s.getCode().getCoding().stream()
                        .anyMatch(c -> "http://loinc.org".equals(c.getSystem()) && "46264-8".equals(c.getCode())))
                .findFirst()
                .orElseThrow(() -> new AssertionError("Medical Devices section not found"));

        Assert.assertEquals("Medical Devices and Implants", section.getTitle());

        final org.hl7.fhir.r4.model.Coding coding = section.getCode().getCoding().stream()
                .filter(c -> "http://loinc.org".equals(c.getSystem()))
                .findFirst()
                .orElseThrow(() -> new AssertionError("LOINC coding not found in Medical Devices section"));
        Assert.assertEquals("46264-8", coding.getCode());
        Assert.assertEquals("History of medical device use", coding.getDisplay());

        Assert.assertFalse("Medical Devices section should have at least one entry", section.getEntry().isEmpty());

        final DeviceUseStatement deviceUseStatement = (DeviceUseStatement) getBundleEntry(bundle, section.getEntryFirstRep().getReference());

        Assert.assertTrue("DeviceUseStatement should have a device reference", deviceUseStatement.hasDevice());
        final Device device = (Device) getBundleEntry(bundle, deviceUseStatement.getDevice().getReference());
        Assert.assertNotNull("Device resource should be present", device);

        Assert.assertFalse("Device should have a deviceName", device.getDeviceName().isEmpty());
        Assert.assertEquals("Lorem ipsum", device.getDeviceNameFirstRep().getName());

        Assert.assertEquals("Lorem ipsum", device.getManufacturer());
        Assert.assertEquals("Lorem ipsum", device.getSerialNumber());
        Assert.assertEquals("Lorem ipsum", device.getModelNumber());
        Assert.assertEquals("Lorem ipsum", device.getLotNumber());
        Assert.assertEquals("Lorem ipsum", device.getVersionFirstRep().getValue());

        Assert.assertEquals("dev/null", device.getUdiCarrierFirstRep().getDeviceIdentifier());

        Assert.assertFalse("Device note should be present", device.getNote().isEmpty());
        Assert.assertEquals("Lorem ipsum", device.getNoteFirstRep().getText());
    }

}
