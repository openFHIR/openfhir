package com.syntaric.openfhir.bootstrap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.syntaric.openfhir.OpenFhirAuthorizationContext;
import com.syntaric.openfhir.db.entity.BootstrapEntity;
import com.syntaric.openfhir.db.entity.FhirConnectContextEntity;
import com.syntaric.openfhir.db.entity.FhirConnectModelEntity;
import com.syntaric.openfhir.db.entity.OptEntity;
import com.syntaric.openfhir.db.repository.BootstrapRepository;
import com.syntaric.openfhir.fc.schema.Metadata;
import com.syntaric.openfhir.fc.schema.context.Context;
import com.syntaric.openfhir.fc.schema.context.ContextTemplate;
import com.syntaric.openfhir.fc.schema.context.FhirConnectContext;
import com.syntaric.openfhir.fc.schema.model.FhirConnectModel;
import com.syntaric.openfhir.manager.FhirConnectManager;
import com.syntaric.openfhir.manager.OptManager;
import com.syntaric.openfhir.producers.UserContextProducerInterface;
import com.syntaric.openfhir.rest.RequestValidationException;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.UUID;
import org.apache.commons.codec.digest.DigestUtils;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * Unit tests for the bootstrap scan: what it creates, what it updates in place, what it skips, and how it copes
 * with ledger rows written before the ledger tracked entity ids.
 */
public class BootstrapServiceTest {

    private static final String TENANT = "default";
    private static final String MODEL_YAML = "metadata:\n  name: some-model\n";
    private static final String CONTEXT_YAML = "context:\n  template:\n    id: some.template.v0\n";

    @TempDir
    Path bootstrapDir;

    private BootstrapRepository bootstrapRepository;
    private FhirConnectManager fhirConnectManager;
    private OptManager optManager;
    private ObjectMapper yamlParser;
    private BootstrapService service;

    /**
     * Ledger rows the mocked repository has "persisted", so a test can assert what was written.
     */
    private List<BootstrapEntity> saved;

    @BeforeEach
    public void setUp() {
        bootstrapRepository = Mockito.mock(BootstrapRepository.class);
        fhirConnectManager = Mockito.mock(FhirConnectManager.class);
        optManager = Mockito.mock(OptManager.class);
        yamlParser = Mockito.mock(ObjectMapper.class);
        saved = new ArrayList<>();

        final UserContextProducerInterface userContextProducer = Mockito.mock(UserContextProducerInterface.class);
        final OpenFhirAuthorizationContext authContext = new OpenFhirAuthorizationContext();
        authContext.setTenant(TENANT);
        authContext.setUserId(TENANT);
        when(userContextProducer.getAuthContext()).thenReturn(authContext);

        when(bootstrapRepository.save(any())).thenAnswer(invocation -> {
            final BootstrapEntity entity = invocation.getArgument(0);
            if (entity.getId() == null) {
                // new rows get their id from the store; mimic that here
                entity.setId(java.util.UUID.randomUUID().toString());
            }
            saved.add(entity);
            return entity;
        });
        when(bootstrapRepository.findByPathAndTenant(anyString(), anyString())).thenReturn(Collections.emptyList());
        when(bootstrapRepository.findByFile(anyString())).thenReturn(Collections.emptyList());
        when(bootstrapRepository.findAllByTenant(anyString())).thenReturn(Collections.emptyList());

        service = new BootstrapService(bootstrapRepository, fhirConnectManager, optManager, yamlParser,
                                       userContextProducer);
        ReflectionTestUtils.setField(service, "bootstrapDir", bootstrapDir.toString());
        ReflectionTestUtils.setField(service, "recursivelyOpenDirectories", true);
    }

    @Test
    public void firstRunCreatesAndStoresEntityId() throws Exception {
        writeFile("some.yaml", MODEL_YAML);
        stubModelParsing();
        stubModelUpsert("model-id-1");

        final BootstrapSummary summary = service.runBootstrap("req");

        assertEquals(1, summary.getCreated());
        assertEquals(0, summary.getUpdated());
        // a create goes in with no target id
        verify(fhirConnectManager).upsertModelMapper(any(), isNull(), eq("req"));

        assertEquals(1, saved.size());
        final BootstrapEntity row = saved.get(0);
        assertEquals("model-id-1", row.getEntityId());
        assertEquals("MODEL", row.getEntityType());
        assertEquals("some.yaml", row.getPath());
        assertEquals("some.yaml", row.getFile());
        assertEquals(TENANT, row.getOrganisation());
        assertEquals(DigestUtils.sha256Hex(MODEL_YAML), row.getContentHash());

        assertEquals("CREATED", summary.getFiles().get(0).getOutcome());
        assertEquals("model-id-1", summary.getFiles().get(0).getEntityId());
    }

