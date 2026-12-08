package com.syntaric.openfhir.mapping.westa;

import ca.uhn.fhir.context.FhirContext;
import ca.uhn.fhir.util.FhirTerser;
import org.hl7.fhir.instance.model.api.IBase;
import org.hl7.fhir.instance.model.api.IBaseExtension;
import org.hl7.fhir.r4.model.Bundle;
import org.hl7.fhir.r4.model.Coding;
import org.hl7.fhir.r4.model.Observation;
import org.hl7.fhir.r4.model.Resource;
import org.junit.Assert;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * FHIR-side assertions that no openEHR path diff can make: a path diff compares flat paths, so it cannot
 * see an extension that went out with a url and no value, a resource that forgot to declare its profile, or a
 * coding that went out with system {@code local}. All three are asserted on every Bundle this suite produces.
 */
final class WestAFhirAssertions {

    /** The profile each Observation must declare, by its {@code code.coding.code}. */
    private static final Map<String, String> PROFILE_BY_CODE = Map.of(
            WestATemplates.NEWS2_TOTAL, WestATemplates.NEWS2_PROFILE,
            WestATemplates.TRIAGE, WestATemplates.TRIAGE_PROFILE,
            WestATemplates.DYSPNOEA_SCREENING, WestATemplates.WARNING_SYMPTOM_PROFILE);

    private WestAFhirAssertions() {
    }

    /**
     * Fails on any extension carrying neither a value nor sub-extensions. Such an extension is invalid FHIR
     * and completely invisible to a flat-path diff, which is why it gets its own assertion — it is what an
     * unguarded optional source produces.
     */
    static void assertNoValuelessExtensions(final String label, final Bundle bundle) {
        final FhirContext ctx = FhirContext.forR4();
        final FhirTerser terser = ctx.newTerser();
        final List<String> offenders = new ArrayList<>();
        for (final Bundle.BundleEntryComponent entry : bundle.getEntry()) {
            final Resource resource = entry.getResource();
            // the terser walks backbone elements too, so a component's extension is covered
            for (final IBase element : terser.getAllPopulatedChildElementsOfType(resource, IBase.class)) {
                if (element instanceof IBaseExtension<?, ?> extension) {
                    final boolean hasValue = extension.getValue() != null;
                    final boolean hasChildren = extension.getExtension() != null
                                                && !extension.getExtension().isEmpty();
                    if (!hasValue && !hasChildren) {
                        offenders.add(resource.fhirType() + " extension " + extension.getUrl());
                    }
                }
            }
        }
        Assert.assertTrue(label + ": " + offenders.size() + " url-only extension(s), which are invalid FHIR:\n    "
                          + String.join("\n    ", offenders), offenders.isEmpty());
    }

    /**
     * Every Observation declares the {@code meta.profile} its code implies. A missing profile means the
     * {@code metaProfile} manual did not fire, which would also make the entry unmatchable on the return leg,
     * since the root mapper discriminates its entries on {@code resource.meta.profile}.
     */
    static void assertDeclaredProfiles(final String label, final Bundle bundle) {
        final List<String> problems = new ArrayList<>();
        for (final Bundle.BundleEntryComponent entry : bundle.getEntry()) {
            if (!(entry.getResource() instanceof Observation observation)) {
                continue;
            }
            final String code = observation.getCode().getCoding().isEmpty()
                    ? null : observation.getCode().getCoding().get(0).getCode();
            final String expected = PROFILE_BY_CODE.get(code);
            if (expected == null) {
                problems.add("Observation with unexpected code " + code);
            } else if (!observation.getMeta().getProfile().stream()
                    .anyMatch(p -> expected.equals(p.getValue()))) {
                problems.add("Observation " + code + " declares " + observation.getMeta().getProfile()
                             + ", expected " + expected);
            }
        }
        Assert.assertTrue(label + ": " + problems.size() + " profile problem(s):\n    "
                          + String.join("\n    ", problems), problems.isEmpty());
    }

    /**
     * Fails on any Coding whose system is the literal {@code local}: the flat {@code |terminology} of an
     * at-code, which is not a resolvable system. Every at-coded value is either given a real system or
     * translated by the mappings' paired manuals; a {@code local} system means one of them did not fire.
     */
    static void assertNoLocalSystems(final String label, final Bundle bundle) {
        final FhirTerser terser = FhirContext.forR4().newTerser();
        final List<String> offenders = new ArrayList<>();
        for (final Bundle.BundleEntryComponent entry : bundle.getEntry()) {
            for (final Coding coding : terser.getAllPopulatedChildElementsOfType(entry.getResource(), Coding.class)) {
                if ("local".equals(coding.getSystem())) {
                    offenders.add(entry.getResource().fhirType() + " coding " + coding.getCode());
                }
            }
        }
        Assert.assertTrue(label + ": " + offenders.size() + " coding(s) with system 'local':\n    "
                          + String.join("\n    ", offenders), offenders.isEmpty());
    }

    /** All of the above, for the common case. */
    static void assertFhirSide(final String label, final Bundle bundle) {
        assertNoValuelessExtensions(label, bundle);
        assertDeclaredProfiles(label, bundle);
        assertNoLocalSystems(label, bundle);
    }
}
