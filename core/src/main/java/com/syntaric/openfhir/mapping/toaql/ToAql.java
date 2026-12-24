package com.syntaric.openfhir.mapping.toaql;

import com.syntaric.openfhir.OpenFhirContextRepository;
import com.syntaric.openfhir.OpenFhirMappingContext;
import com.syntaric.openfhir.ProdDefaultOpenFhirMappingContext;
import com.syntaric.openfhir.aql.FhirQueryParam;
import com.syntaric.openfhir.aql.ToAqlRequest;
import com.syntaric.openfhir.aql.ToAqlResponse;
import com.syntaric.openfhir.db.entity.FhirConnectContextEntity;
import com.syntaric.openfhir.fc.OpenFhirFhirConnectModelMapper;
import com.syntaric.openfhir.fc.schema.context.Context;
import com.syntaric.openfhir.fc.schema.context.ContextQuery;
import com.syntaric.openfhir.fc.schema.model.Condition;
import com.syntaric.openfhir.fc.schema.model.Mapping;
import com.syntaric.openfhir.fc.schema.model.Preprocessor;
import com.syntaric.openfhir.manager.FhirConnectManager;
import com.syntaric.openfhir.manager.OptManager;
import com.syntaric.openfhir.mapping.helpers.HelpersCreator;
import com.syntaric.openfhir.mapping.helpers.MappingHelper;
import com.syntaric.openfhir.operations.MappingIssueCollector;
import com.syntaric.openfhir.rest.RequestValidationException;
import com.syntaric.openfhir.util.OpenEhrTemplateUtils;
import com.syntaric.openfhir.util.OpenFhirMapperUtils;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.stream.Collectors;
import lombok.Builder;
import lombok.Data;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.ehrbase.openehr.sdk.webtemplate.model.WebTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static com.syntaric.openfhir.fc.FhirConnectConst.CONDITION_OPERATOR_NOT_OF;
import static com.syntaric.openfhir.fc.FhirConnectConst.CONDITION_OPERATOR_ONE_OF;

@Component
@Slf4j
public class ToAql {

    private final FhirConnectManager fhirConnectManager;
    private final OpenFhirMapperUtils openFhirMapperUtils;
    private final OpenFhirMappingContext openFhirMappingContext;
    private final ToAqlMappingEngine toAqlMappingEngine;
    private final HelpersCreator helpersCreator;
    private final OpenEhrTemplateUtils templateUtils;
    private final ProdDefaultOpenFhirMappingContext prodOpenFhirMappingContext;
    private final OptManager optManager;

    @Autowired
    public ToAql(final FhirConnectManager fhirConnectManager,
                 final OpenFhirMapperUtils openFhirMapperUtils,
                 final OpenFhirMappingContext openFhirMappingContext,
                 final ToAqlMappingEngine toAqlMappingEngine, HelpersCreator helpersCreator,
                 final OpenEhrTemplateUtils templateUtils,
                 final ProdDefaultOpenFhirMappingContext prodOpenFhirMappingContext,
                 final OptManager optManager) {
        this.fhirConnectManager = fhirConnectManager;
        this.openFhirMapperUtils = openFhirMapperUtils;
        this.openFhirMappingContext = openFhirMappingContext;
        this.toAqlMappingEngine = toAqlMappingEngine;
        this.helpersCreator = helpersCreator;
        this.templateUtils = templateUtils;
        this.prodOpenFhirMappingContext = prodOpenFhirMappingContext;
        this.optManager = optManager;
    }

