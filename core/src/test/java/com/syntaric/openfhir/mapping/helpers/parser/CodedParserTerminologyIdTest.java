package com.syntaric.openfhir.mapping.helpers.parser;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.syntaric.openfhir.util.OpenFhirMapperUtils;
import java.util.List;
import org.hl7.fhir.r4.model.CodeableConcept;
import org.hl7.fhir.r4.model.Coding;
import org.junit.jupiter.api.Test;

/**
 * A TERMINOLOGY_ID is read as {@code name(version)} into {@code Coding.system} and {@code Coding.version}. The
 * lexical form has no space before the parenthesis; {@code name (version)}, which earlier engine versions wrote,
 * is still read the same way so that compositions stored before the change keep mapping.
 */
class CodedParserTerminologyIdTest {

    private static final String PATH = "test_template/element";
    private static final String ATC = "http://fhir.de/CodeSystem/bfarm/atc";
    private static final String SNOMED = "http://snomed.info/sct";

    private final CodedParser parser = new CodedParser(new FhirValueReaders(new OpenFhirMapperUtils()));

    private static JsonObject codedText(final String terminology, final String mappingTerminology) {
        final JsonObject flat = new JsonObject();
        flat.addProperty(PATH + "|code", "B01AC06");
        flat.addProperty(PATH + "|value", "ASS");
        flat.addProperty(PATH + "|terminology", terminology);
        flat.addProperty(PATH + "/_mapping:0/target|code", "387458008");
        flat.addProperty(PATH + "/_mapping:0/target|terminology", mappingTerminology);
        return flat;
    }

    private void assertReadsSystemAndVersion(final String terminology, final String mappingTerminology) {
        final JsonObject flat = codedText(terminology, mappingTerminology);

        final Coding coding = (Coding) parser.coding(List.of(), flat, 0, PATH).getData();
        assertEquals(ATC, coding.getSystem());
        assertEquals("2024", coding.getVersion());

        final CodeableConcept concept = (CodeableConcept) parser.codeableConcept(List.of(), flat, 0, PATH)
                .getData();
        assertEquals(ATC, concept.getCoding().get(0).getSystem());
        assertEquals("2024", concept.getCoding().get(0).getVersion());
        assertEquals(SNOMED, concept.getCoding().get(1).getSystem());
        assertEquals("20230731", concept.getCoding().get(1).getVersion());
    }

    @Test
    void readsTheLexicalForm() {
        assertReadsSystemAndVersion(ATC + "(2024)", SNOMED + "(20230731)");
    }

    @Test
    void readsTheSpacedFormOfEarlierEngineVersions() {
        assertReadsSystemAndVersion(ATC + " (2024)", SNOMED + " (20230731)");
    }

    /** A SNOMED version URI, as written to openEHR, comes back whole as the {@code Coding.version}. */
    @Test
    void readsASnomedVersionUri() {
        final String version = "http://snomed.info/sct/900000000000207008/version/20230731";
        final JsonObject flat = codedText(SNOMED + "(" + version + ")", SNOMED + "(" + version + ")");

        final Coding coding = (Coding) parser.coding(List.of(), flat, 0, PATH).getData();
        assertEquals(SNOMED, coding.getSystem());
        assertEquals(version, coding.getVersion());

        final CodeableConcept concept = (CodeableConcept) parser.codeableConcept(List.of(), flat, 0, PATH)
                .getData();
        assertEquals(version, concept.getCoding().get(1).getVersion());
    }

    @Test
    void withoutVersionTheIdIsTheSystem() {
        final JsonObject flat = codedText(ATC, SNOMED);

        final Coding coding = (Coding) parser.coding(List.of(), flat, 0, PATH).getData();
        assertEquals(ATC, coding.getSystem());
        assertNull(coding.getVersion());
    }

    /** Mappings are read up to the first gap; {@code _mapping:10} does not stand in for a missing {@code :1}. */
    @Test
    void aMappingWithTwoDigitsDoesNotStandInForAMissingOne() {
        final FhirValueReaders readers = new FhirValueReaders(new OpenFhirMapperUtils());
        final JsonObject flat = new JsonObject();
        flat.addProperty(PATH + "/_mapping:10/target|code", "387458008");

        assertFalse(readers.mappingExists(flat, PATH + "/_mapping:1"));
        assertTrue(readers.mappingExists(flat, PATH + "/_mapping:10"));
    }
}
