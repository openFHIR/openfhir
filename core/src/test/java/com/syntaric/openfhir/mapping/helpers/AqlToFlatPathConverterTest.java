package com.syntaric.openfhir.mapping.helpers;

import com.syntaric.openfhir.mapping.helpers.AqlToFlatPathConverter.Result;
import com.syntaric.openfhir.util.OpenFhirStringUtils;
import java.io.InputStream;
import lombok.SneakyThrows;
import org.apache.commons.io.IOUtils;
import org.ehrbase.openehr.sdk.webtemplate.model.WebTemplate;
import org.ehrbase.openehr.sdk.webtemplate.parser.OPTParser;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.openehr.schemas.v1.TemplateDocument;

public class AqlToFlatPathConverterTest {

    private AqlToFlatPathConverter converter;

    @Before
    public void setUp() {
        converter = new AqlToFlatPathConverter(new OpenFhirStringUtils());
    }

    // -----------------------------------------------------------------------------------------------------------------
    // Growth Chart
    // -----------------------------------------------------------------------------------------------------------------

    @Test
    public void growthChart_weight() {
        final WebTemplate wt = loadWebTemplate("/growth_chart/Growth chart.opt");

        // weight: multi-occurrence event → any_event[n]/weight
        assertConversion(wt,
                         "openEHR-EHR-OBSERVATION.body_weight.v2/data[at0002]/events[at0003]/data[at0001]/items[at0004]",
                         "growth_chart/body_weight/any_event[n]/weight",
                         "DV_QUANTITY",
                         true);
    }

    @Test
    public void fall_entlassung() {
        final WebTemplate wt = loadWebTemplate("/kds/fall/KDS_Fall_einfach.opt");

        // weight: multi-occurrence event → any_event[n]/weight
        assertConversion(wt,
                         "openEHR-EHR-ADMIN_ENTRY.episode_institution_local.v0/data[at0001]/items[at0006]",
                         "kds_fall_einfach/institutionsaufenthalt/entlassungsgrundersteundzweitestelle[n]",
                         "DV_CODED_TEXT",
                         true);
    }

    @Test
    public void growthChart_weightTime() {
        final WebTemplate wt = loadWebTemplate("/growth_chart/Growth chart.opt");

        // time sits directly under the event node
        assertConversion(wt,
                         "openEHR-EHR-OBSERVATION.body_weight.v2/data[at0002]/events[at0003]/time",
                         "growth_chart/body_weight/any_event[n]/time",
                         "DV_DATE_TIME",
                         true);
    }

    @Test
    public void growthChart_comment() {
        final WebTemplate wt = loadWebTemplate("/growth_chart/Growth chart.opt");

        assertConversion(wt,
                         "openEHR-EHR-OBSERVATION.body_weight.v2/data[at0002]/events[at0003]/data[at0001]/items[at0024]",
                         "growth_chart/body_weight/any_event[n]/comment",
                         "DV_TEXT",
                         true);
    }

    @Test
    public void growthChart_stateOfDress() {
        final WebTemplate wt = loadWebTemplate("/growth_chart/Growth chart.opt");

        assertConversion(wt,
                         "openEHR-EHR-OBSERVATION.body_weight.v2/data[at0002]/events[at0003]/state[at0008]/items[at0009]",
                         "growth_chart/body_weight/any_event[n]/state_of_dress",
                         "DV_CODED_TEXT",
                         true);
    }

    @Test
    public void growthChart_height() {
        final WebTemplate wt = loadWebTemplate("/growth_chart/Growth chart.opt");

        assertConversion(wt,
                         "openEHR-EHR-OBSERVATION.height.v2/data[at0001]/events[at0002]/data[at0003]/items[at0004]",
                         "growth_chart/height_length/any_event[n]/height_length",
                         "DV_QUANTITY",
                         true);
    }

    @Test
    public void growthChart_bmi() {
        final WebTemplate wt = loadWebTemplate("/growth_chart/Growth chart.opt");

        assertConversion(wt,
                         "openEHR-EHR-OBSERVATION.body_mass_index.v2/data[at0001]/events[at0002]/data[at0003]/items[at0004]",
                         "growth_chart/body_mass_index/any_event[n]/body_mass_index",
                         "DV_QUANTITY",
                         true);
    }