    public ToAqlResponse toAql(final ToAqlRequest toAqlRequest) {
        final String template = toAqlRequest.getTemplate();
        final String fhirFullUrl = toAqlRequest.getFhirFullUrl();
        log.info("Invoking toAql with {}", toAqlRequest);
        final String resourceType = openFhirMapperUtils.parseFhirResourceType(fhirFullUrl);
        final List<FhirQueryParam> queryParams = openFhirMapperUtils.parseFhirQueryParams(fhirFullUrl);
        log.debug("Parsed FHIR resource type '{}' and query params {} from URL '{}'",
                  resourceType, queryParams, fhirFullUrl);
        final String profileUrl = queryParams.stream().filter(p -> "_profile".equals(p.getName()))
                .map(param -> {
                    param.setHandled(true);
                    return param.getValue();
                }).findFirst().orElse(null);

        final FhirConnectContextEntity relevantContext = getContext(template, profileUrl);
        if (relevantContext == null && (StringUtils.isNotEmpty(template) || StringUtils.isNotEmpty(profileUrl))) {
            final String formattedError = String.format(
                    "Couldn't find context relevant to template %s or profile %s",
                    template, profileUrl);
            log.error(formattedError);
            throw new RequestValidationException(formattedError, null);
        } else if (relevantContext != null) {
            // first see if we have hardcoded aqls in our context files
            final ToAqlResponse contextResponse = findQueryResponse(List.of(relevantContext), resourceType, queryParams);
            if (contextResponse != null) {
                return contextResponse;
            }
        }

        // sub-contexts are never a root, they are only reached through the slotContext of the context using them
        final List<FhirConnectContextEntity> allUserContexts = fhirConnectManager.allUserContextEntities().stream()
                .filter(c -> !c.getFhirConnectContext().getContext().isSubContext())
                .toList();
        final ToAqlResponse userContextResponse = findQueryResponse(allUserContexts, resourceType, queryParams);
        if (userContextResponse != null) {
            return userContextResponse;
        }

        final List<ToAqlModels> allModels = getRelevantModelEntities(relevantContext, allUserContexts);
        final List<ToAqlModels> narrowedByResourceType = new ArrayList<>();

        narrowByResourceTypeAndPrecondition(allModels, resourceType, narrowedByResourceType, queryParams);

        final Map<String, List<MappingHelper>> cacheHelpersOfTemplate = new HashMap<>();

        for (final ToAqlModels aModel : narrowedByResourceType) {
            final String templateId = OpenFhirMappingContext.normalizeTemplateId(aModel.getContext().getTemplateId());
            final WebTemplate webTemplate = templateUtils.parseWebTemplate(
                    optManager.byTemplateIdAndOrganization(templateId));

            final List<MappingHelper> mappers;
            if (cacheHelpersOfTemplate.containsKey(templateId)) {
                mappers = cacheHelpersOfTemplate.get(templateId);
            } else {
                mappers = helpersCreator.constructHelpers(templateId,
                                                          aModel.getContext()
                                                                  .getFhirConnectContext()
                                                                  .getContext()
                                                                  .getStart(),
                                                          aModel.getContext()
                                                                  .getFhirConnectContext()
                                                                  .getContext()
                                                                  .getArchetypes(),
                                                          webTemplate).values().stream()
                        .flatMap(List::stream)
                        .collect(Collectors.toList());
                cacheHelpersOfTemplate.put(templateId, mappers);
            }

            final List<OpenFhirFhirConnectModelMapper> relevantModelMappers = aModel.getModelMappers();


            aModel.setMappingHelpers(getRelevantMappingHelpers(relevantModelMappers,
                                                               mappers,
                                                               new ArrayList<>()));
        }

        return toAqlMappingEngine.map(narrowedByResourceType, resourceType, queryParams,
                                      toAqlRequest.getTemplate() != null || profileUrl != null);
    }

    private ToAqlResponse findQueryResponse(final List<FhirConnectContextEntity> contexts,
                                             final String resourceType,
                                             final List<FhirQueryParam> queryParams) {
        for (final FhirConnectContextEntity contextEntity : contexts) {
            final Context context = contextEntity.getFhirConnectContext().getContext();
            final List<ContextQuery> queries = context.getQuery();
            if (queries != null) {
                for (final ContextQuery query : queries) {
                    if (queryMatchesAnyRule(resourceType, queryParams, query.getRules())) {
                        return new ToAqlResponse().addAql(query.getAql(), ToAqlResponse.AqlType.COMPOSITION,
                                                          context.getTemplate().getId());
                    }
                }
            }
        }
        return null;
    }

    static boolean queryMatchesAnyRule(final String resourceType,
                                       final List<FhirQueryParam> queryParams,
                                       final List<String> rules) {
        if (rules == null || rules.isEmpty()) {
            return false;
        }
        return rules.stream().anyMatch(rule -> matchesRule(resourceType, queryParams, rule));
    }