    @Test
    public void unchangedFileIsSkippedWithoutRepositoryWrite() throws Exception {
        writeFile("some.yaml", MODEL_YAML);
        existingLedgerRow("some.yaml", "some.yaml", DigestUtils.sha256Hex(MODEL_YAML), "model-id-1", "MODEL");

        final BootstrapSummary summary = service.runBootstrap("req");

        assertEquals(1, summary.getUnchanged());
        assertEquals(0, summary.getCreated());
        assertEquals(0, summary.getUpdated());
        verify(bootstrapRepository, never()).save(any());
        verify(fhirConnectManager, never()).upsertModelMapper(any(), any(), anyString());
        assertEquals("model-id-1", summary.getFiles().get(0).getEntityId());
    }

    @Test
    public void changedContentUpdatesTheSameEntityAndLedgerRow() throws Exception {
        writeFile("some.yaml", MODEL_YAML);
        final BootstrapEntity existing = existingLedgerRow("some.yaml", "some.yaml", DigestUtils.sha256Hex("older"),
                                                           "model-id-1", "MODEL");
        stubModelParsing();
        stubModelUpsert("model-id-1");

        final BootstrapSummary summary = service.runBootstrap("req");

        assertEquals(1, summary.getUpdated());
        assertEquals(0, summary.getCreated());
        // the stored id is passed through, so the engine updates in place rather than creating a duplicate
        verify(fhirConnectManager).upsertModelMapper(any(), eq("model-id-1"), eq("req"));

        assertEquals(1, saved.size());
        final BootstrapEntity row = saved.get(0);
        // same ledger row id => updated, not duplicated
        assertEquals(existing.getId(), row.getId());
        assertEquals(DigestUtils.sha256Hex(MODEL_YAML), row.getContentHash());
        assertEquals("model-id-1", row.getEntityId());
    }

    @Test
    public void legacyRowResolvesModelIdByNameInsteadOfCreatingDuplicate() throws Exception {
        writeFile("some.yaml", MODEL_YAML);
        // a pre-upgrade row: no path, no organisation, no hash, no entity id
        final BootstrapEntity legacy = new BootstrapEntity(UUID.randomUUID().toString(), "some.yaml", new Date());
        when(bootstrapRepository.findByFile("some.yaml")).thenReturn(List.of(legacy));

        stubModelParsing();
        stubModelUpsert("model-id-1");
        final FhirConnectModelEntity found = new FhirConnectModelEntity();
        found.setId("model-id-1");
        when(fhirConnectManager.findModelsByNames(anyList())).thenReturn(List.of(found));

        final BootstrapSummary summary = service.runBootstrap("req");

        assertEquals(1, summary.getUpdated());
        assertEquals(0, summary.getCreated());
        // id recovered from the natural key, so the uniqueness guard is not tripped and no second entity appears
        verify(fhirConnectManager).upsertModelMapper(any(), eq("model-id-1"), eq("req"));

        final BootstrapEntity row = saved.get(0);
        assertEquals(legacy.getId(), row.getId());
        // the previously missing fields are backfilled
        assertEquals("some.yaml", row.getPath());
        assertEquals(TENANT, row.getOrganisation());
        assertEquals("model-id-1", row.getEntityId());
        assertNotNull(row.getContentHash());
    }

