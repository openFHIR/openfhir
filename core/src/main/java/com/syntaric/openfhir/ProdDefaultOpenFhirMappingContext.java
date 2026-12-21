package com.syntaric.openfhir;

import com.syntaric.openfhir.db.entity.FhirConnectContextEntity;
import com.syntaric.openfhir.db.entity.FhirConnectModelEntity;
import com.syntaric.openfhir.fc.OpenFhirFhirConnectModelMapper;
import com.syntaric.openfhir.fc.schema.context.Context;
import com.syntaric.openfhir.fc.schema.context.FhirConnectContext;
import com.syntaric.openfhir.fc.schema.model.FhirConnectModel;
import com.syntaric.openfhir.manager.FhirConnectManager;
import com.syntaric.openfhir.operations.MappingIssueCollector;
import com.syntaric.openfhir.util.FhirConnectModelMerger;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.web.context.annotation.RequestScope;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * RequestScoped cache of all the needed information for mapping (Context mappers, Model mappers and parsed
 * OPERATIONALTEMPLATE and WebTemplate. This is requested multiple time throughout the mapping but except for the first
 * time, should only be taken from cache directly to avoid performance issues
 */
@Component
@RequestScope
@Slf4j
public class ProdDefaultOpenFhirMappingContext extends OpenFhirMappingContext {

    private final FhirConnectManager fhirConnectManager;

    @Autowired
    public ProdDefaultOpenFhirMappingContext(final FhirConnectManager fhirConnectManager,
                                             final FhirConnectModelMerger modelMerger) {
        super(modelMerger);
        this.fhirConnectManager = fhirConnectManager;
    }

    /**
     * Builds the repository of the given context unless this request already has it (see
     * {@link #initMappingCache(FhirConnectContext)}), then reports the issues kept with it into the given collector,
     * see {@link #reportIssues}: a model mapper or extension the context lists that isn't uploaded is reported on
     * every request, not only on the one that built the repository. This is the only public entry point; a caller
     * that has no outcome to return the issues in passes a collector of its own and leaves them out deliberately.
     *
     * @param issueCollector collector of the current request; never null
     * @throws NullPointerException if issueCollector is null
     */
    public void initMappingCache(final FhirConnectContext context, final MappingIssueCollector issueCollector) {
        Objects.requireNonNull(issueCollector, "issueCollector");
        initMappingCache(context);
        reportIssues(context.getContext().getTemplate().getId(), issueCollector);
    }

    /**
     * Builds the repository of the given context (and of its sub-contexts) unless it already exists, keeping the
     * issues found while joining their models with it. Reports nothing, so it is not public: callers use
     * {@link #initMappingCache(FhirConnectContext, MappingIssueCollector)}, and so should code in this package,
     * which {@code protected} does not keep out. Subclasses override it to change where the repository comes from
     * (e.g. an application-scoped cache); keep the override protected.
     */
    protected void initMappingCache(final FhirConnectContext context) {
        final String templateId = context.getContext().getTemplate().getId();
        final String normalizedRepoId = normalizeTemplateId(templateId);
        if (repository.containsKey(normalizedRepoId)) {
            log.info("Repository for template {} already initialized", normalizedRepoId);
            return;
        }
        final OpenFhirContextRepository fhirContextRepo = new OpenFhirContextRepository();

        final JoinedModels joined = loadJoinedModels(context);
        final Map<String, List<OpenFhirFhirConnectModelMapper>> mappers = groupMappers(joined.mappers());

        fhirContextRepo.setMappers(mappers);
        fhirContextRepo.setContexts(context.getContext().getContexts());
        fhirContextRepo.setIssues(joined.issues());

        context.getContext().setStart(resolveStart(mappers, context.getContext().getStart()));

        registerSubContextsWithIssues(context, tenantContextByName(), this::loadJoinedModels);

        repository.put(normalizedRepoId, fhirContextRepo);
    }

    /**
     * Finds a context by its metadata.name among the tenant's contexts; these are only loaded when a context
     * actually references a sub-context, and then only once.
     */
    private Function<String, FhirConnectContext> tenantContextByName() {
        final List<FhirConnectContextEntity> tenantContexts = new ArrayList<>();
        final boolean[] loaded = {false};
        return name -> {
            if (!loaded[0]) {
                final List<FhirConnectContextEntity> all = fhirConnectManager.allUserContextEntities();
                if (all != null) {
                    tenantContexts.addAll(all);
                }
                loaded[0] = true;
            }
            return tenantContexts.stream()
                    .map(FhirConnectContextEntity::getFhirConnectContext)
                    .filter(c -> c != null && c.getMetadata() != null && name.equals(c.getMetadata().getName()))
                    .findFirst()
                    .orElse(null);
        };
    }

    /**
     * Joins the model mappers and extensions the given context lists, as stored for the tenant, with the issues
     * found while resolving them (see {@link #joinModels}).
     *
     * @throws IllegalArgumentException if none of the archetypes, or none of the listed extensions, is stored
     */
    protected JoinedModels loadJoinedModels(final FhirConnectContext context) {
        return joinModels(contextName(context), context.getContext(), this::findModels);
    }

    /**
     * Same as {@link #loadJoinedModels(FhirConnectContext)} without the issues: names that resolve to no stored
     * model mapper are left out, and logged, not collected, so no request reports them. Kept, protected, only so a
     * subclass built against the previous version still compiles.
     *
     * @deprecated use {@link #loadJoinedModels(FhirConnectContext)}, which also returns the issues to report
     */
    @Deprecated(forRemoval = true)
    protected List<OpenFhirFhirConnectModelMapper> prepareJoinedModels(final Context context) {
        final String templateId = context.getTemplate() == null ? null : context.getTemplate().getId();
        return joinModels(templateId, context, this::findModels).mappers();
    }

    private List<FhirConnectModel> findModels(final List<String> names) {
        final List<FhirConnectModelEntity> entities = fhirConnectManager.findModelsByNames(names);
        if (entities == null) {
            return List.of();
        }
        return entities.stream()
                .map(FhirConnectModelEntity::getFhirConnectModel)
                .collect(Collectors.toList());
    }

}
