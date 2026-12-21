package com.syntaric.openfhir;

import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.when;

import com.syntaric.openfhir.db.entity.FhirConnectContextEntity;
import com.syntaric.openfhir.db.entity.FhirConnectModelEntity;
import com.syntaric.openfhir.fc.schema.context.FhirConnectContext;
import com.syntaric.openfhir.fc.schema.model.FhirConnectModel;
import com.syntaric.openfhir.manager.FhirConnectManager;
import com.syntaric.openfhir.operations.MappingIssueCollector;
import com.syntaric.openfhir.operations.MappingIssueCollector.MappingIssue;
import com.syntaric.openfhir.util.FhirConnectModelMerger;
import com.syntaric.openfhir.util.OpenFhirTestUtility;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import lombok.SneakyThrows;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.mockito.Mockito;

/**
 * A context mapper lists the model mappers (archetypes) and extensions it uses by name. A listed name with no
 * loaded mapper is left out of the mapping, which the FHIRConnect REST API requires to be made explicit: it is
 * reported as a warning on every request that uses the context, also when its mappers come from a cache.
 */
public class ProdDefaultOpenFhirMappingContextTest {

    private static final String TEMPLATE = "Issue Template";
    private static final String MAIN_ARCHETYPE = "OBSERVATION.main.v1";
    private static final String MISSING_ARCHETYPE = "CLUSTER.not_uploaded.v0";
    private static final String EXTENSION = "Main_extension";
    private static final String MISSING_EXTENSION = "Not_uploaded_extension";

    private final Map<String, FhirConnectModel> uploaded = new HashMap<>();
    private final List<FhirConnectContextEntity> tenantContexts = new java.util.ArrayList<>();
    private ProdDefaultOpenFhirMappingContext mappingContext;

    @Before
    public void setUp() {
        final FhirConnectManager manager = Mockito.mock(FhirConnectManager.class);
        when(manager.findModelsByNames(anyList())).thenAnswer(invocation -> {
            final List<String> names = invocation.getArgument(0);
            return names.stream()
                    .filter(uploaded::containsKey)
                    .map(name -> {
                        final FhirConnectModelEntity entity = new FhirConnectModelEntity();
                        entity.setFhirConnectModel(uploaded.get(name));
                        return entity;
                    })
                    .toList();
        });
        when(manager.allUserContextEntities()).thenReturn(tenantContexts);
        mappingContext = new ProdDefaultOpenFhirMappingContext(manager, new FhirConnectModelMerger());
        upload(model(MAIN_ARCHETYPE, "openEHR-EHR-OBSERVATION.main.v1"));
        upload(model("OBSERVATION.sub.v1", "openEHR-EHR-OBSERVATION.sub.v1"));
        upload(extension(EXTENSION, MAIN_ARCHETYPE));
    }

    @Test
    public void missingArchetype_isReportedAsWarning() {
        final FhirConnectContext context = context("Issue context", List.of(MAIN_ARCHETYPE, MISSING_ARCHETYPE),
                null, null);
        final MappingIssueCollector collector = new MappingIssueCollector();

        mappingContext.initMappingCache(context, collector);

        Assert.assertEquals(1, collector.getIssues().size());
        final MappingIssue issue = collector.getIssues().get(0);
        Assert.assertEquals(MappingIssueCollector.SEVERITY_WARNING, issue.severity());
        Assert.assertEquals(MappingIssueCollector.CODE_INCOMPLETE, issue.code());
        Assert.assertEquals("Context 'Issue context': no model mapper found for archetype '" + MISSING_ARCHETYPE
                + "' listed under archetypes; it is not mapped.", issue.diagnostics());
        // the names that do resolve are still mapped
        Assert.assertNotNull(mappingContext.getMapperForArchetype(TEMPLATE, MAIN_ARCHETYPE));
    }

