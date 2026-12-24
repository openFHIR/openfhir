package com.syntaric.openfhir.mapping.toopenehr;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import ca.uhn.fhir.context.FhirContext;
import com.syntaric.openfhir.fc.schema.model.Condition;
import com.syntaric.openfhir.mapping.custommappings.CustomMappingRegistry;
import com.syntaric.openfhir.mapping.helpers.MappingHelper;
import java.util.List;
import org.hl7.fhir.r4.model.Base;
import org.hl7.fhir.r4.model.CodeableConcept;
import org.hl7.fhir.r4.model.Coding;
import org.hl7.fhir.r4.model.Observation;
import com.syntaric.openfhir.producers.FhirContextRegistry;
import com.syntaric.openfhir.util.NoOpPrePostOpenEhrPopulator;
import com.syntaric.openfhir.util.OpenEhrPopulator;
import com.syntaric.openfhir.util.OpenFhirMapperUtils;
import com.syntaric.openfhir.util.FhirConditionEvaluator;
import com.syntaric.openfhir.util.OpenFhirStringUtils;
import org.hl7.fhir.r4.hapi.fluentpath.FhirPathR4;
import ca.uhn.fhir.fhirpath.IFhirPath;
import org.junit.Before;
import org.junit.Test;

public class ToOpenEhrMappingEngineTest {

    private ToOpenEhrMappingEngine engine;

    @Before
    public void setUp() {
        final OpenFhirStringUtils stringUtils = new OpenFhirStringUtils();
        final OpenFhirMapperUtils mapperUtils = new OpenFhirMapperUtils();
        engine = new ToOpenEhrMappingEngine(
                new FhirContextRegistry(),
                stringUtils,
                new OpenEhrPopulator(mapperUtils, null,
                                     new NoOpPrePostOpenEhrPopulator(),
                                     stringUtils),
                mapperUtils, new ToOpenEhrNullFlavour(stringUtils,
                                                      null),
                new CustomMappingRegistry(),
                (section, context, elapsedMs) -> { /* no-op metrics in tests */ },
                new FhirConditionEvaluator(stringUtils));
    }

    // -------------------------------------------------------------------------
    // Case 1: no split path
    // -------------------------------------------------------------------------

    @Test
    public void noSplitPath_noRecurring_returnsPathUnchanged() {
        final MappingHelper h = helper(null, "growth_chart/body_weight/weight");
        assertEquals("growth_chart/body_weight/weight", engine.setIndexAccordingToHierarchy(h, 2));
    }

    @Test
    public void noSplitPath_singleRecurring_replacesLastWithIndex() {
        final MappingHelper h = helper(null, "growth_chart/body_weight/any_event[n]/weight");
        assertEquals("growth_chart/body_weight/any_event[n]/weight",
                     engine.setIndexAccordingToHierarchy(h, 3));
    }

    @Test
    public void noSplitPath_multipleRecurring_replacesOnlyLast() {
        final MappingHelper h = helper(null, "root[n]/child[n]/leaf");
        assertEquals("root[n]/child[n]/leaf", engine.setIndexAccordingToHierarchy(h, 1));
    }

    @Test
    public void noSplitPath_indexZero_producesZeroSuffix() {
        final MappingHelper h = helper(null, "root/event[n]/value");
        assertEquals("root/event[n]/value", engine.setIndexAccordingToHierarchy(h, 0));
    }

    // -------------------------------------------------------------------------
    // Case 2: split path set, path is OUTSIDE its hierarchy
    // -------------------------------------------------------------------------

    @Test
    public void outsideHierarchy_noRecurring_returnsPathUnchanged() {
        // fullPath shares no prefix with splitPath → outside hierarchy
        final MappingHelper h = helper(
                "growth_chart/body_weight/any_event[n]",
                "growth_chart/height_length/any_event/height");
        assertEquals("growth_chart/height_length/any_event/height",
                     engine.setIndexAccordingToHierarchy(h, 1));
    }

    @Test
    public void outsideHierarchy_withRecurring_replacesLast() {
        final MappingHelper h = helper(
                "growth_chart/body_weight/any_event[n]",
                "growth_chart/height_length/any_event[n]/height");
        assertEquals("growth_chart/height_length/any_event:2/height",
                     engine.setIndexAccordingToHierarchy(h, 2));
    }

    // -------------------------------------------------------------------------
    // Case 3: split path set, path is INSIDE its hierarchy
    // -------------------------------------------------------------------------

    @Test
    public void insideHierarchy_singleRecurringInSplitPath_indexedCorrectly() {
        final MappingHelper h = helper(
                "growth_chart/body_weight/any_event[n]",
                "growth_chart/body_weight/any_event[n]/weight");
        // last [n] in split path → :5; no remaining [n]
        assertEquals("growth_chart/body_weight/any_event:5",
                     engine.setIndexAccordingToHierarchy(h, 5));
    }

