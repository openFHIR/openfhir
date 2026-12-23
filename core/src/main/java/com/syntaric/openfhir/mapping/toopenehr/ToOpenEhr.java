package com.syntaric.openfhir.mapping.toopenehr;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.nedap.archie.rm.composition.Composition;
import com.syntaric.openfhir.OpenFhirMappingContext;
import com.syntaric.openfhir.fc.schema.Spec.Version;
import com.syntaric.openfhir.fc.schema.context.FhirConnectContext;
import com.syntaric.openfhir.fc.schema.model.Condition;
import com.syntaric.openfhir.mapping.helpers.CodedTextPreferredTerms;
import com.syntaric.openfhir.mapping.helpers.HelpersCreator;
import com.syntaric.openfhir.mapping.helpers.MappingHelper;
import com.syntaric.openfhir.metrics.MappingMetricsLogger;
import com.syntaric.openfhir.metrics.MappingTimer;
import com.syntaric.openfhir.operations.MappingIssueCollector;
import com.syntaric.openfhir.util.FhirConditionEvaluator;
import com.syntaric.openfhir.util.OpenEhrTemplateUtils;
import lombok.extern.slf4j.Slf4j;
import org.ehrbase.openehr.sdk.serialisation.flatencoding.std.umarshal.FlatJsonUnmarshaller;
import org.ehrbase.openehr.sdk.webtemplate.model.WebTemplate;
import com.syntaric.openfhir.fc.schema.Spec;
import com.syntaric.openfhir.producers.FhirContextRegistry;
import ca.uhn.fhir.fhirpath.IFhirPath;
import org.hl7.fhir.instance.model.api.IAnyResource;
import org.hl7.fhir.instance.model.api.IBaseBooleanDatatype;
import org.hl7.fhir.instance.model.api.IBaseBundle;
import org.hl7.fhir.r4.model.Bundle;
import org.hl7.fhir.r4.model.Resource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

@Component
@Slf4j
public class ToOpenEhr {


    private final ToOpenEhrPrePostProcessorInterface prePostProcessor;
    private final FlatJsonUnmarshaller flatJsonUnmarshaller;
    private final OpenEhrTemplateUtils openEhrApplicationScopedUtils;
    private final HelpersCreator helpersCreator;
    private final Gson gson;
    private final ToOpenEhrMappingEngine toOpenEhrMappingEngine;
    private final FhirContextRegistry fhirContextRegistry;
    private final FhirConditionEvaluator fhirConditionEvaluator;
    private final MappingMetricsLogger metricsLogger;

    @Autowired
    public ToOpenEhr(final ToOpenEhrPrePostProcessorInterface prePostProcessor,
                     final FlatJsonUnmarshaller flatJsonUnmarshaller,
                     final OpenEhrTemplateUtils openEhrApplicationScopedUtils,
                     final HelpersCreator helpersCreator,
                     final Gson gson,
                     final ToOpenEhrMappingEngine toOpenEhrMappingEngine,
                     final FhirContextRegistry fhirContextRegistry,
                     final FhirConditionEvaluator fhirConditionEvaluator,
                     final MappingMetricsLogger metricsLogger) {
        this.prePostProcessor = prePostProcessor;
        this.flatJsonUnmarshaller = flatJsonUnmarshaller;
        this.openEhrApplicationScopedUtils = openEhrApplicationScopedUtils;
        this.helpersCreator = helpersCreator;
        this.gson = gson;
        this.toOpenEhrMappingEngine = toOpenEhrMappingEngine;
        this.fhirContextRegistry = fhirContextRegistry;
        this.fhirConditionEvaluator = fhirConditionEvaluator;
        this.metricsLogger = metricsLogger;
    }



    /**
     * Mapping to a canonical format of a Composition. This method invokes the fhirToFlatJsonObject and then serializes
     * flat json path output to a canonical format.
     *
     * @param context fhir connect context being used for the mappings
     * @param resource FHIR Resource that's being mapped to openEHR
     * @return Composition that's been created based on the FHIR input and fhir connect mappers
     */
    public Composition fhirToCompositionRm(final FhirConnectContext context, final IAnyResource resource,
                                           final WebTemplate webTemplate) {
        return fhirToCompositionRm(context, resource, webTemplate, MappingIssueCollector.failFast());
    }