    @Test
    public void legacyContextRowResolvesIdByTemplateId() throws Exception {
        writeFile("some.context.yaml", CONTEXT_YAML);
        final BootstrapEntity legacy = new BootstrapEntity(UUID.randomUUID().toString(), "some.context.yaml",
                                                           new Date());
        when(bootstrapRepository.findByFile("some.context.yaml")).thenReturn(List.of(legacy));

        final FhirConnectContext parsed = new FhirConnectContext();
        final Context context = new Context();
        final ContextTemplate template = new ContextTemplate();
        template.setId("some.template.v0");
        context.setTemplate(template);
        parsed.setContext(context);
        when(yamlParser.readValue(anyString(), eq(FhirConnectContext.class))).thenReturn(parsed);

        final FhirConnectContextEntity found = new FhirConnectContextEntity();
        found.setId("context-id-1");
        when(fhirConnectManager.findContextByTemplateId("some.template.v0")).thenReturn(found);
        when(fhirConnectManager.upsertContextMapper(any(), anyString(), anyString())).thenReturn(found);

        final BootstrapSummary summary = service.runBootstrap("req");

        assertEquals(1, summary.getUpdated());
        verify(fhirConnectManager).upsertContextMapper(any(), eq("context-id-1"), eq("req"));
        assertEquals("CONTEXT", saved.get(0).getEntityType());
    }

    @Test
    public void legacyFallbackDoesNotAdoptAnotherTenantsRow() throws Exception {
        writeFile("some.yaml", MODEL_YAML);
        // a pathless row belonging to a different tenant must not be mistaken for this tenant's legacy row
        final BootstrapEntity otherTenants = withOrganisation(BootstrapEntity.builder()
                .id(UUID.randomUUID().toString())
                .file("some.yaml")
                .date(new Date())
                .build(), "someone-else");
        when(bootstrapRepository.findByFile("some.yaml")).thenReturn(List.of(otherTenants));
        stubModelParsing();
        stubModelUpsert("model-id-1");

        final BootstrapSummary summary = service.runBootstrap("req");

        assertEquals(1, summary.getCreated());
        assertEquals(0, summary.getUpdated());
        // a fresh row for this tenant, not an overwrite of the other tenant's
        assertTrue(!otherTenants.getId().equals(saved.get(0).getId()));
        assertEquals(TENANT, saved.get(0).getOrganisation());
    }

    @Test
    public void sameFileNameInTwoSubfoldersYieldsTwoDistinctLedgerRows() throws Exception {
        Files.createDirectories(bootstrapDir.resolve("a"));
        Files.createDirectories(bootstrapDir.resolve("b"));
        Files.writeString(bootstrapDir.resolve("a/same.yaml"), MODEL_YAML, StandardCharsets.UTF_8);
        Files.writeString(bootstrapDir.resolve("b/same.yaml"), MODEL_YAML + "# b\n", StandardCharsets.UTF_8);
        stubModelParsing();
        stubModelUpsert("model-id-1");

        final BootstrapSummary summary = service.runBootstrap("req");

        assertEquals(2, summary.getCreated());
        assertEquals(2, saved.size());
        final List<String> paths = saved.stream().map(BootstrapEntity::getPath).sorted().toList();
        assertEquals(List.of("a/same.yaml", "b/same.yaml"), paths);
        // distinct ledger rows, not one row overwritten by the other
        assertTrue(!saved.get(0).getId().equals(saved.get(1).getId()));
    }

    @Test
    public void failingFileDoesNotAbortTheRunAndWritesNoRow() throws Exception {
        writeFile("bad.yaml", "bad: true\n");
        writeFile("good.yml", MODEL_YAML);
        stubModelParsing(); // broad stub first, so the specific one below takes precedence
        // keyed off content rather than call order, since listFiles() ordering is not guaranteed
        when(yamlParser.readValue(eq("bad: true\n"), eq(FhirConnectModel.class)))
                .thenThrow(new IllegalArgumentException("boom"));
        stubModelUpsert("model-id-2");

        final BootstrapSummary summary = service.runBootstrap("req");

        assertEquals(1, summary.getFailed());
        assertEquals(1, summary.getCreated());
        // only the file that succeeded is recorded, so the failed one is retried on the next run
        assertEquals(1, saved.size());
        assertEquals("model-id-2", saved.get(0).getEntityId());

        final BootstrapFileResult failure = summary.getFiles().stream()
                .filter(result -> "FAILED".equals(result.getOutcome()))
                .findFirst()
                .orElseThrow();
        assertEquals("boom", failure.getMessage());
        assertNull(failure.getEntityId());
    }

