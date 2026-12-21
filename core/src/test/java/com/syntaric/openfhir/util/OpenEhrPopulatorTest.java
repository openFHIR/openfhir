package com.syntaric.openfhir.util;

import com.google.gson.JsonObject;
import com.syntaric.openfhir.fc.FhirConnectConst;
import org.hl7.fhir.r4.model.Coding;
import org.hl7.fhir.r4.model.Identifier;
import org.hl7.fhir.r4.model.Reference;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;

import java.util.List;

public class OpenEhrPopulatorTest {

    private OpenEhrPopulator populator;
    private JsonObject flat;

    @Before
    public void setUp() {
        populator = new OpenEhrPopulator(new OpenFhirMapperUtils(), null, new NoOpPrePostOpenEhrPopulator(), new OpenFhirStringUtils());
        flat = new JsonObject();
    }

    @Test
    public void contextStartTimeRetainsEarliestValue() {
        JsonObject localFlat = new JsonObject();
        String path = "test_template/context/start_time";

        populator.addToConstructingFlat(path, "2024-05-05T10:00:00", localFlat);
        populator.addToConstructingFlat(path, "2024-05-05T12:00:00", localFlat);
        populator.addToConstructingFlat(path, "2024-05-05T09:00:00", localFlat);

        Assert.assertEquals("2024-05-05T09:00:00", localFlat.get(path).getAsString());
    }

    @Test
    public void contextEndTimeRetainsLatestValue() {
        JsonObject localFlat = new JsonObject();
        String path = "test_template/context/_end_time";

        populator.addToConstructingFlat(path, "2024-05-05T10:00:00", localFlat);
        populator.addToConstructingFlat(path, "2024-05-05T09:00:00", localFlat);
        populator.addToConstructingFlat(path, "2024-05-05T11:00:00", localFlat);

        Assert.assertEquals("2024-05-05T11:00:00", localFlat.get(path).getAsString());
    }

    @Test
    public void setNullFlavourForDataAbsentReasonCoding() {
        Coding coding = new Coding(
                "http://terminology.hl7.org/CodeSystem/data-absent-reason",
                "unknown",
                "Unknown");

        boolean handled = populator.setNullFlavourForDataAbsentReason("test/value/null_flavour", coding, flat);

        Assert.assertTrue(handled);
        Assert.assertEquals("unknown", flat.get("test/value/null_flavour|value").getAsString());
        Assert.assertEquals("253", flat.get("test/value/null_flavour|code").getAsString());
        Assert.assertEquals("openehr", flat.get("test/value/null_flavour|terminology").getAsString());
    }

    @Test
    public void setOpenEhr() {
        Coding  coding = new Coding(
                "http://terminology.hl7.org/CodeSystem/data-absent-reason",
                "asked-declined",
                "Asked Declined");

        populator.setOpenEhrValue(null, "test/value/null_flavour", coding, FhirConnectConst.CODE_PHRASE, false, flat, null, null);

        Assert.assertEquals("masked", flat.get("test/value/null_flavour|value").getAsString());
        Assert.assertEquals("272", flat.get("test/value/null_flavour|code").getAsString());
        Assert.assertEquals("openehr", flat.get("test/value/null_flavour|terminology").getAsString());
    }

    /**
     * A SNOMED version that names the edition only ({@code http://snomed.info/sct/<module>}, no {@code /version/})
     * has no date to cut out: the whole version is the terminology_id's version.
     */
    @Test
    public void snomedEditionUriWithoutVersionDateIsKeptWhole() {
        final String edition = "http://snomed.info/sct/900000000000207008";
        final List<org.hl7.fhir.instance.model.api.IBaseCoding> codings = List.of(
                new org.hl7.fhir.dstu3.model.Coding("http://snomed.info/sct", "38341003", "Hypertension")
                        .setVersion(edition),
                new Coding("http://snomed.info/sct", "38341003", "Hypertension").setVersion(edition),
                new org.hl7.fhir.r4b.model.Coding("http://snomed.info/sct", "38341003", "Hypertension")
                        .setVersion(edition),
                new org.hl7.fhir.r5.model.Coding("http://snomed.info/sct", "38341003", "Hypertension")
                        .setVersion(edition));
        for (final org.hl7.fhir.instance.model.api.IBaseCoding coding : codings) {
            final JsonObject localFlat = new JsonObject();
            populator.setOpenEhrValue(null, "test/diagnosis", coding, FhirConnectConst.DV_CODED_TEXT, false,
                                      localFlat, null, null);
            Assert.assertEquals(coding.getClass().getName(),
                                "http://snomed.info/sct (" + edition + ")",
                                localFlat.get("test/diagnosis|terminology").getAsString());
        }
    }

