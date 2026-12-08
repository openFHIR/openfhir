package com.syntaric.openfhir.mapping.westa;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.nedap.archie.rm.composition.Composition;
import org.ehrbase.openehr.sdk.serialisation.flatencoding.std.marshal.FlatJsonMarshaller;
import org.hl7.fhir.r4.model.Bundle;
import org.junit.Assert;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Pattern;

/**
 * Coverage over the <em>generated</em> fixture (every element WEST.opt allows, populated by the EHRbase
 * example generator). Diffs the flat path set going in against the set coming back, and fails on any loss
 * not in {@link #KNOWN_GAPS}, any change not in {@link #KNOWN_CHANGED}, and on any listed entry that has
 * quietly started round-tripping — so the lists cannot drift from reality.
 * <p>
 * This list, not the README, is the authoritative record of what WEST-A does not carry.
 */
public class WestAGeneratedCoverageTest extends WestATestSupport {

    /** RM housekeeping with no FHIR equivalent; the engine deliberately does not attempt these. */
    static final Pattern HOUSEKEEPING = Pattern.compile(
            "/_uid"
            + "|/_guideline_id|/_work_flow_id"
            + "|/encoding|/language|/territory"
            + "|/composer|/subject|/_provider|_participation"
            + "|/context/_end_time|/context/end_time"
            + "|/context/location|/context/_health_care_facility|/context/health_care_facility"
            + "|/context/participations"
            + "|/category|/setting"
            + "|/_name"
            + "|/_feeder_audit|/_link"
            + "|/math_function|/width"
            + "|/narrative"
            + "|\\|formalism$");

    /** Every element WEST.opt allows that does not round-trip, each with its reason. Index-free paths. */
    static final Set<String> KNOWN_GAPS = new LinkedHashSet<>();

    /**
     * Paths that come back with a different value, each deliberate.
     */
    static final Set<String> KNOWN_CHANGED = new LinkedHashSet<>(Arrays.asList(
            // The DV_ORDINAL |ordinal is an integer in openEHR and reaches FHIR as component.valueInteger;
            // the flat encoding quotes it as a string on the way back ("3" vs 3). Same number, different
            // JSON literal — not a loss.
            "west/news2/national_early_warning_score_2_news2/respiration_rate|ordinal",
            "west/news2/national_early_warning_score_2_news2/spo_scale_1|ordinal",
            "west/news2/national_early_warning_score_2_news2/spo_scale_2|ordinal",
            "west/news2/national_early_warning_score_2_news2/air_or_oxygen|ordinal",
            "west/news2/national_early_warning_score_2_news2/systolic_blood_pressure|ordinal",
            "west/news2/national_early_warning_score_2_news2/pulse|ordinal",
            "west/news2/national_early_warning_score_2_news2/consciousness|ordinal",
            "west/news2/national_early_warning_score_2_news2/temperature|ordinal"
    ));

    @Test
    public void generatedFixtureIsCovered() {
        prepareWest();
        assertCoverage(WestATemplates.WEST_FLAT);
    }

    private void assertCoverage(final String fixture) {
        final Composition composition = unmarshalFlat(readResource(RESOURCES + fixture));
        // marshal back to flat first, so the flat encoding itself is not counted as loss
        final JsonObject in = new Gson().fromJson(
                new FlatJsonMarshaller().toFlatJson(composition, webTemplate), JsonObject.class);

        final Bundle bundle = toFhirBundle(composition);
        WestAFhirAssertions.assertFhirSide(fixture, bundle);

        final Map<String, String> normalisedIn = normalise(in);
        final Map<String, String> normalisedOut = normalise(backToOpenEhr(bundle));

        final List<String> lost = new ArrayList<>();
        final List<String> changed = new ArrayList<>();
        final Set<String> gapsStillOpen = new LinkedHashSet<>();
        int inScope = 0;

        for (final Map.Entry<String, String> entry : normalisedIn.entrySet()) {
            final String path = entry.getKey();
            if (HOUSEKEEPING.matcher(path).find()) {
                continue;
            }
            inScope++;
            final String outValue = normalisedOut.get(path);
            if (outValue == null) {
                if (KNOWN_GAPS.contains(path)) {
                    gapsStillOpen.add(path);
                } else {
                    lost.add("    LOST    " + path + " = " + entry.getValue());
                }
            } else if (!outValue.equals(entry.getValue()) && !KNOWN_CHANGED.contains(path)) {
                changed.add("    CHANGED " + path + "\n              in : " + entry.getValue()
                            + "\n              out: " + outValue);
            }
        }
        Assert.assertTrue(fixture + ": no in-scope path at all — the fixture or HOUSEKEEPING is wrong",
                          inScope > 0);

        final List<String> stale = new ArrayList<>();
        for (final String gap : KNOWN_GAPS) {
            if (!gapsStillOpen.contains(gap) && normalisedIn.containsKey(gap)) {
                stale.add("    CLOSED  " + gap);
            }
        }
        if (lost.isEmpty() && changed.isEmpty() && stale.isEmpty()) {
            return;
        }
        final StringBuilder message = new StringBuilder(fixture).append(":\n");
        if (!lost.isEmpty()) {
            message.append("  ").append(lost.size())
                   .append(" path(s) the OPT allows are not mapped and are not in KNOWN_GAPS:\n");
            lost.forEach(l -> message.append(l).append('\n'));
        }
        if (!changed.isEmpty()) {
            message.append("  ").append(changed.size()).append(" path(s) came back with a different value:\n");
            changed.forEach(c -> message.append(c).append('\n'));
        }
        if (!stale.isEmpty()) {
            message.append("  ").append(stale.size())
                   .append(" KNOWN_GAPS entr(ies) now round-trip — remove them:\n");
            stale.forEach(g -> message.append(g).append('\n'));
        }
        Assert.fail(message.toString());
    }

    /** Flat paths with repetition indices stripped, so {@code x:0/y:2} and {@code x:1/y:0} unify. */
    static Map<String, String> normalise(final JsonObject flat) {
        final Map<String, String> normalised = new TreeMap<>();
        flat.entrySet().forEach(e -> normalised.put(e.getKey().replaceAll(":\\d+", ""), e.getValue().toString()));
        return normalised;
    }
}