    @Test
    public void missingExtension_isReportedAsWarning() {
        final FhirConnectContext context = context("Issue context", List.of(MAIN_ARCHETYPE),
                List.of(EXTENSION, MISSING_EXTENSION), null);
        final MappingIssueCollector collector = new MappingIssueCollector();

        mappingContext.initMappingCache(context, collector);

        Assert.assertEquals(List.of("Context 'Issue context': no model mapper found for extension '"
                + MISSING_EXTENSION + "' listed under extensions; the extension is not applied."), diagnostics(collector));
        Assert.assertEquals(MappingIssueCollector.SEVERITY_WARNING, collector.getIssues().get(0).severity());
    }

    @Test
    public void everyNamePresent_reportsNothing() {
        final FhirConnectContext context = context("Issue context", List.of(MAIN_ARCHETYPE), List.of(EXTENSION),
                null);
        final MappingIssueCollector collector = new MappingIssueCollector();

        mappingContext.initMappingCache(context, collector);

        Assert.assertTrue(diagnostics(collector).toString(), collector.isEmpty());
    }

    @Test
    public void initializedRepository_replaysTheWarningOnEveryLaterCallWithoutDuplicates() {
        final FhirConnectContext context = context("Issue context", List.of(MAIN_ARCHETYPE, MISSING_ARCHETYPE),
                List.of(EXTENSION, MISSING_EXTENSION), null);
        final MappingIssueCollector first = new MappingIssueCollector();
        mappingContext.initMappingCache(context, first);
        Assert.assertEquals(2, first.getIssues().size());

        // a later call with another collector reuses the initialized repository and reports its stored issues again
        // (as a request would that gets the repository from a subclass's application-scoped cache)
        final MappingIssueCollector second = new MappingIssueCollector();
        mappingContext.initMappingCache(context, second);
        Assert.assertEquals(diagnostics(first), diagnostics(second));

        // the same collector asking twice gets each issue once, and the stored issues do not grow
        mappingContext.initMappingCache(context, second);
        Assert.assertEquals(2, second.getIssues().size());
        Assert.assertEquals(2, first.getIssues().size());
        final OpenFhirContextRepository cached = mappingContext.getRepository()
                .get(OpenFhirMappingContext.normalizeTemplateId(TEMPLATE));
        Assert.assertEquals(2, cached.getIssues().size());
        Assert.assertThrows(UnsupportedOperationException.class, () -> cached.getIssues().add("x"));
    }

    @Test
    public void missingNameOfASubContext_isReportedWithTheSubContextName() {
        final FhirConnectContext subContext = context("Sub context", List.of("OBSERVATION.sub.v1",
                MISSING_ARCHETYPE), null, null);
        subContext.getContext().setScope(com.syntaric.openfhir.fc.schema.context.Context.SCOPE_SUB);
        final FhirConnectContextEntity subEntity = new FhirConnectContextEntity();
        subEntity.setFhirConnectContext(subContext);
        tenantContexts.add(subEntity);
        final FhirConnectContext context = context("Issue context", List.of(MAIN_ARCHETYPE), null,
                List.of("Sub context"));
        final MappingIssueCollector collector = new MappingIssueCollector();

        mappingContext.initMappingCache(context, collector);

        Assert.assertEquals(List.of("Context 'Sub context': no model mapper found for archetype '"
                + MISSING_ARCHETYPE + "' listed under archetypes; it is not mapped."), diagnostics(collector));
    }

    @Test
    public void theOneArgumentPath_keepsTheIssuesForLaterReports() {
        final FhirConnectContext context = context("Issue context", List.of(MAIN_ARCHETYPE, MISSING_ARCHETYPE),
                null, null);
        mappingContext.initMappingCache(context);

        final MappingIssueCollector collector = new MappingIssueCollector();
        mappingContext.reportIssues(TEMPLATE, collector);

        Assert.assertEquals(1, collector.getIssues().size());
    }

