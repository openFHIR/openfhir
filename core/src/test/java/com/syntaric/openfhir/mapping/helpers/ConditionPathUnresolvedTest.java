package com.syntaric.openfhir.mapping.helpers;

import com.google.gson.JsonObject;
import com.syntaric.openfhir.fc.schema.model.Condition;
import com.syntaric.openfhir.fc.schema.model.FhirConnectModel;
import com.syntaric.openfhir.util.OpenEhrConditionEvaluator;
import com.syntaric.openfhir.util.OpenFhirStringUtils;
import com.syntaric.openfhir.util.OpenFhirTestUtility;
import java.util.List;
import lombok.SneakyThrows;
import org.apache.commons.io.IOUtils;
import org.ehrbase.openehr.sdk.webtemplate.model.WebTemplate;
import org.ehrbase.openehr.sdk.webtemplate.parser.OPTParser;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.openehr.schemas.v1.TemplateDocument;

/**
 * An openEHR condition whose path is not in the template is never evaluated against another key; it is reported. A
 * targetAttribute that is not in the template is left out of the condition: no composition of the template can hold
 * it, so the condition is the same without it, for every operator. A targetRoot that is not in the template leaves
 * nothing to evaluate against: the mapping it guards (for a preprocessor condition, every mapping of the model mapper)
 * is skipped, as a mapping whose own openEHR path is not in the template.
 */
public class ConditionPathUnresolvedTest {

    private static final String ARCHETYPE = "openEHR-EHR-OBSERVATION.body_weight.v2";
    private static final String EVENT = ARCHETYPE + "/data[at0002]/events[at0003]";

    private WebTemplate webTemplate;
    private HelpersCreator helpersCreator;

    @SneakyThrows
    @Before
    public void setUp() {
        final String xml = IOUtils.toString(getClass().getResourceAsStream("/growth_chart/Growth chart.opt"));
        webTemplate = new OPTParser(TemplateDocument.Factory.parse(xml).getTemplate()).parse();
        helpersCreator = new HelpersCreator(null, new AqlToFlatPathConverter(new OpenFhirStringUtils()));
    }

    @Test
    public void conditionAttributeSkippingALevel_isLeftOutOfTheCondition() {
        // items[at0004] is below the event's data[at0001], not a child of the event
        final MappingHelper helper = helpers(condition("$archetype/data[at0002]/events[at0003]", "items[at0004]"),
                                             null).get(0);

        Assert.assertFalse(helper.isOpenEhrPathUnresolved());
        Assert.assertEquals(List.of(), helper.getOpenEhrConditions().get(0).getTargetAttributesFlatPath());
        Assert.assertEquals(List.of("Mapping 'weight' of model mapper 'OBSERVATION.body_weight.v2': openEHR condition "
                                            + "path '" + EVENT + "/items[at0004]' does not exist in the template "
                                            + "('items[at0004]' not found); the condition is evaluated without it."),
                            helper.getConstructionIssues());
    }

    @Test
    public void conditionAttributeWithLeadingSlash_isJoinedToTheRootWithASingleSlash() {
        // a targetRoot written with a trailing '/' and a targetAttribute with a leading one
        final MappingHelper helper = helpers(condition("$archetype/data[at0002]/events[at0003]/", "/items[at0004]"),
                                             null).get(0);

        Assert.assertEquals(List.of("Mapping 'weight' of model mapper 'OBSERVATION.body_weight.v2': openEHR condition "
                                            + "path '" + EVENT + "/items[at0004]' does not exist in the template "
                                            + "('items[at0004]' not found); the condition is evaluated without it."),
                            helper.getConstructionIssues());
    }

    @Test
    public void conditionRootNotInTemplate_skipsTheMapping() {
        final MappingHelper helper = helpers(condition("$archetype/events[at0003]", "data[at0001]/items[at0004]"),
                                             null).get(0);

        Assert.assertTrue(helper.isOpenEhrPathUnresolved());
        Assert.assertEquals(1, helper.getConstructionIssues().size());
        Assert.assertTrue(helper.getConstructionIssues().get(0),
                          helper.getConstructionIssues().get(0).contains("('events[at0003]' not found)"));
    }

    @Test
    public void conditionInTemplate_keepsTheMapping() {
        final MappingHelper helper = helpers(condition("$archetype/data[at0002]/events[at0003]",
                                                       "data[at0001]/items[at0004]"), null).get(0);

        Assert.assertFalse(helper.isOpenEhrPathUnresolved());
        Assert.assertNull(helper.getConstructionIssues());
        Assert.assertEquals(List.of("weight"),
                            helper.getOpenEhrConditions().get(0).getTargetAttributesFlatPath());
    }

    @Test
    public void preprocessorConditionRootNotInTemplate_skipsEveryMappingOfTheModel() {
        // events[at0003] is below the archetype's data[at0002], not a child of the archetype root
        final List<MappingHelper> helpers = helpers(null,
                                                    condition("$archetype/events[at0003]",
                                                              "data[at0001]/items[at0004]"));

        Assert.assertEquals(2, helpers.size());
        Assert.assertTrue(helpers.stream().allMatch(MappingHelper::isOpenEhrPathUnresolved));
        // reported once, on the first helper
        Assert.assertEquals(List.of("Preprocessor openEHR condition of model mapper 'OBSERVATION.body_weight.v2': "
                                            + "path '" + ARCHETYPE + "/events[at0003]' does not exist in the template "
                                            + "('events[at0003]' not found); the mappings of the model mapper are "
                                            + "skipped."),
                            helpers.get(0).getConstructionIssues());
        Assert.assertNull(helpers.get(1).getConstructionIssues());
    }

