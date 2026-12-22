package com.syntaric.openfhir.mapping.tofhir;

import ca.uhn.fhir.context.FhirContext;
import ca.uhn.fhir.util.BundleUtil;
import ca.uhn.fhir.util.bundle.BundleEntryParts;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.nedap.archie.rm.composition.Composition;
import com.syntaric.openfhir.fc.schema.Spec;
import com.syntaric.openfhir.fc.schema.context.FhirConnectContext;
import com.syntaric.openfhir.mapping.GenericTest;
import com.syntaric.openfhir.producers.FhirContextRegistry;
import com.syntaric.openfhir.util.OpenFhirTestUtility;
import lombok.SneakyThrows;
import org.apache.commons.io.IOUtils;
import org.ehrbase.openehr.sdk.serialisation.flatencoding.std.umarshal.FlatJsonUnmarshaller;
import org.ehrbase.openehr.sdk.webtemplate.parser.OPTParser;
import org.hl7.fhir.instance.model.api.IBaseBundle;
import org.hl7.fhir.instance.model.api.IBaseReference;
import org.hl7.fhir.instance.model.api.IBaseResource;
import org.junit.Assert;
import org.junit.Assume;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.rules.TestName;
import org.junit.runner.RunWith;
import org.junit.runners.Parameterized;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;
import java.util.function.Predicate;

/**
 * A new version of a Composition keeps its uid's object id, so its resources keep their ids. Ids still follow
 * positions, but only among the resources one mapping creates: when one mapping creates more or fewer resources
 * in a new version, the resources of other mappings keep their ids.
 * <ul>
 *     <li>Entries of a Bundle mapper: a blood pressure event fewer moves no id of the entries another mapping
 *     creates from the 24 hour average.</li>
 *     <li>Resources moved out of references: an Observation that loses its subject in a new version keeps the
 *     id of its performer, which another mapping builds; the same for resources built by inline
 *     {@code resolve()} paths.</li>
 * </ul>
 */
@RunWith(Parameterized.class)
public class ResourceIdStabilityTest extends GenericTest {

    private static final String OPT = "/blood_pressure/Blood Pressure.opt";
    private static final String FLAT = "/blood_pressure/blood-pressure_flat.json";
    private static final String EVENTS = "$composition/content[openEHR-EHR-OBSERVATION.blood_pressure.v2]"
            + "/data[at0001]/events[at0006]";
    private static final String DAY_AVERAGE = "$composition/content[openEHR-EHR-OBSERVATION.blood_pressure.v2]"
            + "/data[at0001]/events[at1042]";

    @Parameterized.Parameters(name = "{0}")
    public static List<Object[]> parameters() {
        return List.of(new Object[]{Spec.Version.STU3}, new Object[]{Spec.Version.R4},
                       new Object[]{Spec.Version.R4B}, new Object[]{Spec.Version.R5});
    }

    @Rule
    public TemporaryFolder mappings = new TemporaryFolder();

    @Rule
    public TestName testName = new TestName();

    private final Spec.Version version;
    private FhirContext fhirContext;

    public ResourceIdStabilityTest(final Spec.Version version) {
        this.version = version;
    }

    @SneakyThrows
    @Override
    protected void prepareState() {
        fhirContext = new FhirContextRegistry().getContext(version);
        operationaltemplateSerialized = IOUtils.toString(getClass().getResourceAsStream(OPT),
                                                         StandardCharsets.UTF_8);
        operationaltemplate = getOperationalTemplate();
        webTemplate = new OPTParser(operationaltemplate).parse();

        final File dir = mappings.newFolder("mappings");
        Files.writeString(new File(dir, "observation.model.yml").toPath(), OBSERVATION_MODEL.formatted(version));
        Files.writeString(new File(dir, "bundle.model.yml").toPath(),
                          BUNDLE_MODEL.formatted(version, EVENTS, DAY_AVERAGE));
        Files.writeString(new File(dir, "inline.model.yml").toPath(), INLINE_RESOLVE_MODEL.formatted(version));
        final String method = testName.getMethodName();
        final String contextYaml = method.startsWith("bundleMapper") ? BUNDLE_CONTEXT
                : method.startsWith("inlineResolve") ? OBSERVATION_CONTEXT.replace("OBSERVATION.stability",
                                                                                     "OBSERVATION.inline")
                : OBSERVATION_CONTEXT;
        context = OpenFhirTestUtility.getYaml().readValue(contextYaml.formatted(version), FhirConnectContext.class);
        repo.initRepository(context, operationaltemplate, dir.getAbsolutePath());
    }

