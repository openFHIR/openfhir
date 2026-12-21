package com.syntaric.openfhir.mapping.tofhir;

import ca.uhn.fhir.context.FhirContext;
import ca.uhn.fhir.util.BundleBuilder;
import ca.uhn.fhir.util.FhirTerser;
import com.nedap.archie.rm.composition.Composition;
import com.nedap.archie.rm.composition.ContentItem;
import com.syntaric.openfhir.fc.schema.Spec;
import com.syntaric.openfhir.fc.schema.context.BundleMetadata;
import com.syntaric.openfhir.fc.schema.context.FhirConnectContext;
import com.syntaric.openfhir.producers.FhirContextRegistry;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.ehrbase.openehr.sdk.webtemplate.model.WebTemplate;
import org.hl7.fhir.instance.model.api.IBaseBundle;
import org.hl7.fhir.instance.model.api.IBaseReference;
import org.hl7.fhir.instance.model.api.IBaseResource;
import org.hl7.fhir.r4.model.*;
import org.springframework.beans.factory.annotation.Value;

import java.util.Date;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;

@Slf4j
public class ToFhirPrePostProcessor implements ToFhirPrePostProcessorInterface {

    final String IPS_PROFILE = "http://hl7.org/fhir/uv/ips/StructureDefinition/Composition-uv-ips";

    @Value("${openfhir.contained-to-separate-entities:true}")
    private boolean containedToSeparateEntries;

    final protected FhirContextRegistry fhirContextRegistry;

    public ToFhirPrePostProcessor(final FhirContextRegistry fhirContextRegistry) {
        this.fhirContextRegistry = fhirContextRegistry;
    }

    public boolean containedToSeparateEntries() {
        return containedToSeparateEntries; // to be able to override it
    }

    @Override
    public IBaseBundle postProcess(final IBaseBundle mappedResource,
                                   final FhirConnectContext context,
                                   final List<Composition> compositions,
                                   final WebTemplate webTemplate) {
        stripEmptyContained(mappedResource, getVersion(context));

        // deprecated, should instead be done via _bundleMetadata
        if (IPS_PROFILE.equals(context.getContext().getProfile().getUrl())) {
            // IPS
            postProcessIps((Bundle) mappedResource);
        }

        final BundleMetadata bundleMetadata = context.getContext().getProfile().getBundleMetadata();
        if (bundleMetadata != null && ResourceType.Bundle.name().equals(mappedResource.fhirType())) {
            log.info("Applying _bundleMetadata");
            if ("document".equals(bundleMetadata.getType())) {
                applyBundleMetadataDocument(mappedResource);
            }
            applyBundleMetadataType(mappedResource, bundleMetadata.getType());
            applyBundleMetadataIdentifier(mappedResource, bundleMetadata);
            mappedResource.getMeta().addProfile(bundleMetadata.getProfile());
        }

        final IBaseBundle processed = moveContainedToSeparateEntries(mappedResource, getVersion(context));
        assignEntryIdsAndFullUrls(processed, getVersion(context));
        return processed;
    }

    /**
     * Gives the entries the engine instantiated itself a legal resource id and a matching {@code fullUrl}.
     * <p>
     * Such resources carry an internal {@code #<uuid>} id (see {@code FhirInstanceCreator}), which is illegal on
     * a Bundle entry. With contained resources hoisted, HAPI's BundleBuilder also copies it into
     * {@code entry.fullUrl}, which is then not a URI; with hoisting off, the entry has no {@code fullUrl}. Here
     * the leading {@code #} is stripped and a missing or {@code #}-prefixed {@code fullUrl} becomes
     * {@code urn:uuid:<uuid>}. Entries with any other id, or none, are left exactly as they were.
     * <p>
     * This holds for every {@code Bundle.type}: {@code #<uuid>} is never a legal id, and a {@code urn:uuid:}
     * {@code fullUrl} is allowed in a {@code transaction} or {@code batch} too. This method does not touch
     * {@code entry.request}; note that hoisting contained resources rebuilds the Bundle and does not keep it.
     */
    protected void assignEntryIdsAndFullUrls(final IBaseBundle bundle, final Spec.Version fhirVersion) {
        if (bundle == null || !ResourceType.Bundle.name().equals(bundle.fhirType())) {
            return;
        }
        for (final BundleEntry entry : entriesOf(bundle, fhirVersion)) {
            final IBaseResource resource = entry.resource();
            if (resource == null) {
                continue;
            }
            final String id = resource.getIdElement() == null ? null : resource.getIdElement().getValue();
            if (id == null || !id.startsWith("#") || !isUuid(id.substring(1))) {
                continue;
            }
            final String internalId = id.substring(1);
            resource.setId(internalId);
            if (StringUtils.isBlank(entry.fullUrl()) || entry.fullUrl().startsWith("#")) {
                entry.fullUrlSetter().accept("urn:uuid:" + internalId);
            }
        }
    }

