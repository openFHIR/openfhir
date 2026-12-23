package com.syntaric.openfhir;

import ca.uhn.fhir.fhirpath.IFhirPath;
import ca.uhn.fhir.parser.DataFormatException;
import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.nedap.archie.rm.composition.Composition;
import com.nedap.archie.rm.composition.ContentItem;
import com.syntaric.openfhir.aql.ToAqlRequest;
import com.syntaric.openfhir.aql.ToAqlResponse;
import com.syntaric.openfhir.db.entity.FhirConnectContextEntity;
import com.syntaric.openfhir.fc.FhirConnectConst;
import com.syntaric.openfhir.fc.schema.Spec;
import com.syntaric.openfhir.fc.schema.model.Condition;
import com.syntaric.openfhir.manager.FhirConnectManager;
import com.syntaric.openfhir.manager.OptManager;
import com.syntaric.openfhir.mapping.MappingDirection;
import com.syntaric.openfhir.mapping.MappingEvent;
import com.syntaric.openfhir.mapping.MappingListenerInterface;
import com.syntaric.openfhir.mapping.toaql.AqlPatientScope;
import com.syntaric.openfhir.mapping.toaql.ToAql;
import com.syntaric.openfhir.mapping.tofhir.ToFhir;
import com.syntaric.openfhir.mapping.toopenehr.ToOpenEhr;
import com.syntaric.openfhir.metrics.MappingMetricsLogger;
import com.syntaric.openfhir.metrics.MappingTimer;
import com.syntaric.openfhir.operations.MappingCallContext;
import com.syntaric.openfhir.operations.MappingIssueCollector;
import com.syntaric.openfhir.producers.FhirContextRegistry;
import com.syntaric.openfhir.util.FhirConditionEvaluator;
import com.syntaric.openfhir.util.OpenEhrTemplateUtils;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.ehrbase.openehr.sdk.serialisation.flatencoding.std.umarshal.FlatJsonUnmarshaller;
import org.ehrbase.openehr.sdk.serialisation.jsonencoding.CanonicalJson;
import org.ehrbase.openehr.sdk.webtemplate.model.WebTemplate;
import org.hl7.fhir.instance.model.api.IAnyResource;
import org.hl7.fhir.instance.model.api.IBase;
import org.hl7.fhir.instance.model.api.IBaseBundle;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

import java.util.*;
import java.util.stream.Collectors;

@Component
@Slf4j
public class OpenFhirEngine {

    private static final String NO_CONTEXT_FOR_FHIR =
            "Couldn't find any Context mapper for the given Resource. Make sure at least one Context mapper exists where incoming Resource.meta.profile matched any one of your context mappers (context.profile.url).";

    private final ToOpenEhr fhirToOpenEhr;
    private final ToFhir openEhrToFhir;
    private final FhirConnectManager fhirConnectManager;
    private final OptManager optManager;
    private final ToAql toAql;
    private final FhirContextRegistry fhirContextRegistry;
    private final OpenEhrTemplateUtils templateUtils;
    private final FlatJsonUnmarshaller flatJsonUnmarshaller;
    private final ProdDefaultOpenFhirMappingContext prodOpenFhirMappingContext;
    private final FhirConditionEvaluator fhirConditionEvaluator;
    private final Gson gson;
    private final MappingMetricsLogger metricsLogger;
    private final List<MappingListenerInterface> mappingListeners;

    @Autowired
    public OpenFhirEngine(final ToOpenEhr fhirToOpenEhr,
                          final ToFhir openEhrToFhir,
                          final FhirConnectManager fhirConnectManager,
                          final OptManager optManager,
                          final ToAql toAql,
                          final FhirContextRegistry fhirContextRegistry,
                          final OpenEhrTemplateUtils templateUtils,
                          final FlatJsonUnmarshaller flatJsonUnmarshaller,
                          final ProdDefaultOpenFhirMappingContext prodOpenFhirMappingContext,
                          final FhirConditionEvaluator fhirConditionEvaluator,
                          final Gson gson,
                          final MappingMetricsLogger metricsLogger,
                          final List<MappingListenerInterface> mappingListeners) {
        this.fhirToOpenEhr = fhirToOpenEhr;
        this.openEhrToFhir = openEhrToFhir;
        this.fhirConnectManager = fhirConnectManager;
        this.optManager = optManager;
        this.toAql = toAql;
        this.fhirContextRegistry = fhirContextRegistry;
        this.templateUtils = templateUtils;
        this.flatJsonUnmarshaller = flatJsonUnmarshaller;
        this.prodOpenFhirMappingContext = prodOpenFhirMappingContext;
        this.fhirConditionEvaluator = fhirConditionEvaluator;
        this.gson = gson;
        this.metricsLogger = metricsLogger;
        this.mappingListeners = List.copyOf(mappingListeners);
    }