    /**
     * Same as {@link #fhirToCompositionRm(FhirConnectContext, IAnyResource, WebTemplate)} but reporting
     * skipped/unmappable elements into the given {@link MappingIssueCollector} instead of only logging them.
     */
    public Composition fhirToCompositionRm(final FhirConnectContext context, final IAnyResource resource,
                                           final WebTemplate webTemplate,
                                           final MappingIssueCollector issueCollector) {
        final String templateId = OpenFhirMappingContext.normalizeTemplateId(
                context.getContext().getTemplate().getId());
        final MappingTimer compositionRmTimer = MappingTimer.start();

        // invoke the actual mapping logic; the flat format has no input for a DV_CODED_TEXT's preferred term, so the
        // mapping holds those next to the flat json, see CodedTextPreferredTerms
        final CodedTextPreferredTerms preferredTerms = new CodedTextPreferredTerms();
        final JsonObject flattenedWithValues = mapToFlat(context, resource, webTemplate, issueCollector,
                                                         preferredTerms);

        // unmarshall flat path to a canonical json format
        final Composition composition = flatJsonUnmarshaller.unmarshal(gson.toJson(flattenedWithValues), webTemplate);

        // the unmarshaller inflates sub-hour DV_DURATION components to hours, see FlatDurationComponentFixer
        FlatDurationComponentFixer.fix(composition, flattenedWithValues);
        preferredTerms.apply(composition, webTemplate, flattenedWithValues, issueCollector);

        prePostProcessor.postProcess(composition);

        metricsLogger.record("fhirToCompositionRm", "template=" + templateId, compositionRmTimer.elapsedMs());

        return composition;
    }

    /**
     * Main method that takes care of mapping from FHIR to openEHR. Mapping is always done to a flat path that can
     * later on be converted to a canonical JSON format.
     *
     * @param context fhir connect context mapper
     * @param resource that needs to be mapped to openEHR, can be a Bundle or a single Resource
     * @return JsonObject representing a flat path structure/format of the mapped openEHR Composition
     */
    public JsonObject fhirToFlatJsonObject(final FhirConnectContext context,
                                           final IAnyResource resource,
                                           final WebTemplate webTemplate) {
        return fhirToFlatJsonObject(context, resource, webTemplate, MappingIssueCollector.failFast());
    }

    /**
     * Same as {@link #fhirToFlatJsonObject(FhirConnectContext, IAnyResource, WebTemplate)} but reporting
     * skipped/unmappable elements into the given {@link MappingIssueCollector} instead of only logging them.
     */
    public JsonObject fhirToFlatJsonObject(final FhirConnectContext context,
                                           final IAnyResource resource,
                                           final WebTemplate webTemplate,
                                           final MappingIssueCollector issueCollector) {
        // a DV_CODED_TEXT's preferred term has no place in the flat format; only a Composition carries it
        return mapToFlat(context, resource, webTemplate, issueCollector, new CodedTextPreferredTerms());
    }

