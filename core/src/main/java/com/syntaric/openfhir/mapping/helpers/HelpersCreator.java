package com.syntaric.openfhir.mapping.helpers;

import static com.syntaric.openfhir.fc.FhirConnectConst.FHIR_RESOURCE_FC;
import static com.syntaric.openfhir.fc.FhirConnectConst.FHIR_ROOT_FC;
import static com.syntaric.openfhir.fc.FhirConnectConst.OPENEHR_ARCHETYPE_FC;
import static com.syntaric.openfhir.fc.FhirConnectConst.OPENEHR_COMPOSITION_FC;
import static com.syntaric.openfhir.fc.FhirConnectConst.OPENEHR_ROOT_FC;
import static com.syntaric.openfhir.fc.FhirConnectConst.REFERENCE;
import static com.syntaric.openfhir.fc.FhirConnectConst.UNIDIRECTIONAL_TOOPENEHR;

import com.syntaric.openfhir.OpenFhirMappingContext;
import com.syntaric.openfhir.fc.FhirConnectConst;
import com.syntaric.openfhir.fc.OpenFhirFhirConnectModelMapper;
import com.syntaric.openfhir.fc.schema.model.Condition;
import com.syntaric.openfhir.fc.schema.model.FhirConnectModel;
import com.syntaric.openfhir.fc.schema.model.FhirConnectReference;
import com.syntaric.openfhir.fc.schema.model.FollowedBy;
import com.syntaric.openfhir.fc.schema.model.Mapping;
import com.syntaric.openfhir.fc.schema.model.Preprocessor;
import com.syntaric.openfhir.fc.schema.terminology.Terminology;

import com.syntaric.openfhir.operations.MappingIssueCollector;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import com.syntaric.openfhir.util.OpenEhrConditionEvaluator;
import com.syntaric.openfhir.util.OpenFhirStringUtils;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.ehrbase.openehr.sdk.webtemplate.model.WebTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

@Slf4j
@Component
public class HelpersCreator {

    final private OpenFhirMappingContext openFhirTemplateRepo;
    final private AqlToFlatPathConverter aqlToFlatPathConverter;

    @Autowired
    public HelpersCreator(final OpenFhirMappingContext openFhirTemplateRepo,
                          final AqlToFlatPathConverter aqlToFlatPathConverter) {
        this.openFhirTemplateRepo = openFhirTemplateRepo;
        this.aqlToFlatPathConverter = aqlToFlatPathConverter;
    }


    /**
     * Same as {@link #constructHelpers(String, String, List, WebTemplate)} but also reporting the problems found
     * while the helpers were built (a mapping whose openEHR path is not in the template, a slot without a model
     * mapper ...) into the given {@link MappingIssueCollector} as warnings. The problems are read from the
     * helpers themselves, so they are reported on every request even when the helper tree comes from a cache.
     */
    public Map<String, List<MappingHelper>> constructHelpers(final String templateId,
                                                             final String startingArchetype,
                                                             final List<String> archetypes,
                                                             final WebTemplate webTemplate,
                                                             final MappingIssueCollector issueCollector) {
        final Map<String, List<MappingHelper>> helpers = constructHelpers(templateId, startingArchetype, archetypes,
                webTemplate);
        if (issueCollector != null) {
            helpers.values().forEach(ofArchetype -> reportConstructionIssues(ofArchetype, issueCollector));
        }
        return helpers;
    }

    private void reportConstructionIssues(final Collection<MappingHelper> helpers,
                                          final MappingIssueCollector issueCollector) {
        if (helpers == null) {
            return;
        }
        for (final MappingHelper helper : helpers) {
            if (helper.getConstructionIssues() != null) {
                for (final String issue : helper.getConstructionIssues()) {
                    // the same helpers are built once per composition of a request; report each problem once
                    if (issueCollector.getIssues().stream().noneMatch(i -> issue.equals(i.diagnostics()))) {
                        issueCollector.addWarning(issue);
                    }
                }
            }
            reportConstructionIssues(helper.getChildren(), issueCollector);
        }
    }

    /**
     * Logs a problem found while building helpers and keeps it on the given helper (when there is one) so it is
     * reported to the caller, see {@link #constructHelpers(String, String, List, WebTemplate, MappingIssueCollector)}.
     */
    private void constructionIssue(final MappingHelper helper, final String issue) {
        log.warn(issue);
        if (helper != null) {
            helper.addConstructionIssue(issue);
        }
    }

    private static String modelName(final FhirConnectModel fhirConnectModel) {
        return fhirConnectModel.getMetadata() == null ? null : fhirConnectModel.getMetadata().getName();
    }

    public Map<String, List<MappingHelper>> constructHelpers(final String templateId,
                                                             final String startingArchetype,
                                                             final List<String> archetypes,
                                                             final WebTemplate webTemplate) {
        final List<OpenFhirFhirConnectModelMapper> startingMappers = openFhirTemplateRepo.getMapperForArchetype(
                templateId,
                startingArchetype);
        final Map<String, List<MappingHelper>> allHelpersPerArchetype = new HashMap<>();

        if (startingMappers == null) {
            // means they're all on the same level, no starting one
            for (final String archetype : archetypes) {
                final List<OpenFhirFhirConnectModelMapper> mappers = openFhirTemplateRepo.getMapperForArchetype(
                        templateId,
                        archetype);
                final List<MappingHelper> mappingHelpers = constructHelpers(templateId, mappers, webTemplate);
                allHelpersPerArchetype.put(archetype, mappingHelpers);
            }
        } else {
            final List<MappingHelper> mappingHelpers = constructHelpers(templateId, startingMappers, webTemplate);
            allHelpersPerArchetype.put(startingArchetype, mappingHelpers);
        }
        return allHelpersPerArchetype;
    }

