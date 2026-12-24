package com.syntaric.openfhir.mapping;

import static com.syntaric.openfhir.util.OpenFhirStringUtils.RESOLVE;

import ca.uhn.fhir.fhirpath.IFhirPath;
import com.syntaric.openfhir.fc.FhirConnectConst;
import com.syntaric.openfhir.fc.schema.Spec;
import com.syntaric.openfhir.fc.schema.model.Condition;
import com.syntaric.openfhir.mapping.helpers.MappingHelper;
import com.syntaric.openfhir.operations.MappingIssueCollector;
import com.syntaric.openfhir.producers.FhirContextRegistry;
import com.syntaric.openfhir.util.MappingExecutionException;

import java.util.List;
import java.util.Optional;
import lombok.extern.slf4j.Slf4j;
import org.hl7.fhir.instance.model.api.IBase;
import org.hl7.fhir.instance.model.api.IBaseReference;
import org.hl7.fhir.instance.model.api.IBaseResource;
import org.hl7.fhir.instance.model.api.IPrimitiveType;

@Slf4j
public class BidirectionalMappingEngine {

    private final FhirContextRegistry fhirContextRegistry;

    protected BidirectionalMappingEngine(final FhirContextRegistry fhirContextRegistry) {
        this.fhirContextRegistry = fhirContextRegistry;
    }

    /**
     * Reports a runtime failure inside one mapping: wraps it with the {@link MappingContext} of the helper being
     * processed, logs it once with the full stack and the reference id, and hands it to the issue collector,
     * which either records it as an {@code error} issue or (in fail-fast mode) throws it.
     *
     * <p>This is the only place the failure is logged — the REST layer must not log it again.
     *
     * @param mappingDirection {@link FhirConnectConst#UNIDIRECTIONAL_TOFHIR} or
     *                         {@link FhirConnectConst#UNIDIRECTIONAL_TOOPENEHR}
     */
    protected void reportMappingFailure(final RuntimeException cause,
                                        final MappingHelper helper,
                                        final String mappingDirection,
                                        final MappingIssueCollector issueCollector) {
        final MappingExecutionException failure = new MappingExecutionException(
                MappingContext.of(helper, mappingDirection), cause);
        log.error("[reference {}] {}", failure.getReference(), failure.getMessage(), cause);
        issueCollector.addError(failure);
    }

    /**
     * Returns false (and logs the reason) if the mapping should be skipped due to
     * unidirectional constraints or failing FHIR/openEHR type conditions.
     *
     * @param mappingDirection the direction this engine is executing toward —
     *                         use {@link FhirConnectConst#UNIDIRECTIONAL_TOFHIR} or
     *                         {@link FhirConnectConst#UNIDIRECTIONAL_TOOPENEHR}
     */
    protected boolean shouldProcessMapping(final MappingHelper mappingHelper,
                                           final String mappingDirection,
                                           final Spec.Version fhirVersion) {
        final boolean toFhir = FhirConnectConst.UNIDIRECTIONAL_TOFHIR.equals(mappingDirection);
        final String executionLog = toFhir ? "ToFhirExecution" : "ToOpenEhrExecution";
        final String blockedUnidirectional = toFhir
                ? FhirConnectConst.UNIDIRECTIONAL_TOOPENEHR
                : FhirConnectConst.UNIDIRECTIONAL_TOFHIR;

        if (blockedUnidirectional.equalsIgnoreCase(mappingHelper.getUnidirectional())) {
            log.info("[{}] Unidirectional '{}' for mapping name {}; skipping mapping.",
                    executionLog, blockedUnidirectional, mappingHelper.getMappingName());
            return false;
        }
        final IBase generatingFhirResource = mappingHelper.getGeneratingFhirResource();
        // only really exclude a mapping if there are no children, else it needs to be limiting
        if (hasNoNonManualChildren(mappingHelper)
                && !fhirTypePasses(mappingHelper, mappingHelper.getFhirConditions(), fhirVersion)) {
            log.info("[{}] FHIR type '{}' does not pass conditions for mapping name {}; skipping mapping.",
                    executionLog, generatingFhirResource == null ? "NULL" : generatingFhirResource.fhirType(),
                    mappingHelper.getMappingName());
            return false;
        }
        if (!openEhrTypePasses(mappingHelper, mappingHelper.getOpenEhrConditions())) {
            log.info("[{}] OpenEHR type '{}' does not pass conditions for mapping name {}; skipping mapping.",
                    executionLog, generatingFhirResource == null ? "NULL" : generatingFhirResource.fhirType(),
                    mappingHelper.getMappingName());
            return false;
        }
        return true;
    }

    private boolean hasNoNonManualChildren(final MappingHelper mappingHelper) {
        if(mappingHelper.getChildren().isEmpty()) {
            return true;
        }
        return mappingHelper.getChildren().stream().allMatch(c -> c.getManualOpenEhrValue() != null);
    }