    /**
     * The mapping itself, holding the preferred terms of the DV_CODED_TEXTs it writes in {@code preferredTerms}.
     */
    private JsonObject mapToFlat(final FhirConnectContext context,
                                 final IAnyResource resource,
                                 final WebTemplate webTemplate,
                                 final MappingIssueCollector issueCollector,
                                 final CodedTextPreferredTerms preferredTerms) {
        final String templateId = OpenFhirMappingContext.normalizeTemplateId(
                context.getContext().getTemplate().getId());

        prePostProcessor.preProcess(context, resource);

        if (resource instanceof IBaseBundle bundle) {
            // one Bundle → one Composition → one EHR/subject; a mixed-subject Bundle cannot be
            // partitioned here (subject is EHR context, external to the Composition), so warn — never block
            MixedSubjectBundleGuard.check(fhirContextRegistry.getContext(FhirContextRegistry.specVersionOf(
                    bundle.getStructureFhirVersionEnum())), bundle, issueCollector);
        }

        /**
         * get start archetype
         * then find Resource that matches that archetype
         * start mapping from there. All resources need to be contained within that one so you don't loop
         * over entry of the Bundle but assume everything is linked from that one (of course that main Resource
         * could also be a Bundle
         */

        final JsonObject finalFlat = new JsonObject();

        final Spec.Version fhirVersion = context.getSpec() != null && context.getSpec().getVersion() != null
                ? context.getSpec().getVersion() : Spec.Version.R4;

        final MappingTimer helpersTimer = MappingTimer.start();
        final Map<String, List<MappingHelper>> mappersOfMainArchetype = helpersCreator.constructHelpers(templateId,
                                                                                                        context.getContext()
                                                                                                                .getStart(),
                                                                                                        context.getContext()
                                                                                                                .getArchetypes(),
                                                                                                        webTemplate,
                                                                                                        issueCollector);
        metricsLogger.record("fhirToFlatJsonObject.constructHelpers", "template=" + templateId, helpersTimer.elapsedMs());

        // apply limiting criteria and find the starting point within the Bundle
        final List<MappingHelper> mappingHelpersOfMainArchetype = mappersOfMainArchetype.get(
                context.getContext().getStart());
        if (mappingHelpersOfMainArchetype == null || mappingHelpersOfMainArchetype.isEmpty()) {
            log.error("No model mapper found for the start archetype {} of template {}",
                      context.getContext().getStart(), templateId);
            issueCollector.addWarning(String.format(
                    "No model mapper was found for the start archetype '%s' of template '%s' — nothing was mapped.",
                    context.getContext().getStart(), templateId));
            return finalFlat;
        }
        final MappingHelper aMapper = mappingHelpersOfMainArchetype.get(0);

        final List<IAnyResource> startingResources = findStartingResource(aMapper, resource, fhirVersion);
        // an empty result means the input carries none of the resource type this template starts from (e.g. a
        // lab Composition needs a DiagnosticReport) — that is unmappable input, not a crash condition
        if (startingResources == null || startingResources.isEmpty()) {
            log.error("No starting resources found for template: {}, archetype: {}", templateId,
                      context.getContext().getStart());
            issueCollector.addWarning(String.format(
                    "No starting resources found in the input for template '%s' (start archetype '%s') — nothing was mapped.",
                    templateId, context.getContext().getStart()));
            // empty flat at this point, nothing mapped
            return finalFlat;
        }

        if (startingResources.size() > 1) {
            final Map<String, Integer> indexByHierarchyPath = new HashMap<>();
            indexByHierarchyPath.put(aMapper.getOpenEhrHierarchySplitFlatPath(), 0);
            for (IAnyResource startingResource : startingResources) {
                mappingHelpersOfMainArchetype.forEach(mh -> {
                    mh.setGeneratingFhirResource(startingResource);
                    mh.setGeneratingFhirRoot(startingResource);
                });
                final MappingTimer mapTimer = MappingTimer.start();
                toOpenEhrMappingEngine.mapToOpenEhr(mappingHelpersOfMainArchetype,
                                                    finalFlat,
                                                    startingResource,
                                                    true,
                                                    indexByHierarchyPath,
                                                    fhirVersion,
                                                    issueCollector,
                                                    preferredTerms,
                                                    webTemplate);
                metricsLogger.record("fhirToFlatJsonObject.mapToOpenEhr",
                        "template=" + templateId + " resources=" + startingResources.size(), mapTimer.elapsedMs());
            }
        } else {
            prepareBundle(startingResources.get(0), fhirVersion);

            mappingHelpersOfMainArchetype.forEach(mh -> {
                mh.setGeneratingFhirResource(startingResources.get(0));
                mh.setGeneratingFhirRoot(startingResources.get(0));
            });
            final MappingTimer mapTimer = MappingTimer.start();
            toOpenEhrMappingEngine.mapToOpenEhr(mappingHelpersOfMainArchetype,
                                                finalFlat,
                                                startingResources.get(0),
                                                true,
                                                new HashMap<>(),
                                                fhirVersion,
                                                issueCollector,
                                                preferredTerms,
                                                webTemplate);
            metricsLogger.record("fhirToFlatJsonObject.mapToOpenEhr",
                    "template=" + templateId + " resources=" + startingResources.size(), mapTimer.elapsedMs());
        }

        prePostProcessor.postProcess(finalFlat);

        // _feeder_audit paths are bookkeeping the engine always adds — a result containing nothing else
        // means no element of the input was actually mapped
        final boolean nothingMapped = finalFlat.keySet().stream()
                .allMatch(key -> key.contains("/_feeder_audit"));
        if (nothingMapped) {
            issueCollector.addWarning(String.format(
                    "Mapping produced an empty result for template '%s': no element of the input FHIR resource could be mapped to the openEHR composition.",
                    templateId));
        }

        return finalFlat;

    }