    /**
     * Returns context for when mapping from FHIR to openEHR, where context is either gotten from the provided
     * templateId, or if none is provided, it will loop through all user's contexts and try to apply
     * fhir condition on them. Each context is tried on the FHIR version it declares; one whose version can not read
     * the resource does not match it. When none matches, or only one without a profile is left to take the resource,
     * the versions that could not read it are reported, as a context of theirs may be the one that was meant.
     *
     * @throws DataFormatException      if no context's version can read the resource
     * @throws IllegalArgumentException if no context takes the resource
     */
    private FhirConnectContextEntity getContextForFhir(final String templateId,
                                                       final String incomingFhirResource,
                                                       final MappingIssueCollector issueCollector) {
        log.debug("Getting context for template {}", templateId);
        if (StringUtils.isNotBlank(templateId)) {
            return fhirConnectManager.findContextByTemplateId(templateId);
        }
        final List<FhirConnectContextEntity> allUserContexts = fhirConnectManager.allUserContextEntities();

        FhirConnectContextEntity fallbackContext = null;

        // each version a context declares is in one of the two: the resource as read on it, or why it can not be read
        final Map<Spec.Version, IAnyResource> resourceByVersion = new EnumMap<>(Spec.Version.class);
        final Map<Spec.Version, DataFormatException> unreadable = new LinkedHashMap<>();
        for (final FhirConnectContextEntity context : allUserContexts) {
            if (context.getFhirConnectContext().getContext().isSubContext()) {
                continue; // a sub-context is never a root, it is only entered via slotContext
            }
            final Spec.Version fhirVersion = getFhirVersion(context);
            if (!resourceByVersion.containsKey(fhirVersion) && !unreadable.containsKey(fhirVersion)) {
                try {
                    resourceByVersion.put(fhirVersion, parseIncomingFhirResource(incomingFhirResource, fhirVersion));
                } catch (final DataFormatException e) {
                    unreadable.put(fhirVersion, e);
                }
            }
            final IAnyResource resource = resourceByVersion.get(fhirVersion);
            if (resource == null) {
                continue;
            }
            final String resourceType = resource.fhirType();
            final List<Condition> conditions = getContextConditions(
                    context.getFhirConnectContext().getContext().getProfile().getUrl(),
                    resourceType);
            if(conditions == null) {
                fallbackContext = context;
                continue;
            }
            for (Condition condition : conditions) {
                final IFhirPath fhirPath = fhirContextRegistry.getFhirPath(fhirVersion);
                if (fhirConditionEvaluator.resourcePassesCondition(condition, resource, fhirPath, IBase.class)) {
                    // mapper matches this Resource, it can handle it
                    log.info(
                            "Found a relevant context ({}) for this input fhir Resource. If there are more relevant other than this one, others will be ignored as this was the first one found.",
                            context.getId());
                    return context;
                }
            }

        }
        if (fallbackContext != null) {
            log.warn("Returning a fallback context for this input fhir Resource {}", fallbackContext.getId());
            if (!unreadable.isEmpty()) {
                final String diagnostics = "No Context mapper matches the profile of the given Resource, so one without "
                        + "a profile was used." + describeUnreadable(unreadable);
                log.warn(diagnostics);
                issueCollector.addWarning(diagnostics);
            }
            return fallbackContext;
        }
        if (resourceByVersion.isEmpty() && !unreadable.isEmpty()) {
            // no context's version can read the input: that is what is wrong, not a missing context
            throw unreadable.values().iterator().next();
        }
        final String logMsg = NO_CONTEXT_FOR_FHIR + describeUnreadable(unreadable);
        log.error(logMsg);
        throw new IllegalArgumentException(logMsg);
    }

    private static String describeUnreadable(final Map<Spec.Version, DataFormatException> unreadable) {
        return unreadable.entrySet().stream()
                .map(entry -> String.format(" Context mappers for %s were not tried, as the Resource can not be read as %s: %s.",
                        entry.getKey(), entry.getKey(), entry.getValue().getMessage()))
                .collect(Collectors.joining());
    }