    static boolean matchesRule(final String resourceType,
                               final List<FhirQueryParam> queryParams,
                               final String rule) {
        if (rule == null) {
            return false;
        }
        // operation rule e.g. "$summary"
        if (rule.startsWith("$")) {
            return queryParams.stream().anyMatch(p -> rule.equals(p.getOperation()));
        }
        // resource[?params] rule e.g. "Condition?code=123&category=lab"
        final int qIdx = rule.indexOf('?');
        final String ruleResource = qIdx < 0 ? rule : rule.substring(0, qIdx);
        if (!ruleResource.equals(resourceType)) {
            return false;
        }
        if (qIdx < 0) {
            return true; // resource matches, no params required
        }
        final String paramsPart = rule.substring(qIdx + 1);
        for (final String pair : paramsPart.split("&")) {
            final String[] kv = pair.split("=", 2);
            final String ruleKey = kv[0];
            final String ruleVal = kv.length > 1 ? kv[1] : null;
            final boolean found = queryParams.stream().anyMatch(p ->
                    p.getName().equals(ruleKey) && (ruleVal == null || ruleVal.equals(p.getValue())));
            if (!found) {
                return false;
            }
        }
        return true;
    }

    /**
     * The helpers of the relevant model mappers, wherever in the helper tree they are (a slotted model sits below
     * the slot's helper): the topmost helper of each, since a helper's children are reached through it (and its
     * conditions) when the query params are matched, see {@link ToAqlMappingEngine#findByFhirPath}.
     */
    final List<MappingHelper> getRelevantMappingHelpers(final List<OpenFhirFhirConnectModelMapper> relevantModelMappers,
                                                        final List<MappingHelper> mappers,
                                                        final List<MappingHelper> relevanOnes) {
        for (final MappingHelper mapper : mappers) {
            final boolean relevant = relevantModelMappers.stream()
                    .anyMatch(m -> mapper.getModelMetadataName().equals(m.getName()));
            if (relevant) {
                relevanOnes.add(mapper);
            } else if (mapper.getChildren() != null && !mapper.getChildren().isEmpty()) {
                getRelevantMappingHelpers(relevantModelMappers, mapper.getChildren(), relevanOnes);
            }
        }
        return relevanOnes;
    }

    /**
     * Narrows down all models by resource type, also following the slotArchetypes
     */
    private void narrowByResourceTypeAndPrecondition(final List<ToAqlModels> allModels,
                                                     final String resourceType,
                                                     final List<ToAqlModels> relevantModels,
                                                     final List<FhirQueryParam> queryParams) {
        for (final ToAqlModels aModel : allModels) {
            if (aModel.getModelMappers() == null) {
                continue;
            }
            for (final OpenFhirFhirConnectModelMapper modelMapper : aModel.getModelMappers()) {
                narrowByResourceTypeAndPrecondition(modelMapper, null, resourceType, aModel, relevantModels,
                                                    queryParams);
            }
        }
    }

    private void narrowByResourceTypeAndPrecondition(final OpenFhirFhirConnectModelMapper theSlot,
                                                     final String comingFromSlot,
                                                     final String resourceType,
                                                     final ToAqlModels lookingIntoModel,
                                                     final List<ToAqlModels> relevantModels,
                                                     final List<FhirQueryParam> queryParams) {
        if (theSlot == null) {
            // slot doesnt exist within this AqlModel, which means FhirConnect mapping is not ok
            return;
        }
        if (resourceType.equals(theSlot.getFhirConfig().getResource()) && preconditionPasses(resourceType, theSlot,
                                                                                             queryParams)) {
            relevantModels.add(lookingIntoModel);
        }
        narrowByResourceTypeAndPrecondition(theSlot.getMappings(), comingFromSlot, resourceType,
                                            lookingIntoModel, relevantModels, queryParams);
    }

