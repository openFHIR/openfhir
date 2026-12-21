package com.syntaric.openfhir;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.nedap.archie.rm.composition.Composition;
import com.syntaric.openfhir.db.entity.FhirConnectContextEntity;
import com.syntaric.openfhir.db.entity.FhirConnectModelEntity;
import com.syntaric.openfhir.fc.schema.Spec;
import com.syntaric.openfhir.fc.schema.context.FhirConnectContext;
import com.syntaric.openfhir.fc.schema.model.FhirConnectModel;
import com.syntaric.openfhir.manager.FhirConnectManager;
import com.syntaric.openfhir.manager.OptManager;
import com.syntaric.openfhir.mapping.tofhir.ToFhir;
import com.syntaric.openfhir.mapping.toopenehr.ToOpenEhr;
import com.syntaric.openfhir.operations.FhirOperationsService;
import com.syntaric.openfhir.operations.MappingCallContext;
import com.syntaric.openfhir.operations.MappingIssueCollector;
import com.syntaric.openfhir.operations.NoOpPatientResolver;
import com.syntaric.openfhir.operations.OperationOutcomeFactory;
import com.syntaric.openfhir.operations.OutcomeVerbosity;
import com.syntaric.openfhir.operations.ProvenanceGenerator;
import com.syntaric.openfhir.operations.SubjectReferencePopulator;
import com.syntaric.openfhir.operations.ToFhirOperationRequest;
import com.syntaric.openfhir.producers.FhirContextRegistry;
import com.syntaric.openfhir.util.FhirConnectModelMerger;
import com.syntaric.openfhir.util.OpenEhrTemplateUtils;
import com.syntaric.openfhir.util.OpenFhirTestUtility;
import java.util.List;
import lombok.SneakyThrows;
import org.ehrbase.openehr.sdk.serialisation.flatencoding.std.umarshal.FlatJsonUnmarshaller;
import org.hl7.fhir.instance.model.api.IBaseBundle;
import org.hl7.fhir.r4.model.Bundle;
import org.hl7.fhir.r4.model.OperationOutcome;
import org.hl7.fhir.r4.model.Parameters;
import org.junit.Assert;
import org.junit.Test;
import org.mockito.Mockito;

/**
 * A model mapper or extension that a context lists but that is not uploaded is reported, through the engine, in
 * the OperationOutcome of {@code $tofhir} and {@code $toopenehr}. The mapping itself is mocked; the engine, the
 * mapping context that loads the listed names and the operation service are real.
 */
public class OpenFhirEngineDroppedMappingNamesTest {

    private static final String TEMPLATE = "Issue Template";
    private static final String MISSING_ARCHETYPE = "CLUSTER.not_uploaded.v0";
    private static final String MISSING_EXTENSION = "Not_uploaded_extension";
    private static final String ARCHETYPE_WARNING = "Context 'Issue context': no model mapper found for archetype '"
            + MISSING_ARCHETYPE + "' listed under archetypes; it is not mapped.";
    private static final String EXTENSION_WARNING = "Context 'Issue context': no model mapper found for extension '"
            + MISSING_EXTENSION + "' listed under extensions; the extension is not applied.";
    private static final String FLAT = "{\"issue_template/context/start_time\": \"2022-02-03T04:05:06\"}";
    private static final String FHIR_BUNDLE = "{\"resourceType\": \"Bundle\", \"type\": \"collection\"}";

    private final FhirContextRegistry fhirContextRegistry = new FhirContextRegistry();
    private final ToFhir toFhir = Mockito.mock(ToFhir.class);
    private final ToOpenEhr toOpenEhr = Mockito.mock(ToOpenEhr.class);
    private FhirConnectContext context;

