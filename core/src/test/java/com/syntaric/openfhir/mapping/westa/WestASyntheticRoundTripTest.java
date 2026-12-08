package com.syntaric.openfhir.mapping.westa;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.nedap.archie.rm.composition.Composition;
import org.ehrbase.openehr.sdk.serialisation.flatencoding.std.marshal.FlatJsonMarshaller;
import org.hl7.fhir.r4.model.Bundle;
import org.junit.Assert;
import org.junit.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * LOST / CHANGED / REGROUPED diff on the hand-authored compositions, which carry real WEST-A values
 * (real at-codes, real bands, offsets, a sparse composition with no screening section) rather than the
 * generator's "Lorem ipsum".
 * <p>
 * The diff runs <b>before</b> {@code OptCompositionValidator}, which short-circuits on the first
 * violation and would hide the rest of the loss list. These files are committed verbatim and are never
 * edited to make a test pass: if one fails, the mapping is wrong.
 */
public class WestASyntheticRoundTripTest extends WestATestSupport {

    @Test
    public void deterioratingRedRoundTrips() {
        prepareWest();
        assertRoundTrip("deteriorating_red.flat.json");
    }

    @Test
    public void wellGreenRoundTrips() {
        prepareWest();
        assertRoundTrip("well_green_scale2.flat.json");
    }

    private void assertRoundTrip(final String fixture) {
        final Composition composition = unmarshalFlat(readResource(WestATemplates.SYNTHETIC + fixture));
        // marshal back to flat so the flat encoding itself is not counted as loss
        final JsonObject in = new Gson().fromJson(
                new FlatJsonMarshaller().toFlatJson(composition, webTemplate), JsonObject.class);

        final Bundle bundle = toFhirBundle(composition);
        WestAFhirAssertions.assertFhirSide(fixture, bundle);
        final JsonObject out = backToOpenEhr(bundle);

        final Map<String, List<String>> valuesIn = byIndexFreePath(in);
        final Map<String, List<String>> valuesOut = byIndexFreePath(out);

        final List<String> findings = new ArrayList<>();
        for (final Map.Entry<String, List<String>> entry : valuesIn.entrySet()) {
            final String path = entry.getKey();
            if (WestAGeneratedCoverageTest.HOUSEKEEPING.matcher(path).find()) {
                continue;
            }
            if (WestAGeneratedCoverageTest.KNOWN_GAPS.contains(path)) {
                continue;
            }
            final List<String> outValues = valuesOut.get(path);
            if (outValues == null) {
                findings.add("    LOST      " + path + " = " + entry.getValue());
            } else if (!outValues.equals(entry.getValue())
                       && !WestAGeneratedCoverageTest.KNOWN_CHANGED.contains(path)) {
                findings.add("    CHANGED   " + path + "\n                in : " + entry.getValue()
                             + "\n                out: " + outValues);
            } else if (outValues.size() != entry.getValue().size()) {
                findings.add("    REGROUPED " + path + ": " + entry.getValue().size()
                             + " in, " + outValues.size() + " out");
            }
        }
        Assert.assertTrue(fixture + ": " + findings.size() + " round-trip finding(s):\n"
                          + String.join("\n", findings), findings.isEmpty());

        // only now, so the whole loss list above is visible first
        assertValidComposition(out);
    }

    /**
     * Values grouped by index-stripped path, as a sorted list per path — so three values collapsing to one
     * is visible. Keeping only the first value once hid exactly that.
     */
    private static Map<String, List<String>> byIndexFreePath(final JsonObject flat) {
        final Map<String, List<String>> grouped = new LinkedHashMap<>();
        flat.entrySet().forEach(e -> grouped
                .computeIfAbsent(e.getKey().replaceAll(":\\d+", ""), k -> new ArrayList<>())
                .add(e.getValue().toString()));
        final Map<String, List<String>> sorted = new TreeMap<>(grouped);
        sorted.values().forEach(java.util.Collections::sort);
        return sorted;
    }
}
