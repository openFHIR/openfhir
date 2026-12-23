package com.syntaric.openfhir;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import ca.uhn.fhir.parser.DataFormatException;
import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.syntaric.openfhir.db.entity.FhirConnectContextEntity;
import com.syntaric.openfhir.fc.schema.Spec;
import com.syntaric.openfhir.fc.schema.context.FhirConnectContext;
import com.syntaric.openfhir.manager.FhirConnectManager;
import com.syntaric.openfhir.manager.OptManager;
import com.syntaric.openfhir.mapping.GenericTest;
import com.syntaric.openfhir.mapping.toopenehr.MixedSubjectBundleGuard;
import com.syntaric.openfhir.mapping.toopenehr.ToOpenEhr;
import com.syntaric.openfhir.operations.MappingIssueCollector;
import com.syntaric.openfhir.producers.FhirContextRegistry;
import com.syntaric.openfhir.util.FhirConditionEvaluator;
import com.syntaric.openfhir.util.OpenEhrTemplateUtils;
import com.syntaric.openfhir.util.OpenFhirStringUtils;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import lombok.SneakyThrows;
import org.apache.commons.io.IOUtils;
import org.ehrbase.openehr.sdk.serialisation.flatencoding.std.umarshal.FlatJsonUnmarshaller;
import org.ehrbase.openehr.sdk.webtemplate.parser.OPTParser;
import org.hl7.fhir.instance.model.api.IAnyResource;
import org.junit.Assert;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.Parameterized;
import org.mockito.ArgumentCaptor;

/**
 * To openEHR through {@link OpenFhirEngine}, from the FHIR JSON a caller sends, on every FHIR version a context can
 * declare (#188): the engine reads the input on the context's version, and finds the context on it when the caller
 * names no template. The mapping is real; only the stored state (contexts, template) is mocked.
 */
@RunWith(Parameterized.class)
public class OpenFhirEngineFhirVersionsTest extends GenericTest {

    private static final String TEMPLATE = "Blood Pressure";
    private static final String PROFILE = "http://example.org/fhir/StructureDefinition/blood-pressure-bundle";
    private static final String METHOD_CODE = "blood_pressure/blood_pressure/method|code";

    private static final String OBSERVATION = """
            {"resourceType": "Observation", "status": "final", "code": {"text": "Blood pressure"},
             "subject": {"reference": "Patient/%s"},
             "method": {"coding": [{"system": "local", "code": "at1036"}], "text": "Auscultation"}}""";

    /** A resource type of each version that R4 does not know, so R4 cannot read a Bundle that has one. */
    private static final Map<Spec.Version, String> TYPE_OF_VERSION = Map.of(
            Spec.Version.STU3, "ProcedureRequest",
            Spec.Version.R4, "EffectEvidenceSynthesis",
            Spec.Version.R4B, "Ingredient",
            Spec.Version.R5, "InventoryItem");

    private static final FhirContextRegistry registry = new FhirContextRegistry();

    @Parameterized.Parameters(name = "{0}")
    public static Collection<Object[]> versions() {
        return Arrays.stream(Spec.Version.values()).map(version -> new Object[]{version}).toList();
    }

    private final Spec.Version version;
    private final FhirConnectManager manager = mock(FhirConnectManager.class);

    public OpenFhirEngineFhirVersionsTest(final Spec.Version version) {
        this.version = version;
    }

    @SneakyThrows
    @Override
    protected void prepareState() {
        final String dir = "/coded_text_preferred_term/" + version.name().toLowerCase() + "/";
        context = getContext(dir + "blood-pressure.context.yml");
        Assert.assertEquals(version, context.getSpec().getVersion());
        context.getContext().getProfile().setUrl(PROFILE);
        operationaltemplateSerialized = IOUtils.toString(
                getClass().getResourceAsStream("/manual_multipath/Blood Pressure.opt"));
        operationaltemplate = getOperationalTemplate();
        repo.initRepository(context, operationaltemplate, getClass().getResource(dir).getFile());
        webTemplate = new OPTParser(operationaltemplate).parse();
    }