    /** The validation's reasons are in the exception's list, not in its message: the summary and the log need them. */
    @Test
    public void aFileTheValidationRefusesSaysWhatWasWrong() throws Exception {
        writeFile("refused.yml", MODEL_YAML);
        stubModelParsing();
        when(fhirConnectManager.upsertModelMapper(any(), any(), anyString())).thenThrow(new RequestValidationException(
                "Couldn't validate against the yaml schema", List.of("first reason", "second reason")));

        final BootstrapSummary summary = service.runBootstrap("req");

        assertEquals(1, summary.getFailed());
        assertEquals("Couldn't validate against the yaml schema: first reason; second reason",
                     summary.getFiles().get(0).getMessage());
    }

    /** A message that is a sentence of its own loses its full stop before the reasons follow. */
    @Test
    public void aRefusalWhoseMessageIsASentenceIsJoinedToItsReasons() throws Exception {
        writeFile("refused.yml", MODEL_YAML);
        stubModelParsing();
        when(fhirConnectManager.upsertModelMapper(any(), any(), anyString())).thenThrow(new RequestValidationException(
                "Couldn't create the mapper. Invalid one.", List.of("A mapper with the name 'x' already exists.")));

        final BootstrapSummary summary = service.runBootstrap("req");

        assertEquals("Couldn't create the mapper. Invalid one: A mapper with the name 'x' already exists.",
                     summary.getFiles().get(0).getMessage());
    }

    /** Without a list the exception holds its own message as the only reason, which is said once. */
    @Test
    public void aRefusalWithoutReasonsOfItsOwnIsSaidOnce() throws Exception {
        writeFile("refused.yml", MODEL_YAML);
        stubModelParsing();
        when(fhirConnectManager.upsertModelMapper(any(), any(), anyString()))
                .thenThrow(new RequestValidationException("A model mapper with that name already exists.", null));

        final BootstrapSummary summary = service.runBootstrap("req");

        assertEquals("A model mapper with that name already exists.", summary.getFiles().get(0).getMessage());
    }

    @Test
    public void concurrentRunIsRejected() throws Exception {
        writeFile("some.yaml", MODEL_YAML);
        stubModelParsing();
        // while the first run is mid-flight, a second one from another thread must be rejected rather than
        // racing it — the lock is not reentrant-friendly across threads by design
        final List<Class<?>> thrown = new ArrayList<>();
        when(fhirConnectManager.upsertModelMapper(any(), any(), anyString())).thenAnswer(invocation -> {
            final Thread other = new Thread(() -> {
                try {
                    service.runBootstrap("nested");
                } catch (final Exception e) {
                    thrown.add(e.getClass());
                }
            });
            other.start();
            other.join();
            final FhirConnectModelEntity entity = new FhirConnectModelEntity();
            entity.setId("model-id-1");
            return entity;
        });

        service.runBootstrap("req");

        assertEquals(List.of(BootstrapAlreadyRunningException.class), thrown);
    }

    @Test
    public void orphanedLedgerEntriesAreReportedButLeftAlone() throws Exception {
        writeFile("present.yaml", MODEL_YAML);
        stubModelParsing();
        stubModelUpsert("model-id-1");
        final BootstrapEntity orphan = withOrganisation(BootstrapEntity.builder()
                .id(UUID.randomUUID().toString())
                .file("gone.yaml")
                .path("gone.yaml")
                .contentHash("hash")
                .entityId("model-id-9")
                .entityType("MODEL")
                .date(new Date())
                .build(), TENANT);
        when(bootstrapRepository.findAllByTenant(TENANT)).thenReturn(List.of(orphan));

        final BootstrapSummary summary = service.runBootstrap("req");

        // the orphan is only logged — nothing is deleted and it does not show up in the summary
        assertEquals(1, summary.getFiles().size());
        assertEquals("present.yaml", summary.getFiles().get(0).getPath());
        final ArgumentCaptor<BootstrapEntity> captor = ArgumentCaptor.forClass(BootstrapEntity.class);
        verify(bootstrapRepository, times(1)).save(captor.capture());
        assertEquals("present.yaml", captor.getValue().getPath());
    }

