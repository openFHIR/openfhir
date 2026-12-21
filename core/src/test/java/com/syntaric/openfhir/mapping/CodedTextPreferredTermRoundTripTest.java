package com.syntaric.openfhir.mapping;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.nedap.archie.rm.composition.Composition;
import com.nedap.archie.rm.datavalues.DvCodedText;
import com.syntaric.openfhir.fc.schema.Spec;
import com.syntaric.openfhir.producers.FhirContextRegistry;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import lombok.SneakyThrows;
import org.apache.commons.io.IOUtils;
import org.ehrbase.openehr.sdk.serialisation.flatencoding.std.umarshal.FlatJsonUnmarshaller;
import org.ehrbase.openehr.sdk.webtemplate.parser.OPTParser;
import org.hl7.fhir.instance.model.api.IAnyResource;
import org.hl7.fhir.instance.model.api.IBaseBundle;
import org.junit.Assert;
import org.junit.Assume;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.Parameterized;

/**
 * FHIRConnect pairs a CodeableConcept's {@code coding.display} with {@code defining_code/preferred_term} and its
 * {@code text} with {@code value}; a Coding's {@code display} pairs with {@code value} (spec, DV_CODED_TEXT). The flat
 * format has no preferred term for a DV_CODED_TEXT, so this runs the whole chain on every FHIR version: FHIR, RM
 * composition, FHIR.
 *
 * <p>FHIR to openEHR is not run on R5: the engine cannot evaluate FHIRPath on R5 here, as the R5 core package
 * ({@code hl7.fhir.r5.core}) is not on the classpath (HAPI-1758). openEHR to FHIR is, from a flat composition.
 */
@RunWith(Parameterized.class)
public class CodedTextPreferredTermRoundTripTest extends GenericTest {

    private static final String OPT = "/manual_multipath/Blood Pressure.opt";
    private static final String FLAT = "/coded_text_preferred_term/blood-pressure_flat.json";
    private static final String METHOD = "/content[openEHR-EHR-OBSERVATION.blood_pressure.v2]/protocol[at0011]/items[at1035]/value";
    private static final String CUFF = "/content[openEHR-EHR-OBSERVATION.blood_pressure.v2]/protocol[at0011]/items[at0013]/value";
    private static final String METHOD_FLAT = "blood_pressure/blood_pressure/method";

    /** The template's own label for at1036, which the unmarshaller writes as the value of a local code. */
    private static final String METHOD_TEXT = "Auscultation";
    private static final String METHOD_DISPLAY = "Auscultation by stethoscope";
    private static final String CUFF_DISPLAY = "Adult Thigh";

    private static final String BUNDLE = """
            {"resourceType": "Bundle", "type": "collection", "entry": [{"resource": {
              "resourceType": "Observation", "status": "final", "code": {"text": "Blood pressure"},
              "method": {"coding": [{"system": "local", "code": "at1036", "display": "%s"}], "text": "%s"},
              "bodySite": {"coding": [{"system": "local", "code": "at0015", "display": "%s"}]}
            }}]}""".formatted(METHOD_DISPLAY, METHOD_TEXT, CUFF_DISPLAY);

    @Parameterized.Parameters(name = "{0}")
    public static Collection<Object[]> versions() {
        return Arrays.asList(new Object[][]{{Spec.Version.STU3}, {Spec.Version.R4}, {Spec.Version.R4B},
                {Spec.Version.R5}});
    }

    private final Spec.Version version;
    private static final FhirContextRegistry registry = new FhirContextRegistry();

    public CodedTextPreferredTermRoundTripTest(final Spec.Version version) {
        this.version = version;
    }

    @SneakyThrows
    @Override
    protected void prepareState() {
        final String dir = "/coded_text_preferred_term/" + version.name().toLowerCase() + "/";
        context = getContext(dir + "blood-pressure.context.yml");
        Assert.assertEquals(version, context.getSpec().getVersion());
        operationaltemplateSerialized = IOUtils.toString(getClass().getResourceAsStream(OPT));
        operationaltemplate = getOperationalTemplate();
        repo.initRepository(context, operationaltemplate, getClass().getResource(dir).getFile());
        webTemplate = new OPTParser(operationaltemplate).parse();
    }

    private IAnyResource input() {
        return (IAnyResource) registry.getContext(version).newJsonParser().parseResource(BUNDLE);
    }

    private Composition toComposition() {
        Assume.assumeFalse("FHIRPath is not available on R5, see the class comment", version == Spec.Version.R5);
        return toOpenEhr.fhirToCompositionRm(context, input(), webTemplate);
    }

    /** A composition read from flat, so without preferred terms, as on every version. */
    private Composition flatComposition() {
        return new FlatJsonUnmarshaller().unmarshal(getFlat(FLAT), webTemplate);
    }

    private JsonObject observation(final Composition composition) {
        final IBaseBundle bundle = toFhir.compositionsToFhir(context, List.of(composition), webTemplate);
        final String json = registry.getContext(version).newJsonParser().encodeResourceToString(bundle);
        final JsonObject resource = new Gson().fromJson(json, JsonObject.class)
                .getAsJsonArray("entry").get(0).getAsJsonObject().getAsJsonObject("resource");
        Assert.assertEquals("Observation", resource.get("resourceType").getAsString());
        return resource;
    }

    private static JsonObject firstCoding(final JsonObject codeableConcept) {
        return codeableConcept.getAsJsonArray("coding").get(0).getAsJsonObject();
    }

