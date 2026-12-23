package com.syntaric.openfhir.producers;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import ca.uhn.fhir.context.support.IValidationSupport;
import ca.uhn.fhir.fhirpath.IFhirPath;
import com.syntaric.openfhir.fc.schema.Spec;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.hl7.fhir.instance.model.api.IBase;
import org.hl7.fhir.instance.model.api.IBaseResource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * Building a FHIRPath engine parses every StructureDefinition of its FHIR version. A cold instance hit by a burst
 * of concurrent requests must build it once and share it, not once per request thread — the latter ran a 2 GB heap
 * out of memory under 200 concurrent users.
 */
class FhirContextRegistryTest {

    /**
     * HAPI's own default for R5 needs hapi-fhir-validation, which is on the classpath of the tests but not of the
     * engine, so with it every R5 test passes and the engine fails.
     */
    @Test
    void r5DoesNotUseTheDefaultThatOnlyWorksInTests() {
        final IValidationSupport support = new FhirContextRegistry().getContext(Spec.Version.R5).getValidationSupport();

        assertInstanceOf(R5StructureDefinitions.class, support);
        assertNotNull(support.fetchStructureDefinition("http://hl7.org/fhir/StructureDefinition/Observation|5.0.0"));
    }

    /** From R4 on, a cast needs the version's StructureDefinitions: without them the type is not valid (HAPI-2154). */
    @ParameterizedTest
    @EnumSource(Spec.Version.class)
    void castsAreEvaluatedOnEveryVersion(final Spec.Version version) {
        final FhirContextRegistry registry = new FhirContextRegistry();
        final IBaseResource observation = registry.getContext(version).newJsonParser().parseResource("""
                {"resourceType": "Observation", "subject": {"display": "Ana"}, "valueQuantity": {"value": 5}}""");
        final IFhirPath fhirPath = registry.getFhirPath(version);

        assertEquals(1, fhirPath.evaluate(observation, "value.as(Quantity)", IBase.class).size());
        assertEquals(0, fhirPath.evaluate(observation, "value.as(CodeableConcept)", IBase.class).size());
        assertEquals(1, fhirPath.evaluate(observation, "subject.as(Reference)", IBase.class).size());
    }

    @Test
    void concurrentFirstAccess_buildsOneSharedEngine() throws Exception {
        final FhirContextRegistry registry = new FhirContextRegistry();
        final int threads = 16;
        final CountDownLatch start = new CountDownLatch(1);
        final ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            final List<Future<IFhirPath>> results = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                results.add(pool.submit(() -> {
                    start.await();
                    return registry.getDefaultFhirPath();
                }));
            }
            start.countDown();

            final Set<IFhirPath> distinct = ConcurrentHashMap.newKeySet();
            for (final Future<IFhirPath> result : results) {
                distinct.add(result.get());
            }
            assertEquals(1, distinct.size());
        } finally {
            pool.shutdownNow();
        }
    }
}
