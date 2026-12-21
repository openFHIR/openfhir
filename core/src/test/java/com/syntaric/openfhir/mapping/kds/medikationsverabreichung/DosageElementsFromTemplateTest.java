package com.syntaric.openfhir.mapping.kds.medikationsverabreichung;

import com.google.gson.JsonObject;
import com.nedap.archie.rm.composition.Composition;
import com.google.gson.JsonParser;
import com.syntaric.openfhir.mapping.custommappings.DosageCustomMappings;
import com.syntaric.openfhir.mapping.helpers.DataWithIndex;
import com.syntaric.openfhir.mapping.helpers.MappingHelper;
import com.syntaric.openfhir.mapping.kds.KdsGenericTest;
import com.syntaric.openfhir.operations.MappingIssueCollector;
import java.util.List;
import lombok.SneakyThrows;
import org.apache.commons.io.IOUtils;
import org.ehrbase.openehr.sdk.serialisation.flatencoding.std.marshal.FlatJsonMarshaller;
import org.ehrbase.openehr.sdk.webtemplate.model.WebTemplate;
import org.ehrbase.openehr.sdk.webtemplate.model.WebTemplateNode;
import org.ehrbase.openehr.sdk.webtemplate.parser.OPTParser;
import org.hl7.fhir.r4.model.Bundle;
import org.hl7.fhir.r4.model.MedicationAdministration;
import org.hl7.fhir.r4.model.Quantity;
import org.hl7.fhir.r4.model.Ratio;
import org.junit.Assert;
import org.junit.Test;

/**
 * The {@code ratio_to_dosage_action} mapping code reads and writes the administration rate (at0134) and duration
 * (at0102) of CLUSTER.dosage.v2. Which flat ids those elements have is the template's to say: a German template
 * names them {@code verabreichungsrate} and {@code verabreichungsdauer}, an English one {@code administration_rate}
 * and {@code administration_duration}. They are found by their archetype node ids.
 *
 * <p>The English template is simulated: the KDS template, parsed, with those elements renamed as the English
 * templates (IPS, SRC Infonet) name them. Mappings, flat format and composition all follow the renamed template.
 */
public class DosageElementsFromTemplateTest extends KdsGenericTest {

    final String MODEL_MAPPINGS = "/kds/core";
    final String CONTEXT = "/kds/core/projects/org.highmed/KDS/medikationsverabreichung/KDS_medikationsverabreichung.context.yaml";
    final String OPT = "/kds/medikationsverabreichung/KDS_Medikamentenverabreichungen.opt";
    final String INPUT = "/kds/medikationsverabreichung/toOpenEHR/input/MedicationAdministration-mii-exa-test-data-patient-2-medadmin-2.json";

    static final String CLUSTER = "kds_medikamentenverabreichungen/arzneimittelanwendung:0/dosierung";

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
    public void toOpenEhr_writesToTheElementsTheTemplateNames() {
        final WebTemplate english = englishTemplate();
        final MappingIssueCollector issues = new MappingIssueCollector();

        final JsonObject flat = toOpenEhr.fhirToFlatJsonObject(context, millilitrePerHourBundle(), english, issues);

        Assert.assertEquals(flat.toString(), 450.0,
                flat.getAsJsonPrimitive(CLUSTER + "/administration_rate/quantity_value|magnitude").getAsDouble(), 0);
        Assert.assertEquals("ml/h",
                flat.getAsJsonPrimitive(CLUSTER + "/administration_rate/quantity_value|unit").getAsString());
        Assert.assertEquals(1,
                flat.getAsJsonPrimitive(CLUSTER + "/administration_duration/duration_value|hour").getAsInt());
        Assert.assertTrue(flat.toString(), flat.keySet().stream()
                .noneMatch(key -> key.contains("verabreichungsrate") || key.contains("verabreichungsdauer")));
        Assert.assertTrue(dosageWarnings(issues).toString(), dosageWarnings(issues).isEmpty());
    }

