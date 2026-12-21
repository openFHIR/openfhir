package com.syntaric.openfhir.util;

import com.google.gson.JsonObject;
import com.syntaric.openfhir.fc.FhirConnectConst;
import com.syntaric.openfhir.fc.schema.terminology.Terminology;
import com.syntaric.openfhir.terminology.OfCoding;
import com.syntaric.openfhir.terminology.TerminologyTranslatorInterface;
import java.math.BigDecimal;
import java.util.List;
import org.hl7.fhir.instance.model.api.IBase;
import org.hl7.fhir.r4.model.Coding;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;

/**
 * FHIRConnect pairs {@code Quantity.system} with {@code DV_QUANTITY.units_system} (spec page
 * {@code DV_QUANTITY}). The system says which terminology the unit code comes from, so dropping it
 * turns a code from any other units system into what openEHR reads as a UCUM code.
 */
public class OpenEhrPopulatorUnitsSystemTest {

    private static final String PATH = "test_template/quantity";
    private static final String SNOMED = "http://snomed.info/sct";
    private static final String UCUM = "http://unitsofmeasure.org";
    // SNOMED CT's concept for "millimeter of mercury", a unit code outside UCUM
    private static final String MM_HG_SNOMED = "259018001";

    private OpenEhrPopulator populator;

    @Before
    public void setUp() {
        populator = new OpenEhrPopulator(new OpenFhirMapperUtils(), null, new NoOpPrePostOpenEhrPopulator(),
                new OpenFhirStringUtils());
    }

    /** A translator that maps the SNOMED unit code to {@code result}, whatever the source system. */
    private static final class UnitTranslator implements TerminologyTranslatorInterface {
        private final Coding result;

        private UnitTranslator(final Coding result) {
            this.result = result;
        }

        @Override
        public Coding translateToFhir(final String code, final String system, final String desiredSystem,
                                      final Terminology terminology) {
            return null;
        }

        @Override
        public Coding translateToOpenEhr(final String code, final String system, final String desiredSystem,
                                         final Terminology terminology, final List<OfCoding> availableCodings) {
            return MM_HG_SNOMED.equals(code) ? result : null;
        }
    }

    private static JsonObject translatedQuantityFor(final Coding translation) {
        final OpenEhrPopulator translating = new OpenEhrPopulator(new OpenFhirMapperUtils(),
                new UnitTranslator(translation), new NoOpPrePostOpenEhrPopulator(), new OpenFhirStringUtils());
        final Terminology terminology = new Terminology();
        terminology.setType("local");
        terminology.setConceptmap("http://example.org/ConceptMap/units");
        final org.hl7.fhir.r4.model.Quantity q = new org.hl7.fhir.r4.model.Quantity();
        q.setValue(new BigDecimal("120")).setCode(MM_HG_SNOMED).setSystem(SNOMED);
        final JsonObject flat = new JsonObject();
        translating.setOpenEhrValue(null, PATH, q, FhirConnectConst.DV_QUANTITY, false, flat, terminology, null);
        return flat;
    }

    /** A translated unit is qualified by the system it was translated into, not by the source's. */
    @Test
    public void translatedUnitTakesTheTranslationsSystem() {
        final JsonObject flat = translatedQuantityFor(new Coding("http://example.org/units", "mmHg-local", null));

        Assert.assertEquals("mmHg-local", flat.get(PATH + "|unit").getAsString());
        Assert.assertEquals("http://example.org/units", flat.get(PATH + "|units_system").getAsString());
    }

    /**
     * A translation that names a code but no system (an inline terminology such as
     * {@code openehr: {code: "{tbl}"}}) leaves the new code unqualified: the source system describes the
     * source code, not this one.
     */
    @Test
    public void translatedUnitWithoutSystemGetsNone() {
        final JsonObject flat = translatedQuantityFor(new Coding(null, "{tbl}", null));

        Assert.assertEquals("{tbl}", flat.get(PATH + "|unit").getAsString());
        Assert.assertFalse(flat.toString(), flat.has(PATH + "|units_system"));
    }