    public List<MappingHelper> constructHelpers(final String templateId,
                                                final List<OpenFhirFhirConnectModelMapper> mappers,
                                                final WebTemplate webTemplate) {
        final List<MappingHelper> allHelpers = new ArrayList<>();
        for (final OpenFhirFhirConnectModelMapper theMapper : mappers) {
            final List<MappingHelper> helpers = createHelpers(theMapper.getOriginalModel(),
                    theMapper.getFhirConfig()
                            .getResource(),
                    theMapper.getMappings(),
                    templateId,
                    webTemplate);
            allHelpers.addAll(helpers);
        }
        return allHelpers;
    }

    List<MappingHelper> createHelpers(final FhirConnectModel fhirConnectModel,
                                      final String fhirDataType,
                                      final List<Mapping> mappings,
                                      final String templateId,
                                      final WebTemplate webTemplate) {
        final List<MappingHelper> result = new ArrayList<>();
        createHelpers(fhirConnectModel, fhirDataType, fhirDataType, mappings, null, result, templateId, null, null, null,
                false, webTemplate, fhirConnectModel.getTerminology());
        return result;
    }

    public void createHelpers(final FhirConnectModel fhirConnectModel,
                              final String fhirDataType,
                              final String referenceDataType,
                              final List<Mapping> mappings,
                              final MappingHelper parentHelper,
                              final List<MappingHelper> creatingHelpers,
                              final String templateId,
                              final String fullSlotPath,
                              final String fullFhirSlotPath,
                              final String slotArchetype,
                              final boolean isFollowedBy,
                              final WebTemplate webTemplate,
                              final Terminology parentTerminology) {
        if (mappings == null) {
            constructionIssue(parentHelper, String.format(
                    "Model mapper '%s' (id %s) has no mappings where some were expected; nothing is mapped there.",
                    modelName(fhirConnectModel), fhirConnectModel.getId()));
            return;
        }

        final List<String> hierarchyIssues = new ArrayList<>();
        final String hierarchySplitFlatPath = getHierarchySplitFlatPath(fhirConnectModel, webTemplate, fullSlotPath,
                parentHelper, hierarchyIssues);
        boolean preprocessorConditionReported = false;

        for (final Mapping mapping : mappings) {
            final MappingHelper mappingHelper = new MappingHelper();
            // a hierarchy problem belongs to the model mapper as a whole; it is kept on its first helper
            hierarchyIssues.forEach(mappingHelper::addConstructionIssue);
            hierarchyIssues.clear();
            mappingHelper.setModelMetadataName(fhirConnectModel.getMetadata().getName());
            mappingHelper.setArchetype(fhirConnectModel.getSpec().getOpenEhrConfig().getArchetype());
            mappingHelper.setMappingName(mapping.getName());
            mappingHelper.setGeneratingResourceType(fhirDataType);
            mappingHelper.setEnteredFromSlotArchetypeLink(slotArchetype != null);

            mappingHelper.setOriginalFhirPath(mapping.getWith().getFhir());
            mappingHelper.setOriginalOpenEhrPath(mapping.getWith().getOpenehr());

            mappingHelper.setProgrammedMapping(mapping.getMappingCode());

            mappingHelper.setOpenEhrHierarchySplitFlatPath(hierarchySplitFlatPath);
            mappingHelper.setPreprocessorFhirConditions(handlePreprocessorFhirConditions(fhirConnectModel,
                    mapping,
                    fhirDataType,
                    parentHelper,
                    fullFhirSlotPath));

            mappingHelper.setFollowedBy(isFollowedBy);

            // terminology
            final Terminology relevantTerminology = getRelevantTerminology(mapping, fhirConnectModel);
            mappingHelper.setTerminology(relevantTerminology == null ? parentTerminology : relevantTerminology);

            // Set FHIR paths
            setFhirPaths(mappingHelper, mapping, fhirDataType, referenceDataType, parentHelper, fullFhirSlotPath);

            // Set OpenEHR paths
            setOpenEhrPaths(mappingHelper, mapping.getWith().getOpenehr(),
                    fhirConnectModel.getSpec().getOpenEhrConfig().getArchetype(), parentHelper,
                    fullSlotPath);

            // with.type picks among the types the template allows, so the paths are resolved knowing it
            mappingHelper.setHardcodedType(mapping.getWith().getType());

            // Find flat paths
            if (webTemplate != null) {
                final AqlToFlatPathConverter.Result flatPathResult = aqlToFlatPathConverter.convert(mappingHelper,
                        webTemplate, mapping.getManualCodedText());
                // children hang off this path, so they are unresolved as well; the parent's warning covers them
                if (flatPathResult.unresolvedSegment() != null
                        && (parentHelper == null || !parentHelper.isOpenEhrPathUnresolved())) {
                    constructionIssue(mappingHelper, String.format(
                            "Mapping '%s' of model mapper '%s': openEHR path '%s' does not exist in the template "
                                    + "('%s' not found); the mapping is skipped.",
                            mapping.getName(),
                            modelName(fhirConnectModel),
                            mappingHelper.getFullOpenEhrPath(),
                            flatPathResult.unresolvedSegment()));
                }
                final List<UnresolvedPath> preprocessorUnresolved = new ArrayList<>();
                final Condition preprocessorCondition = handlePreprocessorOpenEhrCondition(fhirConnectModel,
                        webTemplate,
                        fullSlotPath,
                        preprocessorUnresolved);
                mappingHelper.setPreprocessorOpenEhrCondition(preprocessorCondition);
                if (!preprocessorUnresolved.isEmpty()) {
                    final boolean skips = rootUnresolved(preprocessorUnresolved);
                    if (skips) {
                        // the condition can't be evaluated against the template, so none of the model's mappings apply
                        mappingHelper.setOpenEhrPathUnresolved(true);
                    }
                    // it belongs to the model mapper as a whole: reported once, on its first helper
                    if (!preprocessorConditionReported
                            && (parentHelper == null || !parentHelper.isOpenEhrPathUnresolved())) {
                        preprocessorUnresolved.forEach(unresolved -> constructionIssue(mappingHelper, String.format(
                                "Preprocessor openEHR condition of model mapper '%s': path '%s' does not exist in the "
                                        + "template ('%s' not found); %s",
                                modelName(fhirConnectModel), unresolved.path(), unresolved.segment(),
                                skips ? "the mappings of the model mapper are skipped."
                                        : "the condition is evaluated without it.")));
                    }
                    preprocessorConditionReported = true;
                }
            }

            // Set conditions with amended paths
            setConditions(mappingHelper, mapping, fhirDataType,
                    fhirConnectModel.getSpec().getOpenEhrConfig().getArchetype(), parentHelper, fullSlotPath,
                    fullFhirSlotPath, webTemplate, modelName(fhirConnectModel));

            mappingHelper.setUnidirectional(resolveUnidirectional(mapping, fhirConnectModel));

            // manual values
            if (mapping.getWith().getValue() != null) {
                if (UNIDIRECTIONAL_TOOPENEHR.equalsIgnoreCase(mapping.getUnidirectional())) {
                    mappingHelper.setManualOpenEhrValue(mapping.getWith().getValue());
                } else {
                    mappingHelper.setManualFhirValue(mapping.getWith().getValue());
                }
            }

            // Add to parent or top-level collection
            if (parentHelper != null) {
                parentHelper.getChildren().add(mappingHelper);
            } else {
                creatingHelpers.add(mappingHelper);
            }

            // Process nested mappings recursively
            final FollowedBy followedBy = mapping.getFollowedBy();
            final FhirConnectReference reference = mapping.getReference();
            if (reference != null) {
                mappingHelper.setResolveResourceType(reference.getResourceType());
                createHelpers(fhirConnectModel,
                        fhirDataType,
                        reference.getResourceType(),
                        reference.getMappings(),
                        mappingHelper,
                        null,
                        templateId,
                        fullSlotPath,
                        fullFhirSlotPath,
                        slotArchetype,
                        false,
                        webTemplate,
                        relevantTerminology);
            }
            if (followedBy != null) {
                createHelpers(fhirConnectModel,
                        fhirDataType,
                        fhirDataType,
                        followedBy.getMappings(),
                        mappingHelper,
                        null,
                        templateId,
                        fullSlotPath,
                        fullFhirSlotPath,
                        slotArchetype,
                        true,
                        webTemplate,
                        relevantTerminology);
            }
            if (mapping.getSlotArchetype() != null && mapping.getSlotContext() != null) {
                constructionIssue(mappingHelper, String.format(
                        "Mapping '%s' of model mapper '%s' declares both slotArchetype and slotContext, which are "
                                + "mutually exclusive; the slot is not mapped.",
                        mapping.getName(), modelName(fhirConnectModel)));
                continue;
            }
            if (mapping.getSlotContext() != null) {
                createSlotContextHelpers(mapping, mappingHelper, creatingHelpers, templateId, webTemplate,
                        relevantTerminology);
                continue;
            }
            if (mapping.getSlotArchetype() != null) {
                if (mapping.getSlotArchetype().equals(slotArchetype)) {
                    log.warn("Breaking possible infinite recursion with mapping: {}", mapping.getName());
                    continue;
                }
                final List<OpenFhirFhirConnectModelMapper> nextModelMappers = openFhirTemplateRepo.getMapperForArchetype(
                        templateId, mapping.getSlotArchetype());
                if (nextModelMappers == null) {
                    constructionIssue(mappingHelper, String.format(
                            "Mapping '%s' of model mapper '%s': no model mapper found for slot archetype '%s'; "
                                    + "the slot is not mapped.",
                            mapping.getName(), modelName(fhirConnectModel), mapping.getSlotArchetype()));
                    continue;
                }
                createSlotHelpers(nextModelMappers, mappingHelper, creatingHelpers, templateId,
                        mapping.getSlotArchetype(), webTemplate, relevantTerminology);
            }
        }
    }

