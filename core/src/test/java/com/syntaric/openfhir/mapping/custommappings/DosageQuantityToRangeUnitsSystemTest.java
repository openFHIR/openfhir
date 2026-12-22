package com.syntaric.openfhir.mapping.custommappings;

import com.google.gson.JsonObject;
import com.syntaric.openfhir.fc.FhirConnectConst;
import com.syntaric.openfhir.mapping.helpers.DataWithIndex;
import com.syntaric.openfhir.mapping.helpers.MappingHelper;
import com.syntaric.openfhir.operations.MappingIssueCollector;
import com.syntaric.openfhir.util.NoOpPrePostOpenEhrPopulator;
import com.syntaric.openfhir.util.OpenEhrPopulator;
import com.syntaric.openfhir.util.OpenFhirMapperUtils;
import com.syntaric.openfhir.util.OpenFhirStringUtils;
import java.math.BigDecimal;
import java.util.List;
import org.hl7.fhir.r4.model.Range;
import org.junit.Assert;
import org.junit.Test;

/**
 * A dose Range replaces a single dose Quantity already written at the same path. The Quantity's
 * {@code |units_system} goes with its {@code |magnitude} and {@code |unit}; left behind, it would be a
 * DV_QUANTITY attribute with no DV_QUANTITY.
 */
public class DosageQuantityToRangeUnitsSystemTest {

    private static final String PATH = "test_template/dosage/dose";
    private static final String EDQM = "http://standardterms.edqm.eu";
    private static final String UCUM = "http://unitsofmeasure.org";
    // EDQM standard term "Tablet"
    private static final String TABLET = "10219000";

    @Test
    public void rangeClearsTheSingleQuantitysUnitsSystem() {
        final OpenFhirMapperUtils mapperUtils = new OpenFhirMapperUtils();
        final OpenFhirStringUtils stringUtils = new OpenFhirStringUtils();
        final OpenEhrPopulator populator = new OpenEhrPopulator(mapperUtils, null, new NoOpPrePostOpenEhrPopulator(),
                stringUtils);

        final JsonObject flat = new JsonObject();
        flat.addProperty(PATH + "|magnitude", 1.0);
        flat.addProperty(PATH + "|unit", TABLET);
        flat.addProperty(PATH + "|units_system", EDQM);

        final MappingHelper helper = new MappingHelper();
        helper.setFullOpenEhrFlatPath(PATH);
        helper.setProgrammedMapping("dosageQuantityToRange");
        helper.setPossibleRmTypes(List.of(FhirConnectConst.DV_INTERVAL));

        final Range range = new Range();
        range.getLow().setValue(new BigDecimal("1")).setCode("mg");
        range.getHigh().setValue(new BigDecimal("2")).setCode("mg");

        Assert.assertTrue(new DosageCustomMappings().applyFhirToOpenEhrMapping(
                helper, range, helper.getPossibleRmTypes(), flat, populator, mapperUtils, stringUtils,
                new MappingIssueCollector(), null));

        Assert.assertFalse("stale units_system left behind: " + flat, flat.has(PATH + "|units_system"));
        Assert.assertFalse(flat.has(PATH + "|magnitude"));
    }

    /**
     * FHIR → openEHR → FHIR through both legs of {@code dosageQuantityToRange}: each bound's system, UCUM or not,
     * travels as its units_system and comes back.
     */
    @Test
    public void doseRangeSystemsSurviveTheRoundTrip() {
        final OpenFhirMapperUtils mapperUtils = new OpenFhirMapperUtils();
        final OpenFhirStringUtils stringUtils = new OpenFhirStringUtils();
        final OpenEhrPopulator populator = new OpenEhrPopulator(mapperUtils, null, new NoOpPrePostOpenEhrPopulator(),
                stringUtils);
        final DosageCustomMappings dosage = new DosageCustomMappings();
        final String quantityPath = PATH + "/quantity_value";
        final String intervalPath = PATH + "/interval<dv_quantity>_value";

        final MappingHelper helper = new MappingHelper();
        helper.setFullOpenEhrFlatPath(quantityPath);
        helper.setProgrammedMapping("dosageQuantityToRange");
        helper.setPossibleRmTypes(List.of(FhirConnectConst.DV_INTERVAL));

        final Range range = new Range();
        range.getLow().setValue(new BigDecimal("1")).setCode(TABLET).setSystem(EDQM);
        range.getHigh().setValue(new BigDecimal("2")).setCode("mg").setSystem(UCUM);

        final JsonObject flat = new JsonObject();
        Assert.assertTrue(dosage.applyFhirToOpenEhrMapping(
                helper, range, helper.getPossibleRmTypes(), flat, populator, mapperUtils, stringUtils,
                new MappingIssueCollector(), null));
        Assert.assertEquals(flat.toString(), EDQM, flat.get(intervalPath + "/lower|units_system").getAsString());
        Assert.assertEquals(flat.toString(), UCUM, flat.get(intervalPath + "/upper|units_system").getAsString());

        final DataWithIndex back = dosage.applyOpenEhrToFhirMapping(helper, List.copyOf(flat.keySet()), flat, 0,
                intervalPath, "MedicationStatement", "dose.as(Range)", stringUtils, mapperUtils,
                new MappingIssueCollector(), null);
        final Range backRange = (Range) back.getData();
        // this reader fills Quantity.unit from |unit, not Quantity.code
        Assert.assertEquals(TABLET, backRange.getLow().getUnit());
        Assert.assertEquals(EDQM, backRange.getLow().getSystem());
        Assert.assertEquals("mg", backRange.getHigh().getUnit());
        Assert.assertEquals(UCUM, backRange.getHigh().getSystem());
    }
}