    private List<Condition> getContextConditions(final String profileUrl, final String resourceType) {
        if (profileUrl == null || StringUtils.isEmpty(profileUrl)) {
            return null;
        }
        final List<Condition> toTry = new ArrayList<>();
        final Condition condition = new Condition();
        if ("Bundle".equals(resourceType)) {
            condition.setTargetRoot("Bundle");
            condition.setTargetAttributes(List.of("entry.resource.meta.profile"));
        } else {
            condition.setTargetRoot(resourceType);
            condition.setTargetAttributes(List.of("meta.profile"));
        }
        condition.setOperator("one of");
        condition.setCriterias(List.of(profileUrl));
        toTry.add(condition);

        if ("Bundle".equals(resourceType)) {
            // add another condition to evaluate that checks Bundle.meta.profile
            final Condition condition2 = new Condition();
            condition2.setTargetRoot("Bundle");
            condition2.setTargetAttributes(List.of("meta.profile"));
            condition2.setOperator("one of");
            condition2.setCriterias(List.of(profileUrl));
            toTry.add(condition2);
        }

        return toTry;
    }

    /**
     * Returns context for when mapping from openEHR to FHIR. It will first take the templateId from the incoming
     * payload (flatJson or Composition JSON) and then find it by user and templateId
     */
    private FhirConnectContextEntity getContextForOpenEhr(final String incomingOpenEhr,
                                                          final String incomingTemplateId) {
        log.debug("Getting context for template {}", incomingTemplateId);
        if (StringUtils.isNotBlank(incomingTemplateId)) {
            return fhirConnectManager.findContextByTemplateId(incomingTemplateId);
        }
        log.debug("Will try to obtain template id from the incoming openEhr object");
        final String templateId = getTemplateIdFromOpenEhr(incomingOpenEhr);
        if (StringUtils.isEmpty(templateId)) {
            log.warn("No templateId provided in the request nor could it be deduced from the payload.");
            return null;
        }
        return fhirConnectManager.findContextByTemplateId(templateId);
    }

    String getTemplateIdFromOpenEhr(final String incomingOpenEhr) {
        final JsonObject jsonObject;
        if (incomingOpenEhr.startsWith("[")) {
            // array
            final JsonArray arrayOfCompositions = gson.fromJson(incomingOpenEhr, JsonArray.class);
            jsonObject = arrayOfCompositions.get(0).getAsJsonObject();
        } else {
            jsonObject = gson.fromJson(incomingOpenEhr, JsonObject.class);
        }
        if (jsonObject.get("_type") != null && "COMPOSITION".equals(jsonObject.get("_type").getAsString())) {
            return jsonObject.get("archetype_details").getAsJsonObject().get("template_id").getAsJsonObject()
                    .get("value").getAsString();
        } else if (jsonObject.get("_type") != null) {
            // its a general ContentItem (i.e. OBSERVATION) and we can't know templateid
            return null;
        }
        final Set<String> keys = jsonObject.keySet();
        return new ArrayList<>(keys).get(0).split("/")[0];
    }


    /**
     * templateId is right now required. In the future, context mapper should also have a fhir path condition in there
     * so we could dynamically determine which context mapper is for which Request (incoming Bundle)
     * <p>
     * providing a templateId as an invoker though would mean performance optimization, although I am not sure
     * if the caller will always know which template to use?
     */
    public String toOpenEhr(final String incomingFhirResource, final String incomingTemplateId, final Boolean flat) {
        return toOpenEhr(incomingFhirResource, incomingTemplateId, flat, MappingIssueCollector.failFast());
    }

    /**
     * Same as {@link #toOpenEhr(String, String, Boolean)} but reporting skipped/unmappable elements into the
     * given {@link MappingIssueCollector} instead of only logging them.
     */
    public String toOpenEhr(final String incomingFhirResource, final String incomingTemplateId, final Boolean flat,
                            final MappingIssueCollector issueCollector) {
        return toOpenEhr(incomingFhirResource, incomingTemplateId, flat, MappingCallContext.empty(), issueCollector);
    }

