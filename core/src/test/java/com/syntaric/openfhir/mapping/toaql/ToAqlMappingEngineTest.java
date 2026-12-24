package com.syntaric.openfhir.mapping.toaql;

import com.syntaric.openfhir.aql.FhirQueryParam;
import com.syntaric.openfhir.aql.ToAqlResponse;
import com.syntaric.openfhir.db.entity.FhirConnectContextEntity;
import com.syntaric.openfhir.fc.schema.context.Context;
import com.syntaric.openfhir.fc.schema.context.ContextTemplate;
import com.syntaric.openfhir.fc.schema.context.FhirConnectContext;
import com.syntaric.openfhir.fc.schema.model.Condition;
import com.syntaric.openfhir.mapping.helpers.MappingHelper;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

public class ToAqlMappingEngineTest {

    private ToAqlMappingEngine engine;

    @Before
    public void setUp() {
        engine = new ToAqlMappingEngine(new OpenEhrAqlPopulator());
    }

    @Test
    public void findByFhirPath_nullHelpers_returnsEmpty() {
        final List<MappingHelper> result = engine.findByFhirPath(null, "Observation.code", null);
        Assert.assertTrue(result.isEmpty());
    }

    @Test
    public void findByFhirPath_matchOnTopLevel_returnsHelper() {
        final MappingHelper helper = new MappingHelper();
        helper.setFullFhirPath("Observation.code");
        helper.setFhir("code");

        final List<MappingHelper> result = engine.findByFhirPath(List.of(helper), "Observation.code", null);

        Assert.assertEquals(1, result.size());
        Assert.assertSame(helper, result.get(0));
    }

    @Test
    public void findByFhirPath_noMatch_returnsEmpty() {
        final MappingHelper helper = new MappingHelper();
        helper.setFullFhirPath("Observation.status");
        helper.setFhir("status");

        final List<MappingHelper> result = engine.findByFhirPath(List.of(helper), "Observation.code", null);

        Assert.assertTrue(result.isEmpty());
    }

    @Test
    public void findByFhirPath_matchOnChild_returnsChild() {
        final MappingHelper child = new MappingHelper();
        child.setFullFhirPath("Observation.code.coding");
        child.setFhir("code.coding");

        final MappingHelper parent = new MappingHelper();
        parent.setFullFhirPath("Observation.status");
        parent.setFhir("status");
        parent.getChildren().add(child);

        final List<MappingHelper> result = engine.findByFhirPath(List.of(parent), "Observation.code.coding", null);

        Assert.assertEquals(1, result.size());
        Assert.assertSame(child, result.get(0));
    }

    @Test
    public void findByFhirPath_matchOnBothParentAndChild_returnsBoth() {
        final MappingHelper child = new MappingHelper();
        child.setFullFhirPath("Observation.code.coding");
        child.setFhir("code.coding");

        final MappingHelper parent = new MappingHelper();
        parent.setFullFhirPath("Observation.code");
        parent.setFhir("code");
        parent.getChildren().add(child);

        final List<MappingHelper> result = engine.findByFhirPath(List.of(parent), "Observation.code", null);

        Assert.assertEquals(2, result.size()); // parent matches, child also contains "Observation.code"
    }

    @Test
    public void findByFhirPath_containsMatch_returnsHelper() {
        final MappingHelper helper = new MappingHelper();
        helper.setFullFhirPath("Observation.code.coding.system");
        helper.setFhir("code.coding.system");

        final List<MappingHelper> result = engine.findByFhirPath(List.of(helper), "Observation.code", null);

        Assert.assertEquals(1, result.size());
    }

    @Test
    public void findByFhirPath_pipeSeparatedPaths_matchesFirstSegment() {
        final MappingHelper helper = new MappingHelper();
        helper.setFullFhirPath("Observation.value");
        helper.setFhir("value");

        // "value-quantity" resolves to "(Observation.value as Quantity) | (Observation.value as SampledData)"
        final String pipePath = "(Observation.value as Quantity) | (Observation.value as SampledData)";
        final List<MappingHelper> result = engine.findByFhirPath(List.of(helper), pipePath, null);

        Assert.assertEquals(1, result.size());
        Assert.assertSame(helper, result.get(0));
    }