    /**
     * Before the elements were found by node id, the duration went to {@code verabreichungsdauer} in any template,
     * which an English template does not have: the whole composition failed ("Could not consume Parts").
     */
    @Test
    public void toOpenEhr_buildsTheCompositionOfAnEnglishTemplate() {
        final WebTemplate english = englishTemplate();

        final Composition composition = toOpenEhr.fhirToCompositionRm(context, millilitrePerHourBundle(), english,
                new MappingIssueCollector());

        Assert.assertNotNull(composition);
    }

    /**
     * To FHIR, the mapping code reads the rate and duration from the elements the template names, so a composition
     * of the English template gives the same rateRatio as one of the German template.
     *
     * <p>The mapping code is called directly, on the flat form of the composition, as the engine calls it: the
     * engine does not yet put the Ratio it returns on {@code Dosage.rate} (the KDS toFHIR fixtures have their
     * rateRatio commented out for that reason), so a full round trip cannot show it.
     */
    @Test
    public void toFhir_readsTheElementsTheTemplateNames() {
        final Ratio german = rateRatioReadBack(webTemplate, webTemplate);
        final WebTemplate english = englishTemplate();
        final Ratio fromEnglish = rateRatioReadBack(english, english);

        Assert.assertNotNull(german);
        Assert.assertEquals(0, german.getNumerator().getValue().compareTo(new java.math.BigDecimal("450.0")));
        Assert.assertEquals(0, german.getDenominator().getValue().compareTo(java.math.BigDecimal.ONE));
        Assert.assertEquals("h", german.getDenominator().getCode());
        Assert.assertNotNull(fromEnglish);
        assertSameQuantity(german.getNumerator(), fromEnglish.getNumerator());
        assertSameQuantity(german.getDenominator(), fromEnglish.getDenominator());
    }

    /**
     * Without a template (the Java API overload without one), the KDS flat ids are read, as before.
     */
    @Test
    public void toFhir_withoutATemplate_readsTheKdsIds() {
        final Ratio withTemplate = rateRatioReadBack(webTemplate, webTemplate);
        final Ratio withoutTemplate = rateRatioReadBack(webTemplate, null);

        Assert.assertNotNull(withoutTemplate);
        assertSameQuantity(withTemplate.getNumerator(), withoutTemplate.getNumerator());
        assertSameQuantity(withTemplate.getDenominator(), withoutTemplate.getDenominator());
    }

    /**
     * A template without the duration element: the duration is not written (writing it would make the whole
     * composition fail), a warning says so, and the rate and the rest are still mapped.
     */
    @Test
    public void durationElementMissingFromTheTemplate_isDroppedWithAWarning() {
        removeDosageElement(webTemplate, "at0102");
        final MappingIssueCollector issues = new MappingIssueCollector();

        final JsonObject flat = toOpenEhr.fhirToFlatJsonObject(context, millilitrePerHourBundle(), webTemplate,
                issues);

        Assert.assertEquals(450.0,
                flat.getAsJsonPrimitive(CLUSTER + "/verabreichungsrate/quantity_value|magnitude").getAsDouble(), 0);
        Assert.assertTrue(flat.toString(), flat.keySet().stream().noneMatch(key -> key.contains("verabreichungsdauer")));
        final List<MappingIssueCollector.MappingIssue> warnings = dosageWarnings(issues);
        Assert.assertEquals(issues.getIssues().toString(), 1, warnings.size());
        Assert.assertTrue(warnings.get(0).diagnostics(), warnings.get(0).diagnostics().contains("administration duration"));
        Assert.assertTrue(warnings.get(0).diagnostics(), warnings.get(0).diagnostics().contains("at0102"));

        Assert.assertNotNull(toOpenEhr.fhirToCompositionRm(context, millilitrePerHourBundle(), webTemplate,
                new MappingIssueCollector()));
    }