    @Test
    public void aNullCollector_isRejected_soTheIssuesCannotBeDroppedSilently() {
        final FhirConnectContext context = context("Issue context", List.of(MAIN_ARCHETYPE, MISSING_ARCHETYPE),
                null, null);

        Assert.assertThrows(NullPointerException.class, () -> mappingContext.initMappingCache(context, null));
        // rejected before anything is loaded
        Assert.assertTrue(mappingContext.getRepository().isEmpty());
        Assert.assertThrows(NullPointerException.class, () -> mappingContext.reportIssues(TEMPLATE, null));
    }

    @Test
    public void repository_keepsAnImmutableCopyOfItsIssues() {
        final List<String> issues = new java.util.ArrayList<>(List.of("an issue"));
        final OpenFhirContextRepository repository = new OpenFhirContextRepository();
        repository.setIssues(issues);
        issues.add("added later");

        Assert.assertEquals(List.of("an issue"), repository.getIssues());
        Assert.assertThrows(UnsupportedOperationException.class, () -> repository.getIssues().add("x"));
        repository.setIssues(null);
        Assert.assertEquals(List.of(), repository.getIssues());
    }

    @Test
    public void noListedArchetypeFound_stillFails() {
        final FhirConnectContext context = context("Issue context", List.of(MISSING_ARCHETYPE), null, null);

        Assert.assertThrows(IllegalArgumentException.class,
                () -> mappingContext.initMappingCache(context, new MappingIssueCollector()));
    }

    @Test
    public void noListedExtensionFound_stillFails() {
        final FhirConnectContext context = context("Issue context", List.of(MAIN_ARCHETYPE),
                List.of(MISSING_EXTENSION), null);

        Assert.assertThrows(IllegalArgumentException.class,
                () -> mappingContext.initMappingCache(context, new MappingIssueCollector()));
    }

    private static List<String> diagnostics(final MappingIssueCollector collector) {
        return collector.getIssues().stream().map(MappingIssue::diagnostics).toList();
    }

    private void upload(final FhirConnectModel model) {
        uploaded.put(model.getMetadata().getName(), model);
    }

    @SneakyThrows
    private static FhirConnectModel model(final String name, final String archetype) {
        return OpenFhirTestUtility.getYaml().readValue("""
                grammar: FHIRConnect/v1.0.0
                type: model
                metadata:
                  name: %s
                spec:
                  system: FHIR
                  version: R4
                  openEhrConfig:
                    archetype: %s
                  fhirConfig:
                    structureDefinition: http://hl7.org/fhir/StructureDefinition/Observation
                mappings:
                  - name: "status"
                    with:
                      fhir: "$resource.status"
                      openehr: "$archetype/data[at0001]/events[at0002]/data[at0003]/items[at0004]"
                """.formatted(name, archetype), FhirConnectModel.class);
    }

    @SneakyThrows
    private static FhirConnectModel extension(final String name, final String extendsModel) {
        return OpenFhirTestUtility.getYaml().readValue("""
                grammar: FHIRConnect/v1.0.0
                type: extension
                metadata:
                  name: %s
                spec:
                  system: FHIR
                  version: R4
                  extends: %s
                mappings:
                  - name: "category"
                    extension: "add"
                    with:
                      fhir: "$resource.category"
                      openehr: "$archetype/data[at0001]/events[at0002]/data[at0003]/items[at0005]"
                """.formatted(name, extendsModel), FhirConnectModel.class);
    }

    @SneakyThrows
    private static FhirConnectContext context(final String name, final List<String> archetypes,
                                              final List<String> extensions, final List<String> contexts) {
        final FhirConnectContext context = OpenFhirTestUtility.getYaml().readValue("""
                grammar: FHIRConnect/v1.0.0
                type: context
                metadata:
                  name: %s
                spec:
                  system: FHIR
                  version: R4
                context:
                  profile:
                    url: "Bundle"
                  template:
                    id: "%s"
                  start: %s
                """.formatted(name, TEMPLATE, archetypes.get(0)), FhirConnectContext.class);
        context.getContext().setArchetypes(archetypes);
        context.getContext().setExtensions(extensions);
        context.getContext().setContexts(contexts);
        return context;
    }
}
