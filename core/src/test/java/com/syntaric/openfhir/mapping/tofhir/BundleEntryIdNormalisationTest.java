package com.syntaric.openfhir.mapping.tofhir;

import ca.uhn.fhir.context.FhirContext;
import ca.uhn.fhir.util.BundleBuilder;
import ca.uhn.fhir.util.BundleUtil;
import ca.uhn.fhir.util.FhirTerser;
import ca.uhn.fhir.util.bundle.BundleEntryParts;
import com.syntaric.openfhir.fc.schema.Spec;
import com.syntaric.openfhir.fc.schema.context.FhirConnectContext;
import com.syntaric.openfhir.operations.MappingCallContext;
import com.syntaric.openfhir.operations.ProvenanceGenerator;
import com.syntaric.openfhir.producers.FhirContextRegistry;
import com.syntaric.openfhir.util.OpenFhirTestUtility;
import org.hl7.fhir.instance.model.api.IBaseBundle;
import org.hl7.fhir.instance.model.api.IBaseReference;
import org.hl7.fhir.instance.model.api.IBaseResource;
import org.hl7.fhir.r4.model.Bundle;
import org.hl7.fhir.r4.model.HumanName;
import org.hl7.fhir.r4.model.Observation;
import org.hl7.fhir.r4.model.Patient;
import org.hl7.fhir.r4.model.Provenance;
import org.junit.Assert;
import org.junit.Test;

import java.util.List;
import java.util.UUID;

/**
 * Resources the engine instantiates itself carry an internal {@code #<uuid>} id. On a Bundle entry that is an
 * illegal resource id, and when contained resources are hoisted, HAPI's BundleBuilder copies it into
 * {@code entry.fullUrl} as well, which is not an absolute URI. With hoisting off nothing sets {@code fullUrl} at
 * all. The HL7 validator rejects all three ({@code Invalid Resource id}, {@code bdl-*}).
 */
public class BundleEntryIdNormalisationTest {

    @Test
    public void internalIdIsStrippedAndFullUrlMatchesIt_hoistingOn() {
        final String uuid = UUID.randomUUID().toString();
        final Bundle out = (Bundle) processor(true).postProcess(collectionWith(new Observation().setId("#" + uuid)),
                                                                context("R4"), List.of(), null);

        final Bundle.BundleEntryComponent entry = out.getEntryFirstRep();
        Assert.assertEquals(uuid, entry.getResource().getIdElement().getValue());
        Assert.assertEquals("urn:uuid:" + uuid, entry.getFullUrl());
    }

    @Test
    public void internalIdIsStrippedAndFullUrlMatchesIt_hoistingOff() {
        final String uuid = UUID.randomUUID().toString();
        final Bundle out = (Bundle) processor(false).postProcess(collectionWith(new Observation().setId("#" + uuid)),
                                                                 context("R4"), List.of(), null);

        final Bundle.BundleEntryComponent entry = out.getEntryFirstRep();
        Assert.assertEquals(uuid, entry.getResource().getIdElement().getValue());
        Assert.assertEquals("urn:uuid:" + uuid, entry.getFullUrl());
    }

    /**
     * Only the engine's internal ids are touched. An id a mapping set (which references elsewhere may point at),
     * an absolute id, or no id at all leaves the entry exactly as it was.
     */
    @Test
    public void entriesWithoutAnInternalIdAreLeftAlone() {
        final Patient absolute = new Patient();
        absolute.setId("http://example.org/fhir/Patient/7");
        for (final org.hl7.fhir.r4.model.Resource resource
                : List.of(new Patient().setId("patient-1"), absolute, new Observation(), new Patient().setId("#1"))) {
            final String idBefore = resource.getIdElement().getValue();

            final Bundle out = (Bundle) processor(false).postProcess(collectionWith(resource), context("R4"),
                                                                     List.of(), null);

            Assert.assertEquals(idBefore, out.getEntryFirstRep().getResource().getIdElement().getValue());
            Assert.assertNull(idBefore + " fullUrl", out.getEntryFirstRep().getFullUrl());
        }
    }

