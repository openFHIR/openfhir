package com.syntaric.openfhir.mapping;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.syntaric.openfhir.fc.schema.Spec;
import com.syntaric.openfhir.fc.schema.model.Condition;
import com.syntaric.openfhir.mapping.custommappings.CustomMappingRegistry;
import com.syntaric.openfhir.mapping.helpers.MappingHelper;
import com.syntaric.openfhir.mapping.toopenehr.ToOpenEhrMappingEngine;
import com.syntaric.openfhir.mapping.toopenehr.ToOpenEhrNullFlavour;
import com.syntaric.openfhir.producers.FhirContextRegistry;
import com.syntaric.openfhir.util.FhirConditionEvaluator;
import com.syntaric.openfhir.util.OpenFhirMapperUtils;
import com.syntaric.openfhir.util.OpenFhirStringUtils;
import java.util.ArrayList;
import java.util.List;
import org.hl7.fhir.instance.model.api.IBaseReference;
import org.hl7.fhir.instance.model.api.IBaseResource;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * A FHIR {@code type} condition lets a mapping through only for a value of that type, on every FHIR version (#188),
 * also when the value is behind a reference. Both mapping directions ask the same gate.
 */
class FhirTypeConditionFhirVersionsTest {

    private static final FhirContextRegistry REGISTRY = new FhirContextRegistry();
    private static final String VALUE = "Observation.value";
    private static final String BIRTH_DATE = "Observation.subject.resolve().birthDate";

    @ParameterizedTest
    @EnumSource(Spec.Version.class)
    void theTypeOfTheMappedElementDecides(final Spec.Version version) {
        assertGate(version, VALUE, "string", true);
        assertGate(version, VALUE, "Quantity", false);
    }

    @ParameterizedTest
    @EnumSource(Spec.Version.class)
    void theTypeOfAnElementBehindAReferenceDecides(final Spec.Version version) {
        assertGate(version, BIRTH_DATE, "date", true);
        assertGate(version, BIRTH_DATE, "string", false);
    }

    private static void assertGate(final Spec.Version version, final String targetRoot, final String type,
                                   final boolean expected) {
        final IBaseResource observation = REGISTRY.getContext(version).newJsonParser().parseResource("""
                {"resourceType": "Observation", "status": "final", "code": {"text": "Comment"},
                 "subject": {"reference": "Patient/p1"}, "valueString": "hello"}""");
        REGISTRY.getContext(version).newTerser()
                .getAllPopulatedChildElementsOfType(observation, IBaseReference.class).get(0)
                .setResource(REGISTRY.getContext(version).newJsonParser().parseResource(
                        "{\"resourceType\": \"Patient\", \"birthDate\": \"1980-01-02\"}"));
        final Condition condition = new Condition();
        condition.setTargetRoot(targetRoot);
        condition.setOperator("type");
        condition.setCriterias(List.of(type));
        final MappingHelper helper = new MappingHelper();
        helper.setMappingName("value");
        helper.setFhir(VALUE);
        helper.setFullFhirPath(VALUE);
        helper.setChildren(new ArrayList<>());
        helper.setFhirConditions(List.of(condition));
        helper.setGeneratingFhirResource(observation);
        helper.setGeneratingFhirRoot(observation);

        for (final String direction : List.of("fhir->openehr", "openehr->fhir")) {
            assertEquals(expected, engine().shouldProcessMapping(helper, direction, version),
                         version + " " + direction + " " + targetRoot + " is " + type);
        }
    }

    private static BidirectionalMappingEngine engine() {
        final OpenFhirStringUtils stringUtils = new OpenFhirStringUtils();
        return new ToOpenEhrMappingEngine(REGISTRY, stringUtils, null, new OpenFhirMapperUtils(),
                new ToOpenEhrNullFlavour(stringUtils, null), new CustomMappingRegistry(),
                (section, context, elapsedMs) -> { }, new FhirConditionEvaluator(stringUtils));
    }
}