    /**
     * A SNOMED version with {@code /version/<date>} keeps only the date.
     */
    @Test
    public void snomedVersionUriKeepsOnlyTheDate() {
        final JsonObject localFlat = new JsonObject();
        populator.setOpenEhrValue(null, "test/diagnosis",
                                  new Coding("http://snomed.info/sct", "38341003", "Hypertension")
                                          .setVersion("http://snomed.info/sct/900000000000207008/version/20240101"),
                                  FhirConnectConst.DV_CODED_TEXT, false, localFlat, null, null);
        Assert.assertEquals("http://snomed.info/sct (20240101)",
                            localFlat.get("test/diagnosis|terminology").getAsString());
    }

    /**
     * A DV_IDENTIFIER whose |type and |assigner carried no system of their own gets the
     * {@code http://openehr.org/identifier/...} placeholder on the way out (see IdentifierParser).
     * That placeholder means "no real system" and must not surface in the openEHR value on the way
     * back, the way it already does not for |issuer.
     */
    @Test
    public void identifierPlaceholderSystemIsStrippedOnTheWayBack() {
        final Identifier identifier = new Identifier();
        identifier.setValue("RX-SYNTH-000771");
        identifier.setSystem("http://openehr.org/identifier/Synthetic Clinic Branch");
        identifier.getType().addCoding(
                new Coding("http://openehr.org/identifier/type", "Prescription number", null));

        final Reference assigner = new Reference();
        assigner.setDisplay("Synthetic Clinic Branch");
        assigner.setIdentifier(new Identifier()
                                       .setSystem("http://openehr.org/identifier/assigner")
                                       .setValue("Synthetic Clinic Branch"));
        identifier.setAssigner(assigner);

        populator.setOpenEhrValue(null, "test/order_identifier", identifier,
                                  FhirConnectConst.DV_IDENTIFIER, false, flat, null, null);

        Assert.assertEquals("RX-SYNTH-000771", flat.get("test/order_identifier|id").getAsString());
        Assert.assertEquals("Synthetic Clinic Branch", flat.get("test/order_identifier|issuer").getAsString());
        Assert.assertEquals("Prescription number", flat.get("test/order_identifier|type").getAsString());
        Assert.assertEquals("Synthetic Clinic Branch", flat.get("test/order_identifier|assigner").getAsString());
    }

    /**
     * A system that genuinely came from the source FHIR is not a placeholder and stays, encoded as
     * {@code system::value} — stripping it would lose real data.
     */
    @Test
    public void identifierRealSystemIsPreserved() {
        final Identifier identifier = new Identifier();
        identifier.setValue("12345");
        identifier.getType().addCoding(
                new Coding("http://terminology.hl7.org/CodeSystem/v2-0203", "MR", null));

        final Reference assigner = new Reference();
        assigner.setDisplay("Some Hospital");
        assigner.setIdentifier(new Identifier()
                                       .setSystem("http://example.org/orgs")
                                       .setValue("HOSP-1"));
        identifier.setAssigner(assigner);

        populator.setOpenEhrValue(null, "test/order_identifier", identifier,
                                  FhirConnectConst.DV_IDENTIFIER, false, flat, null, null);

        Assert.assertEquals("http://terminology.hl7.org/CodeSystem/v2-0203::MR",
                            flat.get("test/order_identifier|type").getAsString());
        Assert.assertEquals("http://example.org/orgs::HOSP-1",
                            flat.get("test/order_identifier|assigner").getAsString());
    }

    /**
     * An empty Reference (no reference, identifier or display), e.g. an empty Procedure.performer.actor, carries no
     * party. It must add nothing: an id_scheme or id_namespace without an id is rejected by the flat unmarshaller.
     */
    @Test
    public void emptyReferenceAddsNoPartyOrParticipation() {
        final List<org.hl7.fhir.instance.model.api.IBaseReference> emptyReferences = List.of(
                new org.hl7.fhir.dstu3.model.Reference(),
                new Reference(),
                new org.hl7.fhir.r4b.model.Reference(),
                new org.hl7.fhir.r5.model.Reference());
        for (final org.hl7.fhir.instance.model.api.IBaseReference emptyReference : emptyReferences) {
            final JsonObject localFlat = new JsonObject();

            populator.setOpenEhrValue(null, "test/provider", emptyReference,
                                      FhirConnectConst.DV_PARTY_IDENTIFIED, false, localFlat, null, null);
            populator.setOpenEhrValue(null, "test/context/participations:0", emptyReference,
                                      FhirConnectConst.DV_PARTICIPATION, false, localFlat, null, null);

            Assert.assertEquals(emptyReference.getClass().getName() + " added " + localFlat,
                                0, localFlat.size());
        }
    }

