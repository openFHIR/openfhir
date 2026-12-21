package com.syntaric.openfhir.mapping.tofhir;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.nedap.archie.rm.composition.Composition;
import com.nedap.archie.rm.composition.ContentItem;
import com.syntaric.openfhir.OpenFhirMappingContext;
import com.syntaric.openfhir.fc.schema.Spec;
import com.syntaric.openfhir.fc.schema.context.FhirConnectContext;
import com.syntaric.openfhir.mapping.helpers.CodedTextPreferredTerms;
import com.syntaric.openfhir.mapping.helpers.HelpersCreator;
import com.syntaric.openfhir.mapping.helpers.MappingHelper;
import com.syntaric.openfhir.metrics.MappingMetricsLogger;
import com.syntaric.openfhir.metrics.MappingTimer;
import com.syntaric.openfhir.operations.MappingIssueCollector;
import com.syntaric.openfhir.util.OpenEhrTemplateUtils;
import lombok.extern.slf4j.Slf4j;
import org.ehrbase.openehr.sdk.serialisation.flatencoding.std.marshal.FlatJsonMarshaller;
import org.ehrbase.openehr.sdk.webtemplate.model.WebTemplate;
import org.hl7.fhir.instance.model.api.IBaseBundle;
import org.hl7.fhir.instance.model.api.IBaseResource;
import org.hl7.fhir.r4.model.Bundle;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;

@Slf4j
@Component
public class ToFhir {

    final private Gson gson;
    final private HelpersCreator helpersCreator;
    final private ToFhirPrePostProcessorInterface toFhirPrePostProcessor;
    final private ToFhirMappingEngine toFhirMappingEngine;
    final private ContentItemCompositionBuilder contentItemCompositionBuilder;
    final private MappingMetricsLogger metricsLogger;

    @Autowired
    public ToFhir(final Gson gson,
                  final HelpersCreator helpersCreator,
                  final ToFhirPrePostProcessorInterface toFhirPrePostProcessor,
                  final ToFhirMappingEngine toFhirMappingEngine,
                  final ContentItemCompositionBuilder contentItemCompositionBuilder,
                  final MappingMetricsLogger metricsLogger) {
        this.gson = gson;
        this.helpersCreator = helpersCreator;
        this.toFhirPrePostProcessor = toFhirPrePostProcessor;
        this.toFhirMappingEngine = toFhirMappingEngine;
        this.contentItemCompositionBuilder = contentItemCompositionBuilder;
        this.metricsLogger = metricsLogger;
    }

    /**
     * @param flatJsonMarshaller not used: a composition is marshalled by {@link CodedTextPreferredTerms}, which also
     *                           carries each DV_CODED_TEXT's preferred term
     * @deprecated use the constructor without the marshaller
     */
    @Deprecated
    public ToFhir(final FlatJsonMarshaller flatJsonMarshaller,
                  final Gson gson,
                  final HelpersCreator helpersCreator,
                  final ToFhirPrePostProcessorInterface toFhirPrePostProcessor,
                  final ToFhirMappingEngine toFhirMappingEngine,
                  final ContentItemCompositionBuilder contentItemCompositionBuilder,
                  final MappingMetricsLogger metricsLogger) {
        this(gson, helpersCreator, toFhirPrePostProcessor, toFhirMappingEngine, contentItemCompositionBuilder,
             metricsLogger);
    }

    public IBaseBundle contentItemsToFhir(final FhirConnectContext context,
                                          final List<ContentItem> contentItems,
                                          final WebTemplate webTemplate) {
        return contentItemsToFhir(context, contentItems, webTemplate, MappingIssueCollector.failFast());
    }

    public IBaseBundle contentItemsToFhir(final FhirConnectContext context,
                                          final List<ContentItem> contentItems,
                                          final WebTemplate webTemplate,
                                          final MappingIssueCollector issueCollector) {
        toFhirPrePostProcessor.preProcessContentItems(context, contentItems, webTemplate);

        final Composition composition = contentItemCompositionBuilder.buildComposition(contentItems,
                webTemplate);
        return compositionsToFhir(context, List.of(composition), webTemplate, issueCollector);
    }

    public IBaseBundle compositionsToFhir(final FhirConnectContext context,
                                          final List<Composition> compositions,
                                          final WebTemplate webTemplate) {
        return compositionsToFhir(context, compositions, webTemplate, MappingIssueCollector.failFast());
    }