    @Test
    public void codeableConceptDisplayIsWrittenAsPreferredTerm() {
        final DvCodedText method = (DvCodedText) toComposition().itemAtPath(METHOD);

        Assert.assertEquals("at1036", method.getDefiningCode().getCodeString());
        Assert.assertEquals(METHOD_TEXT, method.getValue());
        Assert.assertEquals(METHOD_DISPLAY, method.getDefiningCode().getPreferredTerm());
    }

    @Test
    public void codingDisplayIsWrittenAsValueOnly() {
        final DvCodedText cuff = (DvCodedText) toComposition().itemAtPath(CUFF);

        Assert.assertEquals("at0015", cuff.getDefiningCode().getCodeString());
        Assert.assertEquals(CUFF_DISPLAY, cuff.getValue());
        Assert.assertNull(cuff.getDefiningCode().getPreferredTerm());
    }

    /** The flat format has no input for the preferred term of a DV_CODED_TEXT, and the flat result has none. */
    @Test
    public void flatOutputCarriesNoPreferredTermKey() {
        Assume.assumeFalse("FHIRPath is not available on R5, see the class comment", version == Spec.Version.R5);
        final JsonObject flat = toOpenEhr.fhirToFlatJsonObject(context, input(), webTemplate);

        Assert.assertEquals(METHOD_TEXT, flat.get(METHOD_FLAT + "|value").getAsString());
        Assert.assertTrue(flat.keySet().toString(), flat.keySet().stream().noneMatch(key -> key.contains("preferred_term")));
        Assert.assertTrue(flat.entrySet().stream()
                                  .noneMatch(entry -> METHOD_DISPLAY.equals(entry.getValue().getAsString())));
        // and the SDK accepts it as it stands
        new FlatJsonUnmarshaller().unmarshal(new Gson().toJson(flat), webTemplate);
    }

    @Test
    public void displaySurvivesTheRoundTrip() {
        final JsonObject observation = observation(toComposition());

        final JsonObject method = observation.getAsJsonObject("method");
        Assert.assertEquals(METHOD_TEXT, method.get("text").getAsString());
        Assert.assertEquals("at1036", firstCoding(method).get("code").getAsString());
        Assert.assertEquals(METHOD_DISPLAY, firstCoding(method).get("display").getAsString());

        final JsonObject cuff = firstCoding(observation.getAsJsonObject("bodySite"));
        Assert.assertEquals("at0015", cuff.get("code").getAsString());
        Assert.assertEquals(CUFF_DISPLAY, cuff.get("display").getAsString());
    }

    /** A preferred term in the composition is the CodeableConcept coding's display, the value its text. */
    @Test
    public void preferredTermIsTheCodeableConceptDisplay() {
        final Composition composition = flatComposition();
        ((DvCodedText) composition.itemAtPath(METHOD)).getDefiningCode().setPreferredTerm(METHOD_DISPLAY);

        final JsonObject method = observation(composition).getAsJsonObject("method");
        Assert.assertEquals(METHOD_TEXT, method.get("text").getAsString());
        Assert.assertEquals(METHOD_DISPLAY, firstCoding(method).get("display").getAsString());
    }

    /** A Coding target takes the value as its display, whether or not the coded text has a preferred term. */
    @Test
    public void codingTargetTakesTheValueOverAPreferredTerm() {
        final Composition composition = flatComposition();
        ((DvCodedText) composition.itemAtPath(CUFF)).getDefiningCode().setPreferredTerm("Thigh cuff (physical object)");

        final JsonObject cuff = firstCoding(observation(composition).getAsJsonObject("bodySite"));
        Assert.assertEquals(CUFF_DISPLAY, cuff.get("display").getAsString());
    }

    /**
     * Without a preferred term a CodeableConcept's coding takes the value as its display, as its text does. A flat
     * input cannot carry a preferred term, so it is always this case.
     */
    @Test
    public void flatInputGivesTheValueAsDisplay() {
        final JsonObject observation = observation(flatComposition());

        final JsonObject method = observation.getAsJsonObject("method");
        Assert.assertEquals(METHOD_TEXT, method.get("text").getAsString());
        Assert.assertEquals("at1036", firstCoding(method).get("code").getAsString());
        Assert.assertEquals(METHOD_TEXT, firstCoding(method).get("display").getAsString());
        Assert.assertEquals(CUFF_DISPLAY,
                            firstCoding(observation.getAsJsonObject("bodySite")).get("display").getAsString());
    }

    /** A composition (not a flat input) whose coded text has no preferred term: the display is the value. */
    @Test
    public void compositionWithoutPreferredTermGivesTheValueAsDisplay() {
        final Composition composition = flatComposition();
        final DvCodedText method = (DvCodedText) composition.itemAtPath(METHOD);
        Assert.assertNull(method.getDefiningCode().getPreferredTerm());

        final JsonObject concept = observation(composition).getAsJsonObject("method");
        Assert.assertEquals(METHOD_TEXT, firstCoding(concept).get("display").getAsString());
    }

    /** The engine's own flat output, read back as flat, has lost the preferred term: the display is the value. */
    @Test
    public void flatOutputGivesTheValueAsDisplay() {
        Assume.assumeFalse("FHIRPath is not available on R5, see the class comment", version == Spec.Version.R5);
        final JsonObject flat = toOpenEhr.fhirToFlatJsonObject(context, input(), webTemplate);
        final Composition composition = new FlatJsonUnmarshaller().unmarshal(new Gson().toJson(flat), webTemplate);

        Assert.assertEquals(METHOD_TEXT,
                            firstCoding(observation(composition).getAsJsonObject("method")).get("display")
                                    .getAsString());
    }
}