    @Test
    public void movedFileWithUnchangedContentAdoptsItsLedgerRowAndMigratesThePath() throws Exception {
        Files.createDirectories(bootstrapDir.resolve("moved"));
        writeFile("moved/some.yaml", MODEL_YAML);
        final BootstrapEntity oldRow = ledgerRow("some.yaml", "some.yaml", DigestUtils.sha256Hex(MODEL_YAML),
                                                 "model-id-1", "MODEL");
        // the row is still found by bare filename, but the fallback refuses rows that carry a path
        when(bootstrapRepository.findByFile("some.yaml")).thenReturn(List.of(oldRow));
        when(bootstrapRepository.findAllByTenant(TENANT)).thenReturn(List.of(oldRow));
        stubModelParsing();
        stubModelNaturalKey("model-id-1");
        stubModelUpsert("model-id-1");

        final BootstrapSummary summary = service.runBootstrap("req");

        assertEquals(1, summary.getUnchanged());
        assertEquals(0, summary.getCreated());
        assertEquals(0, summary.getUpdated());
        assertEquals(0, summary.getFailed());
        // nothing was re-applied; only the ledger row moves to the file's new path
        verify(fhirConnectManager, never()).upsertModelMapper(any(), any(), anyString());
        final ArgumentCaptor<BootstrapEntity> captor = ArgumentCaptor.forClass(BootstrapEntity.class);
        verify(bootstrapRepository, times(1)).save(captor.capture());
        assertEquals(oldRow.getId(), captor.getValue().getId());
        assertEquals("moved/some.yaml", captor.getValue().getPath());
        assertEquals("model-id-1", captor.getValue().getEntityId());
    }

    @Test
    public void movedFileWithChangedContentUpdatesTheSameEntityInPlace() throws Exception {
        Files.createDirectories(bootstrapDir.resolve("moved"));
        writeFile("moved/some.yaml", MODEL_YAML);
        final BootstrapEntity oldRow = ledgerRow("some.yaml", "some.yaml", DigestUtils.sha256Hex("older content"),
                                                 "model-id-1", "MODEL");
        when(bootstrapRepository.findByFile("some.yaml")).thenReturn(List.of(oldRow));
        when(bootstrapRepository.findAllByTenant(TENANT)).thenReturn(List.of(oldRow));
        stubModelParsing();
        stubModelNaturalKey("model-id-1");
        stubModelUpsert("model-id-1");

        final BootstrapSummary summary = service.runBootstrap("req");

        assertEquals(1, summary.getUpdated());
        assertEquals(0, summary.getCreated());
        // the stored entity id is passed through, so the engine updates in place instead of colliding on create
        verify(fhirConnectManager).upsertModelMapper(any(), eq("model-id-1"), eq("req"));
        final ArgumentCaptor<BootstrapEntity> captor = ArgumentCaptor.forClass(BootstrapEntity.class);
        verify(bootstrapRepository, times(1)).save(captor.capture());
        assertEquals(oldRow.getId(), captor.getValue().getId());
        assertEquals("moved/some.yaml", captor.getValue().getPath());
        assertEquals(DigestUtils.sha256Hex(MODEL_YAML), captor.getValue().getContentHash());
    }

    @Test
    public void renamedFileAdoptsItsLedgerRowThroughTheNaturalKey() throws Exception {
        writeFile("renamed.yaml", MODEL_YAML);
        final BootstrapEntity oldRow = ledgerRow("original.yaml", "original.yaml",
                                                 DigestUtils.sha256Hex("older content"), "model-id-1", "MODEL");
        // the file name changed too, so neither the path nor the filename lookup can find the row
        when(bootstrapRepository.findAllByTenant(TENANT)).thenReturn(List.of(oldRow));
        stubModelParsing();
        stubModelNaturalKey("model-id-1");
        stubModelUpsert("model-id-1");

        final BootstrapSummary summary = service.runBootstrap("req");

        assertEquals(1, summary.getUpdated());
        assertEquals(0, summary.getCreated());
        verify(fhirConnectManager).upsertModelMapper(any(), eq("model-id-1"), eq("req"));
        assertEquals(oldRow.getId(), saved.get(0).getId());
        assertEquals("renamed.yaml", saved.get(0).getPath());
    }

