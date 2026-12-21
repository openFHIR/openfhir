package com.syntaric.openfhir.mapping.helpers;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.nedap.archie.rm.composition.Composition;
import com.syntaric.openfhir.operations.MappingIssueCollector;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import org.apache.commons.io.IOUtils;
import org.ehrbase.openehr.sdk.serialisation.flatencoding.std.umarshal.FlatJsonUnmarshaller;
import org.ehrbase.openehr.sdk.webtemplate.model.WebTemplate;
import org.ehrbase.openehr.sdk.webtemplate.parser.OPTParser;
import org.junit.Assert;
import org.junit.BeforeClass;
import org.junit.Test;
import org.openehr.schemas.v1.TemplateDocument;

/**
 * Setting the held preferred terms on the composition the flat json is unmarshalled to.
 */
public class CodedTextPreferredTermsTest {

    private static final String EVENT = "blood_pressure/blood_pressure/any_event:";
    private static final String STANDING = "Standing term";
    private static final String SITTING = "Sitting term";
    private static final String RECLINING = "Reclining term";

    private static WebTemplate webTemplate;

    @BeforeClass
    public static void parseTemplate() throws Exception {
        try (InputStream opt = CodedTextPreferredTermsTest.class.getResourceAsStream(
                "/manual_multipath/Blood Pressure.opt")) {
            webTemplate = new OPTParser(TemplateDocument.Factory.parse(opt).getTemplate()).parse();
        }
    }

    /** The blood pressure flat json with one event at each of the given indices; event i has position code i. */
    private static JsonObject flatWithEvents(final int... indices) throws Exception {
        final JsonObject flat;
        try (InputStream json = CodedTextPreferredTermsTest.class.getResourceAsStream(
                "/coded_text_preferred_term/blood-pressure_flat.json")) {
            flat = new Gson().fromJson(IOUtils.toString(json, StandardCharsets.UTF_8), JsonObject.class);
        }
        flat.keySet().removeIf(key -> key.startsWith(EVENT));
        final String[][] positions = {{"at1000", "Standing"}, {"at1001", "Sitting"}, {"at1002", "Reclining"}};
        for (int i = 0; i < indices.length; i++) {
            final String event = EVENT + indices[i];
            flat.addProperty(event + "/time", "2022-02-03T04:05:0" + i);
            flat.addProperty(event + "/systolic|magnitude", 120.0 + i);
            flat.addProperty(event + "/systolic|unit", "mm[Hg]");
            flat.addProperty(event + "/position|code", positions[i][0]);
            flat.addProperty(event + "/position|value", positions[i][1]);
            flat.addProperty(event + "/position|terminology", "local");
        }
        return flat;
    }

    private static Composition unmarshal(final JsonObject flat) {
        return new FlatJsonUnmarshaller().unmarshal(new Gson().toJson(flat), webTemplate);
    }

    private static String termAt(final Composition composition, final int event) {
        final JsonObject flat = new Gson().fromJson(CodedTextPreferredTerms.toFlatJson(composition, webTemplate),
                                                    JsonObject.class);
        final String key = EVENT + event + "/position" + CodedTextPreferredTerms.FLAT_SUFFIX;
        return flat.has(key) ? flat.get(key).getAsString() : null;
    }

    /** The SDK closes the gaps in x:0, x:2, x:3; a term follows its coded text to x:1 and x:2. */
    @Test
    public void termsFollowTheSdkRenumberingOfSkippedIndices() throws Exception {
        final JsonObject flat = flatWithEvents(0, 2, 3);
        final CodedTextPreferredTerms terms = new CodedTextPreferredTerms();
        terms.put(EVENT + "0/position", STANDING, "at1000", "local");
        terms.put(EVENT + "2/position", SITTING, "at1001", "local");
        terms.put(EVENT + "3/position", RECLINING, "at1002", "local");
        final MappingIssueCollector issues = new MappingIssueCollector();

        final Composition composition = unmarshal(flat);
        final CodedTextPreferredTerms.Outcome outcome = terms.apply(composition, webTemplate, flat, issues);

        Assert.assertEquals(outcome.notApplied().toString(), 3, outcome.applied());
        Assert.assertEquals(STANDING, termAt(composition, 0));
        Assert.assertEquals(SITTING, termAt(composition, 1));
        Assert.assertEquals(RECLINING, termAt(composition, 2));
        Assert.assertTrue(issues.getIssues().toString(), issues.isEmpty());
    }

