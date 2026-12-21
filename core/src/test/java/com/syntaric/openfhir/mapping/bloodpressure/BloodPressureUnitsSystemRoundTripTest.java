package com.syntaric.openfhir.mapping.bloodpressure;

import com.google.gson.JsonObject;
import com.nedap.archie.rm.composition.Composition;
import com.nedap.archie.rm.datavalues.quantity.DvQuantity;
import com.syntaric.openfhir.mapping.GenericTest;
import java.math.BigDecimal;
import java.util.List;
import lombok.SneakyThrows;
import org.apache.commons.io.IOUtils;
import org.ehrbase.openehr.sdk.webtemplate.parser.OPTParser;
import org.hl7.fhir.r4.model.Bundle;
import org.hl7.fhir.r4.model.CodeableConcept;
import org.hl7.fhir.r4.model.Coding;
import org.hl7.fhir.r4.model.Observation;
import org.hl7.fhir.r4.model.Quantity;
import org.hl7.fhir.r4.model.Reference;
import org.junit.Assert;
import org.junit.Test;

/**
 * {@code Quantity.system} ↔ {@code DV_QUANTITY.units_system} (FHIRConnect spec page {@code DV_QUANTITY})
 * through a real mapping: a unit code from a system other than UCUM has to come back with its system,
 * not relabelled as UCUM.
 */
public class BloodPressureUnitsSystemRoundTripTest extends GenericTest {

    private static final String HELPER_LOCATION = "/blood_pressure/";
    private static final String CONTEXT_MAPPING = "/blood_pressure/simple-blood-pressure.context.yml";
    private static final String OPT = "Blood Pressure.opt";

    private static final String SNOMED = "http://snomed.info/sct";
    private static final String UCUM = "http://unitsofmeasure.org";
    // SNOMED CT's concept for "millimeter of mercury", a unit code outside UCUM
    private static final String MM_HG_SNOMED = "259018001";
    private static final String SYSTOLIC_FLAT = "blood_pressure/blood_pressure/any_event:0/systolic";
    private static final String SYSTOLIC_RM =
            "/content[openEHR-EHR-OBSERVATION.blood_pressure.v2]/data[at0001]/events[at0006]/data[at0003]/items[at0004]/value";

    @SneakyThrows
    @Override
    protected void prepareState() {
        context = getContext(CONTEXT_MAPPING);
        operationaltemplateSerialized = IOUtils.toString(getClass().getResourceAsStream(HELPER_LOCATION + OPT));
        operationaltemplate = getOperationalTemplate();
        repo.initRepository(context, operationaltemplate, getClass().getResource(HELPER_LOCATION).getFile());
        webTemplate = new OPTParser(operationaltemplate).parse();
    }

    @Test
    public void nonUcumSystemSurvivesFhirToOpenEhrToFhir() {
        final JsonObject flat = toOpenEhr.fhirToFlatJsonObject(context, systolicBundle(), webTemplate);
        Assert.assertEquals(SNOMED, flat.get(SYSTOLIC_FLAT + "|units_system").getAsString());

        final Composition composition = toOpenEhr.fhirToCompositionRm(context, systolicBundle(), webTemplate);
        final DvQuantity systolic = (DvQuantity) composition.itemsAtPath(SYSTOLIC_RM).get(0);
        Assert.assertEquals(MM_HG_SNOMED, systolic.getUnits());
        Assert.assertEquals(SNOMED, systolic.getUnitsSystem());

        final Bundle back = (Bundle) toFhir.compositionsToFhir(context, List.of(composition), webTemplate);
        final Quantity value = systolicValue(back);
        Assert.assertEquals(0, new BigDecimal("120").compareTo(value.getValue()));
        Assert.assertEquals(MM_HG_SNOMED, value.getCode());
        Assert.assertEquals(SNOMED, value.getSystem());
    }

    /**
     * A UCUM system is copied like any other, so a composition that names UCUM keeps it through
     * openEHR → FHIR → openEHR.
     */
    @Test
    public void ucumSystemSurvivesOpenEhrToFhirToOpenEhr() {
        final Composition composition = toOpenEhr.fhirToCompositionRm(context, systolicBundle("mm[Hg]", UCUM),
                                                                      webTemplate);
        Assert.assertEquals(UCUM, ((DvQuantity) composition.itemsAtPath(SYSTOLIC_RM).get(0)).getUnitsSystem());

        final Bundle fhir = (Bundle) toFhir.compositionsToFhir(context, List.of(composition), webTemplate);
        Assert.assertEquals(UCUM, systolicValue(fhir).getSystem());

        final Composition back = toOpenEhr.fhirToCompositionRm(context, fhir, webTemplate);
        final DvQuantity systolic = (DvQuantity) back.itemsAtPath(SYSTOLIC_RM).get(0);
        Assert.assertEquals("mm[Hg]", systolic.getUnits());
        Assert.assertEquals(UCUM, systolic.getUnitsSystem());
    }

    private static Quantity systolicValue(final Bundle bundle) {
        return bundle.getEntry().stream()
                .filter(e -> e.getResource() instanceof Observation)
                .flatMap(e -> ((Observation) e.getResource()).getComponent().stream())
                .filter(c -> c.getCode().getCoding().stream().anyMatch(coding -> "8480-6".equals(coding.getCode())))
                .map(c -> (Quantity) c.getValue())
                .findFirst()
                .orElseThrow(() -> new AssertionError("no systolic component in " + bundle.getEntry()));
    }

    private static Bundle systolicBundle() {
        return systolicBundle(MM_HG_SNOMED, SNOMED);
    }

    private static Bundle systolicBundle(final String unitCode, final String unitSystem) {
        final Observation observation = new Observation();
        observation.setCode(new CodeableConcept().setText("blood pressure"));
        observation.setSubject(new Reference("Patient/123"));
        final Observation.ObservationComponentComponent systolic = observation.addComponent();
        systolic.setCode(new CodeableConcept().addCoding(new Coding("http://loinc.org", "8480-6", null)));
        systolic.setValue(new Quantity().setValue(120).setUnit("mmHg").setCode(unitCode).setSystem(unitSystem));
        return new Bundle().addEntry(new Bundle.BundleEntryComponent().setResource(observation));
    }
}
