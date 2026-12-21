package com.syntaric.openfhir.mapping.tofhir;

import ca.uhn.fhir.context.FhirContext;
import ca.uhn.fhir.util.BundleUtil;
import ca.uhn.fhir.util.bundle.BundleEntryParts;
import com.nedap.archie.rm.composition.Composition;
import com.nedap.archie.rm.support.identification.ObjectVersionId;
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
import org.junit.Assert;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.rules.TestName;
import org.junit.runner.RunWith;
import org.junit.runners.Parameterized;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * Deterministic ids when a mapping sets {@code id} itself: here an Observation (from the blood pressure
 * OBSERVATION) and a DiagnosticReport (from the COMPOSITION), side by side as the context has no start, both
 * given the id {@code 123}. Each references a Patient built behind {@code subject.resolve()}, given the id
 * {@code pat-1}, which is moved into its own entry. {@link #anIdSetByAMappingOnABundleEntryIsKept()} runs the
 * Observation mapper as the entries of a Bundle mapper instead.
 */
@RunWith(Parameterized.class)
public class MappingSetResourceIdsTest extends GenericTest {

    private static final String OPT = "/blood_pressure/Blood Pressure.opt";
    private static final String FLAT = "/blood_pressure/blood-pressure_flat.json";

    @Parameterized.Parameters(name = "{0}")
    public static List<Object[]> parameters() {
        return List.of(new Object[]{Spec.Version.STU3}, new Object[]{Spec.Version.R4},
                       new Object[]{Spec.Version.R4B}, new Object[]{Spec.Version.R5});
    }

    /** The test that runs with {@link #BUNDLE_CONTEXT}; the others run with {@link #CONTEXT}. */
    private static final String BUNDLE_ROOTED_TEST = "anIdSetByAMappingOnABundleEntryIsKept";

    @Rule
    public TemporaryFolder mappings = new TemporaryFolder();

    @Rule
    public TestName testName = new TestName();

    private final Spec.Version version;
    private FhirContext fhirContext;

    public MappingSetResourceIdsTest(final Spec.Version version) {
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
        Files.writeString(new File(dir, "observation.model.yml").toPath(),
                          MODEL.formatted("OBSERVATION.ids-observation", version, "Observation",
                                          "openEHR-EHR-OBSERVATION.blood_pressure.v2",
                                          "$archetype/data[at0001]/events[at0006]/data[at0003]/items[at0033]",
                                          "$reference",
                                          "$archetype/data[at0001]/events[at0006]/data[at0003]/items[at0033]"));
        Files.writeString(new File(dir, "report.model.yml").toPath(),
                          MODEL.formatted("COMPOSITION.ids-report", version, "DiagnosticReport",
                                          "openEHR-EHR-COMPOSITION.blood_pressure.v0",
                                          "$composition/context/start_time", "$composition",
                                          "$composition/content[openEHR-EHR-OBSERVATION.blood_pressure.v2]"
                                                  + "/data[at0001]/events[at0006]/data[at0003]/items[at0033]"));
        Files.writeString(new File(dir, "bundle.model.yml").toPath(), BUNDLE_MODEL.formatted(version));
        // the repository only loads the model mappers the context lists
        context = parseContext(testName.getMethodName().startsWith(BUNDLE_ROOTED_TEST) ? BUNDLE_CONTEXT : CONTEXT);
        repo.initRepository(context, operationaltemplate, dir.getAbsolutePath());
    }

    /** The id the mapping sets replaces the engine's deterministic one. */
    @Test
    public void anIdSetByAMappingIsKept() {
        final Map<String, String> idsByType = entries(export(composition())).stream()
                .filter(entry -> !"Patient".equals(entry.getResource().fhirType()))
                .collect(Collectors.toMap(entry -> entry.getResource().fhirType(),
                                          entry -> entry.getResource().getIdElement().getIdPart()));

        Assert.assertEquals(Map.of("Observation", "123", "DiagnosticReport", "123"), idsByType);
    }

    /**
     * Two parents of different types share the id a mapping set; the resources moved out of them must not share
     * one (duplicate fullUrl, and references resolving to the wrong resource on the way back).
     */
    @Test
    public void resourcesMovedOutOfParentsSharingAnIdGetDifferentIds() {
        final List<String> patientUrls = patientUrls(export(composition()));

        Assert.assertEquals(2, patientUrls.size());
        Assert.assertEquals(patientUrls.toString(), 2, new HashSet<>(patientUrls).size());
    }

    /** ...also across Compositions, and they stay the same when the same Composition is exported again. */
    @Test
    public void resourcesMovedOutOfAParentWithASetIdFollowTheComposition() {
        final Composition other = composition();
        other.setUid(new ObjectVersionId("7c0f3f8e-2b5b-4c58-9d3e-1c1f3a0e9b11::local.ehrbase.org::1"));

        final List<String> first = patientUrls(export(composition()));
        Assert.assertEquals(first, patientUrls(export(composition())));

        final List<String> ofOther = patientUrls(export(other));
        Assert.assertTrue(first + " / " + ofOther, ofOther.stream().noneMatch(first::contains));
    }

    /**
     * Not so for a resource behind a reference: whatever id its mapping sets ({@code pat-1} here), it becomes a
     * contained {@code #n} first, and is then moved into its own entry under the derived {@code urn:uuid:} id. This
     * is how the engine has always treated such ids; it is pinned here so that a change to it is deliberate.
     */
    @Test
    public void anIdSetByAMappingOnAReferencedResourceIsReplaced() {
        final IBaseBundle bundle = export(composition());

        final List<BundleEntryParts> patients = entries(bundle).stream()
                .filter(entry -> "Patient".equals(entry.getResource().fhirType())).toList();
        Assert.assertEquals(2, patients.size());
        for (final BundleEntryParts patient : patients) {
            Assert.assertTrue(patient.getFullUrl(), patient.getFullUrl().startsWith("urn:uuid:"));
            Assert.assertEquals(patient.getFullUrl(), patient.getResource().getIdElement().getValue());
        }
        Assert.assertFalse(fhirContext.newJsonParser().encodeResourceToString(bundle).contains("pat-1"));
        Assert.assertEquals(patientUrls(bundle), patientUrls(export(composition())));
    }

    /**
     * An id a mapping sets on an entry of a Bundle-rooted mapping is kept too, and the resources moved out of those
     * entries still follow the Composition.
     */
    @Test
    public void anIdSetByAMappingOnABundleEntryIsKept() {
        final IBaseBundle first = export(composition());
        final IBaseBundle second = export(composition());

        final List<String> observationIds = entries(first).stream()
                .filter(entry -> "Observation".equals(entry.getResource().fhirType()))
                .map(entry -> entry.getResource().getIdElement().getIdPart())
                .toList();
        Assert.assertEquals(List.of("123", "123", "123"), observationIds);
        final List<String> patientUrls = patientUrls(first);
        Assert.assertEquals(3, new HashSet<>(patientUrls).size());
        Assert.assertEquals(patientUrls, patientUrls(second));
    }

    @SneakyThrows
    private FhirConnectContext parseContext(final String yaml) {
        return OpenFhirTestUtility.getYaml().readValue(yaml.formatted(version), FhirConnectContext.class);
    }

    private List<String> patientUrls(final IBaseBundle bundle) {
        return entries(bundle).stream()
                .filter(entry -> "Patient".equals(entry.getResource().fhirType()))
                .map(BundleEntryParts::getFullUrl)
                .toList();
    }

    private Composition composition() {
        return new FlatJsonUnmarshaller().unmarshal(getFlat(FLAT), webTemplate);
    }

    private IBaseBundle export(final Composition composition) {
        return toFhir.compositionsToFhir(context, List.of(composition), webTemplate);
    }

    private List<BundleEntryParts> entries(final IBaseBundle bundle) {
        return BundleUtil.toListOfEntries(fhirContext, bundle);
    }

    /**
     * One resource of the given type, with the id {@code 123} (a manual on an openEHR path that has data), whose
     * subject is a Patient behind resolve() named from the given openEHR text.
     */
    private static final String MODEL = """
            grammar: FHIRConnect/v1.0.0
            type: model
            metadata:
              name: "%1$s"
              version: 0.0.1
            spec:
              system: FHIR
              version: %2$s
              openEhrConfig:
                archetype: "%4$s"
              fhirConfig:
                structureDefinition: "http://hl7.org/fhir/StructureDefinition/%3$s"
            mappings:
              - name: "fixedId"
                with:
                  fhir: "$resource.id"
                  openehr: "%5$s"
                manual:
                  - name: "fixedIdValue"
                    fhir:
                      - path: "$fhirRoot"
                        value: "123"
              - name: "subject"
                with:
                  fhir: "$resource.subject"
                  openehr: "%6$s"
                reference:
                  resourceType: "Patient"
                  mappings:
                    - name: "patientName"
                      with:
                        fhir: "name.text"
                        openehr: "%7$s"
                    - name: "patientId"
                      with:
                        fhir: "id"
                        openehr: "%7$s"
                      manual:
                        - name: "patientIdValue"
                          fhir:
                            - path: "$fhirRoot"
                              value: "pat-1"
            """;

    /** A Bundle mapper whose entries, one per blood pressure event, are the Observations of the Observation mapper. */
    private static final String BUNDLE_MODEL = """
            grammar: FHIRConnect/v1.0.0
            type: model
            metadata:
              name: "COMPOSITION.ids-bundle"
              version: 0.0.1
            spec:
              system: FHIR
              version: %s
              openEhrConfig:
                archetype: "openEHR-EHR-COMPOSITION.blood_pressure.v0"
              fhirConfig:
                structureDefinition: "http://hl7.org/fhir/StructureDefinition/Bundle"
            mappings:
              - name: "observations"
                with:
                  fhir: "$resource.entry"
                  openehr: "$composition/content[openEHR-EHR-OBSERVATION.blood_pressure.v2]/data[at0001]/events[at0006]"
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
                            slotArchetype: "OBSERVATION.ids-observation"
            """;

    private static final String BUNDLE_CONTEXT = """
            grammar: FHIRConnect/v1.0.0
            type: context
            metadata:
              name: ids-mapping-set-bundle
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
                - "COMPOSITION.ids-bundle"
                - "OBSERVATION.ids-observation"
              start: "COMPOSITION.ids-bundle"
            """;

    private static final String CONTEXT = """
            grammar: FHIRConnect/v1.0.0
            type: context
            metadata:
              name: ids-mapping-set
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
                - "OBSERVATION.ids-observation"
                - "COMPOSITION.ids-report"
            """;
}