    @Test
    public void movedContextFileAdoptsItsLedgerRow() throws Exception {
        Files.createDirectories(bootstrapDir.resolve("moved"));
        writeFile("moved/some.context.yml", CONTEXT_YAML);
        final BootstrapEntity oldRow = ledgerRow("some.context.yml", "some.context.yml",
                                                 DigestUtils.sha256Hex("older content"), "context-id-1", "CONTEXT");
        when(bootstrapRepository.findByFile("some.context.yml")).thenReturn(List.of(oldRow));
        when(bootstrapRepository.findAllByTenant(TENANT)).thenReturn(List.of(oldRow));

        final FhirConnectContext parsed = new FhirConnectContext();
        final Context context = new Context();
        final ContextTemplate template = new ContextTemplate();
        template.setId("some.template.v0");
        context.setTemplate(template);
        parsed.setContext(context);
        when(yamlParser.readValue(anyString(), eq(FhirConnectContext.class))).thenReturn(parsed);

        final FhirConnectContextEntity found = new FhirConnectContextEntity();
        found.setId("context-id-1");
        when(fhirConnectManager.findContextByTemplateId("some.template.v0")).thenReturn(found);
        when(fhirConnectManager.upsertContextMapper(any(), any(), anyString())).thenReturn(found);

        final BootstrapSummary summary = service.runBootstrap("req");

        assertEquals(1, summary.getUpdated());
        assertEquals(0, summary.getCreated());
        verify(fhirConnectManager).upsertContextMapper(any(), eq("context-id-1"), eq("req"));
        assertEquals(oldRow.getId(), saved.get(0).getId());
        assertEquals("moved/some.context.yml", saved.get(0).getPath());
    }

    @Test
    public void movedSubContextFileAdoptsItsLedgerRowByName() throws Exception {
        Files.createDirectories(bootstrapDir.resolve("moved"));
        writeFile("moved/sub.context.yml", CONTEXT_YAML);
        final BootstrapEntity oldRow = ledgerRow("sub.context.yml", "sub.context.yml",
                                                 DigestUtils.sha256Hex("older content"), "context-id-2", "CONTEXT");
        when(bootstrapRepository.findByFile("sub.context.yml")).thenReturn(List.of(oldRow));
        when(bootstrapRepository.findAllByTenant(TENANT)).thenReturn(List.of(oldRow));

        final FhirConnectContext parsed = new FhirConnectContext();
        final Metadata metadata = new Metadata();
        metadata.setName("sub-context-name");
        parsed.setMetadata(metadata);
        final Context context = new Context();
        context.setScope("sub");
        final ContextTemplate template = new ContextTemplate();
        template.setId("shared.template.v0");
        context.setTemplate(template);
        parsed.setContext(context);
        when(yamlParser.readValue(anyString(), eq(FhirConnectContext.class))).thenReturn(parsed);

        final FhirConnectContextEntity found = new FhirConnectContextEntity();
        found.setId("context-id-2");
        when(fhirConnectManager.findContextByName("sub-context-name")).thenReturn(found);
        when(fhirConnectManager.upsertContextMapper(any(), any(), anyString())).thenReturn(found);

        final BootstrapSummary summary = service.runBootstrap("req");

        assertEquals(1, summary.getUpdated());
        assertEquals(0, summary.getCreated());
        // a sub-context is matched by its name, not its template id, which it may share with its parent
        verify(fhirConnectManager).findContextByName("sub-context-name");
        verify(fhirConnectManager, never()).findContextByTemplateId(anyString());
        verify(fhirConnectManager).upsertContextMapper(any(), eq("context-id-2"), eq("req"));
        assertEquals(oldRow.getId(), saved.get(0).getId());
        assertEquals("moved/sub.context.yml", saved.get(0).getPath());
    }

    @Test
    public void movedOptFileAdoptsItsLedgerRow() throws Exception {
        Files.createDirectories(bootstrapDir.resolve("moved"));
        writeFile("moved/some.opt", "<template/>");
        final BootstrapEntity oldRow = ledgerRow("some.opt", "some.opt", DigestUtils.sha256Hex("older"),
                                                 "opt-id-1", "OPT");
        when(bootstrapRepository.findByFile("some.opt")).thenReturn(List.of(oldRow));
        when(bootstrapRepository.findAllByTenant(TENANT)).thenReturn(List.of(oldRow));

        final OptEntity found = new OptEntity();
        found.setId("opt-id-1");
        when(optManager.templateIdOf(anyString())).thenReturn("some-template");
        when(optManager.byTemplateIdAndOrganization("some-template")).thenReturn(found);
        when(optManager.upsert(anyString(), any(), anyString())).thenReturn(found);

        final BootstrapSummary summary = service.runBootstrap("req");

        assertEquals(1, summary.getUpdated());
        assertEquals(0, summary.getCreated());
        verify(optManager).upsert(anyString(), eq("opt-id-1"), eq("req"));
        assertEquals(oldRow.getId(), saved.get(0).getId());
        assertEquals("moved/some.opt", saved.get(0).getPath());
    }