    /**
     * The fixture mapped to a composition of {@code writtenWith}, then read back by the mapping code with the
     * template {@code readWith}.
     */
    private Ratio rateRatioReadBack(final WebTemplate writtenWith, final WebTemplate readWith) {
        final Composition composition = toOpenEhr.fhirToCompositionRm(context, millilitrePerHourBundle(),
                writtenWith, new MappingIssueCollector());
        final JsonObject flat = JsonParser.parseString(new FlatJsonMarshaller().toFlatJson(composition, writtenWith))
                .getAsJsonObject();
        final MappingHelper helper = new MappingHelper();
        helper.setProgrammedMapping("ratio_to_dosage_action");
        final String cluster = "kds_medikamentenverabreichungen/arzneimittelanwendung[n]/dosierung";
        final DataWithIndex read = new DosageCustomMappings().applyOpenEhrToFhirMapping(helper, List.of(cluster),
                flat, -1, cluster, "MedicationAdministration", "rate", openFhirStringUtils, openFhirMapperUtils,
                new MappingIssueCollector(), readWith);
        return read == null || !(read.getData() instanceof Ratio ratio) ? null : ratio;
    }

    private static void assertSameQuantity(final Quantity expected, final Quantity actual) {
        Assert.assertEquals(0, expected.getValue().compareTo(actual.getValue()));
        Assert.assertEquals(expected.getUnit(), actual.getUnit());
        Assert.assertEquals(expected.getCode(), actual.getCode());
        Assert.assertEquals(expected.getSystem(), actual.getSystem());
    }

    /**
     * The fixture's MedicationAdministration with its rate in mL: 450 mL / 1 h.
     */
    private Bundle millilitrePerHourBundle() {
        final Bundle bundle = getTestBundle(INPUT);
        final MedicationAdministration administration = bundle.getEntry().stream()
                .map(Bundle.BundleEntryComponent::getResource)
                .filter(MedicationAdministration.class::isInstance)
                .map(MedicationAdministration.class::cast)
                .findFirst()
                .orElseThrow(() -> new AssertionError("fixture carries no MedicationAdministration"));
        final Quantity numerator = administration.getDosage().getRateRatio().getNumerator();
        numerator.setCode("mL");
        numerator.setUnit("mL");
        return bundle;
    }

    /**
     * The KDS template, parsed again, with the dosage elements named as the English templates name them.
     */
    private WebTemplate englishTemplate() {
        final WebTemplate english = new OPTParser(operationaltemplate).parse();
        dosageElement(english, "at0134").setId("administration_rate");
        dosageElement(english, "at0102").setId("administration_duration");
        dosageElement(english, "at0144").setId("dose");
        return english;
    }

    private static WebTemplateNode dosageElement(final WebTemplate template, final String nodeId) {
        final List<WebTemplateNode> elements = template.getTree().findMatching(
                n -> "ELEMENT".equals(n.getRmType())
                        && n.getAqlPath().contains("openEHR-EHR-CLUSTER.dosage.v2")
                        && n.getAqlPath().endsWith("/items[" + nodeId + "]"));
        Assert.assertEquals(nodeId, 1, elements.size());
        return elements.get(0);
    }

    private static void removeDosageElement(final WebTemplate template, final String nodeId) {
        final WebTemplateNode element = dosageElement(template, nodeId);
        final List<WebTemplateNode> parents = template.getTree().findMatching(
                n -> n.getChildren().stream().anyMatch(c -> c == element));
        Assert.assertEquals(1, parents.size());
        Assert.assertTrue(parents.get(0).getChildren().removeIf(c -> c == element));
    }

    private static List<MappingIssueCollector.MappingIssue> dosageWarnings(final MappingIssueCollector issues) {
        return issues.getIssues().stream()
                .filter(issue -> issue.diagnostics() != null && issue.diagnostics().contains("administration"))
                .toList();
    }
}
