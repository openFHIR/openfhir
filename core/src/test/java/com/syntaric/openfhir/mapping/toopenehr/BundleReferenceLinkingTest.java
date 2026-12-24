package com.syntaric.openfhir.mapping.toopenehr;

import ca.uhn.fhir.context.FhirContext;
import ca.uhn.fhir.util.BundleBuilder;
import com.syntaric.openfhir.fc.schema.Spec;
import com.syntaric.openfhir.producers.FhirContextRegistry;
import org.hl7.fhir.instance.model.api.IAnyResource;
import org.hl7.fhir.instance.model.api.IBase;
import org.hl7.fhir.instance.model.api.IBaseReference;
import org.hl7.fhir.instance.model.api.IBaseResource;
import org.hl7.fhir.r4.model.Bundle;
import org.hl7.fhir.r4.model.Observation;
import org.hl7.fhir.r4.model.Patient;
import org.hl7.fhir.r4.model.Reference;
import org.junit.Assert;
import org.junit.Test;

import java.util.List;
import java.util.UUID;

/**
 * {@code resolve()} only follows a Reference whose resource is set, so before mapping a Bundle to openEHR each
 * reference is linked to the entry it points at. Inside a Bundle a reference points at an entry's {@code fullUrl}
 * (FHIR, Bundle "Resolving references in Bundles"); the resource's own id, when it has one, is the bare id.
 */
public class BundleReferenceLinkingTest {

    @Test
    public void aUrnUuidReferenceIsLinkedToTheEntryWithThatFullUrl() {
        final String id = UUID.randomUUID().toString();
        final Patient patient = new Patient();
        patient.setId(id);
        final Observation observation = new Observation();
        observation.setSubject(new Reference("urn:uuid:" + id));
        final Bundle bundle = new Bundle();
        bundle.addEntry().setResource(observation).setFullUrl("urn:uuid:" + UUID.randomUUID());
        bundle.addEntry().setResource(patient).setFullUrl("urn:uuid:" + id);

        new ToOpenEhrPrePostProcessor(new FhirContextRegistry()).preProcess(null, bundle);

        Assert.assertSame(patient, observation.getSubject().getResource());
    }

    /** When one entry's id and another entry's fullUrl both equal the reference, the fullUrl wins. */
    @Test
    public void aFullUrlMatchWinsOverAnIdMatch() {
        final String reference = "urn:uuid:" + UUID.randomUUID();
        final Patient byId = new Patient();
        byId.setId(reference);
        final Patient byFullUrl = new Patient();
        final Observation observation = new Observation();
        observation.setSubject(new Reference(reference));
        final Bundle bundle = new Bundle();
        bundle.addEntry().setResource(observation);
        bundle.addEntry().setResource(byId).setFullUrl("urn:uuid:" + UUID.randomUUID());
        bundle.addEntry().setResource(byFullUrl).setFullUrl(reference);

        new ToOpenEhrPrePostProcessor(new FhirContextRegistry()).preProcess(null, bundle);

        Assert.assertSame(byFullUrl, observation.getSubject().getResource());
    }

    /** As before: a reference equal to an entry resource's id is linked too. */
    @Test
    public void aReferenceEqualToAResourceIdIsStillLinked() {
        final Patient patient = new Patient();
        patient.setId("Patient/p1");
        final Observation observation = new Observation();
        observation.setSubject(new Reference("Patient/p1"));
        final Bundle bundle = new Bundle();
        bundle.addEntry().setResource(observation);
        bundle.addEntry().setResource(patient);

        new ToOpenEhrPrePostProcessor(new FhirContextRegistry()).preProcess(null, bundle);

        Assert.assertSame(patient, observation.getSubject().getResource());
    }

    /** On every FHIR version (#188), so that resolve() finds it: by fullUrl, and by id with and without a '#'. */
    @Test
    public void referencesAreLinkedOnEveryFhirVersion() {
        final FhirContextRegistry registry = new FhirContextRegistry();
        for (final Spec.Version version : Spec.Version.values()) {
            final FhirContext ctx = registry.getContext(version);
            for (final String reference : new String[]{"urn:uuid:p1", "Patient/p1", "#Patient/p1"}) {
                final IBaseResource patient = ctx.newJsonParser().parseResource("{\"resourceType\": \"Patient\"}");
                patient.setId("Patient/p1");
                final IBaseResource observation = ctx.newJsonParser().parseResource(
                        "{\"resourceType\": \"Observation\", \"subject\": {\"reference\": \"" + reference + "\"}}");
                final BundleBuilder bundle = new BundleBuilder(ctx);
                bundle.addToEntry(bundle.addEntry(), "resource", observation);
                bundle.addEntry(); // an entry without a resource, as in a transaction's DELETE
                final IBase patientEntry = bundle.addEntry();
                bundle.addToEntry(patientEntry, "fullUrl", bundle.newPrimitive("uri", "urn:uuid:p1"));
                bundle.addToEntry(patientEntry, "resource", patient);

                new ToOpenEhrPrePostProcessor(registry).preProcess(null, (IAnyResource) bundle.getBundle());

                final IBaseReference subject = ctx.newTerser()
                        .getAllPopulatedChildElementsOfType(observation, IBaseReference.class).get(0);
                Assert.assertSame(version + " " + reference, patient, subject.getResource());
                Assert.assertEquals("resolve() on " + version + " " + reference, List.of(patient),
                        registry.getFhirPath(version).evaluate(observation, "subject.resolve()", IBase.class));
            }
        }
    }
}