    /** A translation into UCUM names UCUM, like any other system. */
    @Test
    public void translationIntoUcumWritesTheUcumSystem() {
        final JsonObject flat = translatedQuantityFor(new Coding(UCUM, "mm[Hg]", null));

        Assert.assertEquals("mm[Hg]", flat.get(PATH + "|unit").getAsString());
        Assert.assertEquals(UCUM, flat.get(PATH + "|units_system").getAsString());
    }

    @Test
    public void systemIsWrittenAsUnitsSystemOnStu3() {
        final org.hl7.fhir.dstu3.model.Quantity q = new org.hl7.fhir.dstu3.model.Quantity();
        q.setValue(new BigDecimal("120")).setCode(MM_HG_SNOMED).setSystem(SNOMED);

        assertSnomedUnits(quantityFor(q));
    }

    @Test
    public void systemIsWrittenAsUnitsSystemOnR4() {
        final org.hl7.fhir.r4.model.Quantity q = new org.hl7.fhir.r4.model.Quantity();
        q.setValue(new BigDecimal("120")).setCode(MM_HG_SNOMED).setSystem(SNOMED);

        assertSnomedUnits(quantityFor(q));
    }

    @Test
    public void systemIsWrittenAsUnitsSystemOnR4b() {
        final org.hl7.fhir.r4b.model.Quantity q = new org.hl7.fhir.r4b.model.Quantity();
        q.setValue(new BigDecimal("120")).setCode(MM_HG_SNOMED).setSystem(SNOMED);

        assertSnomedUnits(quantityFor(q));
    }

    @Test
    public void systemIsWrittenAsUnitsSystemOnR5() {
        final org.hl7.fhir.r5.model.Quantity q = new org.hl7.fhir.r5.model.Quantity();
        q.setValue(new BigDecimal("120")).setCode(MM_HG_SNOMED).setSystem(SNOMED);

        assertSnomedUnits(quantityFor(q));
    }

    /**
     * The spec pairs system with units_system with no exception for UCUM, so a UCUM system is copied like any
     * other, though openEHR would also assume UCUM without it.
     */
    @Test
    public void ucumSystemIsCopiedToo() {
        final org.hl7.fhir.r4.model.Quantity q = new org.hl7.fhir.r4.model.Quantity();
        q.setValue(new BigDecimal("120")).setCode("mm[Hg]").setSystem(UCUM);

        final JsonObject flat = quantityFor(q);

        Assert.assertEquals("mm[Hg]", flat.get(PATH + "|unit").getAsString());
        Assert.assertEquals(UCUM, flat.get(PATH + "|units_system").getAsString());
    }

    /** A system with no unit code or text has nothing to qualify. */
    @Test
    public void systemWithoutUnitIsNotWritten() {
        final org.hl7.fhir.r4.model.Quantity q = new org.hl7.fhir.r4.model.Quantity();
        q.setValue(new BigDecimal("120")).setSystem(SNOMED);

        Assert.assertFalse(quantityFor(q).has(PATH + "|units_system"));
    }

    /** No system in FHIR, no units_system in openEHR: the RM then reads the unit as UCUM. */
    @Test
    public void noSystemWritesNoUnitsSystemOnAnyVersion() {
        final IBase[] quantities = {
                new org.hl7.fhir.dstu3.model.Quantity().setValue(new BigDecimal("120")).setCode("mm[Hg]"),
                new org.hl7.fhir.r4.model.Quantity().setValue(new BigDecimal("120")).setCode("mm[Hg]"),
                new org.hl7.fhir.r4b.model.Quantity().setValue(new BigDecimal("120")).setCode("mm[Hg]"),
                new org.hl7.fhir.r5.model.Quantity().setValue(new BigDecimal("120")).setCode("mm[Hg]")};
        for (final IBase quantity : quantities) {
            final JsonObject flat = quantityFor(quantity);

            Assert.assertEquals(quantity.getClass().getName(), "mm[Hg]", flat.get(PATH + "|unit").getAsString());
            Assert.assertFalse(quantity.getClass().getName(), flat.has(PATH + "|units_system"));
        }
    }