    private static boolean isUuid(final String value) {
        try {
            return UUID.fromString(value).toString().equalsIgnoreCase(value);
        } catch (final IllegalArgumentException e) {
            return false;
        }
    }

    /** A version-agnostic view over Bundle.entry. */
    private record BundleEntry(IBaseResource resource, String fullUrl, Consumer<String> fullUrlSetter) {
    }

    private List<BundleEntry> entriesOf(final IBaseBundle bundle, final Spec.Version fhirVersion) {
        return switch (fhirVersion) {
            case STU3 -> ((org.hl7.fhir.dstu3.model.Bundle) bundle).getEntry().stream()
                    .map(e -> new BundleEntry(e.getResource(), e.getFullUrl(), e::setFullUrl))
                    .toList();
            case R4B -> ((org.hl7.fhir.r4b.model.Bundle) bundle).getEntry().stream()
                    .map(e -> new BundleEntry(e.getResource(), e.getFullUrl(), e::setFullUrl))
                    .toList();
            case R5 -> ((org.hl7.fhir.r5.model.Bundle) bundle).getEntry().stream()
                    .map(e -> new BundleEntry(e.getResource(), e.getFullUrl(), e::setFullUrl))
                    .toList();
            default -> ((Bundle) bundle).getEntry().stream()
                    .map(e -> new BundleEntry(e.getResource(), e.getFullUrl(), e::setFullUrl))
                    .toList();
        };
    }

    private void applyBundleMetadataDocument(final IBaseBundle mappedResource) {
        if (mappedResource instanceof Bundle r4Bundle) {
            r4Bundle.setTimestamp(new Date());
        } else if (mappedResource instanceof org.hl7.fhir.r5.model.Bundle r5Bundle) {
            r5Bundle.setTimestamp(new Date());
        } else if (mappedResource instanceof org.hl7.fhir.r4b.model.Bundle r4bBundle) {
            r4bBundle.setTimestamp(new Date());
        }
    }

    private void applyBundleMetadataType(final IBaseBundle mappedResource,
                                         final String bundleType) {
        if (StringUtils.isEmpty(bundleType)) {
            return;
        }
        if (mappedResource instanceof Bundle r4Bundle) {
            r4Bundle.setType(org.hl7.fhir.r4.model.Bundle.BundleType.fromCode(bundleType));
        } else if (mappedResource instanceof org.hl7.fhir.dstu3.model.Bundle stu3Bundle) {
            stu3Bundle.setType(org.hl7.fhir.dstu3.model.Bundle.BundleType.fromCode(bundleType));
        } else if (mappedResource instanceof org.hl7.fhir.r5.model.Bundle r5Bundle) {
            r5Bundle.setType(org.hl7.fhir.r5.model.Bundle.BundleType.fromCode(bundleType));
        } else if (mappedResource instanceof org.hl7.fhir.r4b.model.Bundle r4bBundle) {
            r4bBundle.setType(org.hl7.fhir.r4b.model.Bundle.BundleType.fromCode(bundleType));
        }
    }