    @Test
    public void conditionAttributesPartlyNotInTemplate_dropsThoseAndKeepsTheMapping() {
        // items[at0004] is not a child of the event; the attribute that is in the template still guards the mapping
        final MappingHelper helper = helpers(condition("$archetype/data[at0002]/events[at0003]",
                                                       "data[at0001]/items[at0004]", "items[at0004]"), null).get(0);

        Assert.assertFalse(helper.isOpenEhrPathUnresolved());
        Assert.assertEquals(List.of("weight"), helper.getOpenEhrConditions().get(0).getTargetAttributesFlatPath());
        Assert.assertEquals(List.of("Mapping 'weight' of model mapper 'OBSERVATION.body_weight.v2': openEHR condition "
                                            + "path '" + EVENT + "/items[at0004]' does not exist in the template "
                                            + "('items[at0004]' not found); the condition is evaluated without it."),
                            helper.getConstructionIssues());
    }

    @Test
    public void conditionAttributesNoneInTemplate_emptyHolds_notEmptyAndOneOfDoNot() {
        final JsonObject flat = new JsonObject();
        flat.addProperty("growth_chart/body_weight/any_event:0/weight|magnitude", 70);
        flat.addProperty("growth_chart/body_weight/any_event:0/weight|unit", "kg");
        final OpenEhrConditionEvaluator evaluator = new OpenEhrConditionEvaluator(new OpenFhirStringUtils());

        for (final String operator : List.of("empty", "not empty", "one of")) {
            final Condition condition = condition("$archetype/data[at0002]/events[at0003]",
                                                  "items[at0004]", "items[at0005]")
                    .withOperator(operator)
                    .withCriterias("70");
            final MappingHelper helper = helpers(condition, null).get(0);

            // the mapping is kept; no composition of the template has either attribute
            Assert.assertFalse(operator, helper.isOpenEhrPathUnresolved());
            Assert.assertEquals(operator, 2, helper.getConstructionIssues().size());
            Assert.assertTrue(operator, helper.getConstructionIssues().stream()
                    .allMatch(issue -> issue.endsWith("; the condition is evaluated without it.")));
            final JsonObject split = evaluator.splitByOpenEhrCondition(flat,
                                                                       helper.getOpenEhrConditions().get(0));
            Assert.assertEquals(operator, "empty".equals(operator),
                                split.has("growth_chart/body_weight/any_event:0/weight|magnitude"));
        }
    }

    @Test
    public void preprocessorConditionAttributesPartlyNotInTemplate_keepsTheMappingsOfTheModel() {
        final List<MappingHelper> helpers = helpers(null,
                                                    condition("$archetype/data[at0002]/events[at0003]",
                                                              "data[at0001]/items[at0004]", "items[at0004]"));

        Assert.assertTrue(helpers.stream().noneMatch(MappingHelper::isOpenEhrPathUnresolved));
        Assert.assertEquals(List.of("weight"),
                            helpers.get(1).getPreprocessorOpenEhrCondition().getTargetAttributesFlatPath());
        // reported once, on the first helper
        Assert.assertEquals(List.of("Preprocessor openEHR condition of model mapper 'OBSERVATION.body_weight.v2': "
                                            + "path '" + EVENT + "/items[at0004]' does not exist in the template "
                                            + "('items[at0004]' not found); the condition is evaluated without it."),
                            helpers.get(0).getConstructionIssues());
        Assert.assertNull(helpers.get(1).getConstructionIssues());
    }

    private static Condition condition(final String targetRoot, final String... targetAttributes) {
        return new Condition()
                .withTargetRoot(targetRoot)
                .withTargetAttributes(List.of(targetAttributes))
                .withOperator("not empty");
    }

    @SneakyThrows
    private List<MappingHelper> helpers(final Condition mappingCondition, final Condition preprocessorCondition) {
        final FhirConnectModel model = OpenFhirTestUtility.getYaml().readValue(
                "grammar: FHIRConnect/v1.0.0\n"
                        + "type: model\n"
                        + "metadata:\n"
                        + "  name: OBSERVATION.body_weight.v2\n"
                        + "  version: 0.0.1-alpha\n"
                        + "spec:\n"
                        + "  system: FHIR\n"
                        + "  version: R4\n"
                        + "  openEhrConfig:\n"
                        + "    archetype: " + ARCHETYPE + "\n"
                        + "  fhirConfig:\n"
                        + "    structureDefinition: http://hl7.org/fhir/StructureDefinition/Observation\n"
                        + "mappings:\n"
                        + "  - name: \"weight\"\n"
                        + "    with:\n"
                        + "      fhir: \"$resource.value\"\n"
                        + "      openehr: \"$archetype/data[at0002]/events[at0003]/data[at0001]/items[at0004]\"\n"
                        + "  - name: \"time\"\n"
                        + "    with:\n"
                        + "      fhir: \"$resource.effective\"\n"
                        + "      openehr: \"$archetype/data[at0002]/events[at0003]/time\"\n",
                FhirConnectModel.class);
        if (mappingCondition != null) {
            model.getMappings().get(0).setOpenehrCondition(mappingCondition);
        }
        if (preprocessorCondition != null) {
            final com.syntaric.openfhir.fc.schema.model.Preprocessor preprocessor =
                    new com.syntaric.openfhir.fc.schema.model.Preprocessor();
            preprocessor.setOpenehrCondition(preprocessorCondition);
            model.setPreprocessor(preprocessor);
        }
        return helpersCreator.createHelpers(model, "Observation", model.getMappings(), "growth_chart", webTemplate);
    }
}