    /**
     * A slotContext is a slot whose model - and everything slotted below it - is resolved from the referenced
     * sub-context's own archetypes and extensions instead of from the current context's. A sub-context
     * that can't be entered is logged and skipped, like an unresolvable slotArchetype.
     */
    private void createSlotContextHelpers(final Mapping mapping,
                                             final MappingHelper mappingHelper,
                                             final List<MappingHelper> creatingHelpers,
                                             final String templateId,
                                             final WebTemplate webTemplate,
                                             final Terminology relevantTerminology) {
        final String slotContext = mapping.getSlotContext();
        if (!openFhirTemplateRepo.declaresSubContext(templateId, slotContext)) {
            constructionIssue(mappingHelper, String.format(
                    "Mapping '%s': slotContext '%s' is not listed under the context's contexts; the slot is not "
                            + "mapped.",
                    mapping.getName(), slotContext));
            return;
        }
        final List<OpenFhirFhirConnectModelMapper> startMappers = openFhirTemplateRepo.getStartMappersForContext(
                slotContext);
        if (startMappers == null) {
            constructionIssue(mappingHelper, String.format(
                    "Mapping '%s': no model mapper found for the start archetype of slotContext '%s'; the slot is "
                            + "not mapped.",
                    mapping.getName(), slotContext));
            return;
        }
        createSlotHelpers(startMappers, mappingHelper, creatingHelpers,
                OpenFhirMappingContext.subContextKey(slotContext),
                openFhirTemplateRepo.getStartOfContext(slotContext), webTemplate, relevantTerminology);
    }

