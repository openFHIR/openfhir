package com.syntaric.openfhir.util;

import com.google.gson.JsonObject;
import com.syntaric.openfhir.fc.FhirConnectConst;
import com.syntaric.openfhir.fc.schema.model.Condition;
import java.util.List;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;

/**
 * https://github.com/openFHIR/openfhir/issues/198
 * <p>
 * Narrowing by an openehrCondition must compare flat paths segment by segment: occurrence {@code :1} is not a prefix
 * of {@code :10}, and {@code status} is not a prefix of {@code status_reason}.
 */
public class OpenEhrConditionEvaluatorOccurrenceBoundaryTest {

    private static final int OCCURRENCES = 12;
    private static final String DIAGNOSE = "diagnose/diagnose:";

    private OpenEhrConditionEvaluator evaluator;

    @Before
    public void setUp() {
        evaluator = new OpenEhrConditionEvaluator(new OpenFhirStringUtils());
    }

    /** Only occurrence 1 has the status {@code active}; the others are {@code resolved}. */
    @Test
    public void oneOf_matchingOccurrenceOne_doesNotLetOccurrencesTenAndElevenThrough() {
        final JsonObject flat = new JsonObject();
        for (int i = 0; i < OCCURRENCES; i++) {
            flat.addProperty(DIAGNOSE + i + "/name|code", "code-" + i);
            flat.addProperty(DIAGNOSE + i + "/status|code", i == 1 ? "active" : "resolved");
        }

        final JsonObject narrowed = evaluator.splitByOpenEhrCondition(
                flat, condition(FhirConnectConst.CONDITION_OPERATOR_ONE_OF, "diagnose/diagnose[n]/status", "|code",
                                "active"));

        assertOnlyOccurrenceOneIsKept(narrowed);
    }

    /** Only occurrence 1 has no abatement. */
    @Test
    public void empty_matchingOccurrenceOne_doesNotLetOccurrencesTenAndElevenThrough() {
        final JsonObject flat = new JsonObject();
        for (int i = 0; i < OCCURRENCES; i++) {
            flat.addProperty(DIAGNOSE + i + "/name|code", "code-" + i);
            if (i != 1) {
                flat.addProperty(DIAGNOSE + i + "/abatement", "2022-02-03");
            }
        }

        final JsonObject narrowed = evaluator.splitByOpenEhrCondition(
                flat, condition(FhirConnectConst.CONDITION_OPERATOR_EMPTY, "diagnose/diagnose[n]", "abatement", null));

        assertOnlyOccurrenceOneIsKept(narrowed);
    }

    /** Only occurrence 1 has an abatement. */
    @Test
    public void notEmpty_matchingOccurrenceOne_doesNotLetOccurrencesTenAndElevenThrough() {
        final JsonObject flat = new JsonObject();
        for (int i = 0; i < OCCURRENCES; i++) {
            flat.addProperty(DIAGNOSE + i + "/name|code", "code-" + i);
            if (i == 1) {
                flat.addProperty(DIAGNOSE + i + "/abatement", "2022-02-03");
            }
        }

        final JsonObject narrowed = evaluator.splitByOpenEhrCondition(
                flat,
                condition(FhirConnectConst.CONDITION_OPERATOR_NOT_EMPTY, "diagnose/diagnose[n]", "abatement", null));

        assertOnlyOccurrenceOneIsKept(narrowed);
    }

    /** {@code status_reason} is another node than {@code status}: it must not make {@code status} "not empty". */
    @Test
    public void notEmpty_siblingWithLongerName_doesNotCountAsTheAttribute() {
        final JsonObject flat = new JsonObject();
        flat.addProperty(DIAGNOSE + "0/status", "active");
        flat.addProperty(DIAGNOSE + "1/status_reason", "unknown");

        final JsonObject narrowed = evaluator.splitByOpenEhrCondition(
                flat, condition(FhirConnectConst.CONDITION_OPERATOR_NOT_EMPTY, "diagnose/diagnose[n]", "status", null));

        Assert.assertTrue(narrowed.has(DIAGNOSE + "0/status"));
        Assert.assertFalse("occurrence 1 has a status_reason but no status", narrowed.has(DIAGNOSE + "1/status_reason"));
    }