    @Test
    public void growthChart_bmiTime() {
        final WebTemplate wt = loadWebTemplate("/growth_chart/Growth chart.opt");

        assertConversion(wt,
                         "openEHR-EHR-OBSERVATION.body_mass_index.v2/data[at0001]/events[at0002]/time",
                         "growth_chart/body_mass_index/any_event[n]/time",
                         "DV_DATE_TIME",
                         true);
    }

    @Test
    public void growthChart_headCircumference() {
        final WebTemplate wt = loadWebTemplate("/growth_chart/Growth chart.opt");

        assertConversion(wt,
                         "openEHR-EHR-OBSERVATION.head_circumference.v1/data[at0001]/events[at0010]/data[at0003]/items[at0004]",
                         "growth_chart/head_circumference/any_event[n]/head_circumference",
                         "DV_QUANTITY",
                         true);
    }

    @Test
    public void growthChart_headCircumferenceTime() {
        final WebTemplate wt = loadWebTemplate("/growth_chart/Growth chart.opt");

        assertConversion(wt,
                         "openEHR-EHR-OBSERVATION.head_circumference.v1/data[at0001]/events[at0010]/time",
                         "growth_chart/head_circumference/any_event[n]/time",
                         "DV_DATE_TIME",
                         true);
    }

    // -----------------------------------------------------------------------------------------------------------------
    // Medication Order
    // -----------------------------------------------------------------------------------------------------------------

    @Test
    public void medicationOrder_note() {
        final WebTemplate wt = loadWebTemplate("/medication_order/medication order.opt");

        // items[at0044] = additional_instruction (multi) in the OPT
        assertConversion(wt,
                         "openEHR-EHR-INSTRUCTION.medication_order.v2/activities[at0001]/description[at0002]/items[at0044]",
                         "medication_order/medication_order/order[n]/additional_instruction[n]",
                         "DV_TEXT",
                         true);
    }

    @Test
    public void medicationOrder_time() {
        final WebTemplate wt = loadWebTemplate("/medication_order/medication order.opt");

        assertConversion(wt,
                         "openEHR-EHR-INSTRUCTION.medication_order.v2/activities[at0001]/description[at0002]/items[at0113]/items[at0012]",
                         "medication_order/medication_order/order[n]/order_details/order_start_date_time",
                         "DV_DATE_TIME",
                         true);
    }

    // -----------------------------------------------------------------------------------------------------------------
    // Each segment is a child of the node matched before it: a path does not skip levels
    // -----------------------------------------------------------------------------------------------------------------

    private static final String IPS_PROBLEM_DIAGNOSIS =
            "$composition/content[openEHR-EHR-SECTION.adhoc.v1 and name/value='Problem List']"
                    + "/items[openEHR-EHR-EVALUATION.problem_diagnosis.v1]";

    private static final String IPS_PROBLEM_QUALIFIER =
            IPS_PROBLEM_DIAGNOSIS + "/data[at0001]/items[openEHR-EHR-CLUSTER.problem_qualifier.v2]";

    @Test
    public void ips_segmentSkippingALevel_isUnresolved() {
        final WebTemplate wt = loadWebTemplate("/ips/International Patient Summary.opt");

        // the problem qualifier is below the diagnosis' data[at0001], not a child of the diagnosis itself
        final Result result = converter.convert(
                IPS_PROBLEM_DIAGNOSIS + "/items[openEHR-EHR-CLUSTER.problem_qualifier.v2]", wt);

        Assert.assertFalse(result.valid());
        Assert.assertEquals("items[openEHR-EHR-CLUSTER.problem_qualifier.v2]", result.unresolvedSegment());
        Assert.assertNull(result.rmType());
        Assert.assertFalse(result.flatPath(), result.flatPath().contains("problem_diagnosis_qualifier"));
    }

    @Test
    public void growthChart_firstSegmentNotAChildOfTheArchetype_isUnresolved() {
        final WebTemplate wt = loadWebTemplate("/growth_chart/Growth chart.opt");

        // events[at0003] is below the archetype's data[at0002], not a child of the archetype root
        final Result result = converter.convert(
                "openEHR-EHR-OBSERVATION.body_weight.v2/events[at0003]/data[at0001]/items[at0004]", wt);

        Assert.assertFalse(result.valid());
        Assert.assertEquals("events[at0003]", result.unresolvedSegment());
        Assert.assertEquals("growth_chart/body_weight", result.flatPath());
    }

