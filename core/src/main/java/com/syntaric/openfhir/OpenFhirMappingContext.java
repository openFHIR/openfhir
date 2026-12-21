package com.syntaric.openfhir;

import com.syntaric.openfhir.fc.OpenFhirFhirConnectModelMapper;
import com.syntaric.openfhir.util.FhirConnectModelMerger;
import com.syntaric.openfhir.fc.schema.context.Context;
import com.syntaric.openfhir.fc.schema.context.FhirConnectContext;
import com.syntaric.openfhir.fc.schema.model.FhirConnectModel;
import com.syntaric.openfhir.operations.MappingIssueCollector;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import lombok.Getter;
import lombok.extern.slf4j.Slf4j;


@Slf4j
public abstract class OpenFhirMappingContext {
    @Getter
    Map<String, OpenFhirContextRepository> repository = new HashMap<>();

    private static final String SUB_CONTEXT_KEY_PREFIX = "context:";

    protected final FhirConnectModelMerger modelMerger;

    public OpenFhirMappingContext(final FhirConnectModelMerger modelMerger) {
        this.modelMerger = modelMerger;
    }

    /**
     * Returns a fhir connect model mapper for a specific archetype within a template.
     */
    public List<OpenFhirFhirConnectModelMapper> getMapperForArchetype(final String templateId, final String archetypeId) {
        final OpenFhirContextRepository repoForTemplate = repository.get(normalizeTemplateId(templateId));
        if (repoForTemplate == null) {
            log.warn("No repo exists for template: {}", templateId);
            return null;
        }
        final List<OpenFhirFhirConnectModelMapper> fhirConnectMapper = repoForTemplate.getMappers().get(archetypeId);
        if (fhirConnectMapper == null) {
            return null;
        }
        return fhirConnectMapper.stream().map(OpenFhirFhirConnectModelMapper::copy).collect(Collectors.toList());
    }

    /**
     * Registry key of a sub-context. Sub-contexts are keyed by context name rather than template id, because
     * several sub-contexts may declare the same template id (and the same one as their parent).
     */
    public static String subContextKey(final String contextName) {
        return normalizeTemplateId(SUB_CONTEXT_KEY_PREFIX + contextName);
    }

    /**
     * Returns the model mappers of the start archetype of a registered sub-context, resolved with that
     * sub-context's own archetypes and extensions. Null if no such sub-context has been registered.
     */
    public List<OpenFhirFhirConnectModelMapper> getStartMappersForContext(final String contextName) {
        final String key = subContextKey(contextName);
        final OpenFhirContextRepository subContextRepo = repository.get(key);
        if (subContextRepo == null || subContextRepo.getStart() == null) {
            return null;
        }
        return getMapperForArchetype(key, subContextRepo.getStart());
    }

    /**
     * Resolved start archetype of a registered sub-context, or null if it has not been registered.
     */
    public String getStartOfContext(final String contextName) {
        final OpenFhirContextRepository subContextRepo = repository.get(subContextKey(contextName));
        return subContextRepo == null ? null : subContextRepo.getStart();
    }

    /**
     * Whether the context registered under the given key (a template id or a sub-context key) lists the given
     * sub-context under its 'contexts'.
     */
    public boolean declaresSubContext(final String repositoryKey, final String contextName) {
        final OpenFhirContextRepository repo = repository.get(normalizeTemplateId(repositoryKey));
        return repo != null && repo.getContexts() != null && repo.getContexts().contains(contextName);
    }

    /**
     * Groups joined model mappers by their name and by the archetype they map, which is how they are looked up
     * when a slot is followed.
     */
    protected static Map<String, List<OpenFhirFhirConnectModelMapper>> groupMappers(
            final List<OpenFhirFhirConnectModelMapper> joinedMappers) {
        final Map<String, List<OpenFhirFhirConnectModelMapper>> mappers = new HashMap<>();
        joinedMappers.forEach(mapperEntity -> {
            final String archetype = mapperEntity.getOpenEhrConfig().getArchetype();
            final String mappingName = mapperEntity.getName();
            if (mapperEntity.getFhirConfig() == null) {
                return;
            }
            mappers.computeIfAbsent(mappingName, k -> new ArrayList<>()).add(mapperEntity);
            if (!mappingName.equals(archetype)) {
                mappers.computeIfAbsent(archetype, k -> new ArrayList<>()).add(mapperEntity);
            }
        });
        return mappers;
    }