    /**
     * Same as {@link #compositionsToFhir(FhirConnectContext, List, WebTemplate)} but reporting skipped or
     * unmappable elements into the given {@link MappingIssueCollector} instead of only logging them.
     */
    public IBaseBundle compositionsToFhir(final FhirConnectContext context,
                                          final List<Composition> compositions,
                                          final WebTemplate webTemplate,
                                          final MappingIssueCollector issueCollector) {
        // create flat from composition
        final String templateId = OpenFhirMappingContext.normalizeTemplateId(
                context.getContext().getTemplate().getId());

        toFhirPrePostProcessor.preProcess(context, compositions, webTemplate);

        final Spec.Version fhirVersion = context.getSpec() != null && context.getSpec().getVersion() != null
                ? context.getSpec().getVersion() : Spec.Version.R4;

        final IBaseBundle returningBundle = toFhirMappingEngine.prepareBundle(fhirVersion);
        int compositionIndex = 0;
        for (final Composition composition : compositions) {
            final String compositionContext = "template=" + templateId + " composition#" + compositionIndex++;

            final MappingTimer flatTimer = MappingTimer.start();
            // the SDK's flat json plus each DV_CODED_TEXT's preferred term, which the flat format has no input for
            final String flatJson = CodedTextPreferredTerms.toFlatJson(composition, webTemplate);
            final JsonObject flatJsonObject = gson.fromJson(flatJson, JsonObject.class);
            metricsLogger.record("compositionsToFhir.flatJson", compositionContext, flatTimer.elapsedMs());

            final MappingTimer helpersTimer = MappingTimer.start();
            final Map<String, List<MappingHelper>> mappingHelpers = helpersCreator.constructHelpers(templateId,
                    context.getContext()
                            .getStart(),
                    context.getContext()
                            .getArchetypes(),
                    webTemplate,
                    issueCollector);
            metricsLogger.record("compositionsToFhir.constructHelpers", compositionContext, helpersTimer.elapsedMs());

            final MappingTimer mapTimer = MappingTimer.start();
            final IBaseBundle creatingBundle = toFhirMappingEngine.mapToFhir(mappingHelpers, flatJsonObject,
                    fhirVersion, issueCollector);
            metricsLogger.record("compositionsToFhir.mapToFhir", compositionContext, mapTimer.elapsedMs());

            toFhirMappingEngine.mergeEntries(returningBundle, creatingBundle, fhirVersion);
        }

        final IBaseBundle relevantBundle = extractBundleFromBundle(returningBundle, fhirVersion);
        return toFhirPrePostProcessor.postProcess(relevantBundle, context, compositions, webTemplate);
    }

    private IBaseBundle extractBundleFromBundle(final IBaseBundle returningBundle, final Spec.Version fhirVersion) {
        for (final IBaseResource entry : getBundleResources(returningBundle, fhirVersion)) {
            if (entry instanceof IBaseBundle nestedBundle) {
                return nestedBundle;
            }
        }
        return returningBundle;
    }

    private List<org.hl7.fhir.instance.model.api.IBaseResource> getBundleResources(final IBaseBundle bundle,
                                                                                   final Spec.Version fhirVersion) {
        return switch (fhirVersion) {
            case STU3 -> ((org.hl7.fhir.dstu3.model.Bundle) bundle).getEntry().stream()
                    .map(org.hl7.fhir.dstu3.model.Bundle.BundleEntryComponent::getResource)
                    .collect(java.util.stream.Collectors.toList());
            case R4B -> ((org.hl7.fhir.r4b.model.Bundle) bundle).getEntry().stream()
                    .map(org.hl7.fhir.r4b.model.Bundle.BundleEntryComponent::getResource)
                    .collect(java.util.stream.Collectors.toList());
            case R5 -> ((org.hl7.fhir.r5.model.Bundle) bundle).getEntry().stream()
                    .map(org.hl7.fhir.r5.model.Bundle.BundleEntryComponent::getResource)
                    .collect(java.util.stream.Collectors.toList());
            default -> ((Bundle) bundle).getEntry().stream()
                    .map(Bundle.BundleEntryComponent::getResource)
                    .collect(java.util.stream.Collectors.toList());
        };
    }
}