    /**
     * A version with one blood pressure event fewer: the Bundle mapper creates one Observation entry fewer, and
     * the Condition entry another of its mappings creates from the 24 hour average keeps its id.
     */
    @Test
    public void bundleMapperEntriesOfOneMappingDoNotMoveWhenAnotherCreatesFewer() {
        final IBaseBundle before = export(composition(flat()));
        final JsonObject fewerEvents = flat();
        fewerEvents.keySet().removeIf(key -> key.contains("/any_event:2/"));
        final IBaseBundle after = export(composition(fewerEvents));

        final List<String> observationsBefore = fullUrls(before, type("Observation"));
        Assert.assertEquals(3, observationsBefore.size());
        // the mapping that creates fewer entries keeps the ids of the ones it still creates
        Assert.assertEquals(observationsBefore.subList(0, 2), fullUrls(after, type("Observation")));
        final List<String> conditionsBefore = fullUrls(before, type("Condition"));
        Assert.assertEquals(1, conditionsBefore.size());
        Assert.assertEquals(conditionsBefore, fullUrls(after, type("Condition")));
    }

    /**
     * A version whose first event has no clinical interpretation: its Observation has no subject Patient any more,
     * and the Practitioner its performer points at, built by another mapping, keeps its id.
     */
    @Test
    public void aResourceMovedOutOfAReferenceKeepsItsIdWhenAnEarlierReferenceGoes() {
        assertLaterReferenceKeepsItsIdWhenEarlierGoes("subject", "performer");
    }

    /**
     * The same, for resources mappings build through {@code resolve()} in their own FHIR path rather than through
     * {@code $reference} mappings, here behind two list-valued references: {@code basedOn} (a CarePlan) goes,
     * {@code performer} (a Practitioner) stays.
     */
    @Test
    public void inlineResolveResourceKeepsItsIdWhenAnEarlierReferenceGoes() {
        assertLaterReferenceKeepsItsIdWhenEarlierGoes("basedOn", "performer");
    }

    /**
     * Exports the flat composition, then a version whose first event has no clinical interpretation, which is
     * all the resource behind the earlier reference is built from; the resource behind the later one, built by
     * another mapping, keeps its id.
     */
    private void assertLaterReferenceKeepsItsIdWhenEarlierGoes(final String earlier, final String later) {
        Assume.assumeFalse("on STU3 an empty resource behind a reference is not dropped (resourceIsEmpty counts "
                                   + "the engine's internal id there), so the earlier reference never goes",
                           version == Spec.Version.STU3);
        final IBaseResource firstBefore = firstObservation(export(composition(flat())));
        final JsonObject withoutInterpretation = flat();
        Assert.assertNotNull(withoutInterpretation.remove(
                "blood_pressure/blood_pressure/any_event:0/clinical_interpretation"));
        final IBaseResource firstAfter = firstObservation(export(composition(withoutInterpretation)));

        Assert.assertNotNull(earlier + " before", reference(firstBefore, earlier));
        Assert.assertNull(earlier + " after", reference(firstAfter, earlier));
        final String laterBefore = reference(firstBefore, later);
        Assert.assertNotNull(later + " before", laterBefore);
        Assert.assertEquals(later, laterBefore, reference(firstAfter, later));
    }

    private IBaseResource firstObservation(final IBaseBundle bundle) {
        return entries(bundle).stream()
                .map(BundleEntryParts::getResource)
                .filter(type("Observation"))
                .findFirst().orElseThrow();
    }

    /** The reference value of the given Observation element, or null when it has none. */
    private String reference(final IBaseResource observation, final String element) {
        return fhirContext.newTerser().getValues(observation, element, IBaseReference.class).stream()
                .map(reference -> reference.getReferenceElement().getValue())
                .filter(value -> value != null && !value.isBlank())
                .findFirst().orElse(null);
    }

    private static Predicate<IBaseResource> type(final String resourceType) {
        return resource -> resourceType.equals(resource.fhirType());
    }

    private List<String> fullUrls(final IBaseBundle bundle, final Predicate<IBaseResource> filter) {
        return entries(bundle).stream()
                .filter(entry -> filter.test(entry.getResource()))
                .map(BundleEntryParts::getFullUrl)
                .toList();
    }

    private JsonObject flat() {
        return JsonParser.parseString(getFlat(FLAT)).getAsJsonObject();
    }

    private Composition composition(final JsonObject flat) {
        return new FlatJsonUnmarshaller().unmarshal(flat.toString(), webTemplate);
    }

    private IBaseBundle export(final Composition composition) {
        return toFhir.compositionsToFhir(context, List.of(composition), webTemplate);
    }

    private List<BundleEntryParts> entries(final IBaseBundle bundle) {
        return BundleUtil.toListOfEntries(fhirContext, bundle);
    }