    /**
     * Same as {@link #toOpenEhr(String, String, Boolean, MappingIssueCollector)} for a caller that supplies a call
     * context, such as the EHR the mapped Composition is committed to.
     *
     * @param callContext caller-supplied call context (ehr_id, request id)
     */
    public String toOpenEhr(final String incomingFhirResource, final String incomingTemplateId, final Boolean flat,
                            final MappingCallContext callContext, final MappingIssueCollector issueCollector) {
        // get context and operational template
        final FhirConnectContextEntity fhirConnectContext = getContextForFhir(incomingTemplateId,
                incomingFhirResource, issueCollector);
        if (fhirConnectContext == null) {
            log.error(NO_CONTEXT_FOR_FHIR);
            throw new IllegalArgumentException(NO_CONTEXT_FOR_FHIR);
        }
        final String templateIdToUse = fhirConnectContext.getFhirConnectContext().getContext().getTemplate().getId();

        validatePrerequisites(fhirConnectContext, templateIdToUse);

        final MappingCallContext callContextToUse = Objects.requireNonNullElse(callContext,
                MappingCallContext.empty());
        final MappingEvent mappingEvent = new MappingEvent(MappingDirection.TO_OPEN_EHR,
                fhirConnectContext.getFhirConnectContext(), templateIdToUse, callContextToUse);
        notifyBeforeMapping(mappingEvent);

        final Spec.Version fhirVersion = getFhirVersion(fhirConnectContext);
        final IAnyResource resource = parseIncomingFhirResource(incomingFhirResource, fhirVersion);

        final WebTemplate webTemplate = resolveWebTemplate(templateIdToUse);

        prodOpenFhirMappingContext.initMappingCache(fhirConnectContext.getFhirConnectContext(), issueCollector);

        final String mapped;
        if (flat != null && flat) {
            final JsonObject jsonObject = fhirToOpenEhr.fhirToFlatJsonObject(fhirConnectContext.getFhirConnectContext(),
                    resource,
                    webTemplate,
                    issueCollector);
            mapped = gson.toJson(jsonObject);
        } else {
            final Composition composition = fhirToOpenEhr.fhirToCompositionRm(
                    fhirConnectContext.getFhirConnectContext(),
                    resource,
                    webTemplate,
                    issueCollector);
            mapped = new CanonicalJson().marshal(composition);
        }
        notifyAfterMapping(mappingEvent);
        return mapped;
    }

    /**
     * Reads the incoming Bundle or single Resource into the model classes of the given FHIR version.
     */
    private IAnyResource parseIncomingFhirResource(final String incomingFhirResource, final Spec.Version fhirVersion) {
        return (IAnyResource) fhirContextRegistry.getContext(fhirVersion).newJsonParser()
                .parseResource(incomingFhirResource);
    }

    private Spec.Version getFhirVersion(final FhirConnectContextEntity contextEntity) {
        try {
            final Spec spec = contextEntity.getFhirConnectContext().getSpec();
            if (spec != null && spec.getVersion() != null) {
                return spec.getVersion();
            }
        } catch (final Exception e) {
            log.warn("Could not determine FHIR version from context, defaulting to R4", e);
        }
        return Spec.Version.R4;
    }

    public String toFhir(final String openEhrCompositionJson, final String incomingTemplateId) {
        return toFhir(openEhrCompositionJson, incomingTemplateId, MappingCallContext.empty());
    }

    /**
     * Same as {@link #toFhir(String, String)} for a caller that supplies a call context, such as the EHR the
     * Composition was read from.
     *
     * @param callContext caller-supplied call context (ehr_id, patient/who/onBehalfOf references, request id)
     */
    public String toFhir(final String openEhrCompositionJson, final String incomingTemplateId,
                         final MappingCallContext callContext) {
        final IBaseBundle fhir = toFhirBundle(openEhrCompositionJson, incomingTemplateId, callContext,
                MappingIssueCollector.failFast());
        final Spec.Version fhirVersion = FhirContextRegistry.specVersionOf(fhir.getStructureFhirVersionEnum());
        return fhirContextRegistry.getContext(fhirVersion).newJsonParser().encodeResourceToString(fhir);
    }