    private void narrowByResourceTypeAndPrecondition(final List<Mapping> mappings,
                                                     final String comingFromSlot,
                                                     final String resourceType,
                                                     final ToAqlModels lookingIntoModel,
                                                     final List<ToAqlModels> relevantModels,
                                                     final List<FhirQueryParam> queryParams) {
        if (mappings == null) {
            return;
        }
        for (final Mapping mapping : mappings) {
            if (mapping.getFollowedBy() != null) {
                List<Mapping> followedByMappings = mapping.getFollowedBy().getMappings();
                narrowByResourceTypeAndPrecondition(followedByMappings, comingFromSlot, resourceType, lookingIntoModel,
                                                    relevantModels, queryParams);
            }
            if (mapping.getReference() != null) {
                List<Mapping> referenceMappings = mapping.getReference().getMappings();
                narrowByResourceTypeAndPrecondition(referenceMappings, comingFromSlot, resourceType, lookingIntoModel,
                                                    relevantModels, queryParams);
            }
            if (StringUtils.isNotEmpty(mapping.getSlotContext())) {
                // same hop as a slotArchetype, except that the slotted model - and everything below it - is
                // resolved from the sub-context's own registry
                final String slotContext = mapping.getSlotContext();
                final List<OpenFhirFhirConnectModelMapper> startMappers = openFhirMappingContext
                        .getStartMappersForContext(slotContext);
                if (startMappers == null) {
                    log.warn("Slot context {} couldn't be found.", slotContext);
                    continue;
                }
                final String start = openFhirMappingContext.getStartOfContext(slotContext);
                startMappers.forEach(nextSlot -> narrowByResourceTypeAndPrecondition(
                        nextSlot, start, resourceType,
                        new ToAqlModels(null, startMappers, lookingIntoModel.getContext(), null,
                                        OpenFhirMappingContext.subContextKey(slotContext)),
                        relevantModels, queryParams));
                continue;
            }
            if (StringUtils.isEmpty(mapping.getSlotArchetype())) {
                continue;
            }
            final String slotArchetype = mapping.getSlotArchetype();
            if (slotArchetype.equals(comingFromSlot)) {
                continue; // recursion infinite loop
            }

            final String repositoryKey = lookingIntoModel.getRepositoryKey() != null
                    ? lookingIntoModel.getRepositoryKey()
                    : OpenFhirMappingContext.normalizeTemplateId(lookingIntoModel.getContext().getTemplateId());
            final OpenFhirContextRepository relevantRepositoryForThisTemplate = openFhirMappingContext.getRepository()
                    .get(repositoryKey);
            final List<OpenFhirFhirConnectModelMapper> nextSlots = relevantRepositoryForThisTemplate.getMappers()
                    .get(slotArchetype); // should only be one
            if(nextSlots == null) {
                log.warn("Next slot {} couldn't be found.", slotArchetype);
                continue;
            }
            nextSlots.forEach(nextSlot -> narrowByResourceTypeAndPrecondition(nextSlot, slotArchetype, resourceType,
                                                                              new ToAqlModels(null, nextSlots,
                                                                                              lookingIntoModel.getContext(), null,
                                                                                              lookingIntoModel.getRepositoryKey()),
                                                                              relevantModels, queryParams));
        }
    }

    boolean preconditionPasses(final String resourceType,
                               final OpenFhirFhirConnectModelMapper theSlot,
                               final List<FhirQueryParam> queryParams) {
        final Preprocessor preprocessor = theSlot.getOriginalModel().getPreprocessor();
        if (preprocessor == null) {
            return true;
        }
        final List<Condition> fhirConditions = preprocessor.getFhirConditions();
        if (fhirConditions == null || fhirConditions.isEmpty()) {
            return true;
        }

        for (final Condition fhirCondition : fhirConditions) {
            // multiple targetAttributes are OR-implied: the condition is relevant if ANY attribute's path matches
            final List<String> conditionPaths = fhirCondition.getTargetAttributes().stream()
                    .map(targetAttribute -> String.format("%s.%s", resourceType, targetAttribute))
                    .toList();

            boolean relevantQueryParamPresent = false;
            for (final FhirQueryParam param : queryParams) {
                final String paramName = param.getName();
                final String paramValue = param.getValue();

                final String fhirPathForQueryName = toAqlMappingEngine.getFhirPathForQueryName(resourceType, paramName);
                final Set<String> fhirPathsForQueryName = Set.of(
                        fhirPathForQueryName.split("\\|"));// because it can be many

                if (conditionPaths.stream().noneMatch(conditionPath -> fhirPathsForQueryName.stream().anyMatch(
                        queryPath -> ToAqlMappingEngine.isAtOrUnderFhirPath(conditionPath, queryPath,
                                toAqlMappingEngine.isChoiceElement(queryPath))))) { // the condition is on i.e. Observation.code.coding.code, the param on Observation.code
                    // if ONE OF says this mapping is only relevant for a specific condition
                    // yet that queryParam is not present, it means it's not relevant for the AQL translation
                    if (CONDITION_OPERATOR_ONE_OF.equals(fhirCondition.getOperator())) {
                        relevantQueryParamPresent = false;
                    }
                    continue;
                }
                relevantQueryParamPresent = true;

                // evaluate values
                final String operator = fhirCondition.getOperator();
                final List<String> criterias = fhirCondition.getCriterias();
                switch (operator) {
                    case CONDITION_OPERATOR_ONE_OF:
                        param.setHandled(true);
                        return criterias.contains(paramValue);
                    case CONDITION_OPERATOR_NOT_OF:
                        if (criterias.contains(paramValue)) {
                            return false;
                        }
                }
            }

            if (!relevantQueryParamPresent) {
                return false;
            }
        }

        return true;
    }