    private static String termAt(final Composition composition, final WebTemplate template, final String path) {
        final JsonObject flat = new Gson().fromJson(CodedTextPreferredTerms.toFlatJson(composition, template),
                                                    JsonObject.class);
        final String key = path + CodedTextPreferredTerms.FLAT_SUFFIX;
        return flat.has(key) ? flat.get(key).getAsString() : null;
    }

    private static JsonObject renamed(final JsonObject flat, final String from, final String to) {
        final JsonObject result = new JsonObject();
        flat.entrySet().forEach(entry -> result.add(entry.getKey().replace(from, to), entry.getValue()));
        return result;
    }

    private static CodedTextPreferredTerms.Outcome apply(final CodedTextPreferredTerms terms,
                                                         final Composition composition, final WebTemplate template,
                                                         final JsonObject flat) {
        final MappingIssueCollector issues = new MappingIssueCollector();
        final CodedTextPreferredTerms.Outcome outcome = terms.apply(composition, template, flat, issues);
        Assert.assertTrue(issues.getIssues().toString(), issues.isEmpty());
        return outcome;
    }

    /** No index 0 in use: the SDK makes x:2, x:5 into x:0, x:1. */
    @Test
    public void termsFollowTheSdkWhenIndexZeroIsMissing() throws Exception {
        final JsonObject flat = flatWithEvents(2, 5);
        final CodedTextPreferredTerms terms = new CodedTextPreferredTerms();
        terms.put(EVENT + "2/position", STANDING, "at1000", "local");
        terms.put(EVENT + "5/position", SITTING, "at1001", "local");

        final Composition composition = unmarshal(flat);
        Assert.assertEquals(2, apply(terms, composition, webTemplate, flat).applied());
        Assert.assertEquals(STANDING, termAt(composition, 0));
        Assert.assertEquals(SITTING, termAt(composition, 1));
    }

    /** A single-valued element written with :0 is the element the SDK writes without an index. */
    @Test
    public void zeroIndexOnASingleValuedElementFindsIt() throws Exception {
        final String method = "blood_pressure/blood_pressure/method";
        final JsonObject flat = renamed(flatWithEvents(0), method + "|", method + ":0|");
        final CodedTextPreferredTerms terms = new CodedTextPreferredTerms();
        terms.put(method + ":0", "Auscultation term", "at1036", "local");

        final Composition composition = unmarshal(flat);
        Assert.assertEquals(1, apply(terms, composition, webTemplate, flat).applied());
        Assert.assertEquals("Auscultation term", termAt(composition, webTemplate, method));
    }

    /** A repeating element written without an index is the SDK's index 0. */
    @Test
    public void repeatingElementWithoutIndexIsIndexZero() throws Exception {
        final JsonObject flat = renamed(flatWithEvents(0), "any_event:0/", "any_event/");
        final CodedTextPreferredTerms terms = new CodedTextPreferredTerms();
        terms.put("blood_pressure/blood_pressure/any_event/position", STANDING, "at1000", "local");

        final Composition composition = unmarshal(flat);
        Assert.assertEquals(1, apply(terms, composition, webTemplate, flat).applied());
        Assert.assertEquals(STANDING, termAt(composition, 0));
    }