    /**
     * A context's start may reference a model mapper by name; resolves it to the archetype that mapper maps.
     */
    protected static String resolveStart(final Map<String, List<OpenFhirFhirConnectModelMapper>> mappers,
                                         final String start) {
        if (start == null) {
            return null;
        }
        final List<OpenFhirFhirConnectModelMapper> archetypeMappers = mappers.get(start);
        return archetypeMappers == null ? start : archetypeMappers.get(0).getOpenEhrConfig().getArchetype();
    }

    /**
     * Registers every sub-context the given context lists under 'contexts' (and theirs, recursively) as its
     * own repository under {@link #subContextKey(String)}, so a slotContext resolves its models from the
     * sub-context's archetypes and extensions rather than from the referencing context's.
     *
     * @param context context whose sub-contexts are to be registered
     * @param subContextByName finds a context by its metadata.name; returns null if there is none
     * @param mappersOfContext loads and joins the model mappers of a context
     * @throws IllegalArgumentException if a listed sub-context can't be found or the references are cyclic
     */
    protected void registerSubContexts(final FhirConnectContext context,
                                       final Function<String, FhirConnectContext> subContextByName,
                                       final Function<Context, List<OpenFhirFhirConnectModelMapper>> mappersOfContext) {
        registerSubContextsWithIssues(context, subContextByName,
                subContext -> new JoinedModels(mappersOfContext.apply(subContext.getContext()), List.of()));
    }

    /**
     * Same as {@link #registerSubContexts(FhirConnectContext, Function, Function)}, keeping the issues each
     * sub-context's models were joined with on that sub-context's repository, so {@link #reportIssues} reports
     * them too.
     *
     * @param modelsOfContext loads and joins the model mappers of a context, see {@link #joinModels}
     */
    protected void registerSubContextsWithIssues(final FhirConnectContext context,
                                                 final Function<String, FhirConnectContext> subContextByName,
                                                 final Function<FhirConnectContext, JoinedModels> modelsOfContext) {
        final Set<String> path = new LinkedHashSet<>();
        if (context.getMetadata() != null && context.getMetadata().getName() != null) {
            path.add(context.getMetadata().getName());
        }
        registerSubContexts(context, subContextByName, modelsOfContext, path);
    }

    private void registerSubContexts(final FhirConnectContext context,
                                     final Function<String, FhirConnectContext> subContextByName,
                                     final Function<FhirConnectContext, JoinedModels> modelsOfContext,
                                     final Set<String> path) {
        final List<String> subContextNames = context.getContext().getContexts();
        if (subContextNames == null) {
            return;
        }
        for (final String subContextName : subContextNames) {
            if (path.contains(subContextName)) {
                throw new IllegalArgumentException(
                        "Cyclic context reference: " + String.join(" -> ", path) + " -> " + subContextName);
            }
            final String key = subContextKey(subContextName);
            if (repository.containsKey(key)) {
                continue; // already registered (and its own sub-contexts with it)
            }
            final FhirConnectContext subContext = subContextByName.apply(subContextName);
            if (subContext == null) {
                throw new IllegalArgumentException(
                        "Couldn't find sub-context '" + subContextName + "' listed under contexts of '"
                                + (context.getMetadata() == null ? null : context.getMetadata().getName()) + "'.");
            }
            final JoinedModels joined = modelsOfContext.apply(subContext);
            final Map<String, List<OpenFhirFhirConnectModelMapper>> mappers = groupMappers(joined.mappers());
            final OpenFhirContextRepository subContextRepo = new OpenFhirContextRepository();
            subContextRepo.setMappers(mappers);
            subContextRepo.setStart(resolveStart(mappers, subContext.getContext().getStart()));
            subContextRepo.setContexts(subContext.getContext().getContexts());
            subContextRepo.setIssues(joined.issues());

            path.add(subContextName);
            registerSubContexts(subContext, subContextByName, modelsOfContext, path);
            path.remove(subContextName);

            repository.put(key, subContextRepo);
        }
    }

    /**
     * Model mappers joined for a context, with the problems found while resolving the names the context lists.
     *
     * @param mappers the joined model mappers; copied, never null
     * @param issues  warnings to report on every request that uses these mappers; copied, never null
     */
    public record JoinedModels(List<OpenFhirFhirConnectModelMapper> mappers, List<String> issues) {
        public JoinedModels {
            mappers = mappers == null ? List.of() : List.copyOf(mappers);
            issues = issues == null ? List.of() : List.copyOf(issues);
        }
    }