    /**
     * Creates helpers of the model mappers slotted in at the given mapping, as children of its helper.
     *
     * @param repositoryKey registry the slotted models resolve their own slots from: the template id, or the
     *         sub-context key when the slot was a slotContext
     * @param slotArchetype archetype being slotted, used to break infinite recursion
     */
    private void createSlotHelpers(final List<OpenFhirFhirConnectModelMapper> slottedModelMappers,
                                   final MappingHelper mappingHelper,
                                   final List<MappingHelper> creatingHelpers,
                                   final String repositoryKey,
                                   final String slotArchetype,
                                   final WebTemplate webTemplate,
                                   final Terminology relevantTerminology) {
        mappingHelper.setHasSlot(true);
        for (final OpenFhirFhirConnectModelMapper nextModelMapper : slottedModelMappers) {
            createHelpers(nextModelMapper.getOriginalModel(),
                    nextModelMapper.getFhirConfig().getResource(),
                    nextModelMapper.getFhirConfig().getResource(),
                    nextModelMapper.getMappings(),
                    mappingHelper,
                    creatingHelpers,
                    repositoryKey,
                    mappingHelper.getFullOpenEhrPath(),
                    mappingHelper.getFullFhirPath(),
                    slotArchetype,
                    false,
                    webTemplate,
                    relevantTerminology);
        }
    }

    /**
     * A mapping file can declare unidirectional in its header (spec), in which case every mapping within
     * the file is treated as unidirectional. A unidirectional on the mapping itself takes precedence,
     * so a file-level declaration acts as the default for mappings that don't declare one.
     * https://github.com/openFHIR/openfhir/issues/98
     */
    private String resolveUnidirectional(final Mapping mapping, final FhirConnectModel fhirConnectModel) {
        if (StringUtils.isNotBlank(mapping.getUnidirectional())) {
            return mapping.getUnidirectional();
        }
        if (fhirConnectModel.getSpec() == null) {
            return null;
        }
        return fhirConnectModel.getSpec().getUnidirectional();
    }

    /**
     * Returns specific terminology if it exists (because it takes precedence over the parent one)
     * or null if none exist
     */
    private Terminology getRelevantTerminology(final Mapping specificMapping,
                                               final FhirConnectModel model) {
        final Terminology specificTerminology = specificMapping.getTerminology();
        final Terminology modelTerminology = model.getTerminology();
        return specificTerminology != null ? specificTerminology : modelTerminology;
    }

    private String getHierarchySplitFlatPath(final FhirConnectModel fhirConnectModel,
                                             final WebTemplate webTemplate,
                                             final String fullSlotPath,
                                             final MappingHelper parentHelper,
                                             final List<String> issues) {
        final Preprocessor preprocessor = fhirConnectModel.getPreprocessor();
        if (preprocessor == null || preprocessor.getHierarchy() == null) {
            return null;
        }
        final String openEhrPath = preprocessor.getHierarchy().getWith().getOpenehr();

        final String fallback = amendOpenEhrPath(openEhrPath, openEhrPath, parentHelper);
        final String resolvedOpenEhrPath = resolveFullOpenEhrPath(openEhrPath,
                fhirConnectModel.getSpec().getOpenEhrConfig()
                        .getArchetype(),
                fallback, parentHelper, fullSlotPath);

        final AqlToFlatPathConverter.Result result = aqlToFlatPathConverter.convert(resolvedOpenEhrPath, webTemplate);
        // An unresolved path is only a problem when it also lost its repeating marker: the split path has then
        // collapsed to a non-repeating node, and repeating entries under it silently share an index. A path that
        // kept its [n] resolved well enough (e.g. a hierarchy that is just $archetype), so it stays quiet.
        if (!result.valid() && result.flatPath() != null
                && !result.flatPath().contains(OpenFhirStringUtils.RECURRING_SYNTAX)) {
            final String issue = String.format(
                    "Hierarchy path '%s' of model mapper '%s' could not be fully resolved against the template; "
                            + "resolved to '%s'. Check that the model mapper matches the uploaded operational template.",
                    resolvedOpenEhrPath,
                    modelName(fhirConnectModel),
                    result.flatPath());
            log.warn(issue);
            issues.add(issue);
        }
        return result.flatPath();
    }

    private Condition handlePreprocessorOpenEhrCondition(final FhirConnectModel fhirConnectModel,
                                                         final WebTemplate webTemplate,
                                                         final String fullSlotPath,
                                                         final List<UnresolvedPath> unresolved) {
        final Preprocessor preprocessor = fhirConnectModel.getPreprocessor();
        if (preprocessor == null || preprocessor.getOpenehrCondition() == null) {
            return null;
        }
        return amendCondition(preprocessor.getOpenehrCondition(),
                null,
                fhirConnectModel.getSpec().getOpenEhrConfig().getArchetype(),
                null,
                fullSlotPath,
                false,
                null,
                webTemplate,
                unresolved);
    }