    /**
     * Gaps at two levels: events 1 and 3 with analytes 0, 2 and 1, 4 become events 0 and 1 with analytes 0, 1 each.
     */
    @Test
    public void termsFollowTheSdkRenumberingOfNestedGaps() throws Exception {
        final WebTemplate labTemplate;
        try (InputStream opt = getClass().getResourceAsStream("/kds/laborbericht/KDS_Laborbericht.opt")) {
            labTemplate = new OPTParser(TemplateDocument.Factory.parse(opt).getTemplate()).parse();
        }
        final JsonObject multiples;
        try (InputStream json = getClass().getResourceAsStream("/kds/laborbericht/KDS_Laborbericht_multiples.flat.json")) {
            multiples = new Gson().fromJson(IOUtils.toString(json, StandardCharsets.UTF_8), JsonObject.class);
        }
        final String event = "laborbericht/laborbefund/any_event:";
        final JsonObject flat = new JsonObject();
        multiples.entrySet().stream().filter(entry -> !entry.getKey().startsWith(event))
                .forEach(entry -> flat.add(entry.getKey(), entry.getValue()));
        final String[][] analytes = {{"1", "0", "718-7"}, {"1", "2", "789-8"}, {"3", "1", "777-3"}, {"3", "4", "6690-2"}};
        final CodedTextPreferredTerms terms = new CodedTextPreferredTerms();
        for (final String[] analyte : analytes) {
            flat.addProperty(event + analyte[0] + "/time", "2022-02-03T04:05:06");
            final String name = event + analyte[0] + "/pro_laboranalyt:" + analyte[1] + "/analyte_name";
            flat.addProperty(name + "|code", analyte[2]);
            flat.addProperty(name + "|value", "Analyte " + analyte[2]);
            flat.addProperty(name + "|terminology", "http://loinc.org");
            terms.put(name, "Term " + analyte[2], analyte[2], "http://loinc.org");
        }

        final Composition composition = new FlatJsonUnmarshaller().unmarshal(new Gson().toJson(flat), labTemplate);
        Assert.assertEquals(4, apply(terms, composition, labTemplate, flat).applied());
        Assert.assertEquals("Term 718-7", termAt(composition, labTemplate, event + "0/pro_laboranalyt:0/analyte_name"));
        Assert.assertEquals("Term 789-8", termAt(composition, labTemplate, event + "0/pro_laboranalyt:1/analyte_name"));
        Assert.assertEquals("Term 777-3", termAt(composition, labTemplate, event + "1/pro_laboranalyt:0/analyte_name"));
        Assert.assertEquals("Term 6690-2", termAt(composition, labTemplate, event + "1/pro_laboranalyt:1/analyte_name"));
    }

    /** A term given for another code than the coded text now has is not set, and the caller is told. */
    @Test
    public void termForAnotherCodeIsNotSetAndReported() throws Exception {
        final JsonObject flat = flatWithEvents(0);
        final CodedTextPreferredTerms terms = new CodedTextPreferredTerms();
        terms.put(EVENT + "0/position", "Lying term", "at1003", "local");
        final MappingIssueCollector issues = new MappingIssueCollector();

        final Composition composition = unmarshal(flat);
        final CodedTextPreferredTerms.Outcome outcome = terms.apply(composition, webTemplate, flat, issues);

        Assert.assertEquals(0, outcome.applied());
        Assert.assertEquals(1, outcome.notApplied().size());
        Assert.assertNull(termAt(composition, 0));
        Assert.assertEquals(1, issues.getIssues().size());
        Assert.assertEquals(MappingIssueCollector.SEVERITY_WARNING, issues.getIssues().get(0).severity());
        Assert.assertTrue(issues.getIssues().get(0).diagnostics(),
                          issues.getIssues().get(0).diagnostics().contains(EVENT + "0/position"));
    }

    @Test
    public void termForAnotherTerminologyIsNotSetAndReported() throws Exception {
        final JsonObject flat = flatWithEvents(0);
        final CodedTextPreferredTerms terms = new CodedTextPreferredTerms();
        terms.put(EVENT + "0/position", STANDING, "at1000", "SNOMED-CT");
        final MappingIssueCollector issues = new MappingIssueCollector();

        final Composition composition = unmarshal(flat);
        final CodedTextPreferredTerms.Outcome outcome = terms.apply(composition, webTemplate, flat, issues);

        Assert.assertEquals(0, outcome.applied());
        Assert.assertNull(termAt(composition, 0));
        Assert.assertEquals(1, issues.getIssues().size());
    }

    /** A coded text taken out of the flat json after it was written has nothing left to carry its term. */
    @Test
    public void termOfACodedTextNoLongerInTheFlatIsDropped() throws Exception {
        final JsonObject flat = flatWithEvents(0);
        final CodedTextPreferredTerms terms = new CodedTextPreferredTerms();
        terms.put(EVENT + "4/position", STANDING, "at1000", "local");
        final MappingIssueCollector issues = new MappingIssueCollector();

        final CodedTextPreferredTerms.Outcome outcome = terms.apply(unmarshal(flat), webTemplate, flat, issues);

        Assert.assertEquals(0, outcome.applied());
        Assert.assertTrue(outcome.notApplied().isEmpty());
        Assert.assertTrue(issues.getIssues().toString(), issues.isEmpty());
    }
}