    @Test
    public void aBundleIsMappedOnTheVersionOfTheContext() {
        when(manager.findContextByTemplateId(TEMPLATE)).thenReturn(entity(context));

        assertMapped(engine(toOpenEhr).toOpenEhr(bundle(OBSERVATION.formatted("p1")), TEMPLATE, true));
    }

    @Test
    public void aSingleResourceIsReadOnTheVersionOfTheContext() {
        when(manager.findContextByTemplateId(TEMPLATE)).thenReturn(entity(context));
        final ToOpenEhr mapping = mock(ToOpenEhr.class);
        when(mapping.fhirToFlatJsonObject(any(), any(), any(), any())).thenReturn(new JsonObject());

        engine(mapping).toOpenEhr(OBSERVATION.formatted("p1"), TEMPLATE, true);

        final ArgumentCaptor<IAnyResource> read = ArgumentCaptor.forClass(IAnyResource.class);
        verify(mapping).fhirToFlatJsonObject(eq(context), read.capture(), any(), any());
        Assert.assertEquals("Observation", read.getValue().fhirType());
        Assert.assertEquals(version,
                            FhirContextRegistry.specVersionOf(read.getValue().getStructureFhirVersionEnum()));
    }

    /**
     * Without a template id each context is tried on its own version: the contexts of the versions that cannot read
     * the input come first, and do not keep the matching one from being found.
     */
    @Test
    public void withoutATemplateIdTheContextIsFoundOnItsOwnVersion() {
        final String input = bundle(OBSERVATION.formatted("p1"),
                                    "{\"resourceType\": \"" + TYPE_OF_VERSION.get(version) + "\"}");
        for (final Spec.Version other : Spec.Version.values()) {
            if (other != version && (other == Spec.Version.R4 || version == Spec.Version.R4)) {
                Assert.assertThrows(other + " must not read " + TYPE_OF_VERSION.get(version), DataFormatException.class,
                                    () -> registry.getContext(other).newJsonParser().parseResource(input));
            }
        }
        when(manager.allUserContextEntities()).thenReturn(allVersionsThen(context));

        assertMapped(engine(toOpenEhr).toOpenEhr(input, null, true));
    }

    @Test
    public void inputNoVersionCanReadIsStillReportedAsSuch() {
        when(manager.allUserContextEntities()).thenReturn(allVersionsThen(context));

        Assert.assertThrows(DataFormatException.class,
                            () -> engine(toOpenEhr).toOpenEhr("{\"resourceType\": \"Bundel\"}", null, true));
    }

    /** Some of the contexts can not read the input, but one can and does not match: that no context matches is said. */
    @Test
    public void inputNoContextMatchesIsReportedAsSuch() {
        when(manager.allUserContextEntities()).thenReturn(allVersionsThen(context));
        final String input = bundle("{\"resourceType\": \"" + TYPE_OF_VERSION.get(version) + "\"}")
                .replace(PROFILE, PROFILE + "-of-no-context");

        final IllegalArgumentException thrown = Assert.assertThrows(IllegalArgumentException.class,
                () -> engine(toOpenEhr).toOpenEhr(input, null, true));

        Assert.assertTrue(thrown.getMessage(), thrown.getMessage().startsWith("Couldn't find any Context mapper"));
        Assert.assertTrue("why some contexts were not tried: " + thrown.getMessage(),
                          thrown.getMessage().contains("Unknown resource name \"" + TYPE_OF_VERSION.get(version)));
    }