    private List<ToAqlModels> getRelevantModelEntities(final FhirConnectContextEntity relevantContext,
                                                       final List<FhirConnectContextEntity> allUserContexts) {
        if (relevantContext != null) {
            log.info("Found relevant context for toAql translation {}", relevantContext.getId());
            return List.of(contextToToAqlModels(relevantContext));
        }
        // no specific context found — search across all tenant contexts
        return allUserContexts.stream()
                .map(this::contextToToAqlModels)
                .toList();
    }

    private ToAqlModels contextToToAqlModels(final FhirConnectContextEntity context) {
        // init specific repo first
        initRepo(context);
        final List<OpenFhirFhirConnectModelMapper> mapperForArchetype = openFhirMappingContext
                .getMapperForArchetype(context.getFhirConnectContext().getContext().getTemplate().getId(),
                                       context.getFhirConnectContext().getContext().getStart());
        return ToAqlModels.builder()
                .modelMappers(mapperForArchetype)
                .context(context)
                .build();
    }

    private void initRepo(final FhirConnectContextEntity context) {
        if (prodOpenFhirMappingContext == null) {
            // todo: refactor this similarly to OpenFhirEngine, beacuse right now this class is invoked both
            // from tests as well as from rest, meaning this can be null in tests because it's initialized elsewhere
            return;
        }
        final String templateId = OpenFhirMappingContext.normalizeTemplateId(context.getTemplateId());
        // parsed for its validation side effect: reports a missing/unparseable template before mapping starts
        templateUtils.parseWebTemplate(optManager.byTemplateIdAndOrganization(templateId));
        // an AQL response has no OperationOutcome: the issues (names the context lists that aren't uploaded) are left
        // out here on purpose; they were logged when the context's models were joined
        prodOpenFhirMappingContext.initMappingCache(context.getFhirConnectContext(), new MappingIssueCollector());
    }

    private FhirConnectContextEntity getContext(final String templateId,
                                                final String profileUrl) {
        if (StringUtils.isNotEmpty(templateId)) {
            log.debug("Finding context by templateId {}", templateId);
            return fhirConnectManager.findContextByTemplateId(templateId);
        }
        if (StringUtils.isNotEmpty(profileUrl)) {
            log.debug("Finding context by profile url {}", profileUrl);
            List<FhirConnectContextEntity> byTenant = fhirConnectManager.allUserContextEntities();
            return byTenant.stream()
                    .filter(c -> !c.getFhirConnectContext().getContext().isSubContext())
                    .filter(c -> profileUrl.equals(c.getFhirConnectContext().getContext().getProfile().getUrl()))
                    .findAny()
                    .orElse(null);
        }
        return null;
    }

    @Data
    @Builder
    public static class ToAqlModels {

        private List<MappingHelper> mappingHelpers;
        private List<OpenFhirFhirConnectModelMapper> modelMappers;
        private FhirConnectContextEntity context;
        private String mainArchetype;
        /**
         * Registry the model mappers resolve their slots from when they were reached through a slotContext;
         * null means the registry of the context's template.
         */
        private String repositoryKey;
    }
}
