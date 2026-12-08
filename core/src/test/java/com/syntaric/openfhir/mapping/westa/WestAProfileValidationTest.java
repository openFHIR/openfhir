package com.syntaric.openfhir.mapping.westa;

import ca.uhn.fhir.context.FhirContext;
import ca.uhn.fhir.context.support.DefaultProfileValidationSupport;
import ca.uhn.fhir.validation.FhirValidator;
import ca.uhn.fhir.validation.ResultSeverityEnum;
import ca.uhn.fhir.validation.SingleValidationMessage;
import ca.uhn.fhir.validation.ValidationResult;
import org.hl7.fhir.common.hapi.validation.support.CommonCodeSystemsTerminologyService;
import org.hl7.fhir.common.hapi.validation.support.InMemoryTerminologyServerValidationSupport;
import org.hl7.fhir.common.hapi.validation.support.NpmPackageValidationSupport;
import org.hl7.fhir.common.hapi.validation.support.SnapshotGeneratingValidationSupport;
import org.hl7.fhir.common.hapi.validation.support.ValidationSupportChain;
import org.hl7.fhir.common.hapi.validation.validator.FhirInstanceValidator;
import org.hl7.fhir.r4.model.Bundle;
import org.hl7.fhir.r4.model.Observation;
import org.hl7.fhir.r4.model.Resource;
import org.junit.Assert;
import org.junit.BeforeClass;
import org.junit.Test;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Validates every produced Observation against the WEST-A Triage IG
 * ({@code ig/packages/west-a.triage-0.1.0.tgz}, plus the Swedish and VGR base packages it depends on)
 * with the HAPI {@code FhirInstanceValidator}. This is what proves the mappings satisfy the profiles'
 * slicing, types and required bindings, which no openEHR-side path diff can see.
 * <p>
 * Errors that are <em>expected</em> are listed in {@link #ACCEPTED} with the reason. Anything else fails.
 * Warnings are printed but not enforced: offline, SNOMED CT codes cannot be validated against their
 * code system.
 * <p>
 * The warning-symptom screening Observation is excluded: the IG does not model coded warning symptoms
 * ("not modelled yet"), so it declares a project profile, not an IG one, and there is nothing to
 * validate it against. README gap W1 proposes it as an IG addition.
 */
public class WestAProfileValidationTest extends WestATestSupport {

    private static FhirValidator validator;

    private static final List<Pattern> ACCEPTED = List.of(
            // Offline validation: the Swedish SNOMED CT edition is not a resolvable code system here, so
            // every SNOMED coding reports "unknown code system". The codes themselves are asserted
            // against the IG's own profile patterns by WestABidirectionalTest.
            Pattern.compile("CodeSystem is unknown and can't be validated"),
            Pattern.compile("Unable to expand ValueSet because CodeSystem could not be found"),
            Pattern.compile("None of the codings provided are in the value set"),
            // README decision P1: the OPT carries no patient identifier and no encounter, so
            // subject (1..) and the mustSupport encounter/performer cannot be populated from this
            // template alone. The integration layer fills subject via `context.patient` on $tofhir.
            Pattern.compile("Observation\\.subject: minimum required = 1"),
            // Generated fixture only: the EHRbase example generator writes date-times without an offset.
            // The hand-authored compositions carry +01:00 and do conform.
            Pattern.compile("does not meet dateTime regex|If a date has a time, it must have a timezone"),
            // README gap T3: west-a-triage-observation requires component:chiefComplaint (1..1), bound to
            // west-a-chief-complaint-vs. WEST.opt has no chief-complaint element at all — the template
            // carries only the severity level — so no mapping can populate it and the triage Observation
            // cannot be made fully conformant from this template. It needs either an OPT change (a coded
            // chief complaint, ideally ADMIN_ENTRY.triage.v0's own 'Rationale' at0003, which this template
            // prunes) or the complaint supplied by the integration layer. Asked as open question 1.
            Pattern.compile("Observation\\.component: minimum required = 1"),
            Pattern.compile("Slice 'Observation\\.component:chiefComplaint': a matching slice is required"),
            // Generated fixture only, and a property of the fixture rather than of the mapping: the
            // EHRbase example generator populates every element the OPT allows, so it fills BOTH SpO2
            // scales (westa-obs-1: NEWS2 uses one or the other) and invents a total unrelated to the
            // sub-scores it also invented (westa-obs-2: the total is their sum). Both invariants hold on
            // the hand-authored compositions, which is where they are actually tested —
            // deterioratingRedConforms and wellGreenConforms do NOT accept these.
            Pattern.compile("Constraint failed: westa-obs-[12]:"));

    @BeforeClass
    public static void buildValidator() throws IOException {
        final FhirContext ctx = FhirContext.forR4();
        final NpmPackageValidationSupport ig = new NpmPackageValidationSupport(ctx);
        ig.loadPackageFromClasspath("classpath:/westa/ig/packages/west-a.triage-0.1.0.tgz");
        // the WEST-A profiles derive from these; without them the snapshots cannot be generated
        ig.loadPackageFromClasspath("classpath:/westa/ig/packages/hl7se.fhir.base-1.1.0.tgz");
        ig.loadPackageFromClasspath("classpath:/westa/ig/packages/se.vgregion.fhir.base-1.0.0.tgz");
        final ValidationSupportChain chain = new ValidationSupportChain(
                ig,
                new DefaultProfileValidationSupport(ctx),
                new InMemoryTerminologyServerValidationSupport(ctx),
                new CommonCodeSystemsTerminologyService(ctx),
                new SnapshotGeneratingValidationSupport(ctx));
        validator = ctx.newValidator();
        final FhirInstanceValidator module = new FhirInstanceValidator(chain);
        module.setErrorForUnknownProfiles(false);   // the project profiles are not in the IG package
        module.setNoTerminologyChecks(false);
        validator.registerValidatorModule(module);
    }

    @Test
    public void deterioratingRedConforms() {
        prepareWest();
        assertConforms("deteriorating_red", toFhirBundle(unmarshalFlat(
                readResource(WestATemplates.SYNTHETIC + "deteriorating_red.flat.json"))));
    }

    @Test
    public void wellGreenConforms() {
        prepareWest();
        assertConforms("well_green_scale2", toFhirBundle(unmarshalFlat(
                readResource(WestATemplates.SYNTHETIC + "well_green_scale2.flat.json"))));
    }

    @Test
    public void generatedFixtureConforms() {
        prepareWest();
        assertConforms("west.flat", toFhirBundle(unmarshalFlat(
                readResource(RESOURCES + WestATemplates.WEST_FLAT))), true);
    }

    /**
     * Validates each Observation that declares an IG profile, against that profile. The screening
     * Observation declares a project profile the IG has no definition for and is skipped.
     */
    private void assertConforms(final String label, final Bundle bundle) {
        assertConforms(label, bundle, false);
    }

    /**
     * @param generatedFixture true only for the EHRbase-generated fixture, which additionally violates the
     *                         two NEWS2 invariants for reasons that belong to the generator, not the mapping
     */
    private void assertConforms(final String label, final Bundle bundle, final boolean generatedFixture) {
        final List<String> unexpected = new ArrayList<>();
        final List<String> accepted = new ArrayList<>();
        final List<String> warnings = new ArrayList<>();
        int validated = 0;

        for (final Bundle.BundleEntryComponent entry : bundle.getEntry()) {
            final Resource resource = entry.getResource();
            if (!(resource instanceof Observation observation)) {
                continue;
            }
            final boolean igProfiled = observation.getMeta().getProfile().stream()
                    .anyMatch(p -> p.getValue() != null && p.getValue().startsWith(WestATemplates.IG_SD));
            if (!igProfiled) {
                continue;   // the warning-symptom screening: no IG profile exists (gap W1)
            }
            validated++;
            final ValidationResult result = validator.validateWithResult(resource);
            for (final SingleValidationMessage message : result.getMessages()) {
                final String text = message.getLocationString() + ": " + message.getMessage();
                if (message.getSeverity() == ResultSeverityEnum.ERROR
                    || message.getSeverity() == ResultSeverityEnum.FATAL) {
                    final boolean isGeneratorInvariant = text.contains("westa-obs-1:")
                                                         || text.contains("westa-obs-2:");
                    if (isGeneratorInvariant && !generatedFixture) {
                        unexpected.add(text);   // the hand-authored compositions must satisfy these
                    } else if (ACCEPTED.stream().anyMatch(p -> p.matcher(text).find())) {
                        accepted.add(text);
                    } else {
                        unexpected.add(text);
                    }
                } else if (message.getSeverity() == ResultSeverityEnum.WARNING) {
                    warnings.add(text);
                }
            }
        }
        Assert.assertTrue(label + ": nothing was validated — no Observation declared an IG profile",
                          validated > 0);
        if (!warnings.isEmpty()) {
            System.out.println(label + ": " + warnings.size() + " validation warning(s) (informational):");
            warnings.stream().distinct().forEach(w -> System.out.println("    " + w));
        }
        if (!accepted.isEmpty()) {
            System.out.println(label + ": " + accepted.size() + " accepted error(s), each a documented gap:");
            accepted.stream().distinct().forEach(a -> System.out.println("    " + a));
        }
        Assert.assertTrue(label + ": " + unexpected.size()
                          + " unexpected validation error(s) against the WEST-A IG:\n    "
                          + String.join("\n    ", unexpected), unexpected.isEmpty());
    }
}
