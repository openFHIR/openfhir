package com.syntaric.openfhir.mapping.toopenehr;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.google.gson.JsonObject;
import com.syntaric.openfhir.fc.schema.Spec;
import com.syntaric.openfhir.mapping.custommappings.CustomMappingRegistry;
import com.syntaric.openfhir.mapping.helpers.CodedTextPreferredTerms;
import com.syntaric.openfhir.mapping.helpers.MappingHelper;
import com.syntaric.openfhir.operations.MappingIssueCollector;
import com.syntaric.openfhir.producers.FhirContextRegistry;
import com.syntaric.openfhir.terminology.NoOpTerminologyTranslator;
import com.syntaric.openfhir.util.FhirConditionEvaluator;
import com.syntaric.openfhir.util.NoOpPrePostOpenEhrPopulator;
import com.syntaric.openfhir.util.OpenEhrPopulator;
import com.syntaric.openfhir.util.OpenFhirMapperUtils;
import com.syntaric.openfhir.util.OpenFhirStringUtils;
import java.util.HashMap;
import java.util.List;
import org.hl7.fhir.instance.model.api.IBase;
import org.hl7.fhir.instance.model.api.IBaseResource;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * A primitive that carries no value, only a data-absent-reason extension, is missing data on every FHIR version
 * (#188): its reason becomes the element's null flavour.
 */
class MissingPrimitiveValueFhirVersionsTest {

    private static final String OBSERVATION = """
            {"resourceType": "Observation", "status": "final", "code": {"text": "Comment"},
             "_valueString": {"extension": [{
               "url": "http://hl7.org/fhir/StructureDefinition/data-absent-reason", "valueCode": "unknown"}]}}""";

    private final FhirContextRegistry registry = new FhirContextRegistry();

    @ParameterizedTest
    @EnumSource(Spec.Version.class)
    @SuppressWarnings("unchecked")
    void aValuelessPrimitiveBecomesANullFlavour(final Spec.Version version) throws Exception {
        final IBaseResource observation = registry.getContext(version).newJsonParser().parseResource(OBSERVATION);
        final MappingHelper helper = new MappingHelper();
        helper.setFhir("Observation.value");
        helper.setFullOpenEhrFlatPath("template/observation/comment");
        helper.setPossibleRmTypes(List.of("DV_TEXT"));
        final JsonObject flat = new JsonObject();

        final MappingOutcome outcome = engine().doMapping(helper, flat, observation, new HashMap<>(),
                (Class<? extends IBase>) Class.forName(version.modelPackage() + "Base"), version,
                new MappingIssueCollector(), new CodedTextPreferredTerms(), null);

        assertEquals(MappingOutcome.MAPPED, outcome);
        assertEquals("253", flat.get("template/observation/comment/_null_flavour|code").getAsString(), flat.toString());
    }

    private ToOpenEhrMappingEngine engine() {
        final OpenFhirStringUtils stringUtils = new OpenFhirStringUtils();
        final OpenFhirMapperUtils mapperUtils = new OpenFhirMapperUtils();
        final OpenEhrPopulator populator = new OpenEhrPopulator(mapperUtils, new NoOpTerminologyTranslator(),
                new NoOpPrePostOpenEhrPopulator(), stringUtils);
        return new ToOpenEhrMappingEngine(registry, stringUtils, populator, mapperUtils,
                new ToOpenEhrNullFlavour(stringUtils, populator), new CustomMappingRegistry(),
                (section, context, elapsedMs) -> { }, new FhirConditionEvaluator(stringUtils));
    }
}
