package com.syntaric.openfhir.mapping.toopenehr;

import ca.uhn.fhir.context.FhirContext;
import ca.uhn.fhir.util.BundleUtil;
import ca.uhn.fhir.util.FhirTerser;
import com.google.gson.JsonObject;
import com.nedap.archie.rm.composition.Composition;
import com.nedap.archie.rm.datatypes.CodePhrase;
import com.nedap.archie.rm.generic.PartySelf;
import com.nedap.archie.rm.support.identification.TerminologyId;
import com.syntaric.openfhir.fc.schema.context.FhirConnectContext;
import com.syntaric.openfhir.producers.FhirContextRegistry;
import java.util.List;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.tuple.Pair;
import org.hl7.fhir.instance.model.api.IAnyResource;
import org.hl7.fhir.instance.model.api.IBaseBundle;
import org.hl7.fhir.instance.model.api.IBaseReference;
import org.hl7.fhir.instance.model.api.IBaseResource;
@Slf4j
public class ToOpenEhrPrePostProcessor implements ToOpenEhrPrePostProcessorInterface {

    private final FhirContextRegistry fhirContextRegistry;

    public ToOpenEhrPrePostProcessor(final FhirContextRegistry fhirContextRegistry) {
        this.fhirContextRegistry = fhirContextRegistry;
    }

    @Override
    public void postProcess(final Composition composition) {
// default values; set if not already set by mappings
        if (composition.getLanguage() == null) {
            composition.setLanguage(new CodePhrase(new TerminologyId("ISO_639-1"), "en"));
        }
        if (composition.getTerritory() == null) {
            composition.setTerritory(new CodePhrase(new TerminologyId("ISO_3166-1"), "DE"));
        }
        if (composition.getComposer() == null) {
            composition.setComposer(new PartySelf());
        }
    }

    @Override
    public void postProcess(final JsonObject compositionFlatFormat) {

    }

    @Override
    public void preProcess(final FhirConnectContext context, final IAnyResource startingResource) {
        if (startingResource instanceof IBaseBundle bundle) {
            fixReferencedResources(bundle, fhirContextRegistry.getContext(
                    FhirContextRegistry.specVersionOf(bundle.getStructureFhirVersionEnum())));
        }
    }

    /**
     * Will loop through all Resources within a Bundle and if it's referenced from elsewhere, add it to contained
     * because our resolve() only works if reference has a contains, see FhirProducer setEvaluationContext on
     * fhirPath
     */
    private void fixReferencedResources(final IBaseBundle bundle, final FhirContext fhirContext) {
        final FhirTerser fhirTerser = fhirContext.newTerser();
        // the entries that have a resource, each with its fullUrl
        final List<Pair<String, IBaseResource>> entries = BundleUtil
                .getBundleEntryFullUrlsAndResources(fhirContext, bundle).stream()
                .filter(entry -> entry.getRight() != null)
                .toList();
        for (final Pair<String, IBaseResource> entry : entries) {
            final List<IBaseReference> allReferences = fhirTerser.getAllPopulatedChildElementsOfType(
                    entry.getRight(), IBaseReference.class);
            // check if they're resolveable from within the Bundle
            for (final IBaseReference aReference : allReferences) {
                final String referenceString = aReference.getReferenceElement().getValue();
                if (StringUtils.isBlank(referenceString)) {
                    continue;
                }
                if (aReference.getResource() != null) {
                    // is ok
                    if (referenceString.startsWith("#")) {
                        aReference.setReference(referenceString.substring(1));
                    }
                    continue;
                }
                final IBaseResource referencedResource = findReferenced(entries, referenceString);
                if (referenceString.startsWith("#")) {
                    aReference.setReference(referenceString.substring(1));
                }
                aReference.setResource(referencedResource);
            }
        }
    }

    /**
     * Inside a Bundle a reference points at an entry's fullUrl; the resource id is matched only when no fullUrl does.
     */
    private IBaseResource findReferenced(final List<Pair<String, IBaseResource>> entries, final String reference) {
        return entries.stream()
                .filter(entry -> reference.equals(entry.getLeft()))
                .findFirst()
                .or(() -> entries.stream()
                        .filter(entry -> {
                            final String id = entry.getRight().getIdElement().getValue();
                            return id != null && (id.equals(reference) || id.equals(reference.replace("#", "")));
                        })
                        .findFirst())
                .map(Pair::getRight)
                .orElse(null);
    }
}