    @Test
    public void insideHierarchy_childPathBeyondSplitPath_indexedCorrectly() {
        // fullPath goes deeper than the split path — the result is the indexed
        // splitPath only (the caller uses replacePattern to merge it with the full path)
        final MappingHelper h = helper(
                "growth_chart/body_weight/any_event[n]",
                "growth_chart/body_weight/any_event[n]/state_of_dress");
        assertEquals("growth_chart/body_weight/any_event:0",
                     engine.setIndexAccordingToHierarchy(h, 0));
    }

    @Test
    public void insideHierarchy_outerRecurringCollapsedToZero() {
        // split path itself has a leading [n] that also needs to be resolved
        final MappingHelper h = helper(
                "root[n]/child[n]",
                "root[n]/child[n]/value");
        // replaceLastIndexOf on "root[n]/child[n]" with ":7" → "root[n]/child:7"
        // then remaining [n] → :0  ⇒ "root:0/child:7"
        assertEquals("root:0/child:7", engine.setIndexAccordingToHierarchy(h, 7));
    }

    @Test
    public void insideHierarchy_indexZero() {
        final MappingHelper h = helper(
                "medikamentenliste/aussage_zur_medikamenteneinnahme[n]",
                "medikamentenliste/aussage_zur_medikamenteneinnahme[n]/time");
        assertEquals("medikamentenliste/aussage_zur_medikamenteneinnahme:0",
                     engine.setIndexAccordingToHierarchy(h, 0));
    }

    @Test
    public void insideHierarchy_indexNonZero() {
        final MappingHelper h = helper(
                "medikamentenliste/aussage_zur_medikamenteneinnahme[n]",
                "medikamentenliste/aussage_zur_medikamenteneinnahme[n]/time");
        assertEquals("medikamentenliste/aussage_zur_medikamenteneinnahme:3",
                     engine.setIndexAccordingToHierarchy(h, 3));
    }

    @Test
    public void insideHierarchy_splitPathEqualsFullPath_indexedDirectly() {
        final MappingHelper h = helper(
                "growth_chart/body_mass_index/any_event[n]",
                "growth_chart/body_mass_index/any_event[n]");
        assertEquals("growth_chart/body_mass_index/any_event:2",
                     engine.setIndexAccordingToHierarchy(h, 2));
    }

    // -------------------------------------------------------------------------
    // fhirPreconditionPasses
    // -------------------------------------------------------------------------

    private final IFhirPath fhirPath = new FhirPathR4(FhirContext.forR4());

    private static Condition precondition(final List<String> targetAttributes, final String operator,
                                          final List<String> criterias) {
        final Condition condition = new Condition();
        condition.setTargetRoot("$resource");
        condition.setTargetAttributes(targetAttributes);
        condition.setOperator(operator);
        condition.setCriterias(criterias);
        return condition;
    }

    private static Observation codedObservation(final String... codes) {
        final Observation observation = new Observation();
        final CodeableConcept code = new CodeableConcept();
        for (final String c : codes) {
            code.addCoding(new Coding().setCode(c));
        }
        observation.setCode(code);
        return observation;
    }

    @Test
    public void preconditionPasses_containsSemantics() {
        final Observation observation = codedObservation("prefix-85354-9-suffix");

        // criteria matches as a SUBSTRING of the attribute value, not by equality
        assertTrue(engine.fhirPreconditionPasses(
                List.of(precondition(List.of("code.coding.code"), "one of", List.of("85354-9"))),
                observation, fhirPath, Base.class));

        assertFalse(engine.fhirPreconditionPasses(
                List.of(precondition(List.of("code.coding.code"), "one of", List.of("9999-9"))),
                observation, fhirPath, Base.class));
    }

    @Test
    public void preconditionPasses_negateTakenFromFirstCondition() {
        final Observation observation = codedObservation("85354-9");

        // "not of" on the first condition negates the (matching) result
        assertFalse(engine.fhirPreconditionPasses(
                List.of(precondition(List.of("code.coding.code"), "not of", List.of("85354-9"))),
                observation, fhirPath, Base.class));

        assertTrue(engine.fhirPreconditionPasses(
                List.of(precondition(List.of("code.coding.code"), "not of", List.of("9999-9"))),
                observation, fhirPath, Base.class));
    }

    @Test
    public void preconditionPasses_multiConditionAnd() {
        final Observation observation = codedObservation("85354-9");
        observation.setStatus(Observation.ObservationStatus.FINAL);

        assertTrue(engine.fhirPreconditionPasses(
                List.of(precondition(List.of("code.coding.code"), "one of", List.of("85354-9")),
                        precondition(List.of("status"), "one of", List.of("final"))),
                observation, fhirPath, Base.class));

        // second condition fails -> whole precondition fails (AND across conditions)
        assertFalse(engine.fhirPreconditionPasses(
                List.of(precondition(List.of("code.coding.code"), "one of", List.of("85354-9")),
                        precondition(List.of("status"), "one of", List.of("amended"))),
                observation, fhirPath, Base.class));

        // AND also holds across criterias of a single condition
        assertFalse(engine.fhirPreconditionPasses(
                List.of(precondition(List.of("code.coding.code"), "one of", List.of("85354-9", "9999-9"))),
                observation, fhirPath, Base.class));
    }