    /**
     * A fresh engine with a fresh (request-scoped) mapping context, as each request gets.
     */
    private OpenFhirEngine engine(final Spec.Version version) {
        context = context(version);
        final FhirConnectContextEntity contextEntity = new FhirConnectContextEntity();
        contextEntity.setFhirConnectContext(context);
        final FhirConnectManager manager = Mockito.mock(FhirConnectManager.class);
        when(manager.findContextByTemplateId(TEMPLATE)).thenReturn(contextEntity);
        when(manager.findModelsByNames(anyList())).thenAnswer(invocation -> {
            final List<String> names = invocation.getArgument(0);
            return names.stream().filter(name -> !name.startsWith("CLUSTER.not") && !name.startsWith("Not_"))
                    .map(name -> {
                        final FhirConnectModelEntity entity = new FhirConnectModelEntity();
                        entity.setFhirConnectModel(name.startsWith("OBSERVATION") ? model(name) : extension(name));
                        return entity;
                    })
                    .toList();
        });
        final FlatJsonUnmarshaller flatJsonUnmarshaller = Mockito.mock(FlatJsonUnmarshaller.class);
        final Composition composition = new Composition();
        composition.setContent(List.of(new com.nedap.archie.rm.composition.Observation()));
        when(flatJsonUnmarshaller.unmarshal(anyString(), any())).thenReturn(composition);
        return new OpenFhirEngine(toOpenEhr, toFhir, manager, Mockito.mock(OptManager.class), null,
                fhirContextRegistry, Mockito.mock(OpenEhrTemplateUtils.class), flatJsonUnmarshaller,
                new ProdDefaultOpenFhirMappingContext(manager, new FhirConnectModelMerger()), null, new Gson(),
                (section, ctx, elapsedMs) -> { }, List.of());
    }

    private FhirOperationsService operations(final OutcomeVerbosity verbosity) {
        return new FhirOperationsService(engine(Spec.Version.R4),
                new SubjectReferencePopulator(new NoOpPatientResolver()),
                new ProvenanceGenerator("Device/openfhir-engine", "openFHIR engine"),
                new OperationOutcomeFactory(), fhirContextRegistry, verbosity);
    }

    @Test
    public void toFhirBundle_reportsDroppedNamesIntoTheCollector_onEveryFhirVersion() {
        for (final Spec.Version version : Spec.Version.values()) {
            final OpenFhirEngine engine = engine(version);
            final IBaseBundle mapped = (IBaseBundle) fhirContextRegistry.getContext(version)
                    .getResourceDefinition("Bundle").newInstance();
            when(toFhir.compositionsToFhir(any(), anyList(), any(), any(MappingIssueCollector.class)))
                    .thenReturn(mapped);
            final MappingIssueCollector collector = new MappingIssueCollector();

            engine.toFhirBundle(FLAT, TEMPLATE, MappingCallContext.empty(), collector);

            Assert.assertEquals(version.name(), List.of(ARCHETYPE_WARNING, EXTENSION_WARNING),
                    collector.getIssues().stream().map(MappingIssueCollector.MappingIssue::diagnostics).toList());
        }
    }

    @Test
    public void toFhirOperation_carriesTheWarningsInItsOperationOutcome() {
        when(toFhir.compositionsToFhir(any(), anyList(), any(), any(MappingIssueCollector.class)))
                .thenReturn(new Bundle());

        final String response = operations(OutcomeVerbosity.ALL).toFhir(ToFhirOperationRequest.builder()
                .composition(FLAT).templateId(TEMPLATE).callContext(MappingCallContext.empty()).build());

        final OperationOutcome outcome = fhirContextRegistry.getDefaultContext().newJsonParser()
                .parseResource(Bundle.class, response).getEntry().stream()
                .map(Bundle.BundleEntryComponent::getResource)
                .filter(OperationOutcome.class::isInstance).map(OperationOutcome.class::cast)
                .findFirst().orElseThrow(() -> new AssertionError("no OperationOutcome in " + response));
        assertWarnings(outcome);
    }

    @Test
    public void toOpenEhrOperation_carriesTheWarningsInItsOutcomeParameter() {
        when(toOpenEhr.fhirToFlatJsonObject(any(), any(), any(), any(MappingIssueCollector.class)))
                .thenReturn(new JsonObject());

        final String response = operations(OutcomeVerbosity.ALL).toOpenEhr(FHIR_BUNDLE, TEMPLATE, "flat");

        final Parameters parameters = fhirContextRegistry.getDefaultContext().newJsonParser()
                .parseResource(Parameters.class, response);
        assertWarnings((OperationOutcome) parameters.getParameter("outcome").getResource());
    }