    @Test
    public void findByFhirPath_pipeSeparatedPaths_matchesSecondSegment() {
        final MappingHelper helper = new MappingHelper();
        helper.setFullFhirPath("Observation.component.value");
        helper.setFhir("component.value");

        final String pipePath = "(Observation.value as Quantity) | (Observation.component.value as SampledData)";
        final List<MappingHelper> result = engine.findByFhirPath(List.of(helper), pipePath, null);

        Assert.assertEquals(1, result.size());
        Assert.assertSame(helper, result.get(0));
    }

    @Test
    public void findByFhirPath_pipeSeparatedPaths_noSegmentMatches_returnsEmpty() {
        final MappingHelper helper = new MappingHelper();
        helper.setFullFhirPath("Observation.code");

        final String pipePath = "(Observation.value as Quantity) | (Observation.value as SampledData)";
        final List<MappingHelper> result = engine.findByFhirPath(List.of(helper), pipePath, null);

        Assert.assertTrue(result.isEmpty());
    }

    // -----------------------------------------------------------------------------------------------------------------
    // mapQueryToMappingHelper
    // -----------------------------------------------------------------------------------------------------------------

    @Test
    public void mapQueryToMappingHelper_unknownParam_returnsEmpty() {
        final List<ToAql.ToAqlModels> result = engine.mapQueryToMappingHelper(new FhirQueryParam("nonexistent-param", null, null), "Observation", List.of());
        Assert.assertTrue(result.isEmpty());
    }

    @Test
    public void mapQueryToMappingHelper_knownParam_noMatchingHelper_returnsEmpty() {
        // "code" maps to path "Observation.code" — helper has a different path so nothing matches
        final MappingHelper helper = new MappingHelper();
        helper.setFullFhirPath("Observation.status");

        final ToAql.ToAqlModels model = ToAql.ToAqlModels.builder()
                .context(new FhirConnectContextEntity())
                .mappingHelpers(List.of(helper))
                .build();

        final List<ToAql.ToAqlModels> result = engine.mapQueryToMappingHelper(new FhirQueryParam("code", null, null), "Observation", List.of(model));

        Assert.assertTrue(result.isEmpty());
    }

    @Test
    public void mapQueryToMappingHelper_knownParam_matchingHelper_returnsModel() {
        // "code" resolves to path "Observation.code" — helper contains that path
        final MappingHelper helper = new MappingHelper();
        helper.setFullFhirPath("Observation.code");
        helper.setFhir("code");

        final FhirConnectContextEntity context = new FhirConnectContextEntity();
        final ToAql.ToAqlModels model = ToAql.ToAqlModels.builder()
                .context(context)
                .mappingHelpers(List.of(helper))
                .build();

        final List<ToAql.ToAqlModels> result = engine.mapQueryToMappingHelper(new FhirQueryParam("code", null, null), "Observation", List.of(model));

        Assert.assertEquals(1, result.size());
        Assert.assertSame(context, result.get(0).getContext());
        Assert.assertEquals(1, result.get(0).getMappingHelpers().size());
        Assert.assertSame(helper, result.get(0).getMappingHelpers().get(0));
    }

    @Test
    public void mapQueryToMappingHelper_knownParam_matchInChild_returnsModelWithChild() {
        // "category" resolves to "Observation.category" — match is in a child helper
        final MappingHelper child = new MappingHelper();
        child.setFullFhirPath("Observation.category");
        child.setFhir("category");

        final MappingHelper parent = new MappingHelper();
        parent.setFullFhirPath("Observation.code");
        parent.setFhir("code");
        parent.getChildren().add(child);

        final ToAql.ToAqlModels model = ToAql.ToAqlModels.builder()
                .context(new FhirConnectContextEntity())
                .mappingHelpers(List.of(parent))
                .build();

        final List<ToAql.ToAqlModels> result = engine.mapQueryToMappingHelper(new FhirQueryParam("category", null, null), "Observation", List.of(model));

        Assert.assertEquals(1, result.size());
        Assert.assertEquals(1, result.get(0).getMappingHelpers().size());
        Assert.assertSame(child, result.get(0).getMappingHelpers().get(0));
    }

    // -----------------------------------------------------------------------------------------------------------------
    // archetypeOnlyAql
    // -----------------------------------------------------------------------------------------------------------------

