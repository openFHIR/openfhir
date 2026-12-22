package com.syntaric.openfhir.mapping.ips;

import com.google.gson.JsonObject;
import com.nedap.archie.rm.composition.Composition;
import com.syntaric.openfhir.mapping.GenericTest;
import lombok.SneakyThrows;
import org.apache.commons.io.IOUtils;
import org.ehrbase.openehr.sdk.serialisation.flatencoding.std.umarshal.FlatJsonUnmarshaller;
import org.ehrbase.openehr.sdk.webtemplate.parser.OPTParser;
import org.hl7.fhir.r4.model.Bundle;
import org.hl7.fhir.r4.model.Composition.SectionComponent;
import org.junit.Assert;
import org.junit.Test;

import java.util.List;

/**
 * The display of a section's "nilknown" empty reason is the section's global exclusion statement
 * ({@code items[openEHR-EHR-EVALUATION.exclusion_global.v1]/data[at0001]/items[at0002]}, written from the section),
 * in both directions; not the absence statement of the same section, nor a node of another section.
 */
public class IpsSectionExclusionDisplayTest extends GenericTest {

    private static final String ALLERGIES_LOINC = "48765-2";
    private static final String ALLERGIES = "international_patient_summary/allergies_and_intolerances/";
    private static final String GLOBAL_EXCLUSION =
            ALLERGIES + "exclusion_-_global/global_exclusion_of_adverse_reactions";

    @SneakyThrows
    @Override
    protected void prepareState() {
        context = getContext("/ips/ips.context.yml");
        operationaltemplateSerialized = IOUtils.toString(this.getClass().getResourceAsStream(
                "/ips/International Patient Summary.opt"));
        operationaltemplate = getOperationalTemplate();
        repo.initRepository(context, operationaltemplate, getClass().getResource("/ips/").getFile());
        webTemplate = new OPTParser(operationaltemplate).parse();
    }

    @Test
    public void toFhir_emptyReasonDisplay_isTheGlobalExclusionStatement() {
        final SectionComponent allergies = allergiesSection(toFhir());

        Assert.assertEquals("nilknown", allergies.getEmptyReason().getCodingFirstRep().getCode());
        // ips.flat.json: GLOBAL_EXCLUSION = "No known allergies"; the section has no absence statement
        Assert.assertEquals("No known allergies", allergies.getEmptyReason().getCodingFirstRep().getDisplay());
    }

    @Test
    public void toOpenEhr_emptyReasonDisplay_isWrittenToTheGlobalExclusionStatement() {
        final Bundle bundle = toFhir();
        final SectionComponent allergies = allergiesSection(bundle);
        // only the display carries the statement, so the flat value can only come from it
        allergies.getEmptyReason().setText(null);
        allergies.getEmptyReason().getCodingFirstRep().setDisplay("Display of the exclusion");

        final JsonObject flat = toOpenEhr.fhirToFlatJsonObject(context, bundle, webTemplate);

        Assert.assertEquals("Display of the exclusion",
                            flat.has(GLOBAL_EXCLUSION) ? flat.get(GLOBAL_EXCLUSION).getAsString() : null);
        Assert.assertFalse(flat.keySet().stream().anyMatch(k -> k.startsWith(ALLERGIES + "absence")));
    }

    private Bundle toFhir() {
        final Composition composition = new FlatJsonUnmarshaller().unmarshal(getFlat("/ips/ips.flat.json"),
                                                                             webTemplate);
        return (Bundle) toFhir.compositionsToFhir(context, List.of(composition), webTemplate);
    }

    private static SectionComponent allergiesSection(final Bundle bundle) {
        final org.hl7.fhir.r4.model.Composition composition =
                (org.hl7.fhir.r4.model.Composition) bundle.getEntryFirstRep().getResource();
        return composition.getSection().stream()
                .filter(s -> s.getCode().getCoding().stream().anyMatch(c -> ALLERGIES_LOINC.equals(c.getCode())))
                .findFirst()
                .orElseThrow(() -> new AssertionError("Allergies and Intolerances section not found"));
    }
}
