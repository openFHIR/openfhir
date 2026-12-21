package com.syntaric.openfhir.db;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import com.syntaric.openfhir.OpenFhirAuthorizationContext;
import com.syntaric.openfhir.db.entity.FhirConnectContextEntity;
import com.syntaric.openfhir.db.repository.FhirConnectContextRepository;
import com.syntaric.openfhir.db.repository.FhirConnectModelRepository;
import com.syntaric.openfhir.fc.schema.context.FhirConnectContext;
import com.syntaric.openfhir.producers.UserContextProducerInterface;
import com.syntaric.openfhir.rest.RequestValidationException;
import com.syntaric.openfhir.util.FhirConnectValidator;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * The {@code metadata.name} of a context mapper identifies it (FHIRConnect spec, Header > Metadata): a sub-context is
 * entered by it via {@code slotContext}, and so is a root context entered nested. No two context mappers of a tenant
 * may therefore share a name, whatever their scope.
 */
public class FhirConnectServiceContextNameTest {

    private static final String TENANT = "tenant-1";

    private FhirConnectContextRepository contextRepository;
    private FhirConnectService service;
    private final List<FhirConnectContextEntity> stored = new ArrayList<>();

    @BeforeEach
    public void setUp() {
        contextRepository = mock(FhirConnectContextRepository.class);
        when(contextRepository.findByTenant(TENANT)).thenReturn(stored);
        when(contextRepository.readByTenant(anyString(), anyString())).thenAnswer(invocation -> stored.stream()
                .filter(e -> TENANT.equals(invocation.getArgument(0))
                        && e.getId().equals(invocation.getArgument(1)))
                .findFirst().orElse(null));
        when(contextRepository.save(any())).thenAnswer(invocation -> invocation.getArgument(0));

        final FhirConnectModelRepository modelRepository = mock(FhirConnectModelRepository.class);
        when(modelRepository.findByTenantAndName(anyList(), anyString())).thenReturn(List.of());

        final OpenFhirAuthorizationContext authContext = new OpenFhirAuthorizationContext();
        authContext.setTenant(TENANT);
        authContext.setUserId("user-1");
        final UserContextProducerInterface userContextProducer = mock(UserContextProducerInterface.class);
        when(userContextProducer.getAuthContext()).thenReturn(authContext);

        service = new FhirConnectService(modelRepository, contextRepository, new FhirConnectValidator(),
                                         userContextProducer);
    }

    @Test
    public void createOfARootContextWithTheNameOfAStoredRootContextIsRejected() throws Exception {
        store("ctx-1", root("KDS_Person.context", "KDS_Person"));

        final RequestValidationException e = assertThrows(RequestValidationException.class,
                () -> service.upsertContextMapper(root("KDS_Person.context", "KDS_Person_Pseudonymisiert"), null,
                                                  "req"));

        assertEquals(List.of("A context mapper with the name 'KDS_Person.context' already exists."),
                     e.getMessages());
        verify(contextRepository, never()).save(any());
    }

    @Test
    public void createOfARootContextWithTheNameOfAStoredSubContextIsRejected() throws Exception {
        store("ctx-1", root("summary.context", "Summary"));
        store("ctx-2", sub("problem.context", "Problem List"));

        final RequestValidationException e = assertThrows(RequestValidationException.class,
                () -> service.upsertContextMapper(root("problem.context", "Problems"), null, "req"));

        assertEquals(List.of("A context mapper with the name 'problem.context' already exists."), e.getMessages());
        verify(contextRepository, never()).save(any());
    }

    @Test
    public void createOfASubContextWithTheNameOfAStoredRootContextIsRejected() throws Exception {
        store("ctx-1", root("summary.context", "Summary"));

        final RequestValidationException e = assertThrows(RequestValidationException.class,
                () -> service.upsertContextMapper(sub("summary.context", "Summary"), null, "req"));

        assertEquals(List.of("A context mapper with the name 'summary.context' already exists."), e.getMessages());
        verify(contextRepository, never()).save(any());
    }

    @Test
    public void createOfARootContextWithAFreeNameAndTemplateIsSaved() throws Exception {
        store("ctx-1", root("KDS_Person.context", "KDS_Person"));

        service.upsertContextMapper(root("KDS_Person_Pseudonymisiert.context", "KDS_Person_Pseudonymisiert"), null,
                                    "req");

        verify(contextRepository).save(any());
    }

    @Test
    public void updateOfAContextThatKeepsItsNameIsSaved() throws Exception {
        store("ctx-1", root("growth.context", "Growth chart1"));
        store("ctx-2", root("other.context", "Other"));

        final FhirConnectContextEntity saved = service.upsertContextMapper(root("growth.context", "Growth chart"),
                                                                           "ctx-1", "req");

        assertEquals("ctx-1", saved.getId());
    }

    @Test
    public void updateThatRenamesAContextToAFreeNameIsSaved() throws Exception {
        store("ctx-1", root("growth.context", "Growth chart"));
        store("ctx-2", root("other.context", "Other"));

        final FhirConnectContextEntity saved = service.upsertContextMapper(root("growth-v2.context", "Growth chart"),
                                                                           "ctx-1", "req");

        assertEquals("ctx-1", saved.getId());
    }

    @Test
    public void updateThatRenamesAContextToTheNameOfAnotherContextIsRejected() throws Exception {
        store("ctx-1", root("growth.context", "Growth chart"));
        store("ctx-2", root("other.context", "Other"));

        final RequestValidationException e = assertThrows(RequestValidationException.class,
                () -> service.upsertContextMapper(root("other.context", "Growth chart"), "ctx-1", "req"));

        assertEquals(List.of("A context mapper with the name 'other.context' already exists."), e.getMessages());
        verify(contextRepository, never()).save(any());
    }

