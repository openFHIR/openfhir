package com.syntaric.openfhir.util;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.syntaric.openfhir.fc.schema.context.FhirConnectContext;
import com.syntaric.openfhir.fc.schema.model.FhirConnectModel;
import com.syntaric.openfhir.fc.schema.terminology.Terminology;
import java.io.IOException;
import java.util.List;
import org.junit.Assert;
import org.junit.jupiter.api.Test;

class FhirConnectValidatorTest {

    @Test
    void validateAgainstModelSchema() throws IOException {
        final ObjectMapper yaml = OpenFhirTestUtility.getYaml();
        final FhirConnectModel fhirConnectModel = yaml.readValue(
                getClass().getResourceAsStream("/kds/core/projects/org.highmed/KDS/diagnose/KDS_problem_diagnose.yml"),
                FhirConnectModel.class);
        final List<String> strings = new FhirConnectValidator().validateAgainstModelSchema(fhirConnectModel);
        Assert.assertTrue(strings.isEmpty());
    }

    @Test
    void validateAgainstModelCondition() throws IOException {
        final ObjectMapper yaml = OpenFhirTestUtility.getYaml();
        final FhirConnectModel fhirConnectModel = yaml.readValue(
                getClass().getResourceAsStream("/growth_chart/body-height.model.yml"),
                FhirConnectModel.class);
        final List<String> strings = new FhirConnectValidator().validateAgainstModelSchema(fhirConnectModel);
        Assert.assertTrue(strings.isEmpty());
    }

    @Test
    void slotContext_isAccepted() throws IOException {
        final FhirConnectValidator validator = new FhirConnectValidator();
        final FhirConnectModel model = modelWith("    slotContext: \"a.context\"\n");

        Assert.assertTrue(validator.validateAgainstModelSchema(model).isEmpty());
        Assert.assertTrue(validator.validateFhirConnectModel(model).isEmpty());
    }

    @Test
    void slotContextAndSlotArchetype_areMutuallyExclusive() throws IOException {
        final FhirConnectValidator validator = new FhirConnectValidator();
        final FhirConnectModel model = modelWith(
                "    slotContext: \"a.context\"\n    slotArchetype: \"SECTION.adhoc.v1\"\n");

        Assert.assertFalse(validator.validateAgainstModelSchema(model).isEmpty());
        Assert.assertEquals(1, validator.validateFhirConnectModel(model).size());
    }

    @Test
    void slotContextWithOpenEhrReference_isRejected() throws IOException {
        final FhirConnectModel model = modelWith("    slotContext: \"a.context\"\n");
        model.getMappings().get(0).getWith().setOpenehr("$reference/items[openEHR-EHR-SECTION.adhoc.v1]");

        final List<String> errors = new FhirConnectValidator().validateFhirConnectModel(model);
        Assert.assertEquals(1, errors.size());
        Assert.assertTrue(errors.get(0).contains("separate composition"));
    }

    @Test
    void slotContextNotListedUnderContexts_isUndeclared() throws IOException {
        final FhirConnectValidator validator = new FhirConnectValidator();
        final FhirConnectModel model = modelWith("    slotContext: \"a.context\"\n");

        final List<String> errors = validator.validateSubContexts(context("root.context", null), List.of(),
                                                                  List.of(model));
        Assert.assertEquals(1, errors.size());
        Assert.assertTrue(errors.get(0).startsWith("Undeclared sub-context"));

        Assert.assertTrue(validator.validateSubContexts(context("root.context", "a.context"), List.of(),
                                                        List.of(model)).isEmpty());
    }

    @Test
    void cyclicContexts_areRejected() throws IOException {
        final List<String> errors = new FhirConnectValidator().validateSubContexts(
                context("a.context", "b.context"), List.of(context("b.context", "a.context")), List.of());

        Assert.assertEquals(1, errors.size());
        Assert.assertEquals("Cyclic context reference: a.context -> b.context -> a.context", errors.get(0));
    }

    /** A mapping's terminology names the server to translate through; the grammar class has had the key all along. */
    @Test
    void terminologyServer_isAccepted() throws IOException {
        final FhirConnectModel model = modelWith("    terminology:\n"
                + "      type: \"remote\"\n"
                + "      server: \"my-terminology-server\"\n"
                + "      conceptmap: \"http://example.org/fhir/ConceptMap/example\"\n");
        Assert.assertEquals("my-terminology-server", model.getMappings().get(0).getTerminology().getServer());

        Assert.assertEquals(List.of(), new FhirConnectValidator().validateAgainstModelSchema(model));
    }

    /** The terminology block stays closed: a key the engine does not know is still refused. */
    @Test
    void terminologyWithAnUnknownKey_isRejected() throws IOException {
        final FhirConnectModel model = modelWith("    terminology:\n"
                + "      type: \"remote\"\n"
                + "      server: \"my-terminology-server\"\n");
        final com.fasterxml.jackson.databind.node.ObjectNode asJson =
                new ObjectMapper().valueToTree(model);
        ((com.fasterxml.jackson.databind.node.ObjectNode) asJson.get("mappings").get(0).get("terminology"))
                .put("servr", "typo");

        final List<String> errors = new FhirConnectValidator().validateAgainstSchema(asJson,
                                                                                      "/model-mapping.schema.json");
        // the one error is about the unknown key, and only about it
        Assert.assertEquals(errors.toString(), 1, errors.size());
        Assert.assertTrue(errors.get(0), errors.get(0).contains("[\"servr\"]"));
    }