    /**
     * {@code #<uuid>} is never a legal id, and a {@code urn:uuid:} fullUrl is allowed in a transaction or batch
     * too, so engine-made entries are normalised there exactly as in any other Bundle. The normalisation itself
     * leaves {@code entry.request} alone, which is checked with hoisting off only: hoisting rebuilds the Bundle
     * and drops {@code request} (a separate, known issue). The {@code Provenance.target} that {@code $tofhir}
     * writes follows the entry to its fullUrl.
     */
    @Test
    public void transactionAndBatchEntriesGetALegalIdAndAUrnUuidFullUrl_r4() {
        for (final Bundle.BundleType type : List.of(Bundle.BundleType.TRANSACTION, Bundle.BundleType.BATCH)) {
            for (final boolean hoisting : List.of(true, false)) {
                final String uuid = UUID.randomUUID().toString();
                final Bundle bundle = new Bundle();
                bundle.setType(type);
                bundle.addEntry().setResource(new Patient().setId("#" + uuid))
                        .getRequest().setMethod(Bundle.HTTPVerb.POST).setUrl("Patient");

                final Bundle out = (Bundle) processor(hoisting).postProcess(bundle, context("R4"), List.of(), null);

                final String label = type + ", hoisting " + hoisting;
                final Bundle.BundleEntryComponent entry = out.getEntryFirstRep();
                Assert.assertEquals(label, type, out.getType());
                Assert.assertEquals(label, uuid, entry.getResource().getIdElement().getValue());
                Assert.assertEquals(label, "urn:uuid:" + uuid, entry.getFullUrl());
                if (!hoisting) {
                    Assert.assertEquals(label, Bundle.HTTPVerb.POST, entry.getRequest().getMethod());
                    Assert.assertEquals(label, "Patient", entry.getRequest().getUrl());
                }

                final Provenance provenance = new ProvenanceGenerator("Device/openfhir-engine", "openFHIR engine")
                        .generate(out, MappingCallContext.empty(), null);
                Assert.assertEquals(label, "urn:uuid:" + uuid, provenance.getTargetFirstRep().getReference());
            }
        }
    }

    /** A reference to a hoisted resource points at that entry's fullUrl in a transaction as in a collection. */
    @Test
    public void transactionEntriesReferenceEachOtherByFullUrl() {
        final String observationId = UUID.randomUUID().toString();
        final Observation observation = new Observation();
        observation.setId("#" + observationId);
        observation.getSubject().setResource(new Patient().addName(new HumanName().setFamily("Doe")));
        final Bundle bundle = new Bundle();
        bundle.setType(Bundle.BundleType.TRANSACTION);
        bundle.addEntry().setResource(observation);

        final Bundle out = (Bundle) processor(true).postProcess(bundle, context("R4"), List.of(), null);

        Assert.assertEquals(2, out.getEntry().size());
        final Bundle.BundleEntryComponent observationEntry = out.getEntry().get(0);
        final Bundle.BundleEntryComponent patientEntry = out.getEntry().get(1);
        Assert.assertEquals(observationId, observationEntry.getResource().getIdElement().getValue());
        Assert.assertEquals("urn:uuid:" + observationId, observationEntry.getFullUrl());
        Assert.assertTrue(patientEntry.getFullUrl(), patientEntry.getFullUrl().startsWith("urn:uuid:"));
        Assert.assertEquals(patientEntry.getFullUrl(),
                            ((Observation) observationEntry.getResource()).getSubject().getReference());
    }