    @Test
    public void ips_firstSegmentNotAChildOfTheComposition_isUnresolved() {
        final WebTemplate wt = loadWebTemplate("/ips/International Patient Summary.opt");

        // the diagnosis is inside a section, not a child of the composition
        final Result result = converter.convert(
                "$composition/items[openEHR-EHR-EVALUATION.problem_diagnosis.v1]/data[at0001]", wt);

        Assert.assertFalse(result.valid());
        Assert.assertEquals("items[openEHR-EHR-EVALUATION.problem_diagnosis.v1]", result.unresolvedSegment());
    }

    @Test
    public void ips_childStep_staysInItsOwnSection() {
        final WebTemplate wt = loadWebTemplate("/ips/International Patient Summary.opt");

        // the same exclusion archetype is in several sections; without name predicates their AQL paths are equal
        final Result result = converter.convert(
                "$composition/content[openEHR-EHR-SECTION.adhoc.v1 and name/value='Allergies and Intolerances']"
                        + "/items[openEHR-EHR-EVALUATION.exclusion_global.v1]/data[at0001]/items[at0002]", wt);

        Assert.assertTrue(result.valid());
        Assert.assertEquals(
                "international_patient_summary/allergies_and_intolerances/exclusion_-_global"
                        + "/global_exclusion_of_adverse_reactions", result.flatPath());
    }

    @Test
    public void doubleSlash_isUnresolved() {
        final WebTemplate wt = loadWebTemplate("/growth_chart/Growth chart.opt");

        // '//' is not an openEHR path step; it is not read as '/'
        final Result result = converter.convert(
                "openEHR-EHR-OBSERVATION.body_weight.v2/data[at0002]//events[at0003]/time", wt);

        Assert.assertFalse(result.valid());
        Assert.assertEquals("//", result.unresolvedSegment());
        Assert.assertNull(result.rmType());
    }

    @Test
    public void doubleSlash_insidePredicate_isNotAStep() {
        Assert.assertArrayEquals(new String[]{"items[at0001 and name/value='http://example.org/x']", "value"},
                                 AqlToFlatPathConverter.splitPath(
                                         "items[at0001 and name/value='http://example.org/x']/value"));
        Assert.assertFalse(AqlToFlatPathConverter.containsDoubleSlash(
                "items[at0001 and name/value='http://example.org/x']/value"));
    }

    @Test
    public void ips_segmentNotUnderParent_isUnresolved() {
        final WebTemplate wt = loadWebTemplate("/ips/International Patient Summary.opt");

        // at0004 is not in the template under the problem qualifier, but an items[at0004] exists elsewhere
        // (specific_time of timing_daily under the medication summary)
        final Result result = converter.convert(IPS_PROBLEM_QUALIFIER + "/items[at0004]", wt);

        Assert.assertFalse(result.valid());
        Assert.assertEquals("items[at0004]", result.unresolvedSegment());
        Assert.assertNull(result.rmType());
        Assert.assertFalse(result.flatPath(), result.flatPath().contains("specific_time"));
        Assert.assertTrue(result.flatPath(), result.flatPath().endsWith("/problem_diagnosis_qualifier"));
    }

    @Test
    public void ips_segmentUnderParent_isResolved() {
        final WebTemplate wt = loadWebTemplate("/ips/International Patient Summary.opt");

        final Result result = converter.convert(IPS_PROBLEM_QUALIFIER + "/items[at0003]", wt);

        Assert.assertTrue(result.valid());
        Assert.assertNull(result.unresolvedSegment());
        Assert.assertTrue(result.flatPath(), result.flatPath().contains("/problem_diagnosis_qualifier/"));
    }