    private List<Condition> handlePreprocessorFhirConditions(final FhirConnectModel fhirConnectModel,
                                                             final Mapping mapping,
                                                             final String coreResource,
                                                             final MappingHelper parentHelper,
                                                             final String fullFhirSlotPath) {
        final Preprocessor preprocessor = fhirConnectModel.getPreprocessor();
        if (preprocessor == null) {
            return null;
        }
        if (preprocessor.getFhirCondition() != null) {
            return List.of(amendCondition(preprocessor.getFhirCondition(),
                    coreResource,
                    null,
                    parentHelper,
                    null,
                    true,
                    fullFhirSlotPath,
                    null));
        } else if (preprocessor.getFhirConditions() != null) {
            return preprocessor.getFhirConditions().stream()
                    .map(condition -> amendCondition(condition,
                            coreResource,
                            null,
                            parentHelper,
                            null,
                            true,
                            fullFhirSlotPath,
                            null))
                    .collect(Collectors.toList());
        } else {
            return null;
        }
    }

    private void setFhirPaths(final MappingHelper mappingHelper,
                              final Mapping mapping,
                              final String coreResource,
                              final String referenceResource,
                              final MappingHelper parentHelper,
                              final String fullFhirSlotPath) {
        final String fhirPath = mapping.getWith().getFhir();
        if (StringUtils.isEmpty(fhirPath)) {
            return;
        }

        final String resolveAndCastSuffix = mapping.getReference() == null ? "" : ".as(Reference).resolve()";

        final String relativeFhirPath = getRelativeFhirPath(coreResource, fhirPath, parentHelper, fullFhirSlotPath);
        mappingHelper.setFhir(relativeFhirPath + resolveAndCastSuffix);
        mappingHelper.setUseParentRoot(FHIR_ROOT_FC.equals(fhirPath));

        final String absoluteFhirPath = getAbsoluteFhirPath(fhirPath,
                relativeFhirPath,
                coreResource,
                parentHelper,
                fullFhirSlotPath);
        mappingHelper.setFullFhirPath(absoluteFhirPath + resolveAndCastSuffix);
    }

    private void setOpenEhrPaths(final MappingHelper mappingHelper,
                                 final String openEhrPath,
                                 final String coreArchetype,
                                 final MappingHelper parentHelper,
                                 final String fullSlotPath) {
        // openEhr (local/relative path): $archetype → coreArchetype, $openehrRoot → parent's openEhr
        final String relativeOpenEhrPath;
        if (OPENEHR_ROOT_FC.equals(openEhrPath)) {
            relativeOpenEhrPath = parentHelper != null ? parentHelper.getOpenEhr() : openEhrPath;
        } else if (REFERENCE.equals(openEhrPath)) {
            if (parentHelper == null && StringUtils.isEmpty(fullSlotPath)) {
                // it means $reference really is on the first very level
                relativeOpenEhrPath = String.format("$composition/content[%s]",
                        coreArchetype);
            } else {
                relativeOpenEhrPath = amendOpenEhrPath(coreArchetype, OPENEHR_ARCHETYPE_FC, parentHelper);
            }
        } else {
            relativeOpenEhrPath = amendOpenEhrPath(coreArchetype, openEhrPath, parentHelper);
        }
        mappingHelper.setOpenEhr(relativeOpenEhrPath);


        mappingHelper.setFullOpenEhrPath(
                resolveFullOpenEhrPath(openEhrPath, coreArchetype, relativeOpenEhrPath, parentHelper,
                        fullSlotPath));
    }

    private void setConditions(final MappingHelper mappingHelper,
                               final Mapping mapping,
                               final String coreResource,
                               final String coreArchetype,
                               final MappingHelper parentHelper,
                               final String fullSlotPath,
                               final String fullFhirSlotPath,
                               final WebTemplate webTemplate,
                               final String modelName) {
        // Amend FHIR condition
        if (mapping.getFhirCondition() != null) {

            final Condition amendedFhirCondition = amendCondition(mapping.getFhirCondition(),
                    coreResource, coreArchetype,
                    parentHelper, fullSlotPath, true,
                    fullFhirSlotPath, webTemplate);
            amendedFhirCondition.setMappedPathEndAttributePrefix(
                    mappedPathEndAttributePrefix(mapping.getFhirCondition(), mappingHelper));
            mappingHelper.setFhirConditions(List.of(amendedFhirCondition));
        }

        // Amend OpenEHR condition
        if (mapping.getOpenehrCondition() != null) {
            final List<UnresolvedPath> unresolved = new ArrayList<>();
            final Condition amendedOpenEhrCondition = amendCondition(mapping.getOpenehrCondition(),
                    coreResource, coreArchetype,
                    parentHelper, fullSlotPath, false,
                    null, webTemplate, unresolved);
            mappingHelper.setOpenEhrConditions(List.of(amendedOpenEhrCondition));
            if (!unresolved.isEmpty()) {
                // never evaluated against another key: without its targetRoot, the mapping it guards is skipped, as
                // for its own path; one that is skipped already (its path, its parent's or the preprocessor's) is not
                // reported again
                final boolean skips = rootUnresolved(unresolved);
                final boolean skippedAlready = mappingHelper.isOpenEhrPathUnresolved()
                        || (parentHelper != null && parentHelper.isOpenEhrPathUnresolved());
                if (skips) {
                    mappingHelper.setOpenEhrPathUnresolved(true);
                }
                if (!skippedAlready) {
                    unresolved.forEach(path -> constructionIssue(mappingHelper, String.format(
                            "Mapping '%s' of model mapper '%s': openEHR condition path '%s' does not exist in the "
                                    + "template ('%s' not found); %s",
                            mapping.getName(), modelName, path.path(), path.segment(),
                            skips ? "the mapping is skipped." : "the condition is evaluated without it.")));
                }
            }
        }
    }

