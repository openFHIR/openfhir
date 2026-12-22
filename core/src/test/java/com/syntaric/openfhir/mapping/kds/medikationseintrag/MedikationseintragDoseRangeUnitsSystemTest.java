package com.syntaric.openfhir.mapping.kds.medikationseintrag;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.nedap.archie.json.JacksonUtil;
import com.nedap.archie.rm.composition.Composition;
import com.syntaric.openfhir.mapping.kds.KdsGenericTest;
import java.util.List;
import lombok.SneakyThrows;
import org.apache.commons.io.IOUtils;
import org.ehrbase.openehr.sdk.serialisation.flatencoding.std.marshal.FlatJsonMarshaller;
import org.ehrbase.openehr.sdk.serialisation.flatencoding.std.umarshal.FlatJsonUnmarshaller;
import org.ehrbase.openehr.sdk.webtemplate.parser.OPTParser;
import org.hl7.fhir.r4.model.Bundle;
import org.hl7.fhir.r4.model.Dosage;
import org.hl7.fhir.r4.model.MedicationStatement;
import org.hl7.fhir.r4.model.Range;
import org.junit.Assert;
import org.junit.Test;

/**
 * A dose stored as a DV_INTERVAL&lt;DV_QUANTITY&gt; comes back to FHIR through the {@code dosageQuantityToRange}
 * programmed mapping. Each bound's {@code units_system} is its {@code Quantity.system} (FHIRConnect spec page
 * {@code DV_QUANTITY}); a bound without one is UCUM, as openEHR assumes.
 * <p>
 * The FHIR → openEHR leg of a dose Range is not run here: on this template it is ignored for a mapping conflict
 * (see {@code MedikationseintragToOpenEHRTest#assertToOpenEHR_9}); {@code DosageQuantityToRangeUnitsSystemTest}
 * covers it.
 */
public class MedikationseintragDoseRangeUnitsSystemTest extends KdsGenericTest {

    private static final String MODEL_MAPPINGS = "/kds/core";
    private static final String CONTEXT =
            "/kds/core/projects/org.highmed/KDS/medikationseintrag/KDS_medikationseintrag.context.yaml";
    private static final String OPT = "/kds/medikationseintrag/KDS_Medikationseintrag.opt";
    // a composition whose dose is a DV_INTERVAL<DV_QUANTITY> of 500-1000 mg
    private static final String COMPOSITION =
            "/kds/medikationseintrag/toOpenEHR/output/Composition-mii-exa-test-data-patient-3-medstatement-1.json";

    private static final String EDQM = "http://standardterms.edqm.eu";
    private static final String UCUM = "http://unitsofmeasure.org";
    // EDQM standard term "Tablet"
    private static final String TABLET = "10219000";

    @SneakyThrows
    @Override
    public void prepareState() {
        context = getContext(CONTEXT);
        operationaltemplateSerialized = IOUtils.toString(getClass().getResourceAsStream(OPT));
        operationaltemplate = getOperationalTemplate();
        repo.initRepository(context, operationaltemplate, getClass().getResource(MODEL_MAPPINGS).getFile());
        webTemplate = new OPTParser(operationaltemplate).parse();
    }

    @SneakyThrows
    @Test
    public void doseRangeBoundsTakeTheirUnitsSystem() {
        final Composition original = JacksonUtil.getObjectMapper().readValue(getFile(COMPOSITION), Composition.class);
        final JsonObject flat = new Gson().fromJson(new FlatJsonMarshaller().toFlatJson(original, webTemplate),
                                                    JsonObject.class);
        final String lower = flat.keySet().stream()
                .filter(key -> key.contains("/dosis/") && key.endsWith("lower|magnitude"))
                .map(key -> key.substring(0, key.length() - "|magnitude".length()))
                .findFirst()
                .orElseThrow(() -> new AssertionError("no dose lower bound in " + flat.keySet()));
        flat.addProperty(lower + "|unit", TABLET);
        flat.addProperty(lower + "|units_system", EDQM);

        final Composition composition = new FlatJsonUnmarshaller().unmarshal(flat.toString(), webTemplate);
        final Bundle bundle = (Bundle) toFhir.compositionsToFhir(context, List.of(composition), webTemplate);

        final Range dose = bundle.getEntry().stream()
                .map(Bundle.BundleEntryComponent::getResource)
                .filter(MedicationStatement.class::isInstance)
                .flatMap(r -> ((MedicationStatement) r).getDosage().stream())
                .flatMap(d -> d.getDoseAndRate().stream())
                .filter(Dosage.DosageDoseAndRateComponent::hasDoseRange)
                .map(dr -> (Range) dr.getDose())
                .findFirst()
                .orElseThrow(() -> new AssertionError("no dose Range came back"));
        Assert.assertEquals(TABLET, dose.getLow().getUnit());
        Assert.assertEquals(EDQM, dose.getLow().getSystem());
        Assert.assertEquals("mg", dose.getHigh().getUnit());
        Assert.assertEquals(UCUM, dose.getHigh().getSystem());
    }
}