    /**
     * Maps an openEHR payload (canonical Composition, ContentItem or flat json) to a live FHIR Bundle without
     * encoding it, so callers (e.g. the {@code $tofhir} operation) can post-process the Bundle without a parse
     * round-trip. Skipped/unmappable elements are reported into the given {@link MappingIssueCollector}.
     *
     * @param callContext caller-supplied call context (ehr_id, patient/who/onBehalfOf references, request id)
     */
    public IBaseBundle toFhirBundle(final String openEhrCompositionJson, final String incomingTemplateId,
                                    final MappingCallContext callContext,
                                    final MappingIssueCollector issueCollector) {
        final MappingTimer totalTimer = MappingTimer.start();

        // find the context mapper for the given template
        final FhirConnectContextEntity fhirConnectContext = getContextForOpenEhr(openEhrCompositionJson,
                incomingTemplateId);

        // validate prerequisites before starting any kind of mapping logic
        validatePrerequisites(fhirConnectContext,
                fhirConnectContext != null ? fhirConnectContext.getFhirConnectContext().getContext()
                                             .getTemplate().getId() : incomingTemplateId);

        final String templateIdToUse = fhirConnectContext.getFhirConnectContext().getContext().getTemplate()
                .getId(); // fhirConnectContext can not be null because prerequisites are validated above

        final MappingCallContext callContextToUse = Objects.requireNonNullElse(callContext,
                MappingCallContext.empty());
        final MappingEvent mappingEvent = new MappingEvent(MappingDirection.TO_FHIR,
                fhirConnectContext.getFhirConnectContext(), templateIdToUse, callContextToUse);
        notifyBeforeMapping(mappingEvent);

        final MappingTimer cacheTimer = MappingTimer.start();
        final WebTemplate webTemplate = resolveWebTemplate(templateIdToUse);
        prodOpenFhirMappingContext.initMappingCache(fhirConnectContext.getFhirConnectContext(), issueCollector);
        metricsLogger.record("toFhir.initCache", "template=" + templateIdToUse, cacheTimer.elapsedMs());

        final IncomingOpenEhrType incomingOpenEhrType = deduceIncomingPayloadType(openEhrCompositionJson);
        final MappingTimer mappingTimer = MappingTimer.start();
        final IBaseBundle fhir;
        if (incomingOpenEhrType == IncomingOpenEhrType.COMPOSITION) {
            final List<Composition> compositions = parseCompositions(openEhrCompositionJson);
            fhir = openEhrToFhir.compositionsToFhir(fhirConnectContext.getFhirConnectContext(),
                    compositions,
                    webTemplate,
                    issueCollector);
        } else if (incomingOpenEhrType == IncomingOpenEhrType.CONTENT_ITEM) {
            final List<ContentItem> contentItems = parseContentItem(openEhrCompositionJson);
            fhir = openEhrToFhir.contentItemsToFhir(fhirConnectContext.getFhirConnectContext(),
                    contentItems,
                    webTemplate,
                    issueCollector);
        } else {
            // flat
            final List<Composition> compositions = parseFlat(openEhrCompositionJson, webTemplate);
            fhir = openEhrToFhir.compositionsToFhir(fhirConnectContext.getFhirConnectContext(),
                    compositions,
                    webTemplate,
                    issueCollector);
        }
        metricsLogger.record("toFhir.mapping", "template=" + templateIdToUse + " type=" + incomingOpenEhrType,
                mappingTimer.elapsedMs());
        metricsLogger.record("toFhir.total", "template=" + templateIdToUse, totalTimer.elapsedMs());
        notifyAfterMapping(mappingEvent);
        return fhir;
    }

    /**
     * Tells the mapping listeners about a mapping about to start. A listener that throws refuses the mapping.
     */
    private void notifyBeforeMapping(final MappingEvent event) {
        for (final MappingListenerInterface listener : mappingListeners) {
            listener.beforeMapping(event);
        }
    }

    /**
     * Tells the mapping listeners about a successful mapping. A failing listener is logged and neither fails the
     * mapping nor keeps the other listeners from being told.
     */
    private void notifyAfterMapping(final MappingEvent event) {
        for (final MappingListenerInterface listener : mappingListeners) {
            try {
                listener.afterMapping(event);
            } catch (final Exception e) {
                log.warn("Mapping listener {} failed after a successful {} mapping: {}",
                        listener.getClass().getSimpleName(), event.getDirection(), e.getMessage(), e);
            }
        }
    }

    List<Composition> parseCompositions(final String marshalled) {
        final List<Composition> compositions = new ArrayList<>();
        final CanonicalJson canonicalJson = new CanonicalJson();
        if (marshalled.startsWith("[")) {
            // is array and most definitely in canonical
            final JsonArray arrayOfCompositions = gson.fromJson(marshalled, JsonArray.class);
            for (final JsonElement composition : arrayOfCompositions) {
                final String serializedComposition = composition.toString();
                compositions.add(canonicalJson.unmarshal(serializedComposition));
            }
            return compositions;
        } else {
            compositions.add(canonicalJson.unmarshal(marshalled));
        }
        if (compositions.stream().anyMatch(s -> s.getContent().isEmpty())) {
            log.error("Composition not properly unmarshalled. Empty content. Aborting translation.");
            throw new IllegalArgumentException(
                    "Composition not properly unmarshalled. Empty content. Aborting translation. See log for more info.");
        }
        return compositions;
    }