    /**
     * Replicates the placement dispatch of the deprecated condition-in-fhirPath string splicing
     * ({@code OpenFhirStringUtils.getFhirPathWithConditions}): a condition whose raw targetRoot
     * did not prefix the raw mapped path had its where() clause appended to the END of the mapped
     * path — its attributes were therefore evaluated on the mapped path's results, not on
     * elements at the condition's targetRoot. When the raw targetRoot started with the resource
     * type, the attributes were additionally prefixed with the targetRoot relativized against the
     * raw path (which for unrelated roots produces a path that never resolves — a degeneracy that
     * effectively disabled such conditions and is deliberately preserved).
     *
     * @return {@code null} when the condition anchors at its (amended) targetRoot; otherwise the
     * attribute prefix to apply on the mapped path's results ("" for none)
     */
    private String mappedPathEndAttributePrefix(final Condition rawCondition,
                                                final MappingHelper mappingHelper) {
        final String resource = mappingHelper.getGeneratingResourceType() == null
                ? ""
                : mappingHelper.getGeneratingResourceType().replace(FhirConnectConst.FHIR_BACKBONE_ELEMENT, "");
        final String rawPath = mappingHelper.getOriginalFhirPath() == null
                ? ""
                : mappingHelper.getOriginalFhirPath()
                .replace(FHIR_RESOURCE_FC, resource)
                .replace(FhirConnectConst.FHIR_BACKBONE_ELEMENT, resource);
        if (rawPath.isEmpty() || rawPath.equals(FHIR_ROOT_FC)) {
            // empty paths anchor the condition at its targetRoot; $fhirRoot paths at the parent root
            return null;
        }
        final String rawTargetRoot = rawCondition.getTargetRoot()
                .replace(FHIR_RESOURCE_FC, resource)
                .replace(FHIR_ROOT_FC, "");
        if (rawPath.startsWith(rawTargetRoot)) {
            // targetRoot is a prefix of the mapped path — anchored at the targetRoot itself. Deliberately no element
            // boundary: a targetRoot "class" of a mapping on "classHistory" is evaluated correctly when anchored, and
            // would never resolve through the branches below
            return null;
        }
        if (rawTargetRoot.startsWith(resource)) {
            // legacy "resource-anchored" splice: attributes prefixed with the targetRoot
            // relativized against the raw path
            if (rawTargetRoot.startsWith(rawPath + ".")) {
                return rawTargetRoot.substring(rawPath.length() + 1);
            }
            return rawTargetRoot;
        }
        return "";
    }

    /**
     * The flat path, relative to the condition's targetRoot, of what a condition's {@code targetAttribute}
     * addresses below it.
     *
     * <p>Conditions address openEHR with RM paths, so an attribute of a data value is written {@code type} or
     * {@code value/type} (spelling out the ELEMENT's value attribute), {@code defining_code/code_string} ... rather
     * than {@code |type} or {@code |code}; see {@link RmAttributePins}. It resolves to the pipe attribute (with the
     * type segment of a choice element, {@code quantity_value|magnitude}), and, where the targetRoot's type does not
     * tell, to that of whichever data value type has the attribute. The flat pipe syntax is accepted as-is too, for
     * mappings that already use it. Anything else ({@code value}, {@code items[at0005]}) is an ordinary path.
     */
    private String conditionAttributeFlatPath(final String targetRoot,
                                              final AqlToFlatPathConverter.Result rootResult,
                                              final String targetAttribute,
                                              final WebTemplate webTemplate,
                                              final List<UnresolvedPath> unresolved) {
        if (targetAttribute.startsWith("|")) {
            return targetAttribute;
        }
        // relative to the targetRoot, like a followedBy path
        final String combined = joinOpenEhrPath(targetRoot, targetAttribute);
        final AqlToFlatPathConverter.AttributeResult resolved =
                aqlToFlatPathConverter.resolveAttribute(combined, null, webTemplate);
        if (resolved != null && resolved.unresolvedSegment() != null && unresolved != null) {
            // the holder is not in the template, or its data value has no such attribute
            unresolved.add(new UnresolvedPath(combined, resolved.unresolvedSegment(), true));
        }
        if (resolved != null && resolved.attribute() != null && resolved.unresolvedSegment() == null) {
            final String relative = resolved.flatPath().equals(rootResult.flatPath())
                    ? ""
                    : resolved.flatPath().replace(rootResult.flatPath() + "/", "");
            final String pipe = resolved.pipe();
            if (relative.isEmpty()) {
                // the root itself: its pipe, or the node's own value
                return pipe.isEmpty() ? "value" : pipe;
            }
            return relative + pipe;
        }
        final String spelling = targetAttribute.startsWith("value/")
                ? targetAttribute.substring("value/".length())
                : targetAttribute;
        final RmAttributePins.Attribute anyTypes = "value".equals(targetAttribute)
                ? null
                : RmAttributePins.anyTypes(spelling);
        if (anyTypes != null && !anyTypes.isElementItself()) {
            return "|" + anyTypes.flatAttribute();
        }
        final AqlToFlatPathConverter.Result attrResult = aqlToFlatPathConverter.convert(combined, webTemplate);
        if (attrResult.unresolvedSegment() != null && unresolved != null
                && (resolved == null || resolved.unresolvedSegment() == null)) {
            unresolved.add(new UnresolvedPath(combined, attrResult.unresolvedSegment(), true));
        }
        return attrResult.flatPath().replace(rootResult.flatPath() + "/", "");
    }

