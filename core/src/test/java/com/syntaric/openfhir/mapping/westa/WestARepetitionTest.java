package com.syntaric.openfhir.mapping.westa;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import org.hl7.fhir.r4.model.Bundle;
import org.hl7.fhir.r4.model.Observation;
import org.junit.Assert;
import org.junit.Test;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Arity and ownership for the one repeatable node in WEST.opt: the Dyspnea screening EVENT ({@code 0..*}).
 * <p>
 * Two independent properties, because they fail independently: <b>arity</b> (N events in, N Observations
 * out, N events back) and <b>ownership</b> (each event's own children return under that event, not under a
 * sibling). A mapping can get the count right and still regroup the children, which is the worse failure
 * and the one a value assertion cannot see.
 */
public class WestARepetitionTest extends WestATestSupport {

    private static final Pattern EVENT_INDEX = Pattern.compile("/any_event:(\\d+)/");

    @Test
    public void threeScreeningEventsStayThreeAndKeepTheirOwnChildren() {
        prepareWest();
        // The generated fixture carries three repetitions of the unbounded EVENT. Each event's symptom-name
        // elements are given distinct prose here, so a regrouping cannot hide behind identical values.
        final JsonObject flat = new Gson().fromJson(readResource(RESOURCES + WestATemplates.WEST_FLAT),
                                                    JsonObject.class);
        final JsonObject distinct = new JsonObject();
        flat.entrySet().forEach(e -> {
            final Matcher m = EVENT_INDEX.matcher(e.getKey());
            if (m.find() && e.getKey().endsWith("pulmonary_oedema")) {
                // prose only — never suffix a code or a DV_CODED_TEXT display, which the engine rebuilds
                distinct.addProperty(e.getKey(), "Pulmonary oedema event " + m.group(1));
            } else {
                distinct.add(e.getKey(), e.getValue());
            }
        });

        final Bundle bundle = toFhirBundle(unmarshalFlat(new Gson().toJson(distinct)));

        // arity, forward: one Observation per event
        final List<Observation> screenings = observationsWithCode(bundle, WestATemplates.DYSPNOEA_SCREENING);
        Assert.assertEquals("one screening Observation per event", 3, screenings.size());
        // and NEWS2 / triage are 0..1, so exactly one each — a stray extra would mean the entry parent
        // iterated something it should not
        Assert.assertEquals(1, observationsWithCode(bundle, WestATemplates.NEWS2_TOTAL).size());
        Assert.assertEquals(1, observationsWithCode(bundle, WestATemplates.TRIAGE).size());

        // ownership, forward: each Observation carries its own event's symptom name, not a sibling's
        final Set<String> names = new LinkedHashSet<>();
        for (final Observation screening : screenings) {
            names.add(requireComponent(screening, "pulmonary-oedema").getCode().getText());
        }
        Assert.assertEquals("each event's own symptom-name text must survive, undisplaced",
                            Set.of("Pulmonary oedema event 0",
                                   "Pulmonary oedema event 1",
                                   "Pulmonary oedema event 2"), names);

        // arity, return: three distinct event indices come back
        final JsonObject back = backToOpenEhr(bundle);
        final Set<String> indices = new LinkedHashSet<>();
        back.entrySet().forEach(e -> {
            final Matcher m = EVENT_INDEX.matcher(e.getKey());
            if (m.find()) {
                indices.add(m.group(1));
            }
        });
        Assert.assertEquals("three events in, three events back", Set.of("0", "1", "2"), indices);

        // ownership, return: event i keeps the name event i was sent with
        for (int i = 0; i < 3; i++) {
            final String path = "west/warning_symptoms/dyspnea/any_event:" + i
                                + "/pulmonary_oedema:0/pulmonary_oedema";
            Assert.assertTrue("missing " + path, back.has(path));
            Assert.assertEquals("event " + i + " returned another event's child",
                                "Pulmonary oedema event " + i, back.get(path).getAsString());
        }
        assertValidComposition(back);
    }

    @Test
    public void aSingleScreeningEventProducesASingleObservation() {
        prepareWest();
        // the hand-authored composition has exactly one event; the mapping must not invent repetitions
        final Bundle bundle = toFhirBundle(unmarshalFlat(
                readResource(WestATemplates.SYNTHETIC + "deteriorating_red.flat.json")));
        Assert.assertEquals(1, observationsWithCode(bundle, WestATemplates.DYSPNOEA_SCREENING).size());
    }
}