    @Test
    public void updateThatRenamesASubContextToTheNameOfAnotherContextIsRejected() throws Exception {
        store("ctx-1", root("summary.context", "Summary"));
        store("ctx-2", sub("problem.context", "Problem List"));

        final RequestValidationException e = assertThrows(RequestValidationException.class,
                () -> service.upsertContextMapper(sub("summary.context", "Problem List"), "ctx-2", "req"));

        assertEquals(List.of("A context mapper with the name 'summary.context' already exists."), e.getMessages());
        verify(contextRepository, never()).save(any());
    }

    /**
     * Two contexts stored with the same name before the name had to be unique stay updatable under that name, so
     * that redeploying them (e.g. by the bootstrap) keeps working until one is renamed.
     */
    @Test
    public void updateOfAContextThatAlreadySharedItsNameBeforeIsSaved() throws Exception {
        store("ctx-1", root("KDS_Person.context", "KDS_Person"));
        store("ctx-2", root("KDS_Person.context", "KDS_Person_Pseudonymisiert"));

        final FhirConnectContextEntity saved = service.upsertContextMapper(
                root("KDS_Person.context", "KDS_Person_Pseudonymisiert"), "ctx-2", "req");

        assertEquals("ctx-2", saved.getId());
    }

    /**
     * A slotContext finds its sub-context by the name normalised the way sub-context keys are (lower case, spaces as
     * underscores), so two names that only differ in that could not be told apart.
     */
    @Test
    public void createOfAContextWhoseNameDiffersOnlyInCaseAndSpacesIsRejected() throws Exception {
        store("ctx-1", root("summary.context", "Summary"));
        store("ctx-2", sub("Problem List", "Problem List"));

        final RequestValidationException e = assertThrows(RequestValidationException.class,
                () -> service.upsertContextMapper(sub("problem_list", "Problem List"), null, "req"));

        assertEquals(List.of("A context mapper with the name 'problem_list' already exists as 'Problem List'"
                                     + " (names that differ only in case, or in spaces and underscores, are the same)."),
                     e.getMessages());
        verify(contextRepository, never()).save(any());
    }

    /**
     * The leniency for names shared before they had to be unique only covers keeping that name: a context that
     * shares one with another may not be moved onto the name of a third.
     */
    @Test
    public void updateThatMovesALegacyDuplicateOntoTheNameOfAnotherContextIsRejected() throws Exception {
        store("ctx-1", root("N.context", "Template A"));
        store("ctx-2", root("M.context", "Template B"));
        store("ctx-3", root("N.context", "Template C"));

        final RequestValidationException e = assertThrows(RequestValidationException.class,
                () -> service.upsertContextMapper(root("M.context", "Template A"), "ctx-1", "req"));

        assertEquals(List.of("A context mapper with the name 'M.context' already exists."), e.getMessages());
        verify(contextRepository, never()).save(any());
    }

    @Test
    public void createWhoseTemplateAndNameAreBothTakenReportsBoth() throws Exception {
        store("ctx-1", root("growth.context", "Growth chart"));

        final RequestValidationException e = assertThrows(RequestValidationException.class,
                () -> service.upsertContextMapper(root("growth.context", "Growth chart"), null, "req"));

        assertEquals(List.of("A context mapper for this template already exists.",
                             "A context mapper with the name 'growth.context' already exists."), e.getMessages());
    }

    /**
     * The bootstrap finds the stored context a sub-context file updates by its name. That lookup has to compare names
     * the way the uniqueness check does, or a file whose name differs from its stored version only in case or in
     * spaces and underscores is taken for a create and refused because of its own stored version.
     */
    @Test
    public void aContextFoundByANameDifferingOnlyInCaseAndSpacesIsUpdatable() throws Exception {
        store("ctx-1", root("summary.context", "Summary"));
        store("ctx-2", sub("Problem List", "Problem List"));

        final FhirConnectContextEntity found = service.findContextByName("problem_list");

        assertEquals("ctx-2", found == null ? null : found.getId());
        final FhirConnectContextEntity saved = service.upsertContextMapper(sub("problem_list", "Problem List"),
                                                                           found.getId(), "req");
        assertEquals("ctx-2", saved.getId());
    }

    /**
     * Of two contexts stored under the same name before it had to be unique, the one spelled exactly as asked wins.
     */
    @Test
    public void aLookupByNamePrefersTheExactSpelling() throws Exception {
        store("ctx-1", sub("problem_list", "Problem List"));
        store("ctx-2", sub("Problem List", "Problem List"));

        assertEquals("ctx-2", service.findContextByName("Problem List").getId());
        assertEquals("ctx-1", service.findContextByName("problem_list").getId());
    }

    private void store(final String id, final FhirConnectContext context) {
        stored.add(FhirConnectContextEntity.builder().id(id).fhirConnectContext(context).build());
    }

    private static FhirConnectContext root(final String name, final String templateId) throws Exception {
        return parse(name, templateId, "");
    }

    private static FhirConnectContext sub(final String name, final String templateId) throws Exception {
        return parse(name, templateId, "  scope: sub\n");
    }

    private static FhirConnectContext parse(final String name, final String templateId, final String scope)
            throws Exception {
        final String yaml = """
                grammar: FHIRConnect/v1.0.0
                type: context
                metadata:
                  name: "%s"
                  version: 0.0.1
                spec:
                  system: FHIR
                  version: R4
                context:
                %s  profile:
                    url: "http://example.org/StructureDefinition/x"
                  template:
                    id: "%s"
                  archetypes:
                    - "OBSERVATION.x.v1"
                  start: "OBSERVATION.x.v1"
                """.formatted(name, scope, templateId);
        return new ObjectMapper(new YAMLFactory()).readValue(yaml, FhirConnectContext.class);
    }
}