    @Test
    public void preconditionPasses_missingAttribute() {
        final Observation observation = codedObservation("85354-9");

        // attribute resolves to no value -> criteria cannot be contained -> fails
        assertFalse(engine.fhirPreconditionPasses(
                List.of(precondition(List.of("interpretation.coding.code"), "one of", List.of("85354-9"))),
                observation, fhirPath, Base.class));

        // multiple targetAttributes are OR-implied: passes when ANY attribute contains the criteria
        assertTrue(engine.fhirPreconditionPasses(
                List.of(precondition(List.of("interpretation.coding.code", "code.coding.code"), "one of",
                        List.of("85354-9"))),
                observation, fhirPath, Base.class));
    }

    // -------------------------------------------------------------------------
    // helpers
    // -------------------------------------------------------------------------

    private static MappingHelper helper(final String splitPath, final String fullFlatPath) {
        final MappingHelper h = new MappingHelper();
        h.setOpenEhrHierarchySplitFlatPath(splitPath);
        h.setFullOpenEhrFlatPath(fullFlatPath);
        return h;
    }

    /** A sibling of the split node whose name starts with the split node's is outside the hierarchy. */
    @Test
    public void outsideHierarchy_siblingWithLongerName_isNotIndexedAsTheSplitNode() {
        final MappingHelper h = helper("report/problem[n]", "report/problem_extra[n]/status");
        assertEquals("report/problem_extra:2/status", engine.setIndexAccordingToHierarchy(h, 2));
    }

    /** A child below another node than its parent keeps its own path, also when the names start alike. */
    @Test
    public void fixAllChildren_siblingWithLongerName_keepsItsOwnSegment() {
        final MappingHelper child = helper(null, "diagnose/diagnose[n]/status2");
        engine.fixAllChildrenRecurringElements(child, "diagnose/diagnose:1/status");
        assertEquals("diagnose/diagnose:1/status2", child.getFullOpenEhrFlatPath());
    }

    /**
     * A repeating node beside the split node, below an ancestor that repeats as well, takes the item's index as a node
     * outside the hierarchy does; without it every item would be written to {@code request:0}.
     */
    @Test
    public void besideHierarchy_repeatingSiblingBelowRepeatingAncestor_isIndexedByItem() {
        for (int item = 0; item < 3; item++) {
            final MappingHelper h = helper("report/lab[n]/any_event[n]", "report/lab[n]/request[n]/id");
            assertEquals("report/lab:0/request:" + item + "/id",
                         engine.indexFullPath(h, engine.setIndexAccordingToHierarchy(h, item), item));
        }
    }

    @Test
    public void insideHierarchy_repeatingNodeBelowTheSplitNode_keepsItsMarker() {
        final MappingHelper h = helper("report/lab[n]/any_event[n]", "report/lab[n]/any_event[n]/analyte[n]/name");
        assertEquals("report/lab:0/any_event:2/analyte[n]/name",
                     engine.indexFullPath(h, engine.setIndexAccordingToHierarchy(h, 2), 2));
    }

    @Test
    public void besideHierarchy_nonRepeatingSibling_isNotIndexed() {
        final MappingHelper h = helper("report/lab[n]/any_event[n]", "report/lab[n]/status");
        assertEquals("report/lab:0/status", engine.indexFullPath(h, engine.setIndexAccordingToHierarchy(h, 2), 2));
    }

    /**
     * When the split node itself doesn't repeat, the item index is on the ancestor both share: the sibling's own marker
     * is left for the results of this one item.
     */
    @Test
    public void besideHierarchy_itemIndexIsOnTheSharedAncestor_siblingKeepsItsMarker() {
        final MappingHelper h = helper("report/lab[n]/any_event", "report/lab[n]/specimen[n]/id");
        assertEquals("report/lab:1/specimen[n]/id",
                     engine.indexFullPath(h, engine.setIndexAccordingToHierarchy(h, 1), 1));
    }

    /** Outside the hierarchy the path has its item index already; what is left is not indexed a second time. */
    @Test
    public void outsideHierarchy_itemIndexIsGivenOnce() {
        final MappingHelper h = helper("report/lab[n]/any_event[n]", "report/order[n]/item[n]/id");
        assertEquals("report/order[n]/item:1/id",
                     engine.indexFullPath(h, engine.setIndexAccordingToHierarchy(h, 1), 1));
    }
}
