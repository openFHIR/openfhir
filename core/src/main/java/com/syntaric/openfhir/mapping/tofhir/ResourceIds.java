package com.syntaric.openfhir.mapping.tofhir;

import com.nedap.archie.rm.composition.Composition;
import com.syntaric.openfhir.mapping.helpers.MappingHelper;
import org.apache.commons.lang3.StringUtils;
import org.hl7.fhir.instance.model.api.IAnyResource;
import org.hl7.fhir.instance.model.api.IBase;
import org.hl7.fhir.instance.model.api.IBaseResource;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Deterministic ids for the resources the engine creates when mapping openEHR to FHIR (FHIRConnect, engine /
 * ID-Management, "Deterministic IDs"): exporting the same Composition again must give the same resource ids.
 * <p>
 * An id is a name-based (version 3) UUID, so it is a legal FHIR id and {@code urn:uuid:<id>} serves as the
 * entry's {@code fullUrl}. Every resource the mapping engine creates carries a <em>seed</em>, the input of its
 * id, so that the resources derived from it later (those moved out of a reference into their own entry) are
 * derived from the seed and not from an id a mapping may have set. Nothing is kept beyond the resource
 * instances of the request: every node computes the same id from the same input.
 */
public final class ResourceIds {

    /**
     * Part of every hash input, so that a future change of what goes into an id cannot give a value an earlier
     * scheme gave to something else.
     */
    static final String SCHEME = "openfhir-resource-id/v1";

    private static final String SEED_USER_DATA = ResourceIds.class.getName() + ".seed";

    private static final String ORIGIN_USER_DATA = ResourceIds.class.getName() + ".origin";

    /** Separates object id, creating system id and version tree id in an {@code OBJECT_VERSION_ID}. */
    private static final String VERSION_SEPARATOR = "::";

    private ResourceIds() {
    }

    /**
     * The seed of a Composition's resource ids: its uid without the version, i.e. the
     * {@code object_id::creating_system_id} of a uid in {@code OBJECT_VERSION_ID} form, or the whole uid when it
     * has no version part. The form is told by the value, two {@code ::}, as the ehrbase SDK tells it, whatever
     * type the uid was given. A new version of a Composition is the same Composition, so its resources keep their
     * ids, as a FHIR resource keeps its id across versions. Null when the Composition has no uid: then there is
     * nothing stable to derive an id from and the engine keeps assigning random ones.
     */
    public static String seedOf(final Composition composition) {
        if (composition == null || composition.getUid() == null) {
            return null;
        }
        final String uid = composition.getUid().getValue();
        if (StringUtils.isBlank(uid)) {
            return null;
        }
        if (StringUtils.countMatches(uid, VERSION_SEPARATOR) == 2) {
            // object_id::creating_system_id::version_tree_id, the version dropped
            return uid.substring(0, uid.lastIndexOf(VERSION_SEPARATOR));
        }
        return uid;
    }

    /**
     * The seed of a Composition whose seed (see {@link #seedOf(Composition)}) already occurred
     * {@code earlierOccurrences} times in the same request, as the same Composition or another version of it. The
     * first occurrence keeps the seed, so it gets the ids it gets when exported alone; each repeat gets its own,
     * so one Bundle never carries two entries with the same id.
     */
    public static String seedOfRepeat(final String seed, final int earlierOccurrences) {
        return earlierOccurrences == 0 ? seed : nameBased(seed, "repeat", String.valueOf(earlierOccurrences));
    }

    /**
     * The seed of a top-level resource: the Composition's seed, the flat path of the occurrence the resource was
     * built from (null when the mapping does not split) and the names of the model mappers that build it.
     */
    static String ofTopLevelResource(final String compositionSeed, final String occurrencePath,
                                     final List<String> modelMapperNames) {
        final List<String> parts = new ArrayList<>(List.of(compositionSeed, "top"));
        parts.add(occurrencePath);
        parts.addAll(modelMapperNames);
        return nameBased(parts.toArray(new String[0]));
    }

    /**
     * A name-based UUID of the scheme and the given parts. Each part is prefixed with its length, so no two
     * different lists of parts give the same name, whatever characters the parts contain; a null part counts as
     * empty.
     */
    public static String nameBased(final String... parts) {
        final StringBuilder name = new StringBuilder();
        append(name, SCHEME);
        for (final String part : parts) {
            append(name, part);
        }
        return UUID.nameUUIDFromBytes(name.toString().getBytes(StandardCharsets.UTF_8)).toString();
    }

    private static void append(final StringBuilder name, final String part) {
        final String value = part == null ? "" : part;
        name.append(value.length()).append(':').append(value);
    }

    /** Remembers the seed on the resource instance (HAPI user data, never serialised). */
    static void setSeed(final IBaseResource resource, final String seed) {
        if (resource instanceof IAnyResource anyResource) {
            anyResource.setUserData(SEED_USER_DATA, seed);
        }
    }

    /** The seed the mapping engine gave the resource, or null for a resource it did not create. */
    static String seedOfResource(final IBaseResource resource) {
        if (resource instanceof IAnyResource anyResource
                && anyResource.getUserData(SEED_USER_DATA) instanceof String seed) {
            return seed;
        }
        return null;
    }

    /** A seed for a resource of a Composition without uid: its ids stay random, as before. */
    static String randomSeed() {
        return UUID.randomUUID().toString();
    }

    /**
     * The origin of a resource a mapping creates behind a {@code resolve()} (a {@code $reference} mapping's
     * resource, a Bundle mapper's entry, or one an inline {@code resolve()} builds): the model mapper, the mapping,
     * and its FHIR and openEHR paths. Ids are counted per origin, so that a
     * mapping that creates more or fewer resources in a new version moves no id of another mapping's resources.
     */
    static String originOf(final MappingHelper helper) {
        return nameBased("origin", helper.getModelMetadataName(), helper.getMappingName(), helper.getFullFhirPath(),
                         helper.getFullOpenEhrFlatPath());
    }

    /** Remembers the origin on the element (HAPI user data, never serialised); the first mapping to reach it wins. */
    static void markOrigin(final IBase element, final String origin) {
        if (element != null && element.getUserData(ORIGIN_USER_DATA) == null) {
            element.setUserData(ORIGIN_USER_DATA, origin);
        }
    }

    /** The origin remembered on the resource, or "" when no mapping created it behind a {@code resolve()}. */
    static String originMarkedOn(final IBase resource) {
        return resource != null && resource.getUserData(ORIGIN_USER_DATA) instanceof String origin ? origin : "";
    }
}
