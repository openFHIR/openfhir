package com.syntaric.openfhir;

import com.syntaric.openfhir.fc.OpenFhirFhirConnectModelMapper;
import lombok.Data;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;

@Slf4j
@Component
@Data
public class OpenFhirContextRepository {
    private Map<String, List<OpenFhirFhirConnectModelMapper>> mappers;
    /**
     * Resolved start archetype of the context this repository was built from. Only set for sub-contexts,
     * where it is the entry point when the context is entered via slotContext.
     */
    private String start;
    /**
     * Names of the sub-contexts declared (context.contexts) by the context this repository was built from.
     */
    private List<String> contexts;
    /**
     * Problems found while this repository was built, such as a name listed under the context's archetypes or
     * extensions that has no model mapper. They follow from the mapping content alone, so they are kept with the
     * repository and reported on every request that uses it (see
     * {@link OpenFhirMappingContext#reportIssues(String, com.syntaric.openfhir.operations.MappingIssueCollector)}).
     * Never null, and an immutable copy: the repository is request-scoped here, but a subclass may keep it (or its
     * parts) in an application-scoped cache shared by concurrent requests.
     */
    private List<String> issues = List.of();

    public void setIssues(final List<String> issues) {
        this.issues = issues == null ? List.of() : List.copyOf(issues);
    }
}