    /**
     * Two Quantities can resolve to one DV_QUANTITY, the second overwriting the first. Its unit must not stay
     * qualified by the first one's system.
     */
    @Test
    public void overwritingUnitDropsThePreviousUnitsSystem() {
        final org.hl7.fhir.r4.model.Quantity first = new org.hl7.fhir.r4.model.Quantity();
        first.setValue(new BigDecimal("120")).setCode(MM_HG_SNOMED).setSystem(SNOMED);
        final org.hl7.fhir.r4.model.Quantity second = new org.hl7.fhir.r4.model.Quantity();
        second.setValue(new BigDecimal("500")).setCode("mg");

        final JsonObject flat = quantityFor(first);
        populator.setOpenEhrValue(null, PATH, second, FhirConnectConst.DV_QUANTITY, false, flat, null, null);

        Assert.assertEquals("mg", flat.get(PATH + "|unit").getAsString());
        Assert.assertFalse(flat.toString(), flat.has(PATH + "|units_system"));
    }

    /** A second Quantity with no unit leaves the first one's unit in place, so its system stays with it. */
    @Test
    public void overwriteWithoutUnitKeepsTheUnitsSystem() {
        final org.hl7.fhir.r4.model.Quantity first = new org.hl7.fhir.r4.model.Quantity();
        first.setValue(new BigDecimal("120")).setCode(MM_HG_SNOMED).setSystem(SNOMED);
        final org.hl7.fhir.r4.model.Quantity second = new org.hl7.fhir.r4.model.Quantity();
        second.setValue(new BigDecimal("500"));

        final JsonObject flat = quantityFor(first);
        populator.setOpenEhrValue(null, PATH, second, FhirConnectConst.DV_QUANTITY, false, flat, null, null);

        Assert.assertEquals(MM_HG_SNOMED, flat.get(PATH + "|unit").getAsString());
        Assert.assertEquals(SNOMED, flat.get(PATH + "|units_system").getAsString());
    }

    /** The bounds of a DV_INTERVAL&lt;DV_QUANTITY&gt; are DV_QUANTITYs and carry their system too. */
    @Test
    public void rangeBoundsCarryTheirUnitsSystem() {
        final org.hl7.fhir.r4.model.Range range = new org.hl7.fhir.r4.model.Range();
        range.getLow().setValue(new BigDecimal("80")).setCode(MM_HG_SNOMED).setSystem(SNOMED);
        range.getHigh().setValue(new BigDecimal("120")).setCode(MM_HG_SNOMED).setSystem(SNOMED);

        final JsonObject flat = new JsonObject();
        populator.setOpenEhrValue(null, PATH, range, FhirConnectConst.DV_INTERVAL, false, flat, null, null);

        Assert.assertEquals(SNOMED, flat.get(PATH + "/lower|units_system").getAsString());
        Assert.assertEquals(SNOMED, flat.get(PATH + "/upper|units_system").getAsString());
    }

    private static void assertSnomedUnits(final JsonObject flat) {
        Assert.assertEquals(120.0, flat.get(PATH + "|magnitude").getAsDouble(), 0.0);
        Assert.assertEquals(MM_HG_SNOMED, flat.get(PATH + "|unit").getAsString());
        Assert.assertTrue("units_system missing: " + flat, flat.has(PATH + "|units_system"));
        Assert.assertEquals(SNOMED, flat.get(PATH + "|units_system").getAsString());
    }

    private JsonObject quantityFor(final IBase quantity) {
        final JsonObject flat = new JsonObject();
        populator.setOpenEhrValue(null, PATH, quantity, FhirConnectConst.DV_QUANTITY, false, flat, null, null);
        return flat;
    }
}
