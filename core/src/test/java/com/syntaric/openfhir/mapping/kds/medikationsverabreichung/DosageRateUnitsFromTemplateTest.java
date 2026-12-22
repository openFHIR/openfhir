package com.syntaric.openfhir.mapping.kds.medikationsverabreichung;

import com.google.gson.JsonObject;
import com.syntaric.openfhir.OpenFhirMappingContext;
import com.syntaric.openfhir.fc.schema.Spec;
import com.syntaric.openfhir.mapping.custommappings.CustomMappingRegistry;
import com.syntaric.openfhir.mapping.helpers.CodedTextPreferredTerms;
import com.syntaric.openfhir.mapping.helpers.MappingHelper;
import com.syntaric.openfhir.mapping.kds.KdsGenericTest;
import com.syntaric.openfhir.mapping.toopenehr.ToOpenEhrMappingEngine;
import com.syntaric.openfhir.mapping.toopenehr.ToOpenEhrNullFlavour;
import com.syntaric.openfhir.operations.MappingIssueCollector;
import com.syntaric.openfhir.producers.FhirContextRegistry;
import com.syntaric.openfhir.terminology.NoOpTerminologyTranslator;
import com.syntaric.openfhir.util.FhirConditionEvaluator;
import com.syntaric.openfhir.util.NoOpPrePostOpenEhrPopulator;
import com.syntaric.openfhir.util.OpenEhrPopulator;
import java.util.HashMap;
import java.util.List;
import lombok.SneakyThrows;
import org.apache.commons.io.IOUtils;
import org.ehrbase.openehr.sdk.webtemplate.model.WebTemplate;
import org.ehrbase.openehr.sdk.webtemplate.model.WebTemplateInput;
import org.ehrbase.openehr.sdk.webtemplate.model.WebTemplateInputValue;
import org.ehrbase.openehr.sdk.webtemplate.model.WebTemplateNode;
import org.ehrbase.openehr.sdk.webtemplate.parser.OPTParser;
import org.hl7.fhir.r4.model.Bundle;
import org.hl7.fhir.r4.model.MedicationAdministration;
import org.hl7.fhir.r4.model.Quantity;
import org.junit.Assert;
import org.junit.Test;

/**
 * The {@code ratio_to_dosage_action} mapping code turns a FHIR rateRatio into the administration rate (at0134,
 * a DV_QUANTITY) and duration of CLUSTER.dosage.v2. Which units the rate may carry is the template's to say: the
 * units constraint of that DV_QUANTITY node, any unit when it has none. A rate in a unit the template does not
 * allow is converted (UCUM) to one it does; when there is none it converts to, it is not written, and the outcome
 * says so.
 *
 * <p>The KDS template allows {@code l/h}, {@code ml/h}, {@code ml/s} and {@code ml/min} there. The fixture's
 * rate is 450 mg / 1 h, i.e. {@code mg/h}.
 */
public class DosageRateUnitsFromTemplateTest extends KdsGenericTest {

    final String MODEL_MAPPINGS = "/kds/core";
    final String CONTEXT = "/kds/core/projects/org.highmed/KDS/medikationsverabreichung/KDS_medikationsverabreichung.context.yaml";
    final String OPT = "/kds/medikationsverabreichung/KDS_Medikamentenverabreichungen.opt";
    final String INPUT = "/kds/medikationsverabreichung/toOpenEHR/input/MedicationAdministration-mii-exa-test-data-patient-2-medadmin-2.json";

    static final String RATE = "kds_medikamentenverabreichungen/arzneimittelanwendung:0/dosierung/verabreichungsrate/quantity_value";
    static final String DURATION = "kds_medikamentenverabreichungen/arzneimittelanwendung:0/dosierung/verabreichungsdauer/duration_value|hour";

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
        final Bundle bundle = getTestBundle(INPUT);
        setRateNumeratorUnit(bundle, "mL"); // 450 mL / 1 h -> ml/h, one of the template's units