    /**
     * A resource moved out of a reference gets a legal id, serialised, and its fullUrl and the reference are
     * {@code urn:uuid:<id>}. One resource behind two references of an entry is moved out once: both references
     * point at its one entry. On every FHIR version.
     */
    @Test
    public void aResourceBehindTwoReferencesBecomesOneEntryWithALegalId() {
        for (final String version : List.of("STU3", "R4", "R4B", "R5")) {
            final FhirContext ctx = new FhirContextRegistry().getContext(Spec.Version.valueOf(version));
            final FhirTerser terser = ctx.newTerser();
            final IBaseResource patient = ctx.getResourceDefinition("Patient").newInstance();
            terser.setElement(patient, "gender", "female");
            final IBaseResource observation = ctx.getResourceDefinition("Observation").newInstance();
            observation.setId("#" + UUID.randomUUID());
            terser.setElement(observation, "status", "final");
            ((IBaseReference) terser.addElement(observation, "subject")).setResource(patient);
            ((IBaseReference) terser.addElement(observation, "performer")).setResource(patient);
            final BundleBuilder builder = new BundleBuilder(ctx);
            builder.setType("collection");
            builder.addCollectionEntry(observation);

            final IBaseBundle out = processor(true).postProcess(builder.getBundle(), context(version), List.of(),
                                                                null);

            final List<BundleEntryParts> entries = BundleUtil.toListOfEntries(ctx, out);
            Assert.assertEquals(version + ": " + entries.size() + " entries", 2, entries.size());
            final BundleEntryParts patientEntry = entries.get(1);
            Assert.assertEquals(version, "Patient", patientEntry.getResource().fhirType());
            final String id = patientEntry.getResource().getIdElement().getValue();
            Assert.assertTrue(version + ": illegal id " + id, isUuid(id));
            Assert.assertEquals(version, "urn:uuid:" + id, patientEntry.getFullUrl());
            final List<String> references = terser.getAllPopulatedChildElementsOfType(
                            entries.get(0).getResource(), IBaseReference.class).stream()
                    .map(reference -> reference.getReferenceElement().getValue())
                    .toList();
            Assert.assertEquals(version, List.of(patientEntry.getFullUrl(), patientEntry.getFullUrl()), references);
            Assert.assertTrue(version + ": serialised without its id",
                              ctx.newJsonParser().encodeResourceToString(out).contains("\"id\":\"" + id + "\""));
        }
    }

    /** One resource behind references of two different entries is moved out once too; both point at its entry. */
    @Test
    public void aResourceSharedByTwoEntriesBecomesOneEntry() {
        for (final String version : List.of("STU3", "R4", "R4B", "R5")) {
            final FhirContext ctx = new FhirContextRegistry().getContext(Spec.Version.valueOf(version));
            final FhirTerser terser = ctx.newTerser();
            final IBaseResource patient = ctx.getResourceDefinition("Patient").newInstance();
            terser.setElement(patient, "gender", "female");
            final BundleBuilder builder = new BundleBuilder(ctx);
            builder.setType("collection");
            for (int i = 0; i < 2; i++) {
                final IBaseResource observation = ctx.getResourceDefinition("Observation").newInstance();
                observation.setId("#" + UUID.randomUUID());
                terser.setElement(observation, "status", "final");
                ((IBaseReference) terser.addElement(observation, "subject")).setResource(patient);
                builder.addCollectionEntry(observation);
            }

            final IBaseBundle out = processor(true).postProcess(builder.getBundle(), context(version), List.of(),
                                                                null);

            final List<BundleEntryParts> entries = BundleUtil.toListOfEntries(ctx, out);
            Assert.assertEquals(version + ": " + entries.size() + " entries", 3, entries.size());
            final List<BundleEntryParts> patients = entries.stream()
                    .filter(entry -> "Patient".equals(entry.getResource().fhirType())).toList();
            Assert.assertEquals(version, 1, patients.size());
            final String patientUrl = patients.get(0).getFullUrl();
            Assert.assertEquals(version, "urn:uuid:" + patients.get(0).getResource().getIdElement().getValue(),
                                patientUrl);
            final List<String> references = entries.stream()
                    .filter(entry -> "Observation".equals(entry.getResource().fhirType()))
                    .flatMap(entry -> terser.getAllPopulatedChildElementsOfType(entry.getResource(),
                                                                                IBaseReference.class).stream())
                    .map(reference -> reference.getReferenceElement().getValue())
                    .toList();
            Assert.assertEquals(version, List.of(patientUrl, patientUrl), references);
        }
    }

    private static boolean isUuid(final String value) {
        try {
            return value != null && UUID.fromString(value).toString().equals(value);
        } catch (final IllegalArgumentException e) {
            return false;
        }
    }

