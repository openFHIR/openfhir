package com.syntaric.openfhir.util;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.google.gson.JsonObject;
import com.syntaric.openfhir.fc.FhirConnectConst;
import com.syntaric.openfhir.fc.schema.terminology.Terminology;
import com.syntaric.openfhir.terminology.OfCoding;
import com.syntaric.openfhir.terminology.TerminologyTranslatorInterface;
import java.util.List;
import org.hl7.fhir.instance.model.api.IBase;
import org.hl7.fhir.r4.model.Coding;
import org.junit.jupiter.api.Test;

/**
 * A FHIR {@code Coding.version} goes to {@code terminology_id/version_id}, so the openEHR TERMINOLOGY_ID is
 * written in its lexical form {@code name(version)}: no space between the name and the opening parenthesis.
 * Checked on every FHIR version, for DV_CODED_TEXT (primary coding and additional codings as mappings) and
 * CODE_PHRASE.
 */
class OpenEhrPopulatorTerminologyIdTest {

    private static final String PATH = "test_template/element";
    private static final String ATC = "http://fhir.de/CodeSystem/bfarm/atc";
    private static final String SNOMED = "http://snomed.info/sct";
    private static final String SNOMED_VERSION = "http://snomed.info/sct/900000000000207008/version/20230731";

    /** No translation at all: the FHIR system is written as the terminology id. */
    private static final class NoTranslation implements TerminologyTranslatorInterface {
        @Override
        public Coding translateToFhir(final String code, final String system, final String desiredSystem,
                                      final Terminology terminology) {
            return null;
        }

        @Override
        public Coding translateToOpenEhr(final String code, final String system, final String desiredSystem,
                                         final Terminology terminology, final List<OfCoding> availableCodings) {
            return null;
        }
    }

    private static JsonObject populate(final IBase value, final String openEhrType) {
        final OpenEhrPopulator populator = new OpenEhrPopulator(new OpenFhirMapperUtils(), new NoTranslation(),
                                                                new NoOpPrePostOpenEhrPopulator(),
                                                                new OpenFhirStringUtils());
        final JsonObject flat = new JsonObject();
        populator.setOpenEhrValue(null, PATH, value, openEhrType, false, flat, null, null);
        return flat;
    }

    /**
     * @param atcCoding a Coding {@code ATC|B01AC06} with version {@code 2024}
     * @param concept   a CodeableConcept holding that coding, then a SNOMED coding with a SNOMED version URI
     */
    private static void assertTerminologyIds(final IBase atcCoding, final IBase concept) {
        final JsonObject codePhrase = populate(atcCoding, FhirConnectConst.CODE_PHRASE);
        assertEquals(ATC + "(2024)", codePhrase.get(PATH + "|terminology").getAsString());

        final JsonObject codedFromCoding = populate(atcCoding, FhirConnectConst.DV_CODED_TEXT);
        assertEquals(ATC + "(2024)", codedFromCoding.get(PATH + "|terminology").getAsString());

        final JsonObject coded = populate(concept, FhirConnectConst.DV_CODED_TEXT);
        assertEquals(ATC + "(2024)", coded.get(PATH + "|terminology").getAsString());
        assertEquals(SNOMED + "(" + SNOMED_VERSION + ")",
                     coded.get(PATH + "/_mapping:0/target|terminology").getAsString());
    }

    @Test
    void stu3() {
        final org.hl7.fhir.dstu3.model.Coding atc = new org.hl7.fhir.dstu3.model.Coding(ATC, "B01AC06", "ASS")
                .setVersion("2024");
        final org.hl7.fhir.dstu3.model.CodeableConcept concept = new org.hl7.fhir.dstu3.model.CodeableConcept()
                .addCoding(atc.copy())
                .addCoding(new org.hl7.fhir.dstu3.model.Coding(SNOMED, "387458008", "Aspirin")
                                   .setVersion(SNOMED_VERSION));
        assertTerminologyIds(atc, concept);
    }

    @Test
    void r4() {
        final org.hl7.fhir.r4.model.Coding atc = new org.hl7.fhir.r4.model.Coding(ATC, "B01AC06", "ASS")
                .setVersion("2024");
        final org.hl7.fhir.r4.model.CodeableConcept concept = new org.hl7.fhir.r4.model.CodeableConcept()
                .addCoding(atc.copy())
                .addCoding(new org.hl7.fhir.r4.model.Coding(SNOMED, "387458008", "Aspirin")
                                   .setVersion(SNOMED_VERSION));
        assertTerminologyIds(atc, concept);
    }

    @Test
    void r4b() {
        final org.hl7.fhir.r4b.model.Coding atc = new org.hl7.fhir.r4b.model.Coding(ATC, "B01AC06", "ASS")
                .setVersion("2024");
        final org.hl7.fhir.r4b.model.CodeableConcept concept = new org.hl7.fhir.r4b.model.CodeableConcept()
                .addCoding(atc.copy())
                .addCoding(new org.hl7.fhir.r4b.model.Coding(SNOMED, "387458008", "Aspirin")
                                   .setVersion(SNOMED_VERSION));
        assertTerminologyIds(atc, concept);
    }

    @Test
    void r5() {
        final org.hl7.fhir.r5.model.Coding atc = new org.hl7.fhir.r5.model.Coding(ATC, "B01AC06", "ASS")
                .setVersion("2024");
        final org.hl7.fhir.r5.model.CodeableConcept concept = new org.hl7.fhir.r5.model.CodeableConcept()
                .addCoding(atc.copy())
                .addCoding(new org.hl7.fhir.r5.model.Coding(SNOMED, "387458008", "Aspirin")
                                   .setVersion(SNOMED_VERSION));
        assertTerminologyIds(atc, concept);
    }

    /** Without a version the terminology id is the bare system. */
    @Test
    void noVersionWritesTheBareSystem() {
        final JsonObject flat = populate(new Coding(ATC, "B01AC06", "ASS"), FhirConnectConst.CODE_PHRASE);
        assertEquals(ATC, flat.get(PATH + "|terminology").getAsString());
    }
}