    /**
     * A Reference that names its party only by display carries no id: only |name may be written, never an
     * |id_scheme or |id_namespace without an |id.
     */
    @Test
    public void displayOnlyReferenceAddsOnlyTheName() {
        final List<org.hl7.fhir.instance.model.api.IBaseReference> displayOnly = List.of(
                new org.hl7.fhir.dstu3.model.Reference().setDisplay("Dr. Display"),
                new Reference().setDisplay("Dr. Display"),
                new org.hl7.fhir.r4b.model.Reference().setDisplay("Dr. Display"),
                new org.hl7.fhir.r5.model.Reference().setDisplay("Dr. Display"));
        for (final org.hl7.fhir.instance.model.api.IBaseReference reference : displayOnly) {
            final JsonObject partyFlat = new JsonObject();
            populator.setOpenEhrValue(null, "test/provider", reference,
                                      FhirConnectConst.DV_PARTY_IDENTIFIED, false, partyFlat, null, null);
            Assert.assertEquals(reference.getClass().getName() + " added " + partyFlat, 1, partyFlat.size());
            Assert.assertEquals("Dr. Display", partyFlat.get("test/provider|name").getAsString());

            final JsonObject participationFlat = new JsonObject();
            populator.setOpenEhrValue(null, "test/context/participations:0", reference,
                                      FhirConnectConst.DV_PARTICIPATION, false, participationFlat, null, null);
            Assert.assertEquals(reference.getClass().getName() + " added " + participationFlat,
                                1, participationFlat.size());
            Assert.assertEquals("Dr. Display",
                                participationFlat.get("test/context/participations:0|name").getAsString());
        }
    }

    /**
     * A Reference that names its party only by a logical identifier: the identifier is the |id, qualified by its
     * system, for a party and a participation alike.
     */
    @Test
    public void identifierOnlyReferenceWritesTheIdentifierAsId() {
        final List<org.hl7.fhir.instance.model.api.IBaseReference> identifierOnly = List.of(
                new org.hl7.fhir.dstu3.model.Reference().setIdentifier(
                        new org.hl7.fhir.dstu3.model.Identifier().setSystem("http://example.org/staff").setValue("123")),
                new Reference().setIdentifier(new Identifier().setSystem("http://example.org/staff").setValue("123")),
                new org.hl7.fhir.r4b.model.Reference().setIdentifier(
                        new org.hl7.fhir.r4b.model.Identifier().setSystem("http://example.org/staff").setValue("123")),
                new org.hl7.fhir.r5.model.Reference().setIdentifier(
                        new org.hl7.fhir.r5.model.Identifier().setSystem("http://example.org/staff").setValue("123")));
        for (final org.hl7.fhir.instance.model.api.IBaseReference reference : identifierOnly) {
            final String version = reference.getClass().getName();

            final JsonObject partyFlat = new JsonObject();
            populator.setOpenEhrValue(null, "test/composer", reference,
                                      FhirConnectConst.DV_PARTY_IDENTIFIED, false, partyFlat, null, null);
            Assert.assertEquals(version + " added " + partyFlat, 3, partyFlat.size());
            Assert.assertEquals("123", partyFlat.get("test/composer|id").getAsString());
            Assert.assertEquals("http://example.org/staff", partyFlat.get("test/composer|id_scheme").getAsString());
            Assert.assertEquals("http://example.org/staff",
                                partyFlat.get("test/composer|id_namespace").getAsString());

            final JsonObject participationFlat = new JsonObject();
            populator.setOpenEhrValue(null, "test/context/participations:0", reference,
                                      FhirConnectConst.DV_PARTICIPATION, false, participationFlat, null, null);
            Assert.assertEquals(version + " added " + participationFlat, 3, participationFlat.size());
            Assert.assertEquals("123", participationFlat.get("test/context/participations:0|id").getAsString());
            Assert.assertEquals("http://example.org/staff",
                                participationFlat.get("test/context/participations:0|id_namespace").getAsString());
            Assert.assertEquals("Base", participationFlat.get("test/context/participations:0|id_scheme").getAsString());
        }
    }

    /**
     * A party Reference with a logical identifier that has no system gets "N/A" as scheme and namespace, as a
     * Reference without a base URL does; with a display as well, the display is its |name.
     */
    @Test
    public void identifierOnlyPartyWithoutSystemAndWithDisplay() {
        final JsonObject withoutSystem = new JsonObject();
        populator.setOpenEhrValue(null, "test/composer",
                                  new Reference().setIdentifier(new Identifier().setValue("123")),
                                  FhirConnectConst.DV_PARTY_IDENTIFIED, false, withoutSystem, null, null);
        Assert.assertEquals(withoutSystem.toString(), 3, withoutSystem.size());
        Assert.assertEquals("123", withoutSystem.get("test/composer|id").getAsString());
        Assert.assertEquals("N/A", withoutSystem.get("test/composer|id_scheme").getAsString());
        Assert.assertEquals("N/A", withoutSystem.get("test/composer|id_namespace").getAsString());

        final JsonObject withDisplay = new JsonObject();
        populator.setOpenEhrValue(null, "test/composer",
                                  new Reference().setDisplay("Dr. Display").setIdentifier(
                                          new Identifier().setSystem("http://example.org/staff").setValue("123")),
                                  FhirConnectConst.DV_PARTY_IDENTIFIED, false, withDisplay, null, null);
        Assert.assertEquals(withDisplay.toString(), 4, withDisplay.size());
        Assert.assertEquals("Dr. Display", withDisplay.get("test/composer|name").getAsString());
        Assert.assertEquals("123", withDisplay.get("test/composer|id").getAsString());
    }
}