    @Test
    public void transactionAndBatchEntriesGetALegalIdAndAUrnUuidFullUrl_stu3() {
        for (final org.hl7.fhir.dstu3.model.Bundle.BundleType type
                : List.of(org.hl7.fhir.dstu3.model.Bundle.BundleType.TRANSACTION,
                          org.hl7.fhir.dstu3.model.Bundle.BundleType.BATCH)) {
            for (final boolean hoisting : List.of(true, false)) {
                final String uuid = UUID.randomUUID().toString();
                final org.hl7.fhir.dstu3.model.Bundle bundle = new org.hl7.fhir.dstu3.model.Bundle();
                bundle.setType(type);
                bundle.addEntry().setResource(new org.hl7.fhir.dstu3.model.Patient().setId("#" + uuid))
                        .getRequest().setMethod(org.hl7.fhir.dstu3.model.Bundle.HTTPVerb.POST).setUrl("Patient");

                final org.hl7.fhir.dstu3.model.Bundle out = (org.hl7.fhir.dstu3.model.Bundle) processor(hoisting)
                        .postProcess(bundle, context("STU3"), List.of(), null);

                final String label = type + ", hoisting " + hoisting;
                final org.hl7.fhir.dstu3.model.Bundle.BundleEntryComponent entry = out.getEntryFirstRep();
                Assert.assertEquals(label, type, out.getType());
                Assert.assertEquals(label, uuid, entry.getResource().getIdElement().getValue());
                Assert.assertEquals(label, "urn:uuid:" + uuid, entry.getFullUrl());
                if (!hoisting) {
                    Assert.assertEquals(label, org.hl7.fhir.dstu3.model.Bundle.HTTPVerb.POST,
                                        entry.getRequest().getMethod());
                    Assert.assertEquals(label, "Patient", entry.getRequest().getUrl());
                }
            }
        }
    }

    @Test
    public void transactionAndBatchEntriesGetALegalIdAndAUrnUuidFullUrl_r4b() {
        for (final org.hl7.fhir.r4b.model.Bundle.BundleType type
                : List.of(org.hl7.fhir.r4b.model.Bundle.BundleType.TRANSACTION,
                          org.hl7.fhir.r4b.model.Bundle.BundleType.BATCH)) {
            for (final boolean hoisting : List.of(true, false)) {
                final String uuid = UUID.randomUUID().toString();
                final org.hl7.fhir.r4b.model.Bundle bundle = new org.hl7.fhir.r4b.model.Bundle();
                bundle.setType(type);
                bundle.addEntry().setResource(new org.hl7.fhir.r4b.model.Patient().setId("#" + uuid))
                        .getRequest().setMethod(org.hl7.fhir.r4b.model.Bundle.HTTPVerb.POST).setUrl("Patient");

                final org.hl7.fhir.r4b.model.Bundle out = (org.hl7.fhir.r4b.model.Bundle) processor(hoisting)
                        .postProcess(bundle, context("R4B"), List.of(), null);

                final String label = type + ", hoisting " + hoisting;
                final org.hl7.fhir.r4b.model.Bundle.BundleEntryComponent entry = out.getEntryFirstRep();
                Assert.assertEquals(label, type, out.getType());
                Assert.assertEquals(label, uuid, entry.getResource().getIdElement().getValue());
                Assert.assertEquals(label, "urn:uuid:" + uuid, entry.getFullUrl());
                if (!hoisting) {
                    Assert.assertEquals(label, org.hl7.fhir.r4b.model.Bundle.HTTPVerb.POST,
                                        entry.getRequest().getMethod());
                    Assert.assertEquals(label, "Patient", entry.getRequest().getUrl());
                }
            }
        }
    }

    @Test
    public void transactionAndBatchEntriesGetALegalIdAndAUrnUuidFullUrl_r5() {
        for (final org.hl7.fhir.r5.model.Bundle.BundleType type
                : List.of(org.hl7.fhir.r5.model.Bundle.BundleType.TRANSACTION,
                          org.hl7.fhir.r5.model.Bundle.BundleType.BATCH)) {
            for (final boolean hoisting : List.of(true, false)) {
                final String uuid = UUID.randomUUID().toString();
                final org.hl7.fhir.r5.model.Bundle bundle = new org.hl7.fhir.r5.model.Bundle();
                bundle.setType(type);
                bundle.addEntry().setResource(new org.hl7.fhir.r5.model.Patient().setId("#" + uuid))
                        .getRequest().setMethod(org.hl7.fhir.r5.model.Bundle.HTTPVerb.POST).setUrl("Patient");

                final org.hl7.fhir.r5.model.Bundle out = (org.hl7.fhir.r5.model.Bundle) processor(hoisting)
                        .postProcess(bundle, context("R5"), List.of(), null);

                final String label = type + ", hoisting " + hoisting;
                final org.hl7.fhir.r5.model.Bundle.BundleEntryComponent entry = out.getEntryFirstRep();
                Assert.assertEquals(label, type, out.getType());
                Assert.assertEquals(label, uuid, entry.getResource().getIdElement().getValue());
                Assert.assertEquals(label, "urn:uuid:" + uuid, entry.getFullUrl());
                if (!hoisting) {
                    Assert.assertEquals(label, org.hl7.fhir.r5.model.Bundle.HTTPVerb.POST,
                                        entry.getRequest().getMethod());
                    Assert.assertEquals(label, "Patient", entry.getRequest().getUrl());
                }
            }
        }
    }

