package com.syntaric.openfhir.mapping.helpers.parser;

import com.google.gson.JsonObject;
import com.syntaric.openfhir.mapping.helpers.CodedTextPreferredTerms;
import com.syntaric.openfhir.mapping.helpers.DataWithIndex;
import com.syntaric.openfhir.util.OpenFhirMapperUtils;
import java.util.ArrayList;
import java.util.List;
import org.hl7.fhir.r4.model.CodeableConcept;
import org.hl7.fhir.r4.model.Coding;
import org.junit.Assert;
import org.junit.Test;

/**
 * A DV_CODED_TEXT read as a CodeableConcept: {@code text} is the value, {@code coding.display} is the defining code's
 * preferred term (spec, DV_CODED_TEXT), or the value when there is none, as a flat input never has one. The parser's
 * model is R4 whatever the mapping's version; the other versions are covered end to end by
 * {@code CodedTextPreferredTermRoundTripTest}.
 */
public class CodedParserPreferredTermTest {

    private static final String PATH = "template/observation/coded";

    private final CodedParser parser = new CodedParser(new FhirValueReaders(new OpenFhirMapperUtils()));

    private static JsonObject codedText(final String value, final String preferredTerm) {
        final JsonObject flat = new JsonObject();
        flat.addProperty(PATH + "|code", "386661006");
        flat.addProperty(PATH + "|terminology", "http://snomed.info/sct");
        flat.addProperty(PATH + "|value", value);
        if (preferredTerm != null) {
            flat.addProperty(PATH + CodedTextPreferredTerms.FLAT_SUFFIX, preferredTerm);
        }
        return flat;
    }

    private CodeableConcept parse(final JsonObject flat) {
        final List<String> keys = new ArrayList<>(flat.keySet());
        final DataWithIndex parsed = parser.codeableConcept(keys, flat, 0, PATH);
        return (CodeableConcept) parsed.getData();
    }

    @Test
    public void withoutPreferredTermTheDisplayIsTheValue() {
        final CodeableConcept concept = parse(codedText("Fever", null));

        Assert.assertEquals("Fever", concept.getText());
        final Coding coding = concept.getCodingFirstRep();
        Assert.assertEquals("386661006", coding.getCode());
        Assert.assertEquals("http://snomed.info/sct", coding.getSystem());
        Assert.assertEquals("Fever", coding.getDisplay());
    }

    @Test
    public void preferredTermIsTheCodingDisplay() {
        final CodeableConcept concept = parse(codedText("Fever1", "Fever2"));

        Assert.assertEquals("Fever1", concept.getText());
        Assert.assertEquals("Fever2", concept.getCodingFirstRep().getDisplay());
    }

    /**
     * A DV_ORDINAL is not paired by the spec; its symbol's value stays the display and the ordinal the text, even when
     * the symbol has a preferred term.
     */
    @Test
    public void ordinalKeepsItsSymbolValueAsDisplay() {
        final JsonObject flat = codedText("Mild", "Mild (qualifier value)");
        flat.addProperty(PATH + "|ordinal", 1);

        final CodeableConcept concept = parse(flat);

        Assert.assertEquals("1", concept.getText());
        Assert.assertEquals("Mild", concept.getCodingFirstRep().getDisplay());
    }
}