    /** ... nor make {@code status} fail an "empty" condition. */
    @Test
    public void empty_siblingWithLongerName_doesNotCountAsTheAttribute() {
        final JsonObject flat = new JsonObject();
        flat.addProperty(DIAGNOSE + "0/status", "active");
        flat.addProperty(DIAGNOSE + "1/status_reason", "unknown");

        final JsonObject narrowed = evaluator.splitByOpenEhrCondition(
                flat, condition(FhirConnectConst.CONDITION_OPERATOR_EMPTY, "diagnose/diagnose[n]", "status", null));

        Assert.assertFalse(narrowed.has(DIAGNOSE + "0/status"));
        Assert.assertTrue("occurrence 1 has no status", narrowed.has(DIAGNOSE + "1/status_reason"));
    }

    /** A sibling of the recurring node is context, also when its name starts with the recurring node's. */
    @Test
    public void contextSiblingWithLongerName_isKept() {
        final JsonObject flat = new JsonObject();
        flat.addProperty("diagnose/context/start_time", "2022-02-03T04:05:06");
        flat.addProperty("diagnose/diagnose_extra/comment", "context");
        flat.addProperty(DIAGNOSE + "0/status|code", "active");
        flat.addProperty(DIAGNOSE + "1/status|code", "resolved");

        final JsonObject narrowed = evaluator.splitByOpenEhrCondition(
                flat, condition(FhirConnectConst.CONDITION_OPERATOR_ONE_OF, "diagnose/diagnose[n]/status", "|code",
                                "active"));

        Assert.assertTrue(narrowed.has("diagnose/context/start_time"));
        Assert.assertTrue("diagnose_extra is not an occurrence of diagnose",
                          narrowed.has("diagnose/diagnose_extra/comment"));
        Assert.assertTrue(narrowed.has(DIAGNOSE + "0/status|code"));
        Assert.assertFalse(narrowed.has(DIAGNOSE + "1/status|code"));
    }

    /** The group prefixes a condition narrows by are whole nodes: {@code status_reason} is no {@code status}. */
    @Test
    public void narrowingCriteria_siblingWithLongerName_isNoGroup() {
        final JsonObject flat = new JsonObject();
        flat.addProperty(DIAGNOSE + "0/status/code", "active");
        flat.addProperty(DIAGNOSE + "1/status_reason/code", "unknown");

        Assert.assertEquals(
                List.of(DIAGNOSE + "0/status"),
                evaluator.narrowingCriteria(
                        condition(FhirConnectConst.CONDITION_OPERATOR_EMPTY, "diagnose/diagnose[n]/status", "x", null),
                        flat));
    }

    private void assertOnlyOccurrenceOneIsKept(final JsonObject narrowed) {
        Assert.assertTrue("the matching occurrence must be kept", narrowed.has(DIAGNOSE + "1/name|code"));
        final List<String> others = narrowed.keySet().stream()
                .filter(key -> !key.startsWith(DIAGNOSE + "1/"))
                .toList();
        Assert.assertEquals("only occurrence 1 matches the condition", List.of(), others);
    }

    private Condition condition(final String operator, final String rootFlatPath, final String attributeFlatPath,
                                final String criteria) {
        final Condition condition = new Condition().withTargetRoot("$archetype").withOperator(operator);
        if (criteria != null) {
            condition.setCriterias(List.of(criteria));
        }
        condition.setTargetRootFlatPath(rootFlatPath);
        condition.getTargetAttributesFlatPath().add(attributeFlatPath);
        return condition;
    }
}