    List<ContentItem> parseContentItem(final String marshalled) {
        final List<ContentItem> contentItems = new ArrayList<>();
        final CanonicalJson canonicalJson = new CanonicalJson();
        if (marshalled.startsWith("[")) {
            // is array and most definitely in canonical
            final JsonArray arrayOfCompositions = gson.fromJson(marshalled, JsonArray.class);
            for (final JsonElement composition : arrayOfCompositions) {
                final String serializedComposition = composition.toString();
                contentItems.add(canonicalJson.unmarshal(serializedComposition, ContentItem.class));
            }
            return contentItems;
        } else {
            contentItems.add(canonicalJson.unmarshal(marshalled, ContentItem.class));
        }
        return contentItems;
    }

    List<Composition> parseFlat(final String marshalled,
                                final WebTemplate webTemplate) {
        final List<Composition> compositions = new ArrayList<>();
        compositions.add(flatJsonUnmarshaller.unmarshal(marshalled, webTemplate));
        if (compositions.stream().anyMatch(s -> s.getContent().isEmpty())) {
            log.error("Composition not properly unmarshalled. Empty content. Aborting translation.");
            throw new IllegalArgumentException(
                    "Composition not properly unmarshalled. Empty content. Aborting translation. See log for more info.");
        }
        return compositions;
    }

    /**
     * Validating prerequisites for the mapping, which are that fhir connect context mapper actually exists, that
     * operational template exists within the openFHIR state and that it's a valid one (can be parsed to WebTemplate).
     *
     * @param fhirConnectContext context mapper as found in the database based on the template id
     * @param templateId         template id of the operational template used for mapping
     */
    private void validatePrerequisites(final FhirConnectContextEntity fhirConnectContext, final String templateId) {
        if (fhirConnectContext == null) {
            final String format = String.format(
                    "Couldn't find a Context Mapper for the inbound request. If using flat format for the input body (or a ContentItem instead of a whole Composition), make sure you set query parameter 'templateId' that matches a fhirConnectContext.openEHR.templateId value. Current template id '%s'",
                    templateId);
            log.error(format);
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, format);
        }
        // throws TemplateNotFoundException / InvalidTemplateException, both surfaced as diagnosable responses
        resolveWebTemplate(templateId);
    }

    /**
     * Looks the operational template up for the given (not yet normalized) template id and parses it into a
     * WebTemplate.
     *
     * @throws com.syntaric.openfhir.util.TemplateNotFoundException if no such template is uploaded
     * @throws com.syntaric.openfhir.util.InvalidTemplateException  if the stored template can't be parsed
     */
    private WebTemplate resolveWebTemplate(final String templateId) {
        if (StringUtils.isBlank(templateId)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "No template id could be determined for this request. Set the 'templateId' query parameter or reference a template from the Context mapper.");
        }
        final String normalized = OpenFhirMappingContext.normalizeTemplateId(templateId);
        return templateUtils.parseWebTemplate(optManager.byTemplateIdAndOrganization(normalized), templateId);
    }

    public ToAqlResponse toAql(final ToAqlRequest toAqlRequest) {
        try {
            AqlPatientScope.validate(toAqlRequest);
            final ToAqlResponse aql = toAql.toAql(toAqlRequest);
            // the patient: by ehrId, by subject, or the {{ehrid}} placeholder left for the caller
            AqlPatientScope.apply(toAqlRequest, aql);
            return aql;
        } catch (final Exception e) {
            log.error("Error trying to get AQL", e);
            throw e;
        }
    }

    public IncomingOpenEhrType deduceIncomingPayloadType(final String incomingOpenEhr) {
        final JsonObject jsonObject;
        if (incomingOpenEhr.startsWith("[")) {
            // array
            final JsonArray arrayOfCompositions = gson.fromJson(incomingOpenEhr, JsonArray.class);
            jsonObject = arrayOfCompositions.get(0).getAsJsonObject();
        } else {
            jsonObject = gson.fromJson(incomingOpenEhr, JsonObject.class);
        }
        if (jsonObject.get("_type") != null && "COMPOSITION".equals(jsonObject.get("_type").getAsString())) {
            return IncomingOpenEhrType.COMPOSITION;
        } else if (jsonObject.get("_type") != null) {
            return IncomingOpenEhrType.CONTENT_ITEM;
        }
        return IncomingOpenEhrType.FLAT;
    }

    public enum IncomingOpenEhrType {
        COMPOSITION, CONTENT_ITEM, FLAT
    }

}