    @Test
    public void archetypeOnlyAql_singleHelper_notNarrowedToTemplate() {
        final MappingHelper helper = new MappingHelper();
        helper.setArchetype("openEHR-EHR-OBSERVATION.body_weight.v2");
        helper.setFullOpenEhrPath("openEHR-EHR-OBSERVATION.body_weight.v2/data[at0002]/events[at0003]/data[at0001]/items[at0004]");

        final ToAql.ToAqlModels model = ToAql.ToAqlModels.builder()
                .context(getContext())
                .mappingHelpers(List.of(helper))
                .build();

        final ToAqlResponse response = engine.archetypeOnlyAql(List.of(model), false);

        Assert.assertNotNull(response.getAqls());
        Assert.assertEquals(2, response.getAqls().size());
        Assert.assertEquals(
                "SELECT h FROM EHR e CONTAINS OBSERVATION h [openEHR-EHR-OBSERVATION.body_weight.v2] WHERE e/ehr_id/value='{{ehrid}}'",
                response.getAqls().get(0).getAql());
        Assert.assertEquals(
                "SELECT c FROM EHR e CONTAINS COMPOSITION c CONTAINS OBSERVATION h [openEHR-EHR-OBSERVATION.body_weight.v2] WHERE e/ehr_id/value='{{ehrid}}'",
                response.getAqls().get(1).getAql());
    }

    @Test
    public void archetypeOnlyAql_singleHelper_narrowedToTemplate() {
        final MappingHelper helper = new MappingHelper();
        helper.setArchetype("openEHR-EHR-OBSERVATION.body_weight.v2");
        helper.setFullOpenEhrPath("openEHR-EHR-OBSERVATION.body_weight.v2/data[at0002]/events[at0003]/data[at0001]/items[at0004]");

        final ToAql.ToAqlModels model = ToAql.ToAqlModels.builder()
                .context(getContext())
                .mappingHelpers(List.of(helper))
                .build();

        final ToAqlResponse response = engine.archetypeOnlyAql(List.of(model), true);

        Assert.assertNotNull(response.getAqls());
        Assert.assertEquals(2, response.getAqls().size());
        Assert.assertEquals(
                "SELECT h FROM EHR e CONTAINS OBSERVATION h [openEHR-EHR-OBSERVATION.body_weight.v2] WHERE e/ehr_id/value='{{ehrid}}'",
                response.getAqls().get(0).getAql());
        Assert.assertEquals(
                "SELECT c from EHR e CONTAINS COMPOSITION c [openEHR-EHR-COMPOSITION.growth_chart.v0] CONTAINS OBSERVATION [openEHR-EHR-OBSERVATION.body_weight.v2] WHERE e/ehr_id/value='{{ehrid}}'",
                response.getAqls().get(1).getAql());
    }

    @Test
    public void archetypeOnlyAql_multipleHelpersSameArchetype_archetypeDeduplicatedInAql() {
        final MappingHelper helper1 = new MappingHelper();
        helper1.setArchetype("openEHR-EHR-OBSERVATION.body_weight.v2");
        helper1.setFullOpenEhrPath("openEHR-EHR-OBSERVATION.body_weight.v2/data[at0002]/events[at0003]/data[at0001]/items[at0004]");

        final MappingHelper helper2 = new MappingHelper();
        helper2.setArchetype("openEHR-EHR-OBSERVATION.body_weight.v2");
        helper2.setFullOpenEhrPath("openEHR-EHR-OBSERVATION.body_weight.v2/data[at0002]/events[at0003]/data[at0001]/items[at0005]");

        final ToAql.ToAqlModels model = ToAql.ToAqlModels.builder()
                .context(getContext())
                .mappingHelpers(List.of(helper1, helper2))
                .build();

        final ToAqlResponse response = engine.archetypeOnlyAql(List.of(model), false);

        Assert.assertEquals(
                "SELECT h FROM EHR e CONTAINS OBSERVATION h [openEHR-EHR-OBSERVATION.body_weight.v2] WHERE e/ehr_id/value='{{ehrid}}'",
                response.getAqls().get(0).getAql());

        Assert.assertEquals(
                "SELECT c FROM EHR e CONTAINS COMPOSITION c CONTAINS OBSERVATION h [openEHR-EHR-OBSERVATION.body_weight.v2] WHERE e/ehr_id/value='{{ehrid}}'",
                response.getAqls().get(1).getAql());
    }

