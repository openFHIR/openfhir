package com.syntaric.openfhir.mapping.kds.medikationseintrag;

import com.google.gson.JsonObject;
import com.syntaric.openfhir.mapping.kds.KdsGenericTest;
import com.syntaric.openfhir.operations.MappingIssueCollector;
import java.util.List;
import lombok.SneakyThrows;
import org.apache.commons.io.IOUtils;
import org.ehrbase.openehr.sdk.webtemplate.parser.OPTParser;
import org.junit.Assert;
import org.junit.Test;

/**
 * The {@code ratio_to_dosage} mapping code (MedicationStatement dosage) checks the administration rate's unit
 * against the units the template allows there, as {@code ratio_to_dosage_action} does (see the test of the same
 * name for medication administrations). The KDS template allows {@code l/h}, {@code ml/h}, {@code ml/s} and
 * {@code ml/min}.
 */
public class DosageRateUnitsFromTemplateTest extends KdsGenericTest {

    final String MODEL_MAPPINGS = "/kds/core";
    final String CONTEXT = "/kds/core/projects/org.highmed/KDS/medikationseintrag/KDS_medikationseintrag.context.yaml";
    final String OPT = "/kds/medikationseintrag/KDS_Medikationseintrag.opt";
    // 150 mL / 1 h
    final String ML_PER_HOUR = "/kds/medikationseintrag/toOpenEHR/input/MedicationStatement-mii-exa-test-data-patient-2-medstatement-5.json";
    // 450 mg / 1 h
    final String MG_PER_HOUR = "/kds/medikationseintrag/toOpenEHR/input/MedicationStatement-mii-exa-test-data-patient-2-medstatement-2.json";

    static final String RATE = "medikamentenliste/aussage_zur_medikamenteneinnahme:0/dosierung:0/verabreichungsrate/quantity_value";

    @SneakyThrows
    @Override
    public void prepareState() {
        context = getContext(CONTEXT);
        operationaltemplateSerialized = IOUtils.toString(this.getClass().getResourceAsStream(OPT));
        operationaltemplate = getOperationalTemplate();
        repo.initRepository(context, operationaltemplate, getClass().getResource(MODEL_MAPPINGS).getFile());
        webTemplate = new OPTParser(operationaltemplate).parse();
    }

    @Test
    public void rateInAUnitTheTemplateAllows_isMappedAsBefore() {
        final MappingIssueCollector issues = new MappingIssueCollector();
        final JsonObject flat = toOpenEhr.fhirToFlatJsonObject(context, getTestBundle(ML_PER_HOUR), webTemplate,
                issues);

        Assert.assertEquals(150.0, flat.getAsJsonPrimitive(RATE + "|magnitude").getAsDouble(), 0);
        Assert.assertEquals("ml/h", flat.getAsJsonPrimitive(RATE + "|unit").getAsString());
        Assert.assertTrue(rateWarnings(issues).toString(), rateWarnings(issues).isEmpty());
    }

    @Test
    public void rateInAUnitTheTemplateDoesNotAllow_isDroppedWithAWarning() {
        final MappingIssueCollector issues = new MappingIssueCollector();
        final JsonObject flat = toOpenEhr.fhirToFlatJsonObject(context, getTestBundle(MG_PER_HOUR), webTemplate,
                issues);

        Assert.assertFalse(flat.has(RATE + "|magnitude"));
        Assert.assertFalse(flat.has(RATE + "|unit"));

        final List<MappingIssueCollector.MappingIssue> warnings = rateWarnings(issues);
        Assert.assertEquals(issues.getIssues().toString(), 1, warnings.size());
        final String diagnostics = warnings.get(0).diagnostics();
        Assert.assertTrue(diagnostics, diagnostics.contains("'ratio_to_dosage'"));
        Assert.assertTrue(diagnostics, diagnostics.contains("'mg/h'"));
        Assert.assertTrue(diagnostics, diagnostics.contains(RATE));
    }

    private static List<MappingIssueCollector.MappingIssue> rateWarnings(final MappingIssueCollector issues) {
        return issues.getIssues().stream()
                .filter(issue -> issue.diagnostics() != null && issue.diagnostics().contains("administration rate"))
                .toList();
    }
}
