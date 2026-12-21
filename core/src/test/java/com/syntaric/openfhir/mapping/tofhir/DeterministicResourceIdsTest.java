package com.syntaric.openfhir.mapping.tofhir;

import ca.uhn.fhir.context.FhirContext;
import ca.uhn.fhir.util.bundle.BundleEntryParts;
import ca.uhn.fhir.util.BundleUtil;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.nedap.archie.rm.composition.Composition;
import com.nedap.archie.rm.support.identification.HierObjectId;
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
import org.hl7.fhir.instance.model.api.IBaseReference;
import org.hl7.fhir.instance.model.api.IBaseResource;
import org.junit.Assert;
import org.junit.Assume;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.junit.runners.Parameterized;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * FHIRConnect, engine / ID-Management, "Deterministic IDs": every time a Composition is exported to FHIR, the
 * resource ids in the Bundle must stay the same. The engine derives them from the Composition uid and the
 * openEHR entry path, so the same Composition gives the same ids on every export (and on every node), two
 * occurrences of a mapping get different ids, and two Compositions never share one.
 * <p>
 * Runs on every FHIR version, once with a resource as the mapping root (each event becomes a top-level
 * Observation) and once with a Bundle as the root (each event becomes an entry of the Bundle mapper). Both
 * Observations reference a Patient instantiated behind {@code subject.resolve()}, which is hoisted into its own
 * entry, or left contained in {@link #withHoistingOffTheEntryIdsAreStableToo()}. Ids set by a mapping are
 * covered by {@link MappingSetResourceIdsTest}.
 */
@RunWith(Parameterized.class)
public class DeterministicResourceIdsTest extends GenericTest {

    private static final String OPT = "/blood_pressure/Blood Pressure.opt";
    private static final String FLAT = "/blood_pressure/blood-pressure_flat.json";
    /** The three {@code any_event} occurrences of the flat fixture. */
    private static final int EVENTS = 3;
    private static final Pattern LEGAL_FHIR_ID = Pattern.compile("[A-Za-z0-9\\-.]{1,64}");

    @Parameterized.Parameters(name = "{0} {1}")
    public static List<Object[]> parameters() {
        final List<Object[]> parameters = new ArrayList<>();
        for (final Spec.Version version : List.of(Spec.Version.STU3, Spec.Version.R4, Spec.Version.R4B,
                                                  Spec.Version.R5)) {
            parameters.add(new Object[]{version, Root.RESOURCE});
            parameters.add(new Object[]{version, Root.BUNDLE});
        }
        return parameters;
    }

    enum Root { RESOURCE, BUNDLE }

    @Rule
    public TemporaryFolder mappings = new TemporaryFolder();

    private final Spec.Version version;
    private final Root root;
    private FhirContext fhirContext;
    /** Whether contained resources are moved into their own entries ({@code openfhir.contained-to-separate-entities}). */
    private boolean hoisting = true;

    public DeterministicResourceIdsTest(final Spec.Version version, final Root root) {
        this.version = version;
        this.root = root;
    }

    @Override
    protected boolean containedToSeparateEntites() {
        return hoisting;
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
        Files.writeString(new File(dir, "bundle.model.yml").toPath(), BUNDLE_MODEL.formatted(version));
        context = OpenFhirTestUtility.getYaml().readValue(
                (root == Root.BUNDLE ? BUNDLE_CONTEXT : RESOURCE_CONTEXT).formatted(version),
                FhirConnectContext.class);
        repo.initRepository(context, operationaltemplate, dir.getAbsolutePath());
    }

    @Test
    public void theSameCompositionExportedTwiceGetsTheSameIdsAndFullUrls() {
        final List<String> first = entryIdentities(export(composition()));
        final List<String> second = entryIdentities(export(composition()));

        Assert.assertEquals(2 * EVENTS, first.size());
        Assert.assertEquals(first, second);
    }

    /**
     * With contained resources left contained, the entries are the Observations alone; their ids and fullUrls
     * are just as stable, and each references its Patient as a contained {@code #n}.
     */
    @Test
    public void withHoistingOffTheEntryIdsAreStableToo() {
        hoisting = false;
        final IBaseBundle first = export(composition());
        final IBaseBundle second = export(composition());

        Assert.assertEquals(EVENTS, entries(first).size());
        Assert.assertEquals(entryIdentities(first), entryIdentities(second));
        for (final JsonElement element : serialisedEntries(first)) {
            final JsonObject entry = element.getAsJsonObject();
            final JsonObject resource = entry.getAsJsonObject("resource");
            Assert.assertTrue(entry + " has no id", resource.has("id"));
            final String id = resource.get("id").getAsString();
            Assert.assertTrue("illegal id " + id, LEGAL_FHIR_ID.matcher(id).matches());
            Assert.assertEquals("urn:uuid:" + id, entry.get("fullUrl").getAsString());
            Assert.assertTrue(entry.toString(), resource.getAsJsonArray("contained").size() == 1);
        }
    }

    /**
     * The same Composition twice in one request: the first copy keeps the ids it gets when exported alone, the
     * second gets its own, so the Bundle never has two entries with one fullUrl.
     */
    @Test
    public void theSameCompositionTwiceInOneRequestGetsDistinctIds() {
        Assume.assumeTrue("a Bundle-rooted mapping keeps only the first Composition's Bundle",
                          root == Root.RESOURCE);
        final List<String> alone = entryIdentities(export(composition()));

        final List<String> twice = entryIdentities(toFhir.compositionsToFhir(
                context, List.of(composition(), composition()), webTemplate));

        Assert.assertEquals(2 * alone.size(), twice.size());
        Assert.assertEquals(alone, twice.subList(0, alone.size()));
        Assert.assertEquals(twice.toString(), twice.size(), new HashSet<>(twice).size());
    }

    /**
     * Checked on the serialised Bundle: a Patient moved out of a reference into its own entry carries an id, as
     * the Observations do, so a consumer can update it by id; its fullUrl and the reference to it are
     * {@code urn:uuid:<id>}.
     */
    @Test
    public void everyEntryGetsALegalIdAndAMatchingUrnUuidFullUrl() {
        final JsonArray entries = serialisedEntries(export(composition()));
        Assert.assertEquals(2 * EVENTS, entries.size());
        assertLegalIdsAndUrnUuidFullUrls(entries);
    }

    /**
     * In a {@code transaction} Bundle ({@code _bundleMetadata.type}) the entries get the same legal ids and
     * {@code urn:uuid:} fullUrls as in a collection, stable across exports, with hoisting on and off.
     */
    @Test
    public void transactionBundleEntriesGetStableLegalIdsAndUrnUuidFullUrls() {
        Assume.assumeTrue("a Bundle-rooted mapping brings its own Bundle", root == Root.RESOURCE);
        final FhirConnectContext transaction = parseContext(TRANSACTION_CONTEXT);
        for (final boolean hoistingOn : List.of(true, false)) {
            hoisting = hoistingOn;
            final IBaseBundle first = toFhir.compositionsToFhir(transaction, List.of(composition()), webTemplate);
            final IBaseBundle second = toFhir.compositionsToFhir(transaction, List.of(composition()), webTemplate);

            final String label = "hoisting " + hoistingOn;
            Assert.assertEquals(label, "transaction", fhirContext.newTerser()
                    .getSinglePrimitiveValueOrNull(first, "type"));
            final JsonArray entries = serialisedEntries(first);
            Assert.assertEquals(label, hoistingOn ? 2 * EVENTS : EVENTS, entries.size());
            assertLegalIdsAndUrnUuidFullUrls(entries);
            Assert.assertEquals(label, entryIdentities(first), entryIdentities(second));
        }
    }

    /**
     * A context's {@code start} may name a model mapper or an archetype. On the first request for a template the
     * engine resolves the name to the archetype on that request's context; later requests read the context again
     * and keep it as written. Both must give the same ids.
     */
    @Test
    public void theIdsDoNotDependOnWhetherTheStartWasResolved() {
        final FhirConnectContext asWritten = parseContext(root == Root.BUNDLE ? BUNDLE_CONTEXT : RESOURCE_CONTEXT);
        Assert.assertNotEquals("the setup resolved the start", asWritten.getContext().getStart(),
                               context.getContext().getStart());

        Assert.assertEquals(entryIdentities(export(composition())),
                            entryIdentities(toFhir.compositionsToFhir(asWritten, List.of(composition()),
                                                                      webTemplate)));
    }

    /**
     * Only the version-independent part of the uid (object id and creating system) is hashed: a new version of
     * the Composition is the same Composition, so its resources keep their ids and a consumer updates them,
     * as it would for a new FHIR resource version.
     */
    @Test
    public void aNewVersionOfTheCompositionKeepsItsIds() {
        final Composition version1 = composition();
        final Composition version2 = composition();
        version2.setUid(withVersion(version1, "2"));

        Assert.assertEquals(entryIdentities(export(version1)), entryIdentities(export(version2)));
    }

    /** The version form is told by the value, as the SDK tells it: a uid typed HIER_OBJECT_ID loses its version too. */
    @Test
    public void aVersionedUidTypedAsHierObjectIdKeepsItsIdsAcrossVersions() {
        final Composition version1 = composition();
        final Composition version2 = composition();
        version1.setUid(new HierObjectId(version1.getUid().getValue()));
        version2.setUid(new HierObjectId(withVersion(version1, "2").getValue()));

        Assert.assertEquals(entryIdentities(export(version1)), entryIdentities(export(version2)));
    }

    /** The creating system is part of the Composition's identity: the same object id from another system differs. */
    @Test
    public void theSameObjectIdFromAnotherSystemGetsOtherIds() {
        final Composition original = composition();
        final ObjectVersionId uid = (ObjectVersionId) original.getUid();
        final Composition elsewhere = composition();
        elsewhere.setUid(new ObjectVersionId(uid.getObjectId().getValue(), "other.system.example",
                                             uid.getVersionTreeId().getValue()));

        final Set<String> ofOriginal = new HashSet<>(fullUrls(export(original)));
        final Set<String> ofElsewhere = new HashSet<>(fullUrls(export(elsewhere)));
        Assert.assertEquals(2 * EVENTS, ofElsewhere.size());
        Assert.assertTrue("shared: " + intersection(ofOriginal, ofElsewhere),
                          intersection(ofOriginal, ofElsewhere).isEmpty());
    }

    /** Two versions of one Composition in one request are that Composition twice: the second gets its own ids. */
    @Test
    public void twoVersionsOfOneCompositionInOneRequestGetDistinctIds() {
        Assume.assumeTrue("a Bundle-rooted mapping keeps only the first Composition's Bundle",
                          root == Root.RESOURCE);
        final Composition version1 = composition();
        final Composition version2 = composition();
        version2.setUid(withVersion(version1, "2"));

        final List<String> fullUrls = fullUrls(toFhir.compositionsToFhir(context, List.of(version1, version2),
                                                                         webTemplate));
        Assert.assertEquals(4 * EVENTS, fullUrls.size());
        Assert.assertEquals(fullUrls.toString(), fullUrls.size(), new HashSet<>(fullUrls).size());
    }

    private static ObjectVersionId withVersion(final Composition composition, final String version) {
        final String uid = composition.getUid().getValue();
        Assert.assertTrue(uid, uid.endsWith("::1"));
        return new ObjectVersionId(uid.substring(0, uid.length() - 1) + version);
    }

    /**
     * Every entry, the Observations and the Patients moved out of their references alike, has a legal id and the
     * matching {@code urn:uuid:} fullUrl.
     */
    private static void assertLegalIdsAndUrnUuidFullUrls(final JsonArray entries) {
        Assert.assertTrue("no entries", entries.size() > 0);
        for (final JsonElement element : entries) {
            final JsonObject entry = element.getAsJsonObject();
            final JsonObject resource = entry.getAsJsonObject("resource");
            final String fullUrl = entry.has("fullUrl") ? entry.get("fullUrl").getAsString() : null;
            Assert.assertNotNull(entry + " has no fullUrl", fullUrl);
            Assert.assertTrue(fullUrl, fullUrl.startsWith("urn:uuid:"));
            Assert.assertTrue(entry + " has no id", resource.has("id"));
            final String id = resource.get("id").getAsString();
            Assert.assertTrue("illegal id " + id, LEGAL_FHIR_ID.matcher(id).matches());
            Assert.assertEquals("urn:uuid:" + id, fullUrl);
        }
    }

    @Test
    public void everyOccurrenceGetsItsOwnId() {
        final List<String> fullUrls = entries(export(composition())).stream()
                .map(BundleEntryParts::getFullUrl).toList();

        Assert.assertEquals(2 * EVENTS, fullUrls.size());
        Assert.assertEquals(fullUrls.toString(), fullUrls.size(), new HashSet<>(fullUrls).size());
    }

    /** Observation.subject points at the hoisted Patient's fullUrl, on every export. */
    @Test
    public void referencesPointAtTheEntriesOfTheBundle() {
        for (int export = 0; export < 2; export++) {
            final IBaseBundle bundle = export(composition());
            final Set<String> patientUrls = new HashSet<>();
            final List<String> subjectReferences = new ArrayList<>();
            for (final BundleEntryParts entry : entries(bundle)) {
                if ("Patient".equals(entry.getResource().fhirType())) {
                    patientUrls.add(entry.getFullUrl());
                } else {
                    subjectReferences.addAll(references(entry.getResource()));
                }
            }

            Assert.assertEquals(EVENTS, patientUrls.size());
            Assert.assertEquals(patientUrls, new HashSet<>(subjectReferences));
        }
    }

    /** The uid is what keeps two Compositions apart, also when both are mapped in one request. */
    @Test
    public void differentCompositionsNeverShareAnId() {
        final Composition other = composition();
        other.setUid(new ObjectVersionId("7c0f3f8e-2b5b-4c58-9d3e-1c1f3a0e9b11::local.ehrbase.org::1"));

        final Set<String> ofFirst = new HashSet<>(entryIdentities(export(composition())));
        final Set<String> ofOther = new HashSet<>(entryIdentities(export(other)));
        Assert.assertTrue("shared: " + intersection(ofFirst, ofOther), intersection(ofFirst, ofOther).isEmpty());

        if (root == Root.RESOURCE) {
            // a Bundle-rooted mapping keeps only the first Composition's Bundle, so only here both land in one
            final List<String> fullUrls = entries(toFhir.compositionsToFhir(context,
                                                                            List.of(composition(), other),
                                                                            webTemplate)).stream()
                    .map(BundleEntryParts::getFullUrl).toList();
            Assert.assertEquals(4 * EVENTS, fullUrls.size());
            Assert.assertEquals(fullUrls.toString(), fullUrls.size(), new HashSet<>(fullUrls).size());
        }
    }

    /**
     * Without a uid there is nothing stable to derive an id from: the engine falls back to random ids, as
     * before. Whatever ids and fullUrls the Bundle carries are still legal, unique and resolvable.
     */
    @Test
    public void aCompositionWithoutUidStillGetsLegalUniqueIds() {
        final Composition withoutUid = composition();
        withoutUid.setUid(null);

        final IBaseBundle bundle = export(withoutUid);

        final List<String> ids = new ArrayList<>();
        for (final JsonElement element : serialisedEntries(bundle)) {
            final JsonObject resource = element.getAsJsonObject().getAsJsonObject("resource");
            if (resource.has("id")) {
                final String id = resource.get("id").getAsString();
                Assert.assertTrue("illegal id " + id, LEGAL_FHIR_ID.matcher(id).matches());
                ids.add(id);
            }
        }
        final List<String> fullUrls = new ArrayList<>();
        final Set<String> subjectReferences = new HashSet<>();
        for (final BundleEntryParts entry : entries(bundle)) {
            if (entry.getFullUrl() != null) {
                fullUrls.add(entry.getFullUrl());
            }
            subjectReferences.addAll(references(entry.getResource()));
        }
        Assert.assertEquals(2 * EVENTS, entries(bundle).size());
        Assert.assertEquals(ids.toString(), ids.size(), new HashSet<>(ids).size());
        Assert.assertEquals(fullUrls.toString(), fullUrls.size(), new HashSet<>(fullUrls).size());
        Assert.assertEquals(EVENTS, subjectReferences.size());
        Assert.assertTrue(fullUrls.containsAll(subjectReferences));
    }

    private Composition composition() {
        return new FlatJsonUnmarshaller().unmarshal(getFlat(FLAT), webTemplate);
    }

    @SneakyThrows
    private FhirConnectContext parseContext(final String yaml) {
        return OpenFhirTestUtility.getYaml().readValue(yaml.formatted(version), FhirConnectContext.class);
    }

    private List<String> fullUrls(final IBaseBundle bundle) {
        return entries(bundle).stream().map(BundleEntryParts::getFullUrl).toList();
    }

    private IBaseBundle export(final Composition composition) {
        return toFhir.compositionsToFhir(context, List.of(composition), webTemplate);
    }

    private JsonArray serialisedEntries(final IBaseBundle bundle) {
        return JsonParser.parseString(fhirContext.newJsonParser().encodeResourceToString(bundle)).getAsJsonObject()
                .getAsJsonArray("entry");
    }

    private List<BundleEntryParts> entries(final IBaseBundle bundle) {
        return BundleUtil.toListOfEntries(fhirContext, bundle);
    }

    /** resourceType, id and fullUrl of each entry, plus the references it holds, in Bundle order. */
    private List<String> entryIdentities(final IBaseBundle bundle) {
        return entries(bundle).stream()
                .map(entry -> entry.getResource().fhirType() + " id=" + entry.getResource().getIdElement().getValue()
                        + " fullUrl=" + entry.getFullUrl() + " references=" + references(entry.getResource()))
                .toList();
    }

    private List<String> references(final IBaseResource resource) {
        return fhirContext.newTerser().getAllPopulatedChildElementsOfType(resource, IBaseReference.class).stream()
                .map(reference -> reference.getReferenceElement().getValue())
                .toList();
    }

    private static Set<String> intersection(final Set<String> a, final Set<String> b) {
        final Set<String> both = new HashSet<>(a);
        both.retainAll(b);
        return both;
    }

    /** One Observation per blood pressure event; its subject is a Patient built behind resolve(). */
    private static final String OBSERVATION_MODEL = """
            grammar: FHIRConnect/v1.0.0
            type: model
            metadata:
              name: "OBSERVATION.ids"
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
              - name: "comment"
                with:
                  fhir: "$resource.note.text"
                  openehr: "$archetype/data[at0001]/events[at0006]/data[at0003]/items[at0033]"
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
                        openehr: "$archetype/data[at0001]/events[at0006]/data[at0003]/items[at0033]"
            """;

    /** A Bundle mapper whose entries are the Observations of {@link #OBSERVATION_MODEL}. */
    private static final String BUNDLE_MODEL = """
            grammar: FHIRConnect/v1.0.0
            type: model
            metadata:
              name: "COMPOSITION.ids"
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
                            slotArchetype: "OBSERVATION.ids"
            """;

    private static final String RESOURCE_CONTEXT = """
            grammar: FHIRConnect/v1.0.0
            type: context
            metadata:
              name: ids-resource-root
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
                - "OBSERVATION.ids"
              start: "OBSERVATION.ids"
            """;

    private static final String TRANSACTION_CONTEXT = """
            grammar: FHIRConnect/v1.0.0
            type: context
            metadata:
              name: ids-transaction
              version: 0.0.1
            spec:
              system: FHIR
              version: %s
            context:
              profile:
                url: "Observation"
                _bundleMetadata:
                  type: "transaction"
              template:
                id: "Blood Pressure"
              archetypes:
                - "OBSERVATION.ids"
              start: "OBSERVATION.ids"
            """;

    private static final String BUNDLE_CONTEXT = """
            grammar: FHIRConnect/v1.0.0
            type: context
            metadata:
              name: ids-bundle-root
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
                - "COMPOSITION.ids"
                - "OBSERVATION.ids"
              start: "COMPOSITION.ids"
            """;
}