    @Test
    public void archetypeOnlyAql_multipleHelpersDifferentArchetypes_bothArchetypesInAql() {
        final MappingHelper helper1 = new MappingHelper();
        helper1.setArchetype("openEHR-EHR-OBSERVATION.body_weight.v2");
        helper1.setFullOpenEhrPath("openEHR-EHR-OBSERVATION.body_weight.v2/data[at0002]/events[at0003]/data[at0001]/items[at0004]");

        final MappingHelper helper2 = new MappingHelper();
        helper2.setArchetype("openEHR-EHR-OBSERVATION.height.v2");
        helper2.setFullOpenEhrPath("openEHR-EHR-OBSERVATION.height.v2/data[at0001]/events[at0002]/data[at0003]/items[at0004]");

        final ToAql.ToAqlModels model = ToAql.ToAqlModels.builder()
                .context(getContext())
                .mappingHelpers(List.of(helper1, helper2))
                .build();

        final ToAqlResponse response = engine.archetypeOnlyAql(List.of(model), false);

        Assert.assertEquals(
                "SELECT h FROM EHR e CONTAINS OBSERVATION h [openEHR-EHR-OBSERVATION.body_weight.v2,openEHR-EHR-OBSERVATION.height.v2] WHERE e/ehr_id/value='{{ehrid}}'",
                response.getAqls().get(0).getAql());

        Assert.assertEquals(
                "SELECT c FROM EHR e CONTAINS COMPOSITION c CONTAINS OBSERVATION h [openEHR-EHR-OBSERVATION.body_weight.v2,openEHR-EHR-OBSERVATION.height.v2] WHERE e/ehr_id/value='{{ehrid}}'",
                response.getAqls().get(1).getAql());
    }

    // -----------------------------------------------------------------------------------------------------------------
    // map — multiple params combined into a single AQL
    // -----------------------------------------------------------------------------------------------------------------

    @Test
    public void map_twoMatchingParams_producedSingleAqlWithBothConditions() {
        // Two params both matching helpers on the same model — should produce one AQL with both conditions AND-ed
        final MappingHelper codeHelper = new MappingHelper();
        codeHelper.setFullFhirPath("Observation.code");
        codeHelper.setFhir("code");
        codeHelper.setPossibleRmTypes(List.of("DV_CODED_TEXT"));
        codeHelper.setArchetype("openEHR-EHR-OBSERVATION.body_weight.v2");
        codeHelper.setFullOpenEhrPath("$composition/content[openEHR-EHR-OBSERVATION.body_weight.v2]/data[at0002]/events[at0003]/data[at0001]/items[at0004]");

        final MappingHelper statusHelper = new MappingHelper();
        statusHelper.setFullFhirPath("Observation.status");
        statusHelper.setFhir("status");
        statusHelper.setPossibleRmTypes(List.of("DV_CODED_TEXT"));
        statusHelper.setArchetype("openEHR-EHR-OBSERVATION.body_weight.v2");
        statusHelper.setFullOpenEhrPath("$composition/content[openEHR-EHR-OBSERVATION.body_weight.v2]/data[at0002]/events[at0003]/data[at0001]/items[at0005]");


        final ToAql.ToAqlModels model = ToAql.ToAqlModels.builder()
                .context(getContext())
                .mappingHelpers(List.of(codeHelper, statusHelper))
                .build();

        final List<FhirQueryParam> params = new ArrayList<>();
        params.add(new FhirQueryParam("code", "29463-7", null));
        params.add(new FhirQueryParam("status", "final", null));

        final ToAqlResponse response = engine.map(List.of(model), "Observation", params, false);

        Assert.assertNotNull(response.getAqls());
        Assert.assertEquals(2, response.getAqls().size());

        final ToAqlResponse.AqlResponse entryAqlResponse = response.getAqls().stream()
                .filter(a -> a.getType() == ToAqlResponse.AqlType.ENTRY).findFirst().orElseThrow();
        Assert.assertEquals(
                "SELECT h FROM EHR e CONTAINS OBSERVATION h [openEHR-EHR-OBSERVATION.body_weight.v2] WHERE e/ehr_id/value='{{ehrid}}' AND h/data[at0002]/events[at0003]/data[at0001]/items[at0004]/value/defining_code/code_string = '29463-7' AND h/data[at0002]/events[at0003]/data[at0001]/items[at0005]/value/defining_code/code_string = 'final'",
                entryAqlResponse.getAql());

        final ToAqlResponse.AqlResponse compositionAqlResponse = response.getAqls().stream()
                .filter(a -> a.getType() == ToAqlResponse.AqlType.COMPOSITION).findFirst().orElseThrow();
        Assert.assertEquals(
                "SELECT c from EHR e CONTAINS COMPOSITION c WHERE e/ehr_id/value='{{ehrid}}' and c/content[openEHR-EHR-OBSERVATION.body_weight.v2]/data[at0002]/events[at0003]/data[at0001]/items[at0004]/value/defining_code/code_string = '29463-7' AND c/content[openEHR-EHR-OBSERVATION.body_weight.v2]/data[at0002]/events[at0003]/data[at0001]/items[at0005]/value/defining_code/code_string = 'final'",
                compositionAqlResponse.getAql());

        Assert.assertTrue(response.getUnhandledParams() == null || response.getUnhandledParams().isEmpty());
    }