        final MappingIssueCollector issues = new MappingIssueCollector();
        final JsonObject flat = toOpenEhr.fhirToFlatJsonObject(context, bundle, webTemplate, issues);

        Assert.assertEquals(450.0, flat.getAsJsonPrimitive(RATE + "|magnitude").getAsDouble(), 0);
        Assert.assertEquals("ml/h", flat.getAsJsonPrimitive(RATE + "|unit").getAsString());
        Assert.assertEquals(1, flat.getAsJsonPrimitive(DURATION).getAsInt());
        Assert.assertTrue(rateWarnings(issues).toString(), rateWarnings(issues).isEmpty());
    }

    @Test
    public void rateInAUnitTheTemplateDoesNotAllow_isDroppedWithAWarning() {
        final MappingIssueCollector issues = new MappingIssueCollector();
        final JsonObject flat = toOpenEhr.fhirToFlatJsonObject(context, getTestBundle(INPUT), webTemplate, issues);

        Assert.assertFalse(flat.has(RATE + "|magnitude"));
        Assert.assertFalse(flat.has(RATE + "|unit"));
        // the duration is still mapped
        Assert.assertEquals(1, flat.getAsJsonPrimitive(DURATION).getAsInt());

        final List<MappingIssueCollector.MappingIssue> warnings = rateWarnings(issues);
        Assert.assertEquals(issues.getIssues().toString(), 1, warnings.size());
        final String diagnostics = warnings.get(0).diagnostics();
        Assert.assertEquals(MappingIssueCollector.SEVERITY_WARNING, warnings.get(0).severity());
        Assert.assertEquals(MappingIssueCollector.CODE_INCOMPLETE, warnings.get(0).code());
        Assert.assertTrue(diagnostics, diagnostics.contains("'mg/h'"));
        Assert.assertTrue(diagnostics, diagnostics.contains("ratio_to_dosage_action"));
        Assert.assertTrue(diagnostics, diagnostics.contains("ml/h"));
    }

    @Test
    public void rateInAUnitTheTemplateWasChangedToAllow_isMapped() {
        final WebTemplateInputValue mgPerHour = new WebTemplateInputValue();
        mgPerHour.setValue("mg/h");
        mgPerHour.setLabel("mg/h");
        rateUnitInput().getList().add(mgPerHour);

        final MappingIssueCollector issues = new MappingIssueCollector();
        final JsonObject flat = toOpenEhr.fhirToFlatJsonObject(context, getTestBundle(INPUT), webTemplate, issues);

        Assert.assertEquals(450.0, flat.getAsJsonPrimitive(RATE + "|magnitude").getAsDouble(), 0);
        Assert.assertEquals("mg/h", flat.getAsJsonPrimitive(RATE + "|unit").getAsString());
        Assert.assertTrue(rateWarnings(issues).toString(), rateWarnings(issues).isEmpty());
    }

    @Test
    public void rateNodeWithoutAUnitsConstraint_acceptsAnyUnit() {
        rateUnitInput().getList().clear();

        final MappingIssueCollector issues = new MappingIssueCollector();
        final JsonObject flat = toOpenEhr.fhirToFlatJsonObject(context, getTestBundle(INPUT), webTemplate, issues);

        Assert.assertEquals(450.0, flat.getAsJsonPrimitive(RATE + "|magnitude").getAsDouble(), 0);
        Assert.assertEquals("mg/h", flat.getAsJsonPrimitive(RATE + "|unit").getAsString());
        Assert.assertTrue(rateWarnings(issues).toString(), rateWarnings(issues).isEmpty());
    }

    /**
     * Without a units constraint the unit is written as FHIR sends it: it is not lowercased.
     */
    @Test
    public void rateNodeWithoutAUnitsConstraint_keepsTheUnitAsSent() {
        rateUnitInput().getList().clear();
        final Bundle bundle = getTestBundle(INPUT);
        setRateNumeratorUnit(bundle, "mL");

        final MappingIssueCollector issues = new MappingIssueCollector();
        final JsonObject flat = toOpenEhr.fhirToFlatJsonObject(context, bundle, webTemplate, issues);

        Assert.assertEquals("mL/h", flat.getAsJsonPrimitive(RATE + "|unit").getAsString());
        Assert.assertTrue(rateWarnings(issues).toString(), rateWarnings(issues).isEmpty());
    }

    /**
     * UCUM is case-sensitive: {@code Mg} is megagram, not milligram, so {@code Mg/h} is not the template's
     * {@code mg/h} spelled differently. It is converted to it, like any other unit of the same kind.
     */
    @Test
    public void unitsDifferingInCaseOtherThanTheLitre_areDifferentUnits() {
        restrictRateUnitsTo("mg/h");
        final Bundle bundle = getTestBundle(INPUT);
        setRateNumeratorUnit(bundle, "Mg"); // 450 Mg / 1 h

        final MappingIssueCollector issues = new MappingIssueCollector();
        final JsonObject flat = toOpenEhr.fhirToFlatJsonObject(context, bundle, webTemplate, issues);

        Assert.assertEquals("mg/h", flat.getAsJsonPrimitive(RATE + "|unit").getAsString());
        Assert.assertEquals(4.5e11, flat.getAsJsonPrimitive(RATE + "|magnitude").getAsDouble(), 0);
        Assert.assertTrue(rateWarnings(issues).toString(), rateWarnings(issues).isEmpty());
    }

    /**
     * A rate in a unit the template does not allow is converted to the first unit the template allows that measures
     * the same thing: 450 mL / 1 h is 0.45 l/h.
     */
    @Test
    public void rateInAUnitTheTemplateDoesNotAllow_isConvertedToOneItDoes() {
        restrictRateUnitsTo("l/h");
        final Bundle bundle = getTestBundle(INPUT);
        setRateNumeratorUnit(bundle, "mL");

        final MappingIssueCollector issues = new MappingIssueCollector();
        final JsonObject flat = toOpenEhr.fhirToFlatJsonObject(context, bundle, webTemplate, issues);

        Assert.assertEquals("l/h", flat.getAsJsonPrimitive(RATE + "|unit").getAsString());
        Assert.assertEquals(0.45, flat.getAsJsonPrimitive(RATE + "|magnitude").getAsDouble(), 1e-12);
        Assert.assertEquals(1, flat.getAsJsonPrimitive(DURATION).getAsInt());
        Assert.assertTrue(rateWarnings(issues).toString(), rateWarnings(issues).isEmpty());
    }

    /**
     * The time part converts too: 450 mL over 30 min is 15 mL/min, written as 900 ml/h when the template allows
     * only that. The duration is still the 30 minutes that were sent.
     */
    @Test
    public void rateOverATimeTheTemplateDoesNotAllow_isConvertedToOneItDoes() {
        restrictRateUnitsTo("ml/h");
        final Bundle bundle = getTestBundle(INPUT);
        setRateNumeratorUnit(bundle, "mL");
        final Quantity denominator = administration(bundle).getDosage().getRateRatio().getDenominator();
        denominator.setValue(30);
        denominator.setCode("min");
        denominator.setUnit("min");

        final MappingIssueCollector issues = new MappingIssueCollector();
        final JsonObject flat = toOpenEhr.fhirToFlatJsonObject(context, bundle, webTemplate, issues);

        Assert.assertEquals("ml/h", flat.getAsJsonPrimitive(RATE + "|unit").getAsString());
        Assert.assertEquals(900.0, flat.getAsJsonPrimitive(RATE + "|magnitude").getAsDouble(), 1e-9);
        Assert.assertEquals(30, flat.getAsJsonPrimitive(
                "kds_medikamentenverabreichungen/arzneimittelanwendung:0/dosierung/verabreichungsdauer/duration_value|minute")
                .getAsInt());
        Assert.assertTrue(rateWarnings(issues).toString(), rateWarnings(issues).isEmpty());
    }

    /**
     * Of the template's units, the one that is the same unit spelled differently wins over a conversion: with
     * {@code l/h} listed first, {@code mL/h} is still written as 450 {@code ml/h}, not 0.45 {@code l/h}.
     */
    @Test
    public void theSameUnitSpelledDifferently_winsOverAConversion() {
        restrictRateUnitsTo("l/h", "ml/h");
        final Bundle bundle = getTestBundle(INPUT);
        setRateNumeratorUnit(bundle, "mL");

        final MappingIssueCollector issues = new MappingIssueCollector();
        final JsonObject flat = toOpenEhr.fhirToFlatJsonObject(context, bundle, webTemplate, issues);

        Assert.assertEquals("ml/h", flat.getAsJsonPrimitive(RATE + "|unit").getAsString());
        Assert.assertEquals(450.0, flat.getAsJsonPrimitive(RATE + "|magnitude").getAsDouble(), 0);
    }

    /**
     * A unit that is not UCUM cannot be converted: against a template that constrains the units, the rate is
     * dropped with a warning, and nothing throws.
     */
    @Test
    public void rateInANonUcumUnit_isDroppedWithAWarning() {
        final Bundle bundle = getTestBundle(INPUT);
        setRateNumeratorUnit(bundle, "Tropfen");

        final MappingIssueCollector issues = new MappingIssueCollector();
        final JsonObject flat = toOpenEhr.fhirToFlatJsonObject(context, bundle, webTemplate, issues);

        Assert.assertFalse(flat.has(RATE + "|magnitude"));
        Assert.assertEquals(1, flat.getAsJsonPrimitive(DURATION).getAsInt());
        final List<MappingIssueCollector.MappingIssue> warnings = rateWarnings(issues);
        Assert.assertEquals(issues.getIssues().toString(), 1, warnings.size());
        Assert.assertTrue(warnings.get(0).diagnostics(), warnings.get(0).diagnostics().contains("'Tropfen/h'"));
    }

    /**
     * UCUM ignores annotations and knows arbitrary units such as the drop: {@code [drp]/min} would be silently
     * converted by assuming 20 drops per mL, and {@code mL{sodium}/h} would lose its annotation. Neither is a
     * conversion the sender asked for, so the rate is dropped with a warning.
     */
    @Test
    public void rateInAnArbitraryOrAnnotatedUnit_isNotConverted_butDroppedWithAWarning() {
        for (final String numerator : new String[]{"[drp]", "mL{sodium}"}) {
            final Bundle bundle = getTestBundle(INPUT);
            setRateNumeratorUnit(bundle, numerator);

            final MappingIssueCollector issues = new MappingIssueCollector();
            final JsonObject flat = toOpenEhr.fhirToFlatJsonObject(context, bundle, webTemplate, issues);

            Assert.assertFalse(numerator, flat.has(RATE + "|magnitude"));
            Assert.assertEquals(numerator, 1, rateWarnings(issues).size());
        }
    }

    @Test
    public void rateWithoutAUnit_isReportedNotDroppedSilently() {
        final Bundle bundle = getTestBundle(INPUT);
        setRateNumeratorUnit(bundle, null);

        final MappingIssueCollector issues = new MappingIssueCollector();
        final JsonObject flat = toOpenEhr.fhirToFlatJsonObject(context, bundle, webTemplate, issues);

        Assert.assertFalse(flat.has(RATE + "|magnitude"));
        final List<MappingIssueCollector.MappingIssue> warnings = rateWarnings(issues);
        Assert.assertEquals(issues.getIssues().toString(), 1, warnings.size());
        Assert.assertTrue(warnings.get(0).diagnostics(), warnings.get(0).diagnostics().contains("no unit"));
    }

    /**
     * The mapping code writes to a fixed child of the dosage cluster. A template without that element cannot hold
     * the rate: writing it anyway would make the whole composition fail ("Could not consume Parts"). So the rate is
     * dropped with a warning, and the rest of the composition is still built.
     */
    @Test
    public void rateElementMissingFromTheTemplate_isDroppedWithAWarning() {
        final List<WebTemplateNode> elements = webTemplate.getTree().findMatching(
                n -> "ELEMENT".equals(n.getRmType())
                        && n.getAqlPath().contains("openEHR-EHR-CLUSTER.dosage.v2")
                        && n.getAqlPath().endsWith("/items[at0134]"));
        Assert.assertEquals(1, elements.size());
        final WebTemplateNode element = elements.get(0);
        final List<WebTemplateNode> parents = webTemplate.getTree().findMatching(
                n -> n.getChildren().stream().anyMatch(c -> c == element));
        Assert.assertEquals(1, parents.size());
        Assert.assertTrue(parents.get(0).getChildren().removeIf(c -> c == element));

        final MappingIssueCollector issues = new MappingIssueCollector();
        final JsonObject flat = toOpenEhr.fhirToFlatJsonObject(context, getTestBundle(INPUT), webTemplate, issues);

        Assert.assertFalse(flat.has(RATE + "|magnitude"));
        Assert.assertFalse(flat.has(RATE + "|unit"));
        Assert.assertEquals(1, flat.getAsJsonPrimitive(DURATION).getAsInt());
        final List<MappingIssueCollector.MappingIssue> warnings = rateWarnings(issues);
        Assert.assertEquals(issues.getIssues().toString(), 1, warnings.size());
        Assert.assertTrue(warnings.get(0).diagnostics(),
                warnings.get(0).diagnostics().contains("not found in the template"));

        // the composition is built: nothing was written to a path the template does not have
        Assert.assertNotNull(toOpenEhr.fhirToCompositionRm(context, getTestBundle(INPUT), webTemplate,
                new MappingIssueCollector()));
    }

    /**
     * The units are read from the template of the mapping request, not from the one the mapping helpers were built
     * from: helpers may be cached across requests, and the template re-uploaded in between.
     */
    @Test
    public void unitsComeFromTheTemplateOfTheRequest_notFromTheOneTheHelpersWereBuiltFrom() {
        // built from the template as parsed (allows l/h, ml/h, ml/s, ml/min)
        final List<MappingHelper> helpers = helpersCreator.constructHelpers(
                OpenFhirMappingContext.normalizeTemplateId(context.getContext().getTemplate().getId()),
                context.getContext().getStart(), context.getContext().getArchetypes(), webTemplate)
                .get(context.getContext().getStart());
        Assert.assertFalse(helpers.isEmpty());
        // the same template, uploaded again with the rate restricted to l/h
        final WebTemplate reuploaded = new OPTParser(operationaltemplate).parse();
        final WebTemplateInput reuploadedUnits = rateUnitInput(reuploaded);
        reuploadedUnits.getList().removeIf(unit -> !"l/h".equals(unit.getValue()));
        Assert.assertEquals(1, reuploadedUnits.getList().size());
        Assert.assertTrue(rateUnitInput(webTemplate).getList().stream().anyMatch(u -> "ml/h".equals(u.getValue())));

        final Bundle bundle = getTestBundle(INPUT);
        setRateNumeratorUnit(bundle, "mL"); // ml/h: allowed by the helpers' template, not as such by the request's
        final MedicationAdministration administration = administration(bundle);
        helpers.forEach(helper -> {
            helper.setGeneratingFhirResource(administration);
            helper.setGeneratingFhirRoot(administration);
        });
        final OpenEhrPopulator populator = new OpenEhrPopulator(openFhirMapperUtils, new NoOpTerminologyTranslator(),
                new NoOpPrePostOpenEhrPopulator(), openFhirStringUtils);
        final ToOpenEhrMappingEngine engine = new ToOpenEhrMappingEngine(new FhirContextRegistry(),
                openFhirStringUtils, populator, openFhirMapperUtils,
                new ToOpenEhrNullFlavour(openFhirStringUtils, populator), new CustomMappingRegistry(),
                (section, context, elapsedMs) -> { /* no-op metrics in tests */ },
                new FhirConditionEvaluator(openFhirStringUtils));

        final MappingIssueCollector issues = new MappingIssueCollector();
        final JsonObject flat = engine.mapToOpenEhr(helpers, new JsonObject(), administration, true, new HashMap<>(),
                Spec.Version.R4, issues, new CodedTextPreferredTerms(), reuploaded);

        // the helpers' template would have kept 450 ml/h; the request's allows only l/h, so it is converted
        Assert.assertEquals(flat.toString(), "l/h", flat.getAsJsonPrimitive(RATE + "|unit").getAsString());
        Assert.assertEquals(0.45, flat.getAsJsonPrimitive(RATE + "|magnitude").getAsDouble(), 1e-12);
        Assert.assertTrue(rateWarnings(issues).toString(), rateWarnings(issues).isEmpty());
    }

    private static MedicationAdministration administration(final Bundle bundle) {
        return bundle.getEntry().stream()
                .map(Bundle.BundleEntryComponent::getResource)
                .filter(MedicationAdministration.class::isInstance)
                .map(MedicationAdministration.class::cast)
                .findFirst()
                .orElseThrow(() -> new AssertionError("fixture carries no MedicationAdministration"));
    }

    private static void setRateNumeratorUnit(final Bundle bundle, final String unit) {
        final Quantity numerator = administration(bundle).getDosage().getRateRatio().getNumerator();
        numerator.setCode(unit);
        numerator.setUnit(unit);
    }

    /**
     * The administration rate's DV_QUANTITY in the parsed template.
     */
    private static WebTemplateNode rateValueNode(final WebTemplate template) {
        final List<WebTemplateNode> rates = template.getTree().findMatching(
                n -> "DV_QUANTITY".equals(n.getRmType())
                        && n.getAqlPath().contains("openEHR-EHR-CLUSTER.dosage.v2")
                        && n.getAqlPath().endsWith("/items[at0134]/value"));
        Assert.assertEquals(1, rates.size());
        return rates.get(0);
    }

    /**
     * Makes the parsed template allow only {@code units} for the administration rate, in that order.
     */
    private void restrictRateUnitsTo(final String... units) {
        final List<WebTemplateInputValue> list = rateUnitInput().getList();
        list.clear();
        for (final String unit : units) {
            final WebTemplateInputValue value = new WebTemplateInputValue();
            value.setValue(unit);
            value.setLabel(unit);
            list.add(value);
        }
    }

    /**
     * The {@code unit} input of the administration rate's DV_QUANTITY in the parsed template.
     */
    private WebTemplateInput rateUnitInput() {
        return rateUnitInput(webTemplate);
    }

    private static WebTemplateInput rateUnitInput(final WebTemplate template) {
        final WebTemplateInput unit = rateValueNode(template).getInputs().stream()
                .filter(input -> "unit".equals(input.getSuffix()))
                .findFirst()
                .orElseThrow(() -> new AssertionError("the rate has no unit input"));
        Assert.assertFalse("the template constrains the rate's units, otherwise these tests prove nothing",
                unit.getList().isEmpty());
        return unit;
    }

    private static List<MappingIssueCollector.MappingIssue> rateWarnings(final MappingIssueCollector issues) {
        return issues.getIssues().stream()
                .filter(issue -> issue.diagnostics() != null && issue.diagnostics().contains("administration rate"))
                .toList();
    }
}
