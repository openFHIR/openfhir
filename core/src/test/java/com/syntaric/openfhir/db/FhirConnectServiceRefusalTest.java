package com.syntaric.openfhir.db;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.syntaric.openfhir.OpenFhirAuthorizationContext;
import com.syntaric.openfhir.db.repository.FhirConnectContextRepository;
import com.syntaric.openfhir.db.repository.FhirConnectModelRepository;
import com.syntaric.openfhir.fc.schema.model.FhirConnectModel;
import com.syntaric.openfhir.producers.UserContextProducerInterface;
import com.syntaric.openfhir.rest.RequestValidationException;
import com.syntaric.openfhir.util.FhirConnectValidator;
import com.syntaric.openfhir.util.OpenFhirTestUtility;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

/**
 * A model mapper the validation refuses. The caller of the REST API is given the reasons; whoever reads the log
 * instead (the mapper came from the bootstrap directory, say) must find them there too.
 */
public class FhirConnectServiceRefusalTest {

    private static final String REASON = "Mapping 'section': slotContext with openehr: $reference would create a"
            + " separate composition, which is not supported.";

    private static FhirConnectModel modelThatAsksForASeparateComposition() throws Exception {
        return OpenFhirTestUtility.getYaml().readValue(
                "grammar: FHIRConnect/v1.0.0\n"
                        + "type: model\n"
                        + "metadata:\n"
                        + "  name: COMPOSITION.health_summary.v1\n"
                        + "  version: 0.0.1-alpha\n"
                        + "spec:\n"
                        + "  system: FHIR\n"
                        + "  version: R4\n"
                        + "  openEhrConfig:\n"
                        + "    archetype: openEHR-EHR-COMPOSITION.health_summary.v1\n"
                        + "  fhirConfig:\n"
                        + "    structureDefinition: http://hl7.org/fhir/StructureDefinition/Composition\n"
                        + "mappings:\n"
                        + "  - name: \"section\"\n"
                        + "    with:\n"
                        + "      fhir: \"$resource.section\"\n"
                        + "      openehr: \"$reference\"\n"
                        + "    slotContext: \"some-context\"\n",
                FhirConnectModel.class);
    }

    @Test
    public void theLogSaysWhyAMapperWasRefused() throws Exception {
        final FhirConnectModelRepository modelRepository = mock(FhirConnectModelRepository.class);
        final OpenFhirAuthorizationContext authContext = new OpenFhirAuthorizationContext();
        authContext.setTenant("tenant-1");
        authContext.setUserId("user-1");
        final UserContextProducerInterface userContextProducer = mock(UserContextProducerInterface.class);
        when(userContextProducer.getAuthContext()).thenReturn(authContext);
        final FhirConnectService service = new FhirConnectService(
                modelRepository, mock(FhirConnectContextRepository.class), new FhirConnectValidator(),
                userContextProducer);
        final Logger logger = (Logger) LoggerFactory.getLogger(FhirConnectService.class);
        final ListAppender<ILoggingEvent> logged = new ListAppender<>();
        logged.start();
        logger.addAppender(logged);

        final RequestValidationException e;
        try {
            e = assertThrows(RequestValidationException.class,
                             () -> service.upsertModelMapper(modelThatAsksForASeparateComposition(), null, "req-1"));
        } finally {
            logger.detachAppender(logged);
        }

        assertEquals(List.of(REASON), e.getMessages());
        assertEquals("Error occurred trying to validate semantic correctness of the mapper", e.getMessage());
        final List<String> errors = logged.list.stream().filter(event -> event.getLevel() == Level.ERROR)
                .map(ILoggingEvent::getFormattedMessage).toList();
        assertEquals(1, errors.size(), errors.toString());
        assertTrue(errors.get(0).startsWith("[req-1] "), errors.get(0));
        assertTrue(errors.get(0).contains(REASON), errors.get(0));
        verify(modelRepository, never()).save(any());
    }
}
