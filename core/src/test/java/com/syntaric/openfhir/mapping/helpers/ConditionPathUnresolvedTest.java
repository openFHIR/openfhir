package com.syntaric.openfhir.mapping.helpers;

import com.syntaric.openfhir.fc.schema.model.Condition;
import com.syntaric.openfhir.fc.schema.model.FhirConnectModel;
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
 * An openEHR condition whose path is not in the template is never evaluated against another key: it is reported,
 * and the mapping it guards (for a preprocessor condition: every mapping of the model mapper) is skipped, as a
 * mapping whose own openEHR path is not in the template.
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
    public void conditionAttributeSkippingALevel_skipsTheMapping() {
        // items[at0004] is below the event's data[at0001], not a child of the event
        final MappingHelper helper = helpers(condition("$archetype/data[at0002]/events[at0003]", "items[at0004]"),
                                             null).get(0);

        Assert.assertTrue(helper.isOpenEhrPathUnresolved());
        Assert.assertEquals(List.of("Mapping 'weight' of model mapper 'OBSERVATION.body_weight.v2': openEHR condition "
                                            + "path '" + EVENT + "/items[at0004]' does not exist in the template "
                                            + "('items[at0004]' not found); the mapping is skipped."),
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
    public void conditionJoin_trailingAndLeadingSlash_isASingleSlash() {
        // targetRoot + "/" + targetAttribute: a '/' on either side does not make it '//'
        final Condition amended = helpersCreator.amendCondition(
                condition(EVENT + "/", "/data[at0001]/items[at0004]"), null, ARCHETYPE, null, null, false, null,
                webTemplate);

        Assert.assertEquals(List.of("weight"), amended.getTargetAttributesFlatPath());
    }

    @Test
    public void preprocessorConditionNotInTemplate_skipsEveryMappingOfTheModel() {
        final List<MappingHelper> helpers = helpers(null,
                                                    condition("$archetype/data[at0002]/events[at0003]",
                                                              "items[at0004]"));

        Assert.assertEquals(2, helpers.size());
        Assert.assertTrue(helpers.stream().allMatch(MappingHelper::isOpenEhrPathUnresolved));
        // reported once, on the first helper
        Assert.assertEquals(List.of("Preprocessor openEHR condition of model mapper 'OBSERVATION.body_weight.v2': "
                                            + "path '" + EVENT + "/items[at0004]' does not exist in the template "
                                            + "('items[at0004]' not found); the mappings of the model mapper are "
                                            + "skipped."),
                            helpers.get(0).getConstructionIssues());
        Assert.assertNull(helpers.get(1).getConstructionIssues());
    }

    private static Condition condition(final String targetRoot, final String targetAttribute) {
        return new Condition()
                .withTargetRoot(targetRoot)
                .withTargetAttributes(List.of(targetAttribute))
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