    Condition amendCondition(final Condition originalCondition,
                             final String coreResource,
                             final String coreArchetype,
                             final MappingHelper parentHelper,
                             final String fullSlotPath,
                             final boolean isFhirCondition,
                             final String fullFhirSlotPath,
                             final WebTemplate webTemplate) {
        return amendCondition(originalCondition, coreResource, coreArchetype, parentHelper, fullSlotPath,
                              isFhirCondition, fullFhirSlotPath, webTemplate, null);
    }

    /**
     * As {@link #amendCondition(Condition, String, String, MappingHelper, String, boolean, String, WebTemplate)},
     * adding to {@code unresolved} (when given) every openEHR path of the condition, its targetRoot or a
     * targetRoot + targetAttribute, that is not in the template. A targetAttribute that is not in the template gets
     * no flat path: no composition of the template can hold it, so as {@link OpenEhrConditionEvaluator} combines the
     * attributes ({@code empty} when all are absent, {@code not empty} and {@code one of} when any is present or
     * matches) the condition is the same without it. The spec does not cover a condition path the template doesn't
     * have (FHIRConnect {@code basics/Conditions.adoc}).
     */
    Condition amendCondition(final Condition originalCondition,
                             final String coreResource,
                             final String coreArchetype,
                             final MappingHelper parentHelper,
                             final String fullSlotPath,
                             final boolean isFhirCondition,
                             final String fullFhirSlotPath,
                             final WebTemplate webTemplate,
                             final List<UnresolvedPath> unresolved) {
        final Condition amendedCondition = originalCondition.copy();

        final String amendedTargetRoot;
        if (isFhirCondition) {
            final String condTargetRoot = amendedCondition.getTargetRoot();
            final String relativeFhirPath = getRelativeFhirPath(coreResource, condTargetRoot, parentHelper,
                    fullFhirSlotPath);
            amendedTargetRoot = getAbsoluteFhirPath(condTargetRoot, relativeFhirPath,
                    coreResource, parentHelper, fullFhirSlotPath);
        } else {
            final String targetRoot = amendedCondition.getTargetRoot();
            amendedTargetRoot = resolveFullOpenEhrPath(targetRoot, coreArchetype, targetRoot, parentHelper,
                    fullSlotPath);

            // Populate flat path alternatives for openEHR conditions
            if (webTemplate != null && StringUtils.isNotBlank(amendedTargetRoot)) {
                final AqlToFlatPathConverter.Result rootResult =
                        aqlToFlatPathConverter.convert(amendedTargetRoot, webTemplate);
                amendedCondition.setTargetRootFlatPath(rootResult.flatPath());
                if (rootResult.unresolvedSegment() != null && unresolved != null) {
                    unresolved.add(new UnresolvedPath(amendedTargetRoot, rootResult.unresolvedSegment(), false));
                }

                // may legitimately be null on an attribute-less condition; FhirConditionEvaluator
                // treats that as a no-op condition, so amending must tolerate it too
                final List<String> targetAttributes = amendedCondition.getTargetAttributes() == null
                        ? Collections.<String>emptyList() : amendedCondition.getTargetAttributes();
                for (final String targetAttribute : targetAttributes) {
                    if (!StringUtils.isNotBlank(targetAttribute)) {
                        continue;
                    }
                    // below a targetRoot that is not in the template, only the root is reported; an attribute is
                    // left out whether or not the caller collects the reports
                    final List<UnresolvedPath> attributeUnresolved = new ArrayList<>();
                    final String attributeFlatPath = conditionAttributeFlatPath(amendedTargetRoot, rootResult,
                            targetAttribute, webTemplate,
                            rootResult.unresolvedSegment() == null ? attributeUnresolved : null);
                    if (attributeUnresolved.isEmpty()) {
                        amendedCondition.getTargetAttributesFlatPath().add(attributeFlatPath);
                    } else if (unresolved != null) {
                        unresolved.addAll(attributeUnresolved);
                    }
                }
            }
        }
        amendedCondition.setTargetRoot(amendedTargetRoot);

        return amendedCondition;
    }

    private String resolveFullOpenEhrPath(final String openEhrPath,
                                          final String coreArchetype,
                                          final String fallback,
                                          final MappingHelper parentHelper,
                                          final String fullSlotPath) {
        if (StringUtils.isEmpty(openEhrPath) || openEhrPath.contains(OPENEHR_COMPOSITION_FC)) {
            return fallback;
        }
        if (openEhrPath.contains(OPENEHR_ARCHETYPE_FC)) {
            final String suffix = openEhrPath.substring(OPENEHR_ARCHETYPE_FC.length());
            if (!StringUtils.isEmpty(fullSlotPath)) {
                return fullSlotPath + suffix;
            }
            return coreArchetype + suffix;
        }
        if (openEhrPath.contains(OPENEHR_ROOT_FC)) {
            final String parentFullPath = parentHelper != null ? parentHelper.getFullOpenEhrPath() : null;
            final String fullRootPath = StringUtils.isEmpty(parentFullPath) ? fullSlotPath
                    : parentFullPath;
            if (fullRootPath != null) {
                return openEhrPath.replace(OPENEHR_ROOT_FC, fullRootPath);
            }
            return fallback;
        }
        if (parentHelper != null && parentHelper.getFullOpenEhrPath() != null) {
            final String openEhrPathWithoutReference = openEhrPath.replace(REFERENCE, "");
            if (StringUtils.isEmpty(openEhrPathWithoutReference)) {
                return parentHelper.getFullOpenEhrPath(); // so there's no trailing slash
            }
            return joinOpenEhrPath(parentHelper.getFullOpenEhrPath(), openEhrPathWithoutReference);
        }
        return fallback;
    }

