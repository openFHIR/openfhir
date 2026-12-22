package com.syntaric.openfhir.mapping.toopenehr;

import com.syntaric.openfhir.producers.FhirContextRegistry;
import org.hl7.fhir.r4.model.Bundle;
import org.hl7.fhir.r4.model.Observation;
import org.hl7.fhir.r4.model.Patient;
import org.hl7.fhir.r4.model.Reference;
import org.junit.Assert;
import org.junit.Test;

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
}
