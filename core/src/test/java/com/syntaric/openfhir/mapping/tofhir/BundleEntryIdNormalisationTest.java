package com.syntaric.openfhir.mapping.tofhir;

import com.syntaric.openfhir.fc.schema.context.FhirConnectContext;
import com.syntaric.openfhir.producers.FhirContextRegistry;
import com.syntaric.openfhir.util.OpenFhirTestUtility;
import org.hl7.fhir.instance.model.api.IBaseBundle;
import org.hl7.fhir.r4.model.Bundle;
import org.hl7.fhir.r4.model.Observation;
import org.hl7.fhir.r4.model.Patient;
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

    /** Transaction and batch entries are addressed by request.url; a fullUrl there means something else. */
    @Test
    public void transactionAndBatchBundlesAreNotTouched() {
        for (final Bundle.BundleType type : List.of(Bundle.BundleType.TRANSACTION, Bundle.BundleType.BATCH)) {
            final String internalId = "#" + UUID.randomUUID();
            final Bundle bundle = new Bundle();
            bundle.setType(type);
            bundle.addEntry().setResource(new Patient().setId(internalId));

            final Bundle out = (Bundle) processor(false).postProcess(bundle, context("R4"), List.of(), null);

            Assert.assertEquals(type + " entry id", internalId,
                                out.getEntryFirstRep().getResource().getIdElement().getValue());
            Assert.assertNull(type + " entry fullUrl", out.getEntryFirstRep().getFullUrl());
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
