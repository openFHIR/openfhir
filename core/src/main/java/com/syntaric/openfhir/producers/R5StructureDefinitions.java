package com.syntaric.openfhir.producers;

import ca.uhn.fhir.context.FhirContext;
import ca.uhn.fhir.context.support.IValidationSupport;
import ca.uhn.fhir.parser.IParser;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.GZIPInputStream;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream;
import org.apache.commons.lang3.StringUtils;
import org.hl7.fhir.instance.model.api.IBaseResource;
import org.hl7.fhir.r5.model.StructureDefinition;

/**
 * The R5 StructureDefinitions HAPI's FHIRPath engine works from, read from the {@code hl7.fhir.r5.core} package on
 * the classpath ({@code hapi-fhir-validation-resources-r5}).
 *
 * <p>For R5 HAPI's own default needs {@code hapi-fhir-validation} at runtime, which brings some 38 MB of libraries
 * (SQLite and an HTTP client among them) that the engine has no other use for. FHIRPath needs the StructureDefinitions
 * only, so nothing else of the package is served. They are read on first use, once.
 */
class R5StructureDefinitions implements IValidationSupport {

    private static final String PACKAGE = "/org/hl7/fhir/r5/packages/hl7.fhir.r5.core-5.0.0.tgz";
    private static final String ENTRY_PREFIX = "package/StructureDefinition-";

    private final FhirContext fhirContext;
    private Map<String, StructureDefinition> byUrl;

    R5StructureDefinitions(final FhirContext fhirContext) {
        this.fhirContext = fhirContext;
    }

    @Override
    public FhirContext getFhirContext() {
        return fhirContext;
    }

    @Override
    @SuppressWarnings("unchecked")
    public <T extends IBaseResource> List<T> fetchAllStructureDefinitions() {
        return (List<T>) List.copyOf(byUrl().values());
    }

    @Override
    public IBaseResource fetchStructureDefinition(final String url) {
        return url == null ? null : byUrl().get(StringUtils.substringBefore(url, "|"));
    }

    @Override
    public <T extends IBaseResource> T fetchResource(final Class<T> type, final String uri) {
        final IBaseResource found = fetchStructureDefinition(uri);
        return type != null && type.isInstance(found) ? type.cast(found) : null;
    }

    private synchronized Map<String, StructureDefinition> byUrl() {
        if (byUrl == null) {
            byUrl = read();
        }
        return byUrl;
    }

    private Map<String, StructureDefinition> read() {
        final Map<String, StructureDefinition> read = new HashMap<>();
        final IParser parser = fhirContext.newJsonParser();
        try (InputStream packaged = getClass().getResourceAsStream(PACKAGE)) {
            if (packaged == null) {
                throw new IllegalStateException("The R5 core package is not on the classpath: " + PACKAGE);
            }
            final TarArchiveInputStream tar = new TarArchiveInputStream(new GZIPInputStream(packaged));
            for (TarArchiveEntry entry = tar.getNextEntry(); entry != null; entry = tar.getNextEntry()) {
                if (entry.getName().startsWith(ENTRY_PREFIX)) {
                    final StructureDefinition definition = parser.parseResource(
                            StructureDefinition.class, new String(tar.readAllBytes(), StandardCharsets.UTF_8));
                    read.put(definition.getUrl(), definition);
                }
            }
        } catch (final IOException e) {
            throw new UncheckedIOException("Could not read the R5 core package " + PACKAGE, e);
        }
        return read;
    }
}