    private void applyBundleMetadataIdentifier(final IBaseBundle mappedResource,
                                               final BundleMetadata bundleMetadata) {
        final String identifierSystem = bundleMetadata.getIdentifierSystem();
        final String identifierValue = StringUtils.isEmpty(bundleMetadata.getIdentifierValue()) && StringUtils.isNotEmpty(identifierSystem) ? UUID.randomUUID().toString() : bundleMetadata.getIdentifierValue();
        if (mappedResource instanceof Bundle r4Bundle) {
            r4Bundle.setIdentifier(new Identifier().setSystem(identifierSystem).setValue(identifierValue));
        } else if (mappedResource instanceof org.hl7.fhir.dstu3.model.Bundle stu3Bundle) {
            stu3Bundle.setIdentifier(new org.hl7.fhir.dstu3.model.Identifier().setSystem(identifierSystem).setValue(identifierValue));
        } else if (mappedResource instanceof org.hl7.fhir.r5.model.Bundle r5Bundle) {
            r5Bundle.setIdentifier(new org.hl7.fhir.r5.model.Identifier().setSystem(identifierSystem).setValue(identifierValue));
        } else if (mappedResource instanceof org.hl7.fhir.r4b.model.Bundle r4bBundle) {
            r4bBundle.setIdentifier(new org.hl7.fhir.r4b.model.Identifier().setSystem(identifierSystem).setValue(identifierValue));
        }
    }

    @Override
    public void preProcess(final FhirConnectContext context, final List<Composition> compositions,
                           final WebTemplate webTemplate) {

    }

    @Override
    public void preProcessContentItems(FhirConnectContext context, List<ContentItem> contentItems, WebTemplate webTemplate) {

    }

    /**
     * Moves every resource behind a reference into an entry of its own and points the reference at it. A resource
     * the engine instantiated gets the internal id {@code #<uuid>} and the reference {@code urn:uuid:<uuid>};
     * {@link #assignEntryIdsAndFullUrls} then makes {@code <uuid>} its id and {@code urn:uuid:<uuid>} its
     * {@code fullUrl}. A resource behind several references is moved out once, and all of them point at its entry.
     */
    public IBaseBundle moveContainedToSeparateEntries(final IBaseBundle bundle, final Spec.Version fhirVersion) {
        if (!containedToSeparateEntries()) {
            return bundle;
        }
        final FhirContext ctx = fhirContextRegistry.getContext(fhirVersion);
        final FhirTerser fhirTerser = ctx.newTerser();
        final BundleBuilder bundleBuilder = new BundleBuilder(ctx);
        // the reference each resource moved out so far is reached by, keyed by instance
        final Map<IBaseResource, String> movedOut = new IdentityHashMap<>();

        getResourcesFromBundle(bundle, fhirVersion).forEach(resource -> {
            final List<IBaseReference> allReferences = fhirTerser.getAllPopulatedChildElementsOfType(
                    resource, IBaseReference.class);
            bundleBuilder.addCollectionEntry(resource);
            // resources moved out of this parent so far, counted per mapping that made the reference
            final Map<String, Integer> hoisted = new HashMap<>();
            for (final IBaseReference reference : allReferences) {
                final IBaseResource containedResource = reference.getResource();
                if (containedResource == null || containedResource.isEmpty()) {
                    continue;
                }

                String target = movedOut.get(containedResource);
                if (target == null) {
                    // In postProcess, stripEmptyContained has renumbered every contained resource to #n first, so
                    // an id a mapping set only gets here from a caller that moves resources without stripping.
                    if (!containedResource.getIdElement().isEmpty()
                            && !containedResource.getIdElement().getValue().startsWith("#")) {
                        target = String.format("%s/%s", containedResource.fhirType(),
                                containedResource.getIdElement().getIdPart());
                    } else {
                        final String origin = ResourceIds.originMarkedOn(containedResource);
                        final String id = hoistedResourceId(resource, origin,
                                                            hoisted.merge(origin, 1, Integer::sum) - 1);
                        target = "urn:uuid:" + id;
                        containedResource.setId("#" + id);
                    }
                    movedOut.put(containedResource, target);
                    bundleBuilder.addCollectionEntry(containedResource);
                }
                reference.setReference(target);
                reference.setResource(null);
            }
        });

        return copyBundleMetadata(bundle, bundleBuilder.getBundle(), fhirVersion);
    }