    private boolean fhirTypePasses(final MappingHelper mappingHelper,
                                   final List<Condition> fhirConditions,
                                   final Spec.Version fhirVersion) {
        if (fhirConditions == null || fhirConditions.isEmpty()) {
            return true;
        }
        final IFhirPath fhirPath = fhirContextRegistry.getFhirPath(fhirVersion);
        return fhirConditions.stream().allMatch(fhirCondition -> {
            if (!fhirCondition.getOperator().equals(FhirConnectConst.CONDITION_OPERATOR_TYPE)) {
                return true;
            }

            final String targetRoot = fhirCondition.getTargetRoot();
            final boolean takeFhirRoot = targetRoot.equals(mappingHelper.getFullFhirPath());
            final IBase instance = takeFhirRoot ? (IBase) mappingHelper.getGeneratingFhirRoot() : mappingHelper.getGeneratingFhirResource();
            final String fhirPathExpr = takeFhirRoot ? mappingHelper.getFhir() : targetRoot;

            if (fhirPathExpr.contains(RESOLVE)) {
                final IBase resolvedInstance = getReferencedResource(instance, fhirPathExpr, fhirPath);
                final String afterResolve = fhirPathExpr.split("\\.resolve\\(\\)")[1].substring(1);
                return resolvesFhirTypeName(resolvedInstance, afterResolve + "[0]", fhirPath, fhirVersion)
                        .map(name -> fhirCondition.getCriterias().stream().anyMatch(name::equals))
                        .orElse(true);
            } else {
                return resolvesFhirTypeName(instance, fhirPathExpr + "[0]", fhirPath, fhirVersion)
                        .map(name -> fhirCondition.getCriterias().stream().anyMatch(name::equals))
                        .orElse(true);
            }
        });
    }

    private Optional<String> resolvesFhirTypeName(final IBase instance, final String fhirPathExpr,
                                                   final IFhirPath fhirPath, final Spec.Version fhirVersion) {
        try {
            if (fhirVersion == Spec.Version.STU3) {
                // FHIRPath on STU3 has no type() function
                return fhirPath.evaluateFirst(instance, fhirPathExpr, IBase.class).map(IBase::fhirType);
            }
            final Optional<IBase> result = fhirPath.evaluateFirst(instance, fhirPathExpr + ".type().name", IBase.class);
            return result.map(r -> {
                if (r instanceof IPrimitiveType<?> name) {
                    return name.getValueAsString();
                }
                return r.toString();
            });
        } catch (final Exception e) {
            log.debug("Could not evaluate type name via FHIRPath '{}': {}", fhirPathExpr, e.getMessage());
            return Optional.empty();
        }
    }

    private boolean openEhrTypePasses(final MappingHelper mappingHelper,
                                      final List<Condition> openEhrConditions) {
        if (openEhrConditions == null || openEhrConditions.isEmpty()) {
            return true;
        }
        return openEhrConditions.stream().allMatch(condition -> {
            if (!condition.getOperator().equals(FhirConnectConst.CONDITION_OPERATOR_TYPE)) {
                return true;
            }
            if (mappingHelper.getDetectedType() != null) {
                // this should be populated when going openehr -> fhir, because in that case we know exactly which
                // type it is
                return condition.getCriterias().stream()
                        .anyMatch(c -> detectedTypeMatches(c, mappingHelper.getDetectedType()));
            } else {
                // this is fhir->openehr and we just check if possibleRmType is one of those
                return condition.getCriterias().stream().anyMatch(c -> mappingHelper.getPossibleRmTypes().contains(c));
            }
        });
    }

    /**
     * Compares a condition criteria against the detected RM type, tolerating generic parameters.
     *
     * <p>Templates report interval types in their parameterized form (e.g.
     * {@code DV_INTERVAL<DV_QUANTITY>}) while mappings usually declare the bare container type
     * ({@code DV_INTERVAL}), so a bare criteria matches any parameterization of itself. This only
     * widens the criteria — never the detected type — so a mapping guarded on {@code DV_QUANTITY}
     * still does not match a value that was detected as an interval.
     */
    private boolean detectedTypeMatches(final String criteria, final String detectedType) {
        if (criteria == null || detectedType == null) {
            return false;
        }
        if (criteria.equals(detectedType)) {
            return true;
        }
        return !criteria.contains("<") && detectedType.startsWith(criteria + "<");
    }

    private IBase getReferencedResource(final IBase initialResource, final String fhirPathExpr,
                                         final IFhirPath fhirPath) {
        if (!fhirPathExpr.contains(RESOLVE)) {
            return initialResource;
        }
        final String fhirPathWithoutResolve = fhirPathExpr.split(String.format("\\.%s", RESOLVE))[0];
        try {
            final Optional<IBase> reference = fhirPath.evaluateFirst(initialResource,
                    fhirPathWithoutResolve,
                    IBase.class);
            if (reference.isEmpty()) {
                return initialResource;
            }
            final IBase ref = reference.get();
            if (ref instanceof IBaseReference) {
                final IBaseResource resource = ((IBaseReference) ref).getResource();
                if (resource != null) {
                    return resource;
                }
            }
            return initialResource;
        } catch (Exception e) {
            log.warn("Nothing resolved by evaluating {}", fhirPathWithoutResolve);
            return initialResource;
        }
    }
}