    @Test
    public void firstStep_ofSeveralMatchingChildren_isTheFirstInTemplateOrder() {
        final WebTemplate wt = loadWebTemplate("/ips/International Patient Summary.opt");

        // without a name, the step matches every IPS section; the first in the template is the Problem List
        final Result result = converter.convert("$composition/content[openEHR-EHR-SECTION.adhoc.v1]", wt);

        Assert.assertEquals("international_patient_summary/problem_list", result.flatPath());
        Assert.assertEquals("/content[openEHR-EHR-SECTION.adhoc.v1 and name/value='Problem List']",
                            result.node().getAqlPath(true));
    }

    // -----------------------------------------------------------------------------------------------------------------
    // An RM attribute that is not a child step falls back to a same-named node
    // -----------------------------------------------------------------------------------------------------------------

    @Test
    public void rmAttribute_childOfTheArchetype() {
        assertConversion(loadWebTemplate("/kds/vitalstatus/KDS_Vitalstatus.opt"),
                         "openEHR-EHR-EVALUATION.vital_status.v1/links",
                         "kds_vitalstatus/vitalstatus/links[n]", "LINK", true);
    }

    @Test
    public void rmAttribute_childOfTheComposition() {
        assertConversion(loadWebTemplate("/blood_pressure/Blood Pressure.opt"),
                         "$composition/feeder_audit",
                         "blood_pressure/feeder_audit", "FEEDER_AUDIT", true);
    }

    @Test
    public void compositionContext_startTime() {
        final Result result = converter.convert("$composition/context/start_time",
                                                loadWebTemplate("/kds/todesursache/KDS_Todesursache.opt"));

        Assert.assertTrue(result.valid());
        Assert.assertEquals("kds_todesursache/context/start_time", result.flatPath());
        Assert.assertEquals("DV_DATE_TIME", result.rmType());
        Assert.assertEquals("/context/start_time", result.node().getAqlPath(true));
    }

    @Test
    public void rmAttribute_notBelowItsParent_fallsBackToTheFirstOneInTheTemplate() {
        final Result result = converter.convert("$composition/context/start_time/null_flavour",
                                                loadWebTemplate("/kds/todesursache/KDS_Todesursache.opt"));

        // start_time has no null_flavour node; the first one in the template carries its RM type
        Assert.assertTrue(result.valid());
        Assert.assertEquals("kds_todesursache/context/start_time/null_flavour", result.flatPath());
        Assert.assertEquals("DV_CODED_TEXT", result.rmType());
        Assert.assertEquals("/context/other_context[at0001]/items[at0002]/null_flavour",
                            result.node().getAqlPath(true));
    }

    @Test
    public void rmAttribute_belowItsParent_isTakenBeforeOneElsewhere() {
        final Result result = converter.convert(
                "openEHR-EHR-OBSERVATION.blood_pressure.v2/data[at0001]/events[at1042]/null_flavour",
                loadWebTemplate("/blood_pressure/Blood Pressure.opt"));

        // the most direct null_flavour below the 24 hour average event, not the first one of the archetype (which
        // is below the any_event event, events[at0006])
        Assert.assertEquals("blood_pressure/blood_pressure/a24_hour_average/null_flavour", result.flatPath());
        Assert.assertEquals("/content[openEHR-EHR-OBSERVATION.blood_pressure.v2]/data[at0001]/events[at1042]"
                                    + "/data[at0003]/items[at0004]/null_flavour",
                            result.node().getAqlPath(true));
    }

    // -----------------------------------------------------------------------------------------------------------------
    // Helpers
    // -----------------------------------------------------------------------------------------------------------------

    private void assertConversion(final WebTemplate webTemplate,
                                  final String aqlPath,
                                  final String expectedFlatPath,
                                  final String expectedRmType,
                                  final boolean expectedValid) {
        final Result result = converter.convert(aqlPath, webTemplate);
        Assert.assertEquals("flatPath for " + aqlPath, expectedFlatPath, result.flatPath());
        Assert.assertTrue("rmType for " + aqlPath, result.possibleTypes().contains(expectedRmType));
        Assert.assertEquals("valid for " + aqlPath, expectedValid, result.valid());
    }

    @SneakyThrows
    private WebTemplate loadWebTemplate(final String resourcePath) {
        final InputStream is = getClass().getResourceAsStream(resourcePath);
        final String xml = IOUtils.toString(is);
        final var opt = TemplateDocument.Factory.parse(xml).getTemplate();
        return new OPTParser(opt).parse();
    }
}
