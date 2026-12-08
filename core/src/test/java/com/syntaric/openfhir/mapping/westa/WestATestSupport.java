package com.syntaric.openfhir.mapping.westa;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.nedap.archie.rm.composition.Composition;
import com.syntaric.openfhir.fc.schema.Spec;
import com.syntaric.openfhir.mapping.GenericTest;
import com.syntaric.openfhir.mapping.OptCompositionValidator;
import com.syntaric.openfhir.mapping.toopenehr.ToOpenEhrPrePostProcessor;
import com.syntaric.openfhir.producers.FhirContextRegistry;
import lombok.SneakyThrows;
import org.apache.commons.io.IOUtils;
import org.ehrbase.openehr.sdk.serialisation.flatencoding.std.umarshal.FlatJsonUnmarshaller;
import org.ehrbase.openehr.sdk.webtemplate.parser.OPTParser;
import org.hl7.fhir.r4.model.Bundle;
import org.hl7.fhir.r4.model.CodeableConcept;
import org.hl7.fhir.r4.model.Observation;
import org.hl7.fhir.r4.model.Resource;
import org.junit.Assert;

import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * Shared plumbing for the WEST-A test classes: template setup, the openEHR → FHIR → openEHR helpers and
 * the Observation lookups the assertions are written against.
 * <p>
 * The suite needs no ConceptMap: the WEST template codes nothing through terminology services (the WEST
 * severity level is a DV_TEXT translated by paired manual blocks — see README decision T1), so
 * {@link GenericTest}'s defaults are all it runs with.
 */
abstract class WestATestSupport extends GenericTest {

    static final String RESOURCES = WestATemplates.RESOURCES;

    @Override
    protected void prepareState() {
        // per-template setup happens in prepareWest()
    }

    @SneakyThrows
    void prepareWest() {
        context = getContext(RESOURCES + WestATemplates.WEST_CONTEXT);
        operationaltemplateSerialized = IOUtils.toString(
                getClass().getResourceAsStream(RESOURCES + WestATemplates.WEST_OPT), StandardCharsets.UTF_8);
        operationaltemplate = getOperationalTemplate();
        repo.initRepository(context, operationaltemplate, getClass().getResource(RESOURCES).getFile());
        webTemplate = new OPTParser(operationaltemplate).parse();
    }

    @SneakyThrows
    String readResource(final String path) {
        return IOUtils.toString(getClass().getResourceAsStream(path), StandardCharsets.UTF_8);
    }

    Composition unmarshalFlat(final String flatJson) {
        return new FlatJsonUnmarshaller().unmarshal(flatJson, webTemplate);
    }

    /**
     * openEHR → FHIR, returning the Bundle as a consumer receives it: serialised to JSON and parsed again,
     * so contained references are wired the way the return leg resolves them: HAPI wires {@code #id}
     * references only on parse.
     */
    Bundle toFhirBundle(final Composition composition) {
        final Bundle produced = (Bundle) toFhir.compositionsToFhir(context, List.of(composition), webTemplate);
        // A model mapping whose metadata.name is missing from context.archetypes is skipped silently by the
        // loader, which shows up as an empty Bundle rather than an error — so guard on it.
        Assert.assertFalse("Bundle has no entries — a model mapping was probably not loaded at all",
                           produced.getEntry().isEmpty());
        final ca.uhn.fhir.context.FhirContext ctx = new FhirContextRegistry().getContext(Spec.Version.R4);
        final Bundle bundle = ctx.newJsonParser().parseResource(
                Bundle.class, ctx.newJsonParser().encodeResourceToString(produced));
        if (System.getProperty("dumpBundle") != null) {
            System.out.println(prettyPrint(bundle));
        }
        return bundle;
    }

    JsonObject backToOpenEhr(final Bundle bundle) {
        final JsonObject flat = toOpenEhr.fhirToFlatJsonObject(context, bundle, webTemplate);
        Assert.assertFalse("Nothing came back from the FHIR → openEHR direction", flat.entrySet().isEmpty());
        if (System.getProperty("dumpBundle") != null) {
            System.out.println(new GsonBuilder().setPrettyPrinting().create().toJson(flat));
        }
        return flat;
    }

    void assertValidComposition(final JsonObject flat) {
        final Composition canonical = unmarshalFlat(new Gson().toJson(flat));
        new ToOpenEhrPrePostProcessor(new FhirContextRegistry()).postProcess(canonical);
        OptCompositionValidator.assertValid(operationaltemplate, canonical);
    }

    static String prettyPrint(final Resource resource) {
        return new FhirContextRegistry().getContext(Spec.Version.R4)
                .newJsonParser().setPrettyPrint(true).encodeResourceToString(resource);
    }

    static List<Observation> observations(final Bundle bundle) {
        return bundle.getEntry().stream()
                .map(Bundle.BundleEntryComponent::getResource)
                .filter(Observation.class::isInstance)
                .map(Observation.class::cast)
                .toList();
    }

    /** The Observations carrying a given {@code code.coding.code}, in Bundle order. */
    static List<Observation> observationsWithCode(final Bundle bundle, final String code) {
        return observations(bundle).stream()
                .filter(o -> o.getCode().getCoding().stream().anyMatch(c -> code.equals(c.getCode())))
                .toList();
    }

    static Observation singleObservationWithCode(final Bundle bundle, final String code) {
        final List<Observation> found = observationsWithCode(bundle, code);
        Assert.assertEquals("expected exactly one Observation with code " + code, 1, found.size());
        return found.get(0);
    }

    /** The component of {@code observation} whose code matches, or {@code null} when it is absent. */
    static Observation.ObservationComponentComponent component(final Observation observation, final String code) {
        return observation.getComponent().stream()
                .filter(c -> c.getCode().getCoding().stream().anyMatch(cc -> code.equals(cc.getCode())))
                .findFirst()
                .orElse(null);
    }

    static Observation.ObservationComponentComponent requireComponent(final Observation observation,
                                                                      final String code) {
        final Observation.ObservationComponentComponent found = component(observation, code);
        Assert.assertNotNull("component " + code + " is missing", found);
        return found;
    }

    /** The first coding of a CodeableConcept, asserting there is one. */
    static org.hl7.fhir.r4.model.Coding firstCoding(final CodeableConcept concept) {
        Assert.assertTrue("expected a coding", concept != null && !concept.getCoding().isEmpty());
        return concept.getCoding().get(0);
    }
}