    @Test
    public void duplicateFileDoesNotAdoptARowWhosePathIsStillOccupied() throws Exception {
        Files.createDirectories(bootstrapDir.resolve("original"));
        Files.createDirectories(bootstrapDir.resolve("copy"));
        writeFile("original/same.yaml", MODEL_YAML);
        writeFile("copy/same.yaml", MODEL_YAML);
        final BootstrapEntity row = ledgerRow("original/same.yaml", "same.yaml",
                                              DigestUtils.sha256Hex(MODEL_YAML), "model-id-1", "MODEL");
        when(bootstrapRepository.findByPathAndTenant("original/same.yaml", TENANT)).thenReturn(List.of(row));
        when(bootstrapRepository.findByFile("same.yaml")).thenReturn(List.of(row));
        when(bootstrapRepository.findAllByTenant(TENANT)).thenReturn(List.of(row));
        stubModelParsing();
        stubModelNaturalKey("model-id-1");
        // the real name-uniqueness guard: a create (null id) for an existing name is rejected
        when(fhirConnectManager.upsertModelMapper(any(), isNull(), anyString()))
                .thenThrow(new RequestValidationException("Model mapper with this name some-model already exists",
                                                          null));

        final BootstrapSummary summary = service.runBootstrap("req");

        // the original is untouched; the duplicate still goes down the create path and fails there, loudly
        assertEquals(1, summary.getUnchanged());
        assertEquals(1, summary.getFailed());
        assertEquals(0, summary.getUpdated());
        verify(fhirConnectManager, never()).upsertModelMapper(any(), eq("model-id-1"), anyString());
    }

    @Test
    public void fileMatchingAnEntityWithoutALedgerRowStillGoesThroughCreate() throws Exception {
        writeFile("some.yaml", MODEL_YAML);
        // the entity exists (created outside bootstrap), but no ledger row points at it
        stubModelParsing();
        stubModelNaturalKey("model-id-9");
        stubModelUpsert("model-id-9");

        final BootstrapSummary summary = service.runBootstrap("req");

        assertEquals(1, summary.getCreated());
        verify(fhirConnectManager).upsertModelMapper(any(), isNull(), eq("req"));
    }

    /**
     * A ledger row as the store would return it, without stubbing any lookup — the tests above stub the
     * lookups themselves, so a row that must NOT be found by path stays findable only where intended.
     */
    private BootstrapEntity ledgerRow(final String path, final String file, final String hash,
                                      final String entityId, final String entityType) {
        return withOrganisation(BootstrapEntity.builder()
                .id(UUID.randomUUID().toString())
                .file(file)
                .path(path)
                .contentHash(hash)
                .entityId(entityId)
                .entityType(entityType)
                .date(new Date())
                .build(), TENANT);
    }

    private void stubModelNaturalKey(final String entityId) {
        final FhirConnectModelEntity found = new FhirConnectModelEntity();
        found.setId(entityId);
        when(fhirConnectManager.findModelsByNames(anyList())).thenReturn(List.of(found));
    }

    @Test
    public void allOfTenantReturnsOnlyThisTenantsLedgerEntries() {
        final BootstrapEntity mine = withOrganisation(BootstrapEntity.builder()
                .id(UUID.randomUUID().toString())
                .file("mine.yaml")
                .path("mine.yaml")
                .date(new Date())
                .build(), TENANT);
        when(bootstrapRepository.findAllByTenant(TENANT)).thenReturn(List.of(mine));

        final List<BootstrapEntity> result = service.allOfTenant();

        assertEquals(1, result.size());
        assertEquals("mine.yaml", result.get(0).getPath());
        // the lookup is tenant-scoped at the repository level
        verify(bootstrapRepository).findAllByTenant(TENANT);
    }