    /**
     * The id of the n-th resource that one mapping's references move out of the given parent: derived from the
     * seed the mapping engine remembered on the parent (see {@link ResourceIds}), not from the parent's id, which a
     * mapping may have set to a value other parents share, and from the mapping that made the reference, so that a
     * reference another mapping no longer makes moves no id. The same Composition gives the same ids on every
     * export; a parent the engine did not create gives a random one.
     */
    private static String hoistedResourceId(final IBaseResource parent, final String origin, final int ordinal) {
        final String parentSeed = ResourceIds.seedOfResource(parent);
        if (parentSeed == null) {
            return UUID.randomUUID().toString();
        }
        return ResourceIds.nameBased(parentSeed, "hoisted", origin, String.valueOf(ordinal));
    }

    private IBaseBundle copyBundleMetadata(final IBaseBundle source, final IBaseBundle target,
                                           final Spec.Version fhirVersion) {
        switch (fhirVersion) {
            case STU3 -> {
                final org.hl7.fhir.dstu3.model.Bundle src = (org.hl7.fhir.dstu3.model.Bundle) source;
                final org.hl7.fhir.dstu3.model.Bundle tgt = (org.hl7.fhir.dstu3.model.Bundle) target;
                tgt.setMeta(src.getMeta());
                if (src.getType() != null) {
                    tgt.setType(src.getType());
                }
                tgt.setIdentifier(src.getIdentifier());
            }
            case R4B -> {
                final org.hl7.fhir.r4b.model.Bundle src = (org.hl7.fhir.r4b.model.Bundle) source;
                final org.hl7.fhir.r4b.model.Bundle tgt = (org.hl7.fhir.r4b.model.Bundle) target;
                tgt.setMeta(src.getMeta());
                if (src.getType() != null) {
                    tgt.setType(src.getType());
                }
                tgt.setTimestamp(src.getTimestamp());
                tgt.setIdentifier(src.getIdentifier());
            }
            case R5 -> {
                final org.hl7.fhir.r5.model.Bundle src = (org.hl7.fhir.r5.model.Bundle) source;
                final org.hl7.fhir.r5.model.Bundle tgt = (org.hl7.fhir.r5.model.Bundle) target;
                tgt.setMeta(src.getMeta());
                if (src.getType() != null) {
                    tgt.setType(src.getType());
                }
                tgt.setTimestamp(src.getTimestamp());
                tgt.setIdentifier(src.getIdentifier());
            }
            default -> {
                final Bundle src = (Bundle) source;
                final Bundle tgt = (Bundle) target;
                tgt.setMeta(src.getMeta());
                if (src.getType() != null) {
                    tgt.setType(src.getType());
                }
                tgt.setTimestamp(src.getTimestamp());
                tgt.setIdentifier(src.getIdentifier());
            }
        }
        return target;
    }

    private void postProcessIps(final Bundle mappedResource) {
        mappedResource.setIdentifier(new Identifier().setSystem("urn:oid:2.16.840.1.113883.3.72").setValue(UUID.randomUUID().toString()));
        mappedResource.setType(Bundle.BundleType.DOCUMENT);
        mappedResource.getMeta().setProfile(List.of(new CanonicalType("http://hl7.org/fhir/uv/ips/StructureDefinition/Bundle-uv-ips")));
        mappedResource.setTimestamp(new Date());
        org.hl7.fhir.r4.model.Composition compositionResource = (org.hl7.fhir.r4.model.Composition) mappedResource.getEntryFirstRep().getResource();
        if (compositionResource.getDate() == null) {
            compositionResource.setDate(new Date());
        }
        if (compositionResource.getAuthor().isEmpty()) {
            compositionResource.addAuthor(new Reference().setDisplay("openFHIR"));
        }
    }