    /**
     * Resolves the model mappers a context lists under 'archetypes' and the extensions it lists under
     * 'extensions' by their metadata.name, and joins them. A listed name that resolves to no model mapper is left
     * out, and is returned as an issue naming the context, the name and the list it is in, so it is not dropped
     * silently. Only a context none of whose archetypes resolve, or none of whose (listed) extensions resolve,
     * fails.
     *
     * @param contextName   name of the context, for the issues, see {@link #contextName(FhirConnectContext)}
     * @param context       the context whose models are joined
     * @param modelsByNames looks the given names up; returns the models found, in any order
     * @throws IllegalArgumentException if no archetype, or no listed extension, resolves
     */
    protected JoinedModels joinModels(final String contextName, final Context context,
                                      final Function<List<String>, List<FhirConnectModel>> modelsByNames) {
        final List<String> issues = new ArrayList<>();
        final List<FhirConnectModel> coreModels = context.getArchetypes() == null || context.getArchetypes().isEmpty()
                ? List.of() : Objects.requireNonNullElse(modelsByNames.apply(context.getArchetypes()), List.of());
        if (coreModels.isEmpty()) {
            log.error("Couldn't find any model entities that would match {}", context.getArchetypes());
            throw new IllegalArgumentException("Couldn't find any model entities for this template.");
        }
        missingNames(context.getArchetypes(), coreModels).forEach(name -> issues.add(String.format(
                "Context '%s': no model mapper found for archetype '%s' listed under archetypes; it is not mapped.",
                contextName, name)));

        List<FhirConnectModel> extensionModels = null;
        if (context.getExtensions() == null || context.getExtensions().isEmpty()) {
            log.debug("No extensions defined.");
        } else {
            extensionModels = Objects.requireNonNullElse(modelsByNames.apply(context.getExtensions()), List.of());
            if (extensionModels.isEmpty()) {
                log.error("Couldn't find extension model mappers ({}) in the database.", context.getExtensions());
                throw new IllegalArgumentException("Couldn't find defined extension model mappers in the database.");
            }
            missingNames(context.getExtensions(), extensionModels).forEach(name -> issues.add(String.format(
                    "Context '%s': no model mapper found for extension '%s' listed under extensions; the extension "
                            + "is not applied.", contextName, name)));
        }
        issues.forEach(log::warn);
        return new JoinedModels(modelMerger.joinModelMappers(coreModels, extensionModels), issues);
    }

    private static List<String> missingNames(final List<String> listed, final List<FhirConnectModel> found) {
        final Set<String> foundNames = found.stream()
                .map(model -> model == null || model.getMetadata() == null ? null : model.getMetadata().getName())
                .collect(Collectors.toSet());
        return listed.stream().filter(name -> !foundNames.contains(name)).distinct().toList();
    }

    /**
     * How issues name a context: its metadata.name, or its template id if it has no name.
     */
    protected static String contextName(final FhirConnectContext context) {
        if (context.getMetadata() != null && context.getMetadata().getName() != null) {
            return context.getMetadata().getName();
        }
        return context.getContext() == null || context.getContext().getTemplate() == null ? null
                : context.getContext().getTemplate().getId();
    }

    /**
     * Reports the issues kept with the repository of the given template, and with the repositories of the
     * sub-contexts it declares (all of them, recursively, whether or not the payload enters them), into the given
     * collector as warnings. The repository may come from a cache, so this is called on every request; an issue
     * the collector already holds is not added again.
     *
     * @param templateId     template id of the context, as given to the mapping (normalized here)
     * @param issueCollector collector of the current request; never null
     * @throws NullPointerException if issueCollector is null
     */
    protected void reportIssues(final String templateId, final MappingIssueCollector issueCollector) {
        Objects.requireNonNull(issueCollector, "issueCollector");
        reportIssues(repository.get(normalizeTemplateId(templateId)), issueCollector, new HashSet<>());
    }

    private void reportIssues(final OpenFhirContextRepository repo, final MappingIssueCollector issueCollector,
                              final Set<String> reportedContexts) {
        if (repo == null) {
            return;
        }
        for (final String issue : repo.getIssues()) {
            if (issueCollector.getIssues().stream().noneMatch(i -> issue.equals(i.diagnostics()))) {
                issueCollector.addWarning(issue);
            }
        }
        if (repo.getContexts() != null) {
            for (final String subContextName : repo.getContexts()) {
                if (reportedContexts.add(subContextName)) {
                    reportIssues(repository.get(subContextKey(subContextName)), issueCollector, reportedContexts);
                }
            }
        }
    }

    public static String normalizeTemplateId(final String templateId) {
        if (templateId == null) {
            return null;
        }
        return templateId.toLowerCase().replace(" ", "_");
    }
}