    /** A mapping can say what happens when its terminology server can't be asked. */
    @Test
    void terminologyFailurePolicy_isAccepted() throws IOException {
        for (final String policy : List.of("fail", "passthrough")) {
            final FhirConnectModel model = modelWith("    terminology:\n"
                    + "      type: \"remote\"\n"
                    + "      server: \"my-terminology-server\"\n"
                    + "      conceptmap: \"http://example.org/fhir/ConceptMap/example\"\n"
                    + "      failurePolicy: \"" + policy + "\"\n");
            Assert.assertEquals(policy, model.getMappings().get(0).getTerminology().getFailurePolicy());

            Assert.assertEquals(policy, List.of(), new FhirConnectValidator().validateAgainstModelSchema(model));
        }
    }

    /** Only the two policies there are: a typo must not quietly mean "whatever the server says". */
    @Test
    void terminologyFailurePolicyThatDoesNotExist_isRejected() throws IOException {
        final FhirConnectModel model = modelWith("    terminology:\n"
                + "      type: \"remote\"\n"
                + "      server: \"my-terminology-server\"\n"
                + "      failurePolicy: \"ignore\"\n");

        final List<String> errors = new FhirConnectValidator().validateAgainstModelSchema(model);

        Assert.assertEquals(errors.toString(), 1, errors.size());
        Assert.assertTrue(errors.get(0), errors.get(0).contains("ignore"));
        Assert.assertTrue(errors.get(0), errors.get(0).contains("passthrough"));
    }

    /** The key is about a server that can't be asked, so it goes with the type that asks one. */
    @Test
    void terminologyFailurePolicyWithoutAServerToAsk_isRejected() throws IOException {
        for (final String type : List.of("local", "inline")) {
            final FhirConnectModel model = modelWith("    terminology:\n"
                    + "      type: \"" + type + "\"\n"
                    + "      failurePolicy: \"passthrough\"\n");

            final List<String> errors = new FhirConnectValidator().validateAgainstModelSchema(model);

            Assert.assertEquals(type + ": " + errors, 1, errors.size());
            Assert.assertTrue(errors.get(0), errors.get(0).contains("remote"));
        }
        // and without a type at all
        final List<String> errors = new FhirConnectValidator().validateAgainstModelSchema(
                modelWith("    terminology:\n      failurePolicy: \"passthrough\"\n"));
        Assert.assertEquals(errors.toString(), 1, errors.size());
        Assert.assertTrue(errors.get(0), errors.get(0).contains("type"));
    }

    /** The engine works on copies of a mapping, so a key the copy drops never reaches the translation. */
    @Test
    void terminologyFailurePolicy_survivesTheCopyTheEngineWorksOn() throws IOException {
        final FhirConnectModel model = modelWith("    terminology:\n"
                + "      type: \"remote\"\n"
                + "      server: \"my-terminology-server\"\n"
                + "      conceptmap: \"http://example.org/fhir/ConceptMap/example\"\n"
                + "      failurePolicy: \"passthrough\"\n");

        final Terminology copy = model.getMappings().get(0).copy().getTerminology();

        Assert.assertEquals("passthrough", copy.getFailurePolicy());
        Assert.assertEquals("my-terminology-server", copy.getServer());
        Assert.assertEquals("http://example.org/fhir/ConceptMap/example", copy.getConceptmap());
        Assert.assertEquals("remote", copy.getType());
    }

    private FhirConnectModel modelWith(final String slot) throws IOException {
        return OpenFhirTestUtility.getYaml().readValue(
                "grammar: FHIRConnect/v1.0.0\n"
                        + "type: model\n"
                        + "metadata:\n"
                        + "  name: COMPOSITION.health_summary.v1\n"
                        + "  version: 0.0.1-alpha\n"
                        + "spec:\n"
                        + "  system: FHIR\n"
                        + "  version: R4\n"
                        + "  openEhrConfig:\n"
                        + "    archetype: openEHR-EHR-COMPOSITION.health_summary.v1\n"
                        + "  fhirConfig:\n"
                        + "    structureDefinition: http://hl7.org/fhir/StructureDefinition/Composition\n"
                        + "mappings:\n"
                        + "  - name: \"section\"\n"
                        + "    with:\n"
                        + "      fhir: \"$resource.section\"\n"
                        + "      openehr: \"$composition/content[openEHR-EHR-SECTION.adhoc.v1]\"\n"
                        + slot,
                FhirConnectModel.class);
    }

    private FhirConnectContext context(final String name, final String subContext) throws IOException {
        return OpenFhirTestUtility.getYaml().readValue(
                "grammar: FHIRConnect/v1.0.0\n"
                        + "type: context\n"
                        + "metadata:\n"
                        + "  name: " + name + "\n"
                        + "  version: 0.0.1-alpha\n"
                        + "spec:\n"
                        + "  system: FHIR\n"
                        + "  version: R4\n"
                        + "context:\n"
                        + "  profile:\n"
                        + "    url: \"http://example.org/StructureDefinition/summary\"\n"
                        + "  template:\n"
                        + "    id: \"Summary\"\n"
                        + "  archetypes:\n"
                        + "    - \"COMPOSITION.health_summary.v1\"\n"
                        + (subContext == null ? "" : "  contexts:\n    - \"" + subContext + "\"\n")
                        + "  start: \"COMPOSITION.health_summary.v1\"\n",
                FhirConnectContext.class);
    }
}
