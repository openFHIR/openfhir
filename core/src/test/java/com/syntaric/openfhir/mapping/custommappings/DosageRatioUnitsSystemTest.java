package com.syntaric.openfhir.mapping.custommappings;

import com.google.gson.JsonObject;
import com.syntaric.openfhir.mapping.helpers.DataWithIndex;
import com.syntaric.openfhir.mapping.helpers.MappingHelper;
import com.syntaric.openfhir.operations.MappingIssueCollector;
import com.syntaric.openfhir.util.OpenFhirMapperUtils;
import com.syntaric.openfhir.util.OpenFhirStringUtils;
import java.util.List;
import org.hl7.fhir.r4.model.Quantity;
import org.hl7.fhir.r4.model.Ratio;
import org.junit.Assert;
import org.junit.Test;

/**
 * openEHR → FHIR of {@code ratio_to_dosage} and {@code ratio_to_dosage_action}: the Ratio's numerator is the
 * administration rate, or else the dose, and keeps that DV_QUANTITY's {@code units_system} as its system
 * (FHIRConnect spec page {@code DV_QUANTITY}). Without one it is UCUM, as openEHR assumes.
 */
public class DosageRatioUnitsSystemTest {

    private static final String DOSAGE = "test_template/medication/dosierung";
    private static final String EDQM = "http://standardterms.edqm.eu";
    private static final String UCUM = "http://unitsofmeasure.org";
    // EDQM standard term "Tablet"
    private static final String TABLET = "10219000";
    private static final String RATE_UNITS = "http://example.org/rate-units";
    private static final List<String> MAPPING_CODES = List.of("ratio_to_dosage", "ratio_to_dosage_action");

    @Test
    public void doseNumeratorKeepsItsUnitsSystem() {
        final JsonObject flat = new JsonObject();
        flat.addProperty(DOSAGE + ":0/dosis/quantity_value|magnitude", 1);
        flat.addProperty(DOSAGE + ":0/dosis/quantity_value|unit", TABLET);
        flat.addProperty(DOSAGE + ":0/dosis/quantity_value|units_system", EDQM);
        flat.addProperty(DOSAGE + ":0/verabreichungsdauer", "PT1H");

        for (final String mappingCode : MAPPING_CODES) {
            final Ratio ratio = ratioFor(mappingCode, flat);
            Assert.assertEquals(mappingCode, TABLET, ratio.getNumerator().getCode());
            Assert.assertEquals(mappingCode, EDQM, ratio.getNumerator().getSystem());
            Assert.assertEquals(mappingCode, UCUM, ratio.getDenominator().getSystem());
        }
    }

    @Test
    public void rateNumeratorKeepsItsUnitsSystem() {
        final JsonObject flat = new JsonObject();
        flat.addProperty(DOSAGE + ":0/verabreichungsrate/quantity_value|magnitude", 2);
        flat.addProperty(DOSAGE + ":0/verabreichungsrate/quantity_value|unit", "tbl/h");
        flat.addProperty(DOSAGE + ":0/verabreichungsrate/quantity_value|units_system", RATE_UNITS);
        flat.addProperty(DOSAGE + ":0/verabreichungsdauer", "PT1H");

        for (final String mappingCode : MAPPING_CODES) {
            final Quantity numerator = ratioFor(mappingCode, flat).getNumerator();
            Assert.assertEquals(mappingCode, 2.0, numerator.getValue().doubleValue(), 0.0);
            Assert.assertEquals(mappingCode, RATE_UNITS, numerator.getSystem());
        }
    }

    @Test
    public void doseWithoutUnitsSystemIsUcum() {
        final JsonObject flat = new JsonObject();
        flat.addProperty(DOSAGE + ":0/dosis/quantity_value|magnitude", 500);
        flat.addProperty(DOSAGE + ":0/dosis/quantity_value|unit", "mg");
        flat.addProperty(DOSAGE + ":0/verabreichungsdauer", "PT1H");

        Assert.assertEquals(UCUM, ratioFor("ratio_to_dosage", flat).getNumerator().getSystem());
    }

    /**
     * The dose read is the first one in the composition; the units_system has to be that dose's own. Another
     * occurrence's optional units_system must not be taken for it.
     */
    @Test
    public void unitsSystemIsNotTakenFromAnotherOccurrence() {
        final JsonObject flat = new JsonObject();
        flat.addProperty(DOSAGE + ":0/dosis/quantity_value|magnitude", 500);
        flat.addProperty(DOSAGE + ":0/dosis/quantity_value|unit", "mg");
        flat.addProperty(DOSAGE + ":0/verabreichungsdauer", "PT1H");
        flat.addProperty(DOSAGE + ":1/dosis/quantity_value|magnitude", 1);
        flat.addProperty(DOSAGE + ":1/dosis/quantity_value|unit", TABLET);
        flat.addProperty(DOSAGE + ":1/dosis/quantity_value|units_system", EDQM);

        final Quantity numerator = ratioFor("ratio_to_dosage", flat).getNumerator();
        Assert.assertEquals("mg", numerator.getCode());
        Assert.assertEquals(UCUM, numerator.getSystem());
    }

    private static Ratio ratioFor(final String mappingCode, final JsonObject flat) {
        final MappingHelper helper = new MappingHelper();
        helper.setProgrammedMapping(mappingCode);
        final DataWithIndex result = new DosageCustomMappings().applyOpenEhrToFhirMapping(
                helper, List.copyOf(flat.keySet()), flat, 0, DOSAGE + ":0", "MedicationStatement", "dose",
                new OpenFhirStringUtils(), new OpenFhirMapperUtils(), new MappingIssueCollector(), null);
        Assert.assertNotNull(mappingCode + " mapped nothing from " + flat, result);
        Assert.assertTrue(mappingCode + " gave " + result.getData(), result.getData() instanceof Ratio);
        return (Ratio) result.getData();
    }
}