    @Test
    public void stu3() {
        final String uuid = UUID.randomUUID().toString();
        final org.hl7.fhir.dstu3.model.Bundle bundle = new org.hl7.fhir.dstu3.model.Bundle();
        bundle.setType(org.hl7.fhir.dstu3.model.Bundle.BundleType.COLLECTION);
        bundle.addEntry().setResource(new org.hl7.fhir.dstu3.model.Observation().setId("#" + uuid));

        for (final boolean hoisting : List.of(true, false)) {
            final org.hl7.fhir.dstu3.model.Bundle out = (org.hl7.fhir.dstu3.model.Bundle) processor(hoisting)
                    .postProcess(bundle.copy(), context("STU3"), List.of(), null);
            Assert.assertEquals("hoisting " + hoisting, uuid,
                                out.getEntryFirstRep().getResource().getIdElement().getValue());
            Assert.assertEquals("hoisting " + hoisting, "urn:uuid:" + uuid, out.getEntryFirstRep().getFullUrl());
        }
    }

    @Test
    public void r4b() {
        final String uuid = UUID.randomUUID().toString();
        final org.hl7.fhir.r4b.model.Bundle bundle = new org.hl7.fhir.r4b.model.Bundle();
        bundle.setType(org.hl7.fhir.r4b.model.Bundle.BundleType.COLLECTION);
        bundle.addEntry().setResource(new org.hl7.fhir.r4b.model.Observation().setId("#" + uuid));

        for (final boolean hoisting : List.of(true, false)) {
            final org.hl7.fhir.r4b.model.Bundle out = (org.hl7.fhir.r4b.model.Bundle) processor(hoisting)
                    .postProcess(bundle.copy(), context("R4B"), List.of(), null);
            Assert.assertEquals("hoisting " + hoisting, uuid,
                                out.getEntryFirstRep().getResource().getIdElement().getValue());
            Assert.assertEquals("hoisting " + hoisting, "urn:uuid:" + uuid, out.getEntryFirstRep().getFullUrl());
        }
    }

    @Test
    public void r5() {
        final String uuid = UUID.randomUUID().toString();
        final org.hl7.fhir.r5.model.Bundle bundle = new org.hl7.fhir.r5.model.Bundle();
        bundle.setType(org.hl7.fhir.r5.model.Bundle.BundleType.COLLECTION);
        bundle.addEntry().setResource(new org.hl7.fhir.r5.model.Observation().setId("#" + uuid));

        for (final boolean hoisting : List.of(true, false)) {
            final org.hl7.fhir.r5.model.Bundle out = (org.hl7.fhir.r5.model.Bundle) processor(hoisting)
                    .postProcess(bundle.copy(), context("R5"), List.of(), null);
            Assert.assertEquals("hoisting " + hoisting, uuid,
                                out.getEntryFirstRep().getResource().getIdElement().getValue());
            Assert.assertEquals("hoisting " + hoisting, "urn:uuid:" + uuid, out.getEntryFirstRep().getFullUrl());
        }
    }

    private static ToFhirPrePostProcessor processor(final boolean hoisting) {
        return new ToFhirPrePostProcessor(new FhirContextRegistry()) {
            @Override
            public boolean containedToSeparateEntries() {
                return hoisting;
            }
        };
    }

    private static IBaseBundle collectionWith(final org.hl7.fhir.r4.model.Resource resource) {
        final Bundle bundle = new Bundle();
        bundle.setType(Bundle.BundleType.COLLECTION);
        bundle.addEntry().setResource(resource);
        return bundle;
    }

    private static FhirConnectContext context(final String fhirVersion) {
        final String yaml = """
                grammar: FHIRConnect/v1.0.0
                type: context
                metadata:
                  name: entry-id-test
                  version: 0.0.1
                spec:
                  system: FHIR
                  version: %s
                context:
                  profile:
                    url: Bundle
                  template:
                    id: T
                  archetypes: []
                  start: x
                """.formatted(fhirVersion);
        try {
            return OpenFhirTestUtility.getYaml().readValue(yaml, FhirConnectContext.class);
        } catch (final Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