    /**
     * A context without a profile takes input no other one matches. When some could not be tried because their version
     * can not read the input, the caller is told, as one of those may be the context that was meant.
     */
    @Test
    public void aContextWithoutAProfileTakesTheInputAndTheUntriedVersionsAreReported() {
        context.getContext().getProfile().setUrl(null);
        when(manager.allUserContextEntities()).thenReturn(allVersionsThen(context));
        final MappingIssueCollector issues = new MappingIssueCollector();

        final String mapped = engine(toOpenEhr).toOpenEhr(
                bundle(OBSERVATION.formatted("p1"), "{\"resourceType\": \"" + TYPE_OF_VERSION.get(version) + "\"}"),
                null, true, issues);

        assertMapped(mapped);
        Assert.assertTrue(issues.getIssues().toString(), issues.getIssues().stream().anyMatch(
                issue -> MappingIssueCollector.SEVERITY_WARNING.equals(issue.severity())
                        && issue.diagnostics().contains(
                                "Unknown resource name \"" + TYPE_OF_VERSION.get(version))));
    }

    @Test
    public void aBundleOfTwoSubjectsIsReported() {
        when(manager.findContextByTemplateId(TEMPLATE)).thenReturn(entity(context));
        final MappingIssueCollector issues = new MappingIssueCollector();

        engine(toOpenEhr).toOpenEhr(bundle(OBSERVATION.formatted("p1"), OBSERVATION.formatted("p2")), TEMPLATE, true,
                                    issues);

        final List<String> reported = issues.getIssues().stream()
                .filter(issue -> MixedSubjectBundleGuard.CODE_MULTIPLE_MATCHES.equals(issue.code()))
                .map(MappingIssueCollector.MappingIssue::diagnostics).toList();
        Assert.assertEquals(issues.getIssues().toString(), 1, reported.size());
        Assert.assertTrue(reported.get(0), reported.get(0).contains("(Patient/p1, Patient/p2)"));
    }

    // ── helpers ────────────────────────────────────────────────────────────────

    private static void assertMapped(final String flat) {
        final JsonObject mapped = new Gson().fromJson(flat, JsonObject.class);
        Assert.assertTrue(flat, mapped.has(METHOD_CODE));
        Assert.assertEquals("at1036", mapped.get(METHOD_CODE).getAsString());
    }

    private static String bundle(final String... resources) {
        return """
                {"resourceType": "Bundle", "meta": {"profile": ["%s"]}, "type": "collection", "entry": [%s]}"""
                .formatted(PROFILE, String.join(",", Arrays.stream(resources)
                        .map(resource -> "{\"resource\": " + resource + "}").toList()));
    }

    /** A context of every version whose profile the input does not have, followed by the given one. */
    private List<FhirConnectContextEntity> allVersionsThen(final FhirConnectContext last) {
        final List<FhirConnectContextEntity> entities = new ArrayList<>();
        for (final Spec.Version other : Spec.Version.values()) {
            final FhirConnectContext unrelated = getContext(
                    "/coded_text_preferred_term/" + other.name().toLowerCase() + "/blood-pressure.context.yml");
            unrelated.getContext().getProfile().setUrl(PROFILE + "-unrelated");
            entities.add(entity(unrelated));
        }
        entities.add(entity(last));
        return entities;
    }

    private static FhirConnectContextEntity entity(final FhirConnectContext context) {
        final FhirConnectContextEntity entity = new FhirConnectContextEntity();
        entity.setFhirConnectContext(context);
        return entity;
    }

    private OpenFhirEngine engine(final ToOpenEhr mapping) {
        final OpenEhrTemplateUtils templateUtils = mock(OpenEhrTemplateUtils.class);
        when(templateUtils.parseWebTemplate(any(), anyString())).thenReturn(webTemplate);
        return new OpenFhirEngine(mapping, toFhir, manager, mock(OptManager.class), null, registry, templateUtils,
                                  new FlatJsonUnmarshaller(), mock(ProdDefaultOpenFhirMappingContext.class),
                                  new FhirConditionEvaluator(new OpenFhirStringUtils()), new Gson(),
                                  (section, ctx, elapsedMs) -> { }, List.of());
    }
}