    protected Spec.Version getVersion(final FhirConnectContext context) {
        if (context != null && context.getSpec() != null && context.getSpec().getVersion() != null) {
            return context.getSpec().getVersion();
        }
        return Spec.Version.R4;
    }

    public void stripEmptyContained(final IBaseBundle bundle, final Spec.Version fhirVersion) {
        final FhirTerser terser = fhirContextRegistry.getContext(fhirVersion).newTerser();
        final List<IBaseResource> resources = getResourcesFromBundle(bundle, fhirVersion);
        int resourceIndex = 1;
        for (final IBaseResource resource : resources) {
            final List<IBaseReference> allReferences =
                    terser.getAllPopulatedChildElementsOfType(resource, IBaseReference.class);
            for (final IBaseReference reference : allReferences) {
                final IBaseResource contained = reference.getResource();
                final String refValue = reference.getReferenceElement().getValue();
                if (refValue != null && (refValue.startsWith("http://") || refValue.startsWith("https://"))) {
                    // means it doesn't necessarily have to be present in our bundle because it can/is referenced
                    // from anther server
                    reference.setResource(null);
                    continue;
                }
                if (resourceIsEmpty(contained)) {
                    reference.setResource(null);
                    reference.setReference(null);
                } else {
                    reference.setReference(String.format("#%s", resourceIndex));
                    contained.setId(String.format("#%s", resourceIndex));
                    resourceIndex++;
                }
            }
        }
    }

    private List<IBaseResource> getResourcesFromBundle(final IBaseBundle bundle, final Spec.Version fhirVersion) {
        return switch (fhirVersion) {
            case STU3 -> ((org.hl7.fhir.dstu3.model.Bundle) bundle).getEntry().stream()
                    .map(org.hl7.fhir.dstu3.model.Bundle.BundleEntryComponent::getResource)
                    .filter(r -> r != null)
                    .map(r -> (IBaseResource) r)
                    .toList();
            case R4B -> ((org.hl7.fhir.r4b.model.Bundle) bundle).getEntry().stream()
                    .map(org.hl7.fhir.r4b.model.Bundle.BundleEntryComponent::getResource)
                    .filter(r -> r != null)
                    .map(r -> (IBaseResource) r)
                    .toList();
            case R5 -> ((org.hl7.fhir.r5.model.Bundle) bundle).getEntry().stream()
                    .map(org.hl7.fhir.r5.model.Bundle.BundleEntryComponent::getResource)
                    .filter(r -> r != null)
                    .map(r -> (IBaseResource) r)
                    .toList();
            default -> ((Bundle) bundle).getEntry().stream()
                    .map(Bundle.BundleEntryComponent::getResource)
                    .filter(r -> r != null)
                    .map(r -> (IBaseResource) r)
                    .toList();
        };
    }

    private boolean resourceIsEmpty(final IBaseResource resource) {
        if (resource == null) return true;
        try {
            if (resource instanceof org.hl7.fhir.dstu3.model.Base stu3Base) {
                return stu3Base.isEmpty();
            }
            if (resource instanceof Base r4Base) {
                final Base copy = r4Base.copy();
                copy.setIdBase(null);
                return copy.isEmpty();
            }
            if (resource instanceof org.hl7.fhir.r4b.model.Base r4bBase) {
                final org.hl7.fhir.r4b.model.Base copy = r4bBase.copy();
                copy.setIdBase(null);
                return copy.isEmpty();
            }
            if (resource instanceof org.hl7.fhir.r5.model.Base r5Base) {
                final org.hl7.fhir.r5.model.Base copy = r5Base.copy();
                copy.setIdBase(null);
                return copy.isEmpty();
            }
            return resource.isEmpty();
        } catch (Exception e) {
            // because copy can be tricky but if it turns out to be tricky, it means element isn't empty..
            return false;
        }
    }
}