    @Test
    public void map_paramOnANodeWithoutADataValue_isLeftOutWithAWarning() {
        final MappingHelper codeHelper = new MappingHelper();
        codeHelper.setFullFhirPath("Observation.code");
        codeHelper.setFhir("code");
        codeHelper.setPossibleRmTypes(List.of("DV_CODED_TEXT"));
        codeHelper.setArchetype("openEHR-EHR-OBSERVATION.body_weight.v2");
        codeHelper.setFullOpenEhrPath("$composition/content[openEHR-EHR-OBSERVATION.body_weight.v2]/data[at0002]/events[at0003]/data[at0001]/items[at0004]");

        // an EVENT holds no data value a search value could be compared to
        final MappingHelper statusHelper = new MappingHelper();
        statusHelper.setFullFhirPath("Observation.status");
        statusHelper.setFhir("status");
        statusHelper.setPossibleRmTypes(List.of("EVENT"));
        statusHelper.setArchetype("openEHR-EHR-OBSERVATION.body_weight.v2");
        statusHelper.setFullOpenEhrPath("$composition/content[openEHR-EHR-OBSERVATION.body_weight.v2]/data[at0002]/events[at0003]");

        final ToAql.ToAqlModels model = ToAql.ToAqlModels.builder()
                .context(getContext())
                .mappingHelpers(List.of(codeHelper, statusHelper))
                .build();
        final List<FhirQueryParam> params = new ArrayList<>();
        params.add(new FhirQueryParam("code", "29463-7", null));
        params.add(new FhirQueryParam("status", "final", null));

        final ToAqlResponse response = engine.map(List.of(model), "Observation", params, false);

        final ToAqlResponse.AqlResponse entryAqlResponse = response.getAqls().stream()
                .filter(a -> a.getType() == ToAqlResponse.AqlType.ENTRY).findFirst().orElseThrow();
        Assert.assertEquals(
                "SELECT h FROM EHR e CONTAINS OBSERVATION h [openEHR-EHR-OBSERVATION.body_weight.v2] WHERE e/ehr_id/value='{{ehrid}}' AND h/data[at0002]/events[at0003]/data[at0001]/items[at0004]/value/defining_code/code_string = '29463-7'",
                entryAqlResponse.getAql());
        Assert.assertEquals(1, response.getUnhandledParams().size());
        Assert.assertEquals("status", response.getUnhandledParams().get(0).getParamName());
        Assert.assertEquals(ToAqlResponse.UnhandledParamType.WARNING, response.getUnhandledParams().get(0).getType());
    }

    // -----------------------------------------------------------------------------------------------------------------
    // map — unhandled params
    // -----------------------------------------------------------------------------------------------------------------

    @Test
    public void map_unknownParam_addsUnhandledParam() {
        final ToAqlResponse response = engine.map(List.of(), "Observation", List.of(new FhirQueryParam("nonexistent-param", "val", null)), false);

        Assert.assertNotNull(response.getUnhandledParams());
        Assert.assertEquals(1, response.getUnhandledParams().size());
        Assert.assertEquals("nonexistent-param", response.getUnhandledParams().get(0).getParamName());
        Assert.assertEquals(ToAqlResponse.UnhandledParamType.ERROR, response.getUnhandledParams().get(0).getType());
        Assert.assertNotNull(response.getUnhandledParams().get(0).getMessage());
    }

