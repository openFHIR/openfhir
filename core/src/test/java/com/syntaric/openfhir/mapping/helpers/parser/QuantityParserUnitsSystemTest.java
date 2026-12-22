package com.syntaric.openfhir.mapping.helpers.parser;

import com.google.gson.JsonObject;
import com.syntaric.openfhir.mapping.helpers.DataWithIndex;
import com.syntaric.openfhir.terminology.NoOpTerminologyTranslator;
import com.syntaric.openfhir.util.FhirInstancePopulator;
import com.syntaric.openfhir.util.NoOpPrePostFhirInstancePopulator;
import com.syntaric.openfhir.util.OpenFhirMapperUtils;
import java.util.List;
import org.hl7.fhir.r4.model.Quantity;
import org.hl7.fhir.r4.model.Range;
import org.junit.Assert;
import org.junit.Test;

/**
 * FHIRConnect pairs {@code DV_QUANTITY.units_system} with {@code Quantity.system} (spec page
 * {@code DV_QUANTITY}). When openEHR carries no units_system the RM reads the unit as UCUM, so UCUM
 * stays the FHIR default.
 */
public class QuantityParserUnitsSystemTest {

    private static final String PATH = "test_template/quantity";
    private static final String SNOMED = "http://snomed.info/sct";
    private static final String UCUM = "http://unitsofmeasure.org";
    // SNOMED CT's concept for "millimeter of mercury", a unit code outside UCUM
    private static final String MM_HG_SNOMED = "259018001";

    private final FhirValueReaders readers = new FhirValueReaders(new OpenFhirMapperUtils());
    private final QuantityParser quantityParser = new QuantityParser(readers);
    private final TemporalParser temporalParser = new TemporalParser(readers);
    private final TestPopulator fhirPopulator = new TestPopulator();

    @Test
    public void unitsSystemBecomesTheQuantitySystem() {
        final Quantity q = parse(flatWithUnitsSystem(SNOMED));

        Assert.assertEquals(MM_HG_SNOMED, q.getCode());
        Assert.assertEquals(SNOMED, q.getSystem());
    }

    @Test
    public void absentUnitsSystemStaysUcum() {
        Assert.assertEquals(UCUM, parse(flatWithUnitsSystem(null)).getSystem());
    }

    /** The parser builds an R4 Quantity; the populator then carries its system onto every version. */
    @Test
    public void unitsSystemReachesEveryFhirVersion() {
        final Quantity parsed = parse(flatWithUnitsSystem(SNOMED));

        final org.hl7.fhir.dstu3.model.Quantity stu3 = new org.hl7.fhir.dstu3.model.Quantity();
        fhirPopulator.populate(stu3, parsed.copy());
        Assert.assertEquals(SNOMED, stu3.getSystem());

        final Quantity r4 = new Quantity();
        fhirPopulator.populate(r4, parsed.copy());
        Assert.assertEquals(SNOMED, r4.getSystem());

        final org.hl7.fhir.r4b.model.Quantity r4b = new org.hl7.fhir.r4b.model.Quantity();
        fhirPopulator.populate(r4b, parsed.copy());
        Assert.assertEquals(SNOMED, r4b.getSystem());

        final org.hl7.fhir.r5.model.Quantity r5 = new org.hl7.fhir.r5.model.Quantity();
        fhirPopulator.populate(r5, parsed.copy());
        Assert.assertEquals(SNOMED, r5.getSystem());
    }

    /** The bounds of a DV_INTERVAL&lt;DV_QUANTITY&gt; are DV_QUANTITYs and carry their system too. */
    @Test
    public void rangeBoundsReadTheirUnitsSystem() {
        final JsonObject flat = new JsonObject();
        flat.addProperty(PATH + "/lower|magnitude", 80);
        flat.addProperty(PATH + "/lower|unit", MM_HG_SNOMED);
        flat.addProperty(PATH + "/lower|units_system", SNOMED);
        flat.addProperty(PATH + "/upper|magnitude", 120);
        flat.addProperty(PATH + "/upper|unit", "mm[Hg]");

        final DataWithIndex parsed = temporalParser.range(List.copyOf(flat.keySet()), flat, 0, PATH);
        final Range range = (Range) parsed.getData();

        Assert.assertEquals(SNOMED, range.getLow().getSystem());
        Assert.assertEquals(MM_HG_SNOMED, range.getLow().getUnit());
        Assert.assertEquals("a bound without units_system is UCUM, as openEHR assumes", UCUM,
                            range.getHigh().getSystem());
    }

    /** A bound with a magnitude only names no unit, so no system is invented for it. */
    @Test
    public void unitlessRangeBoundGetsNoSystem() {
        final JsonObject flat = new JsonObject();
        flat.addProperty(PATH + "/lower|magnitude", 80);

        final Range range = (Range) temporalParser.range(List.copyOf(flat.keySet()), flat, 0, PATH).getData();

        Assert.assertFalse(range.getLow().hasSystem());
    }

    /** A DV_INTERVAL&lt;DV_DURATION&gt; bound is no DV_QUANTITY, so no units system is invented for it. */
    @Test
    public void durationBoundGetsNoSystem() {
        final JsonObject flat = new JsonObject();
        flat.addProperty(PATH + "/lower|value", "P1D");

        final Range range = (Range) temporalParser.range(List.copyOf(flat.keySet()), flat, 0, PATH).getData();

        Assert.assertFalse(range.getLow().hasSystem());
    }

    private Quantity parse(final JsonObject flat) {
        final DataWithIndex parsed = quantityParser.quantity(List.copyOf(flat.keySet()), flat, 0, PATH);
        return (Quantity) parsed.getData();
    }

    private static JsonObject flatWithUnitsSystem(final String unitsSystem) {
        final JsonObject flat = new JsonObject();
        flat.addProperty(PATH + "|magnitude", 120);
        flat.addProperty(PATH + "|unit", MM_HG_SNOMED);
        if (unitsSystem != null) {
            flat.addProperty(PATH + "|units_system", unitsSystem);
        }
        return flat;
    }

    /** Exposes the populator's type dispatch, which is protected. */
    private static final class TestPopulator extends FhirInstancePopulator {
        TestPopulator() {
            super(new NoOpPrePostFhirInstancePopulator(), new NoOpTerminologyTranslator());
        }

        void populate(final Object toPopulate, final Quantity data) {
            handleSpecificTypePopulation(toPopulate, data, null);
        }
    }
}
