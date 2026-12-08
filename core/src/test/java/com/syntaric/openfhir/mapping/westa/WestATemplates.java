package com.syntaric.openfhir.mapping.westa;

/**
 * The one WEST-A template: OPT file, context mapping and generated fixture, plus the canonical URLs the
 * assertions pin, in one place so the test classes agree on the names.
 */
final class WestATemplates {

    static final String RESOURCES = "/westa/";
    static final String SYNTHETIC = RESOURCES + "synthetic/";

    static final String WEST_OPT = "WEST.opt";
    static final String WEST_CONTEXT = "west.context.yml";
    static final String WEST_FLAT = "west.flat.json";

    /** Canonical base of the WEST-A Triage IG (west-a.triage 0.1.0). */
    static final String IG = "https://vadi2.github.io/west-a-triage-ig/";
    static final String IG_SD = IG + "StructureDefinition/";
    static final String NEWS2_PROFILE = IG_SD + "west-a-news2-observation";
    static final String TRIAGE_PROFILE = IG_SD + "west-a-triage-observation";
    static final String TRIAGE_PRIORITY_CS = IG + "CodeSystem/west-a-triage-priority-cs";

    /**
     * Project namespace for what the IG does not model: the warning-symptom screening and the NEWS2
     * clinical risk category (README gaps W1 and N2).
     */
    static final String PROJECT = "http://openfhir.com/westa/fhir/";
    static final String WARNING_SYMPTOM_PROFILE = PROJECT + "StructureDefinition/west-a-warning-symptom-screening";
    static final String WARNING_SYMPTOM_CS = PROJECT + "CodeSystem/west-a-warning-symptom";
    static final String RISK_CATEGORY_EXTENSION = PROJECT + "StructureDefinition/news2-clinical-risk-category";

    static final String SCT = "http://snomed.info/sct";
    static final String SCT_SE = "http://snomed.info/sct/45991000052106";
    static final String OBS_CATEGORY = "http://terminology.hl7.org/CodeSystem/observation-category";

    /** SNOMED code of the NEWS2 total, and the eight sub-score component codes in profile slice order. */
    static final String NEWS2_TOTAL = "1104051000000101";
    static final String RESPIRATION_RATE = "1104301000000104";
    static final String SPO2_SCALE_1 = "1104311000000102";
    static final String SPO2_SCALE_2 = "1104321000000108";
    static final String AIR_OR_OXYGEN = "1104331000000105";
    static final String SYSTOLIC_BP = "1104341000000101";
    static final String PULSE = "1104351000000103";
    static final String CONSCIOUSNESS = "1104361000000100";
    static final String TEMPERATURE = "1104371000000107";
    /** SNOMED code of the triage act. */
    static final String TRIAGE = "425705009";
    /** Local code of the dyspnea screening panel. */
    static final String DYSPNOEA_SCREENING = "dyspnoea-screening";

    private WestATemplates() {
    }
}