    /**
     * One Observation per blood pressure event. Its subject is a Patient named from the event's clinical
     * interpretation, its performer a Practitioner named from the event's comment.
     */
    private static final String OBSERVATION_MODEL = """
            grammar: FHIRConnect/v1.0.0
            type: model
            metadata:
              name: "OBSERVATION.stability"
              version: 0.0.1
            spec:
              system: FHIR
              version: %s
              openEhrConfig:
                archetype: "openEHR-EHR-OBSERVATION.blood_pressure.v2"
              fhirConfig:
                structureDefinition: "http://hl7.org/fhir/StructureDefinition/Observation"
            preprocessor:
              hierarchy:
                with:
                  fhir: "$resource"
                  openehr: "$archetype/data[at0001]/events[at0006]"
                split:
                  fhir:
                    create: "resource"
            mappings:
              - name: "subject"
                with:
                  fhir: "$resource.subject"
                  openehr: "$reference"
                reference:
                  resourceType: "Patient"
                  mappings:
                    - name: "patientName"
                      with:
                        fhir: "name.text"
                        openehr: "$archetype/data[at0001]/events[at0006]/data[at0003]/items[at1059]"
              - name: "performer"
                with:
                  fhir: "$resource.performer"
                  openehr: "$reference"
                reference:
                  resourceType: "Practitioner"
                  mappings:
                    - name: "practitionerName"
                      with:
                        fhir: "name.text"
                        openehr: "$archetype/data[at0001]/events[at0006]/data[at0003]/items[at0033]"
            """;

    /**
     * One Observation per blood pressure event, with a CarePlan it is based on, noted from the event's clinical
     * interpretation, and a Practitioner performer named from its comment, both built by inline {@code resolve()}.
     */
    private static final String INLINE_RESOLVE_MODEL = """
            grammar: FHIRConnect/v1.0.0
            type: model
            metadata:
              name: "OBSERVATION.inline"
              version: 0.0.1
            spec:
              system: FHIR
              version: %s
              openEhrConfig:
                archetype: "openEHR-EHR-OBSERVATION.blood_pressure.v2"
              fhirConfig:
                structureDefinition: "http://hl7.org/fhir/StructureDefinition/Observation"
            preprocessor:
              hierarchy:
                with:
                  fhir: "$resource"
                  openehr: "$archetype/data[at0001]/events[at0006]"
                split:
                  fhir:
                    create: "resource"
            mappings:
              - name: "carePlanNote"
                with:
                  fhir: "$resource.basedOn.resolve().as(CarePlan).note.text"
                  openehr: "$archetype/data[at0001]/events[at0006]/data[at0003]/items[at1059]"
              - name: "practitionerName"
                with:
                  fhir: "$resource.performer.resolve().as(Practitioner).name.text"
                  openehr: "$archetype/data[at0001]/events[at0006]/data[at0003]/items[at0033]"
            """;

    /**
     * A Bundle mapper with two mappings: one Observation entry per blood pressure event (through the Observation
     * mapper), then one Condition entry from the 24 hour average.
     */
    private static final String BUNDLE_MODEL = """
            grammar: FHIRConnect/v1.0.0
            type: model
            metadata:
              name: "COMPOSITION.stability"
              version: 0.0.1
            spec:
              system: FHIR
              version: %1$s
              openEhrConfig:
                archetype: "openEHR-EHR-COMPOSITION.blood_pressure.v0"
              fhirConfig:
                structureDefinition: "http://hl7.org/fhir/StructureDefinition/Bundle"
            mappings:
              - name: "observations"
                with:
                  fhir: "$resource.entry"
                  openehr: "%2$s"
                fhirCondition:
                  targetRoot: "$resource.entry"
                  targetAttribute: "resource"
                  operator: "type"
                  criterias:
                    - "Observation"
                followedBy:
                  mappings:
                    - name: "observation"
                      with:
                        fhir: "resource"
                        openehr: "$reference"
                      reference:
                        resourceType: "Observation"
                        mappings:
                          - name: "observationSlot"
                            with:
                              fhir: "$fhirRoot"
                              openehr: "$composition/content[openEHR-EHR-OBSERVATION.blood_pressure.v2]"
                            slotArchetype: "OBSERVATION.stability"
              - name: "conditions"
                with:
                  fhir: "$resource.entry"
                  openehr: "%3$s"
                fhirCondition:
                  targetRoot: "$resource.entry"
                  targetAttribute: "resource"
                  operator: "type"
                  criterias:
                    - "Condition"
                followedBy:
                  mappings:
                    - name: "condition"
                      with:
                        fhir: "resource"
                        openehr: "$reference"
                      reference:
                        resourceType: "Condition"
                        mappings:
                          - name: "conditionNote"
                            with:
                              fhir: "note.text"
                              openehr: "%3$s/data[at0003]/items[at0033]"
            """;

    private static final String BUNDLE_CONTEXT = """
            grammar: FHIRConnect/v1.0.0
            type: context
            metadata:
              name: ids-stability-bundle
              version: 0.0.1
            spec:
              system: FHIR
              version: %s
            context:
              profile:
                url: "Bundle"
              template:
                id: "Blood Pressure"
              archetypes:
                - "COMPOSITION.stability"
                - "OBSERVATION.stability"
              start: "COMPOSITION.stability"
            """;

    private static final String OBSERVATION_CONTEXT = """
            grammar: FHIRConnect/v1.0.0
            type: context
            metadata:
              name: ids-stability
              version: 0.0.1
            spec:
              system: FHIR
              version: %s
            context:
              profile:
                url: "Observation"
              template:
                id: "Blood Pressure"
              archetypes:
                - "OBSERVATION.stability"
              start: "OBSERVATION.stability"
            """;
}