    private List<IAnyResource> findStartingResource(final MappingHelper aMapperFromStartingArchetype,
                                                     final IAnyResource toEvaluateOn,
                                                     final Spec.Version fhirVersion) {
        final IFhirPath fhirPath = fhirContextRegistry.getFhirPath(fhirVersion);
        final List<Condition> preprocessorFhirConditions = aMapperFromStartingArchetype.getPreprocessorFhirConditions();
        if (preprocessorFhirConditions == null) {
            // still we need to narrow it down because entrypoint is always a Bundle
            if (toEvaluateOn instanceof IBaseBundle) {
                if (aMapperFromStartingArchetype.getGeneratingResourceType().equals("Bundle")) {
                    return Collections.singletonList(toEvaluateOn);
                }
                if (fhirVersion == Spec.Version.STU3) {
                    // no ofType function
                    return fhirPath.evaluate(toEvaluateOn,
                                      String.format("entry.resource.where($this is %s)",
                                                    aMapperFromStartingArchetype.getGeneratingResourceType()),
                                             IAnyResource.class);
                } else {
                    return fhirPath.evaluate(toEvaluateOn,
                                             String.format("entry.resource.ofType(%s)",
                                                           aMapperFromStartingArchetype.getGeneratingResourceType()),
                                             IAnyResource.class);
                }
            } else {
                return Collections.singletonList(toEvaluateOn);
            }
        }

        final String mainResource = aMapperFromStartingArchetype.getGeneratingResourceType();

        // A bare resource is the starting point in its own right — the Bundle-rooted path below would find
        // nothing in it. The branch above already accepts bare input this way; mappers that declare a
        // preprocessor condition must not behave differently, or an input matching the mapper's own
        // structureDefinition silently maps to an empty Composition.
        if (!(toEvaluateOn instanceof IBaseBundle)) {
            return matchesGeneratingResourceType(toEvaluateOn, mainResource)
                    ? Collections.singletonList(toEvaluateOn)
                    : null;
        }

        final String startingResourcePath = fhirVersion == Version.STU3
                ? String.format("Bundle.entry.resource.where($this is %s)", mainResource)
                : String.format("Bundle.entry.resource.ofType(%s)", mainResource);

        // apply limiting factor; for R4/R4B the preprocessor condition is deliberately NOT applied when
        // selecting starting resources — it is enforced per-resource by fhirPreconditionPasses instead.
        // STU3 keeps filtering here, as it always has.
        List<IAnyResource> relevantDataPoints = fhirPath.evaluate(toEvaluateOn, startingResourcePath,
                IAnyResource.class);
        if (fhirVersion == Version.STU3) {
            relevantDataPoints = relevantDataPoints.stream()
                    .filter(resource -> preprocessorFhirConditions.stream()
                            .allMatch(condition -> fhirConditionEvaluator.resourcePassesCondition(condition, resource,
                                    fhirPath, org.hl7.fhir.dstu3.model.Base.class)))
                    .toList();
        }

        if (relevantDataPoints.isEmpty()) {
            log.warn("No relevant resources found for {}",
                     startingResourcePath);
            return null;
        } else {
            log.info("Evaluation of {} returned {} entries that will be used for mapping.",
                     startingResourcePath,
                     relevantDataPoints.size());
            return relevantDataPoints;
        }
    }

    /**
     * Whether a bare (non-Bundle) input is of the resource type the start archetype's model mapper generates.
     * A mapper generating "Bundle" takes any input, mirroring the Bundle branch of
     * {@link #findStartingResource}.
     */
    private boolean matchesGeneratingResourceType(final IAnyResource resource, final String generatingResourceType) {
        if (generatingResourceType == null || "Bundle".equals(generatingResourceType)) {
            return true;
        }
        return generatingResourceType.equals(resource.fhirType());
    }

    private IBaseBundle prepareBundle(final IAnyResource startingResource, final Spec.Version fhirVersion) {
        if (startingResource instanceof IBaseBundle) {
            return (IBaseBundle) startingResource;
        }
        switch (fhirVersion) {
            case STU3 -> {
                final org.hl7.fhir.dstu3.model.Bundle b = new org.hl7.fhir.dstu3.model.Bundle();
                b.addEntry(new org.hl7.fhir.dstu3.model.Bundle.BundleEntryComponent()
                        .setResource((org.hl7.fhir.dstu3.model.Resource) startingResource));
                return b;
            }
            case R4B -> {
                final org.hl7.fhir.r4b.model.Bundle b = new org.hl7.fhir.r4b.model.Bundle();
                b.addEntry(new org.hl7.fhir.r4b.model.Bundle.BundleEntryComponent()
                        .setResource((org.hl7.fhir.r4b.model.Resource) startingResource));
                return b;
            }
            case R5 -> {
                final org.hl7.fhir.r5.model.Bundle b = new org.hl7.fhir.r5.model.Bundle();
                b.addEntry(new org.hl7.fhir.r5.model.Bundle.BundleEntryComponent()
                        .setResource((org.hl7.fhir.r5.model.Resource) startingResource));
                return b;
            }
            default -> {
                final Bundle b = new Bundle();
                b.addEntry(new Bundle.BundleEntryComponent().setResource((Resource) startingResource));
                return b;
            }
        }
    }
}