    @Test
    public void map_knownParamNoMatchingHelper_addsUnhandledParam() {
        // "code" resolves to "Observation.code" but the helper has a different path — no match
        final MappingHelper helper = new MappingHelper();
        helper.setFullFhirPath("Observation.status");
        helper.setArchetype("openEHR-EHR-OBSERVATION.body_weight.v2");

        final ToAql.ToAqlModels model = ToAql.ToAqlModels.builder()
                .context(getContext())
                .mappingHelpers(List.of(helper))
                .build();

        final ToAqlResponse response = engine.map(List.of(model), "Observation", List.of(new FhirQueryParam("code", "123", null)), false);

        Assert.assertNotNull(response.getUnhandledParams());
        Assert.assertEquals(1, response.getUnhandledParams().size());
        Assert.assertEquals("code", response.getUnhandledParams().get(0).getParamName());
        Assert.assertEquals(ToAqlResponse.UnhandledParamType.ERROR, response.getUnhandledParams().get(0).getType());
    }

    @Test
    public void map_knownParamWithMatchingHelper_noUnhandledParams() {
        // "code" resolves to "Observation.code" — helper matches, so no unhandled param
        final MappingHelper helper = new MappingHelper();
        helper.setFullFhirPath("Observation.code");
        helper.setFhir("code");
        helper.setArchetype("openEHR-EHR-OBSERVATION.body_weight.v2");
        helper.setFullOpenEhrPath("openEHR-EHR-OBSERVATION.body_weight.v2/data[at0002]/events[at0003]/data[at0001]/items[at0004]");
        helper.setPossibleRmTypes(List.of("DV_CODED_TEXT"));

        final ToAql.ToAqlModels model = ToAql.ToAqlModels.builder()
                .context(getContext())
                .mappingHelpers(List.of(helper))
                .build();

        final ToAqlResponse response = engine.map(List.of(model), "Observation", List.of(new FhirQueryParam("code", "123", null)), false);

        Assert.assertTrue(response.getUnhandledParams() == null || response.getUnhandledParams().isEmpty());
    }

    @Test
    public void map_multipleParams_onlyUnmatchedAddedToUnhandled() {
        final MappingHelper helper = new MappingHelper();
        helper.setFullFhirPath("Observation.code");
        helper.setFhir("code");
        helper.setArchetype("openEHR-EHR-OBSERVATION.body_weight.v2");
        helper.setFullOpenEhrPath("openEHR-EHR-OBSERVATION.body_weight.v2/data[at0002]/events[at0003]/data[at0001]/items[at0004]");
        helper.setPossibleRmTypes(List.of("DV_CODED_TEXT"));

        final ToAql.ToAqlModels model = ToAql.ToAqlModels.builder()
                .context(getContext())
                .mappingHelpers(List.of(helper))
                .build();

        // "code" matches, "status" does not (different path)
        final ToAqlResponse response = engine.map(List.of(model), "Observation",
                List.of(new FhirQueryParam("code", "123", null), new FhirQueryParam("nonexistent-param", "val", null)), false);

        Assert.assertNotNull(response.getUnhandledParams());
        Assert.assertEquals(1, response.getUnhandledParams().size());
        Assert.assertEquals("nonexistent-param", response.getUnhandledParams().get(0).getParamName());
    }

    @Test
    public void mapQueryToMappingHelper_knownParam_onlyMatchingModelsReturned() {
        // Two models — only one has a helper matching "Observation.status"
        final MappingHelper matching = new MappingHelper();
        matching.setFullFhirPath("Observation.status");
        matching.setFhir("status");

        final MappingHelper nonMatching = new MappingHelper();
        nonMatching.setFullFhirPath("Observation.code");
        nonMatching.setFhir("code");

        final FhirConnectContextEntity matchingContext = new FhirConnectContextEntity();
        final ToAql.ToAqlModels matchingModel = ToAql.ToAqlModels.builder()
                .context(matchingContext)
                .mappingHelpers(List.of(matching))
                .build();
        final ToAql.ToAqlModels nonMatchingModel = ToAql.ToAqlModels.builder()
                .context(new FhirConnectContextEntity())
                .mappingHelpers(List.of(nonMatching))
                .build();

        final List<ToAql.ToAqlModels> result = engine.mapQueryToMappingHelper(new FhirQueryParam("status", null, null), "Observation",
                List.of(matchingModel, nonMatchingModel));

        Assert.assertEquals(1, result.size());
        Assert.assertSame(matchingContext, result.get(0).getContext());
    }