    @Test
    public void outcomeVerbosityErrors_leavesTheWarningsOut() {
        when(toOpenEhr.fhirToFlatJsonObject(any(), any(), any(), any(MappingIssueCollector.class)))
                .thenReturn(new JsonObject());

        // the same request reports the warnings at verbosity ALL, so their absence below is the verbosity's doing
        final String reported = operations(OutcomeVerbosity.ALL).toOpenEhr(FHIR_BUNDLE, TEMPLATE, "flat");
        Assert.assertNotNull(reported, fhirContextRegistry.getDefaultContext().newJsonParser()
                .parseResource(Parameters.class, reported).getParameter("outcome"));

        final String response = operations(OutcomeVerbosity.ERRORS).toOpenEhr(FHIR_BUNDLE, TEMPLATE, "flat");

        final Parameters parameters = fhirContextRegistry.getDefaultContext().newJsonParser()
                .parseResource(Parameters.class, response);
        Assert.assertNull(response, parameters.getParameter("outcome"));
    }

    private static void assertWarnings(final OperationOutcome outcome) {
        Assert.assertEquals(2, outcome.getIssue().size());
        Assert.assertEquals(ARCHETYPE_WARNING, outcome.getIssue().get(0).getDiagnostics());
        Assert.assertEquals(EXTENSION_WARNING, outcome.getIssue().get(1).getDiagnostics());
        for (final OperationOutcome.OperationOutcomeIssueComponent issue : outcome.getIssue()) {
            Assert.assertEquals(OperationOutcome.IssueSeverity.WARNING, issue.getSeverity());
            Assert.assertEquals(OperationOutcome.IssueType.INCOMPLETE, issue.getCode());
        }
    }

    @SneakyThrows
    private static FhirConnectContext context(final Spec.Version version) {
        return OpenFhirTestUtility.getYaml().readValue("""
                grammar: FHIRConnect/v1.0.0
                type: context
                metadata:
                  name: Issue context
                spec:
                  system: FHIR
                  version: %s
                context:
                  profile:
                    url: "Bundle"
                  template:
                    id: "%s"
                  archetypes:
                    - OBSERVATION.main.v1
                    - %s
                  extensions:
                    - Main_extension
                    - %s
                  start: OBSERVATION.main.v1
                """.formatted(version.name(), TEMPLATE, MISSING_ARCHETYPE, MISSING_EXTENSION),
                FhirConnectContext.class);
    }

    @SneakyThrows
    private static FhirConnectModel model(final String name) {
        return OpenFhirTestUtility.getYaml().readValue("""
                grammar: FHIRConnect/v1.0.0
                type: model
                metadata:
                  name: %s
                spec:
                  system: FHIR
                  version: R4
                  openEhrConfig:
                    archetype: openEHR-EHR-OBSERVATION.main.v1
                  fhirConfig:
                    structureDefinition: http://hl7.org/fhir/StructureDefinition/Observation
                mappings:
                  - name: "status"
                    with:
                      fhir: "$resource.status"
                      openehr: "$archetype/data[at0001]/events[at0002]/data[at0003]/items[at0004]"
                """.formatted(name), FhirConnectModel.class);
    }

    @SneakyThrows
    private static FhirConnectModel extension(final String name) {
        return OpenFhirTestUtility.getYaml().readValue("""
                grammar: FHIRConnect/v1.0.0
                type: extension
                metadata:
                  name: %s
                spec:
                  system: FHIR
                  version: R4
                  extends: OBSERVATION.main.v1
                mappings:
                  - name: "category"
                    extension: "add"
                    with:
                      fhir: "$resource.category"
                      openehr: "$archetype/data[at0001]/events[at0002]/data[at0003]/items[at0005]"
                """.formatted(name), FhirConnectModel.class);
    }
}
