package com.syntaric.openfhir.producers;

import ca.uhn.fhir.context.FhirContext;
import ca.uhn.fhir.fhirpath.IFhirPath;
import ca.uhn.fhir.fhirpath.IFhirPathEvaluationContext;
import com.syntaric.openfhir.fc.schema.Spec;
import jakarta.annotation.Nonnull;
import jakarta.annotation.Nullable;
import lombok.extern.slf4j.Slf4j;
import org.hl7.fhir.instance.model.api.IBase;
import org.hl7.fhir.instance.model.api.IIdType;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Registry that provides version-specific {@link FhirContext} and {@link IFhirPath} instances.
 * Instances are created lazily and cached per FHIR version; the default R4 FHIRPath engine is built eagerly
 * when running as a Spring bean (see {@link #afterSingletonsInstantiated()}).
 */
@Component
@Slf4j
public class FhirContextRegistry implements SmartInitializingSingleton {

    private final Map<Spec.Version, FhirContext> contextCache = new ConcurrentHashMap<>();
    private final Map<Spec.Version, IFhirPath> fhirPathCache = new ConcurrentHashMap<>();

    /**
     * Builds the default R4 FHIRPath engine before the web server starts accepting requests. Building it parses
     * every R4 StructureDefinition from HAPI's bundled XML, which is slow and memory hungry; left to the first
     * request, a burst of concurrent traffic on a cold instance queues behind it and times out.
     */
    @Override
    public void afterSingletonsInstantiated() {
        final long start = System.currentTimeMillis();
        getDefaultFhirPath();
        log.info("Initialised R4 FHIRPath engine in {} ms", System.currentTimeMillis() - start);
    }

    public FhirContext getContext(final Spec.Version version) {
        return contextCache.computeIfAbsent(version, this::createFhirContext);
    }

    public IFhirPath getFhirPath(final Spec.Version version) {
        return fhirPathCache.computeIfAbsent(version, v -> createFhirPath(v, getContext(v)));
    }

    /**
     * Convenience method for callers that don't have a version — defaults to R4.
     */
    public FhirContext getDefaultContext() {
        return getContext(Spec.Version.R4);
    }

    /**
     * Maps a HAPI structure version (as reported by {@code IBaseResource.getStructureFhirVersionEnum()}) to the
     * engine's {@link Spec.Version}, defaulting to R4.
     */
    public static Spec.Version specVersionOf(final ca.uhn.fhir.context.FhirVersionEnum versionEnum) {
        if (versionEnum == null) {
            return Spec.Version.R4;
        }
        return switch (versionEnum) {
            case DSTU3 -> Spec.Version.STU3;
            case R4B -> Spec.Version.R4B;
            case R5 -> Spec.Version.R5;
            default -> Spec.Version.R4;
        };
    }

    /**
     * Convenience method for callers that don't have a version — defaults to R4.
     */
    public IFhirPath getDefaultFhirPath() {
        return getFhirPath(Spec.Version.R4);
    }

    private FhirContext createFhirContext(final Spec.Version version) {
        log.info("Creating FhirContext for FHIR version {}", version);
        switch (version) {
            case STU3:
                return FhirContext.forDstu3();
            case R4B:
                return FhirContext.forR4B();
            case R5:
                final FhirContext r5 = FhirContext.forR5();
                r5.setValidationSupport(new R5StructureDefinitions(r5));
                return r5;
            case R4:
            default:
                return FhirContext.forR4();
        }
    }

    private IFhirPath createFhirPath(final Spec.Version version, final FhirContext ctx) {
        final IFhirPath fhirPath = new CastNormalizingFhirPath(
                version == Spec.Version.STU3 ? new Stu3FhirPath(ctx) : ctx.newFhirPath());
        fhirPath.setEvaluationContext(new IFhirPathEvaluationContext() {
            @Override
            public IBase resolveReference(@Nonnull IIdType theReference, @Nullable IBase theContext) {
                if (theContext == null) {
                    return null;
                }
                if (theContext instanceof org.hl7.fhir.dstu3.model.Reference) {
                    return ((org.hl7.fhir.dstu3.model.Reference) theContext).getResource();
                }
                if (theContext instanceof org.hl7.fhir.r4.model.Reference) {
                    return ((org.hl7.fhir.r4.model.Reference) theContext).getResource();
                }
                if (theContext instanceof org.hl7.fhir.r4b.model.Reference) {
                    return ((org.hl7.fhir.r4b.model.Reference) theContext).getResource();
                }
                if (theContext instanceof org.hl7.fhir.r5.model.Reference) {
                    return ((org.hl7.fhir.r5.model.Reference) theContext).getResource();
                }
                return null;
            }
        });
        return fhirPath;
    }
}