    private FhirConnectContextEntity getContext() {
        final FhirConnectContextEntity context = new FhirConnectContextEntity();
        FhirConnectContext fhirConnectContext = new FhirConnectContext();
        Context context1 = new Context();
        ContextTemplate template = new ContextTemplate();
        template.setId("Growth chart");
        context1.setTemplate(template);
        context1.setStart("openEHR-EHR-COMPOSITION.growth_chart.v0");
        fhirConnectContext.setContext(context1);
        context.setFhirConnectContext(fhirConnectContext);
        return context;
    }

    // a FHIR path element whose name merely starts with (or contains) another's is another element

    private static MappingHelper helper(final String resource, final String fhir) {
        final MappingHelper helper = new MappingHelper();
        helper.setFullFhirPath(resource + "." + fhir);
        helper.setFhir(fhir);
        return helper;
    }

    @Test
    public void findByFhirPath_mappedElementWithLongerName_isNotMatched() {
        final MappingHelper status = helper("MedicationRequest", "status");
        final MappingHelper statusReason = helper("MedicationRequest", "statusReason");

        Assert.assertEquals(List.of(status), engine.findByFhirPath(List.of(status, statusReason),
                "MedicationRequest.status", null));
    }

    @Test
    public void findByFhirPath_mappedElementWithShorterName_isNotMatched() {
        final MappingHelper conclusion = helper("DiagnosticReport", "conclusion");
        final MappingHelper conclusionCode = helper("DiagnosticReport", "conclusionCode");

        Assert.assertEquals(List.of(conclusionCode), engine.findByFhirPath(List.of(conclusion, conclusionCode),
                "DiagnosticReport.conclusionCode", null));
    }

    /** {@code valueCodeableConcept} is {@code value as CodeableConcept}, spelled as in the JSON. */
    @Test
    public void findByFhirPath_choiceElementInJsonSpelling_isMatched() {
        final MappingHelper helper = helper("Observation", "valueCodeableConcept.coding");

        Assert.assertEquals(List.of(helper), engine.findByFhirPath(List.of(helper),
                "(Observation.value as CodeableConcept)", null));
    }

    @Test
    public void fhirConditionPasses_conditionOnElementWithLongerName_isNotEvaluatedAgainstTheParam() {
        final Condition condition = new Condition();
        condition.setTargetRoot("MedicationRequest.statusReason");
        condition.setTargetAttributes(List.of("text"));
        condition.setOperator("one of");
        condition.setCriterias(List.of("allergy"));
        final MappingHelper helper = helper("MedicationRequest", "status");
        helper.setFhirConditions(List.of(condition));

        Assert.assertTrue(engine.fhirConditionPasses(new FhirQueryParam("status", "active", null), helper, "status"));
    }

    /** A condition on {@code valueCodeableConcept} is one on {@code value}: the param has to meet it. */
    @Test
    public void fhirConditionPasses_conditionOnChoiceElementInJsonSpelling_isEvaluatedAgainstTheParam() {
        final Condition condition = new Condition();
        condition.setTargetRoot("Observation");
        condition.setTargetAttributes(List.of("valueCodeableConcept.coding.code"));
        condition.setOperator("one of");
        condition.setCriterias(List.of("positive"));
        final MappingHelper helper = helper("Observation", "value");
        helper.setGeneratingResourceType("Observation");
        helper.setFhirConditions(List.of(condition));

        Assert.assertTrue(engine.fhirConditionPasses(new FhirQueryParam("value-concept", "positive", null), helper,
                "value"));
        Assert.assertFalse(engine.fhirConditionPasses(new FhirQueryParam("value-concept", "negative", null), helper,
                "value"));
    }

    /** {@code performerType} and {@code subscriberId} are elements of their own, no spelling of a choice element. */
    @Test
    public void findByFhirPath_elementNameEndingInATypeName_isNotMatched() {
        Assert.assertEquals(List.of(), engine.findByFhirPath(List.of(helper("ServiceRequest", "performerType")),
                "ServiceRequest.performer", null));
        Assert.assertEquals(List.of(), engine.findByFhirPath(List.of(helper("Coverage", "subscriberId")),
                "Coverage.subscriber", null));
    }

    @Test
    public void findByFhirPath_nestedChoiceElementInJsonSpelling_isMatched() {
        final MappingHelper helper = helper("Observation", "component.valueQuantity");

        Assert.assertEquals(List.of(helper), engine.findByFhirPath(List.of(helper),
                "(Observation.component.value as Quantity)", null));
    }
}