    /**
     * {@code organisation} is inherited from UserBasedEntity, so it is outside Lombok's generated builder.
     */
    private BootstrapEntity withOrganisation(final BootstrapEntity entity, final String organisation) {
        entity.setOrganisation(organisation);
        return entity;
    }

    private void writeFile(final String name, final String contents) throws Exception {
        Files.writeString(bootstrapDir.resolve(name), contents, StandardCharsets.UTF_8);
    }

    private BootstrapEntity existingLedgerRow(final String path, final String file, final String hash,
                                              final String entityId, final String entityType) {
        final BootstrapEntity entity = withOrganisation(BootstrapEntity.builder()
                .id(UUID.randomUUID().toString())
                .file(file)
                .path(path)
                .contentHash(hash)
                .entityId(entityId)
                .entityType(entityType)
                .date(new Date())
                .build(), TENANT);
        when(bootstrapRepository.findByPathAndTenant(path, TENANT)).thenReturn(List.of(entity));
        return entity;
    }

    private void stubModelParsing() throws Exception {
        final FhirConnectModel model = new FhirConnectModel();
        final Metadata metadata = new Metadata();
        metadata.setName("some-model");
        model.setMetadata(metadata);
        when(yamlParser.readValue(anyString(), eq(FhirConnectModel.class))).thenReturn(model);
    }

    private void stubModelUpsert(final String id) {
        final FhirConnectModelEntity entity = new FhirConnectModelEntity();
        entity.setId(id);
        when(fhirConnectManager.upsertModelMapper(any(), any(), anyString())).thenReturn(entity);
    }

    @Test
    public void nonMatchingFilesAreIgnored() throws Exception {
        writeFile("readme.txt", "not a mapping");
        new File(bootstrapDir.toFile(), "subdir.yaml").mkdirs();

        final BootstrapSummary summary = service.runBootstrap("req");

        // the directory named *.yaml must not fall through into the suffix chain
        assertEquals(0, summary.getCreated());
        assertEquals(0, summary.getFailed());
        assertTrue(summary.getFiles().isEmpty());
    }

    /**
     * Readiness must stay false until something explicitly marks the startup scan done - a plain re-run through
     * {@code POST /$bootstrap} is not the startup scan and must not flip it.
     */
    @Test
    public void startupScanComplete_isFalseUntilMarked() {
        assertFalse(service.isStartupScanComplete());

        service.runBootstrap("req");
        assertFalse(service.isStartupScanComplete());

        service.markStartupScanComplete();
        assertTrue(service.isStartupScanComplete());
    }

    /**
     * The runner reports readiness even when the scan throws, so an unparseable fixture cannot leave the
     * application permanently advertising itself as not ready.
     */
    @Test
    public void runner_marksComplete_evenWhenScanThrows() {
        final BootstrapService throwing = Mockito.mock(BootstrapService.class);
        when(throwing.runBootstrap(anyString())).thenThrow(new RuntimeException("boom"));

        final BootstrapRunner runner = new BootstrapRunner(throwing);
        assertThrows(RuntimeException.class, () -> runner.run(null));

        verify(throwing).markStartupScanComplete();
    }

    /**
     * The happy path: a successful startup scan leaves the application ready.
     */
    @Test
    public void runner_marksComplete_afterSuccessfulScan() {
        final BootstrapService ok = Mockito.mock(BootstrapService.class);

        new BootstrapRunner(ok).run(null);

        verify(ok).runBootstrap(anyString());
        verify(ok).markStartupScanComplete();
    }

    /** IGNORED is listed in the run's files and counted in its own counter, not in failed. */
    @Test
    public void ignoredOutcomeIsListedAndCountedAsIgnored() {
        final BootstrapSummary summary = BootstrapSummary.builder().build();

        summary.add(BootstrapFileResult.builder().path("foreign.json").outcome("IGNORED").build());

        assertEquals(1, summary.getIgnored());
        assertEquals(0, summary.getCreated());
        assertEquals(0, summary.getUpdated());
        assertEquals(0, summary.getUnchanged());
        assertEquals(0, summary.getFailed());
        assertEquals(1, summary.getFiles().size());
        assertEquals("IGNORED", summary.getFiles().get(0).getOutcome());
    }
}