    /**
     * {@code parent + "/" + child} with a single '/' between them, so a parent written with a trailing '/' or a
     * relative path written with a leading one ({@code /items[...]}, {@code $reference/items[...]}) does not put a
     * '//' into the full openEHR path.
     */
    static String joinOpenEhrPath(final String parent, final String child) {
        return StringUtils.removeEnd(parent, "/") + "/" + StringUtils.removeStart(child, "/");
    }

    /**
     * An openEHR path that is not in the template, and the step of it that was not found; {@code attribute} when it
     * is a condition's targetRoot + targetAttribute rather than a targetRoot.
     */
    record UnresolvedPath(String path, String segment, boolean attribute) {

    }

    /**
     * Whether an openEHR condition with these unresolved paths has nothing to be evaluated against: its targetRoot is
     * not in the template. Its targetAttributes that are not in the template are left out of it instead, even all of
     * them: with none, {@code empty} holds and {@code not empty} and {@code one of} do not, as for any composition of
     * the template.
     */
    private static boolean rootUnresolved(final List<UnresolvedPath> unresolved) {
        return unresolved.stream().anyMatch(path -> !path.attribute());
    }

    String getRelativeFhirPath(final String coreResource,
                               final String pathToAmend,
                               final MappingHelper parentHelper,
                               final String fullFhirSlotPath) {
        if (StringUtils.isEmpty(pathToAmend)) {
            return pathToAmend;
        }
        final String resolvedResource = coreResource.replace("BackboneElement", "");

        // Handle exact constant matches first
        if (FHIR_RESOURCE_FC.equals(pathToAmend)) {
            return resolvedResource;
        }
        if (FHIR_ROOT_FC.equals(pathToAmend)) {
            return parentHelper != null ? parentHelper.getFullFhirPath() : fullFhirSlotPath;
        }

        // Replace constants in the path
        return pathToAmend
                .replace(String.format("%s.", FHIR_ROOT_FC), "")
                .replace(String.format("%s.", FHIR_RESOURCE_FC), "");
    }

    String getAbsoluteFhirPath(final String originalFhirPath,
                               final String relativeFhirPath,
                               final String generatingResource,
                               final MappingHelper parentHelper,
                               final String fullFhirSlotPath) {
        if (StringUtils.isEmpty(originalFhirPath)) {
            return originalFhirPath;
        }

        final String parentFullFhirPath = parentHelper != null ? parentHelper.getFullFhirPath() : generatingResource;

        // Handle exact constant matches first
        if (FHIR_RESOURCE_FC.equals(originalFhirPath)) {
            if (StringUtils.isNotEmpty(fullFhirSlotPath)) {
                return fullFhirSlotPath;
            } else {
                return parentFullFhirPath;
            }
        }
        if (FHIR_ROOT_FC.equals(originalFhirPath)) {
            if (StringUtils.isNotEmpty(parentFullFhirPath)) {
                return parentFullFhirPath;
            } else {
                return fullFhirSlotPath;
            }
        }

        final String resourceWithDot = String.format("%s.", FHIR_RESOURCE_FC);
        final String rootWithDot = String.format("%s.", FHIR_ROOT_FC);

        if (originalFhirPath.contains(resourceWithDot)) {
            if (StringUtils.isNotEmpty(fullFhirSlotPath)) {
                return String.format("%s.%s", fullFhirSlotPath, relativeFhirPath);
            } else {
                return String.format("%s.%s", parentFullFhirPath, relativeFhirPath);
            }
        }
        if (originalFhirPath.contains(rootWithDot)) {
            if (StringUtils.isNotEmpty(parentFullFhirPath)) {
                return String.format("%s.%s", parentFullFhirPath, relativeFhirPath);
            } else {
                return String.format("%s.%s", fullFhirSlotPath, relativeFhirPath);
            }
        }
        // means there's no constant, just concatenation
        final String relevantPrefix = parentFullFhirPath != null ? parentFullFhirPath : fullFhirSlotPath;
        return String.format("%s.%s", relevantPrefix, relativeFhirPath);
    }

    String amendOpenEhrPath(final String coreOpenEhrArchetype,
                            final String pathToAmend,
                            final MappingHelper parentHelper) {
        if (StringUtils.isEmpty(pathToAmend)) {
            return pathToAmend;
        }

        // $composition paths are left untouched (runtime-resolved)
        if (pathToAmend.contains(OPENEHR_COMPOSITION_FC)) {
            return pathToAmend;
        }

        // Handle exact constant matches first
        if (OPENEHR_ARCHETYPE_FC.equals(pathToAmend)) {
            return coreOpenEhrArchetype;
        }
        if (OPENEHR_ROOT_FC.equals(pathToAmend)) {
            return parentHelper != null ? parentHelper.getFullOpenEhrPath() : pathToAmend;
        }

        // Replace constants in the path
        String result = pathToAmend.replace(OPENEHR_ARCHETYPE_FC, coreOpenEhrArchetype);
        if (parentHelper != null && parentHelper.getFullOpenEhrPath() != null) {
            result = result.replace(OPENEHR_ROOT_FC, parentHelper.getFullOpenEhrPath());
        }
        return result;
    }
}
