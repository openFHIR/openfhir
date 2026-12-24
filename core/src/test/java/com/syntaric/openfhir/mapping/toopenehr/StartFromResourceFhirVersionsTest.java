package com.syntaric.openfhir.mapping.toopenehr;

import com.google.gson.JsonObject;
import com.syntaric.openfhir.fc.schema.Spec;
import com.syntaric.openfhir.mapping.GenericTest;
import com.syntaric.openfhir.operations.MappingIssueCollector;
import com.syntaric.openfhir.producers.FhirContextRegistry;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import lombok.SneakyThrows;
import org.apache.commons.io.IOUtils;
import org.ehrbase.openehr.sdk.webtemplate.parser.OPTParser;
import org.hl7.fhir.instance.model.api.IAnyResource;
import org.junit.Assert;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.junit.runners.Parameterized;

/**
 * To openEHR with a start archetype that maps a concrete resource, not a Bundle, on every FHIR version (#188). The
 * starting resources are then picked by type. From R4 on, that, a cast and a {@code reference} mapping need the
 * version's StructureDefinitions, which a mapping that starts from a Bundle may never touch.
 */
@RunWith(Parameterized.class)
public class StartFromResourceFhirVersionsTest extends GenericTest {

    private static final String DIR = "/start_from_resource/";
    private static final String EVENT = "blood_pressure/blood_pressure/any_event:0/";

    private static final String BUNDLE = """
            {"resourceType": "Bundle", "type": "collection", "entry": [
              {"fullUrl": "urn:uuid:p1", "resource": {"resourceType": "Patient", "name": [{"text": "Ana"}]}},
              {"resource": {"resourceType": "Observation", "status": "final", "code": {"text": "Blood pressure"},
                "subject": {"reference": "urn:uuid:p1"},
                "valueQuantity": {"value": 120, "unit": "mm[Hg]"}}}]}""";

    @Rule
    public final TemporaryFolder mappings = new TemporaryFolder();

    @Parameterized.Parameters(name = "{0}")
    public static Collection<Object[]> versions() {
        return Arrays.stream(Spec.Version.values()).map(version -> new Object[]{version}).toList();
    }

    private final Spec.Version version;

    public StartFromResourceFhirVersionsTest(final Spec.Version version) {
        this.version = version;
    }

    @SneakyThrows
    @Override
    protected void prepareState() {
        for (final String file : List.of("blood-pressure.context.yml", "blood-pressure.model.yml")) {
            final Path onVersion = mappings.getRoot().toPath().resolve(file);
            Files.writeString(onVersion, getFlat(DIR + file).replace("version: R4", "version: " + version));
        }
        context = getContext(DIR + "blood-pressure.context.yml");
        context.getSpec().setVersion(version);
        operationaltemplateSerialized = IOUtils.toString(
                getClass().getResourceAsStream("/manual_multipath/Blood Pressure.opt"));
        operationaltemplate = getOperationalTemplate();
        repo.initRepository(context, operationaltemplate, mappings.getRoot().getPath());
        webTemplate = new OPTParser(operationaltemplate).parse();
    }

    @Test
    public void theResourceIsFoundInTheBundleAndItsCastsAndReferencesAreMapped() {
        final IAnyResource bundle = (IAnyResource) new FhirContextRegistry().getContext(version).newJsonParser()
                .parseResource(BUNDLE);
        final MappingIssueCollector issues = new MappingIssueCollector();

        final JsonObject flat = toOpenEhr.fhirToFlatJsonObject(context, bundle, webTemplate, issues);

        Assert.assertEquals(List.of(), issues.getIssues());
        Assert.assertEquals("as(Quantity): " + flat, "120.0", string(flat, "systolic|magnitude"));
        Assert.assertEquals("resolve(): " + flat, "Ana", string(flat, "comment"));
        Assert.assertEquals("a reference mapping: " + flat, "Ana", string(flat, "clinical_interpretation"));
    }

    private static String string(final JsonObject flat, final String element) {
        return flat.has(EVENT + element) ? flat.get(EVENT + element).getAsString() : null;
    }
}
