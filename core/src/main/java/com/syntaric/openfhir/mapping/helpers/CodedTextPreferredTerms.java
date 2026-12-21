package com.syntaric.openfhir.mapping.helpers;

import static com.syntaric.openfhir.util.OpenFhirStringUtils.RECURRING_SYNTAX;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.nedap.archie.rm.composition.Composition;
import com.nedap.archie.rm.datatypes.CodePhrase;
import com.nedap.archie.rm.datavalues.DvCodedText;
import com.syntaric.openfhir.operations.MappingIssueCollector;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.TreeSet;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.ehrbase.openehr.sdk.serialisation.exception.MarshalException;
import org.ehrbase.openehr.sdk.serialisation.flatencoding.std.marshal.StdFromCompositionWalker;
import org.ehrbase.openehr.sdk.serialisation.jsonencoding.ArchieObjectMapperProvider;
import org.ehrbase.openehr.sdk.serialisation.walker.Context;
import org.ehrbase.openehr.sdk.webtemplate.model.WebTemplate;
import org.hl7.fhir.r4.model.Coding;

/**
 * Carries {@code DV_CODED_TEXT.defining_code.preferred_term} past the flat format.
 *
 * <p>FHIRConnect pairs a CodeableConcept's {@code coding.display} with {@code defining_code/preferred_term} and its
 * {@code text} with {@code value} (spec, DV_CODED_TEXT). The ehrbase SDK's flat format has no input for the preferred
 * term of a DV_CODED_TEXT: it reads and writes only {@code |code}, {@code |value}, {@code |terminology} and
 * {@code |formatting}, and rejects any other attribute.
 *
 * <ul>
 *     <li>FHIR to openEHR: an instance holds the terms of one mapping call, keyed by the coded text's flat path, next
 *     to (not in) the flat json the call builds. {@link #apply} sets them on the composition the flat json is
 *     unmarshalled to. A flat result does not carry them.</li>
 *     <li>openEHR to FHIR: {@link #toFlatJson} marshals a composition to the same flat json the SDK writes, plus the
 *     key {@code <coded text path>}{@link #FLAT_SUFFIX} for every coded text that has a preferred term. That flat
 *     json is the input of the openEHR to FHIR mapping (the mapping engine, and the custom mappings it hands values
 *     to); it is not returned to the caller of {@code ToFhir}.</li>
 * </ul>
 *
 * <p>A coded text is matched by its flat path, which the SDK's own walker builds. Nothing is kept between calls.
 */
@Slf4j
public final class CodedTextPreferredTerms {

    /** Attribute of a coded text's preferred term in the flat json {@link #toFlatJson} builds for openEHR to FHIR. */
    public static final String FLAT_ATTRIBUTE = "openfhir_preferred_term";
    public static final String FLAT_SUFFIX = "|" + FLAT_ATTRIBUTE;

    /** User data on a parsed defining-code Coding: the coded text's value, see {@link #codingDisplay}. */
    private static final String VALUE_USER_DATA = CodedTextPreferredTerms.class.getName() + ".value";

    /**
     * A preferred term, with the defining code it was given for ({@code |code} and {@code |terminology} as written)
     * and the number of the write that put it.
     */
    private record Term(String preferredTerm, String code, String terminology, long write) {
    }

    /** The defining codes of the held terms' coded texts in the flat json at one moment, see {@link #snapshot}. */
    public record Snapshot(long writes, Map<String, List<String>> definingCodes) {
    }

    /**
     * What {@link #apply} did: how many terms it set, and each term it could not set, with the reason.
     */
    public record Outcome(int applied, List<String> notApplied) {
    }

    private final TreeMap<String, Term> byPath = new TreeMap<>();
    private long writes;

    /**
     * Notes the coded text's value on the Coding parsed from its defining code. That Coding's display is the
     * preferred term (else the value), which is what a CodeableConcept target takes; a Coding target takes the value
     * (spec, DV_CODED_TEXT, Coding).
     */
    public static void setValue(final Coding coding, final String value) {
        if (coding != null && value != null) {
            coding.setUserData(VALUE_USER_DATA, value);
        }
    }

    /**
     * The display for a Coding target: the coded text's value when the coding is a defining code as parsed, else the
     * coding's own display (a term mapping's target, or a coding the terminology translation returned).
     */
    public static String codingDisplay(final Coding coding) {
        if (coding == null) {
            return null;
        }
        return coding.getUserData(VALUE_USER_DATA) instanceof String value ? value : coding.getDisplay();
    }

    /**
     * Holds the preferred term of the coded text at {@code path}, given for the defining code written there. A
     * blank term removes the one held, as the coded text written now has none.
     */
    public void put(final String path, final String preferredTerm, final String code, final String terminology) {
        writes++;
        if (StringUtils.isBlank(preferredTerm)) {
            byPath.remove(path);
            return;
        }
        byPath.put(path, new Term(preferredTerm, code, terminology, writes));
    }

    /** @return the preferred term held for the coded text at {@code path}, or null */
    public String get(final String path) {
        final Term term = byPath.get(path);
        return term == null ? null : term.preferredTerm();
    }

    public boolean isEmpty() {
        return byPath.isEmpty();
    }

    /**
     * Notes the defining code in the flat json of every coded text a term is held for that a write to
     * {@code writtenPath} can reach (the coded text at it or under it, e.g. a choice's {@code coded_text_value}), so
     * that {@link #clearOverwritten} can tell which were written over.
     */
    public Snapshot snapshot(final JsonObject flat, final String writtenPath) {
        if (byPath.isEmpty()) {
            return new Snapshot(writes, Map.of());
        }
        final String written = StringUtils.substringBefore(writtenPath.replace(RECURRING_SYNTAX, ":0"), "|");
        final Map<String, List<String>> definingCodes = new HashMap<>();
        byPath.subMap(written, true, written + Character.MAX_VALUE, true).keySet()
                .forEach(path -> definingCodes.put(path, definingCode(flat, path)));
        return new Snapshot(writes, definingCodes);
    }

    /**
     * Drops the term of each coded text whose defining code ({@code |code} or {@code |terminology}) was written
     * over since the snapshot, unless the write put a term of its own. The term belongs to the defining code, so a
     * write of the {@code |value} alone keeps it.
     */
    public void clearOverwritten(final JsonObject flat, final Snapshot before) {
        if (byPath.isEmpty() || before.definingCodes().isEmpty()) {
            return;
        }
        before.definingCodes().forEach((path, definingCode) -> {
            final Term term = byPath.get(path);
            if (term != null && term.write() <= before.writes() && !definingCode.equals(definingCode(flat, path))) {
                byPath.remove(path);
            }
        });
    }

    /**
     * Sets each held term on the defining code of its coded text in the composition unmarshalled from {@code flat}.
     *
     * <p>The SDK numbers repeated elements anew when it unmarshals: an index nothing was written to is left out and
     * the ones after it move up ({@code x:0}, {@code x:2} become {@code x:0}, {@code x:1}). A term's path is
     * renumbered the same way before it is looked up. A term is set only where the coded text still has the
     * defining code the term was given for.
     *
     * <p>A term whose coded text is no longer in {@code flat} (removed after it was written) is dropped silently:
     * there is nothing left to carry it. Every other term that cannot be set is reported as one warning.
     */
    public Outcome apply(final Composition composition, final WebTemplate webTemplate, final JsonObject flat,
                         final MappingIssueCollector issueCollector) {
        if (composition == null || byPath.isEmpty()) {
            return new Outcome(0, List.of());
        }
        final CodedTextWalker walker = new CodedTextWalker(false);
        walker.walk(composition, new LinkedHashMap<>(), webTemplate, null, webTemplate.getTemplateId());
        final Map<String, TreeSet<Integer>> indices = indicesInUse(flat);

        int applied = 0;
        final List<String> notApplied = new ArrayList<>();
        for (final Map.Entry<String, Term> entry : byPath.entrySet()) {
            final String path = entry.getKey();
            final Term term = entry.getValue();
            if (!flat.has(path + "|code")) {
                log.debug("The coded text at {} was removed from the flat json; its preferred term is dropped", path);
                continue;
            }
            final DvCodedText codedText = walker.codedTexts.get(withoutZeroIndices(renumber(path, indices)));
            final CodePhrase definingCode = codedText == null ? null : codedText.getDefiningCode();
            final String reason;
            if (definingCode == null) {
                reason = "the composition has no coded text there";
            } else if (!Objects.equals(term.code(), definingCode.getCodeString())) {
                reason = "its code is " + definingCode.getCodeString() + ", the term was given for " + term.code();
            } else if (term.terminology() != null && definingCode.getTerminologyId() != null
                    && !term.terminology().equals(definingCode.getTerminologyId().getValue())) {
                reason = "its terminology is " + definingCode.getTerminologyId().getValue()
                        + ", the term was given for " + term.terminology();
            } else {
                reason = null;
            }
            if (reason != null) {
                notApplied.add(path + " (" + reason + ")");
                continue;
            }
            definingCode.setPreferredTerm(term.preferredTerm());
            applied++;
        }
        if (!notApplied.isEmpty()) {
            final String warning = String.format("The preferred term (coding.display) of %d DV_CODED_TEXT(s) was not "
                                                         + "set: %s", notApplied.size(),
                                                 String.join("; ", notApplied));
            log.warn(warning);
            if (issueCollector != null) {
                issueCollector.addWarning(warning);
            }
        }
        return new Outcome(applied, notApplied);
    }

    /**
     * Marshals the composition to flat json, as {@code FlatJsonMarshaller} does, adding the key
     * {@code <coded text path>|openfhir_preferred_term} for every coded text whose defining code has a preferred
     * term.
     */
    public static String toFlatJson(final Composition composition, final WebTemplate webTemplate) {
        final Map<String, Object> flat = new LinkedHashMap<>();
        new CodedTextWalker(true).walk(composition, flat, webTemplate, null, webTemplate.getTemplateId());
        try {
            return ArchieObjectMapperProvider.getObjectMapper().writeValueAsString(flat);
        } catch (final JsonProcessingException e) {
            throw new MarshalException(e.getMessage(), e);
        }
    }

    private static List<String> definingCode(final JsonObject flat, final String path) {
        return List.of(asString(flat.get(path + "|code")), asString(flat.get(path + "|terminology")));
    }

    private static String asString(final JsonElement element) {
        return element == null || element.isJsonNull() ? "" : element.toString();
    }

    /**
     * For each repeatable element under each parent, the indices the flat json uses: the key of the group is the
     * parent's path as written, then the element's name. A segment without an index counts as index 0, as for the
     * SDK.
     */
    private static Map<String, TreeSet<Integer>> indicesInUse(final JsonObject flat) {
        final Map<String, TreeSet<Integer>> indices = new HashMap<>();
        for (final String key : flat.keySet()) {
            final int attribute = key.indexOf('|');
            final String path = attribute < 0 ? key : key.substring(0, attribute);
            final StringBuilder parent = new StringBuilder();
            for (final String segment : path.split("/")) {
                final int colon = indexColon(segment);
                final String name = colon < 0 ? segment : segment.substring(0, colon);
                final int index = colon < 0 ? 0 : Integer.parseInt(segment.substring(colon + 1));
                indices.computeIfAbsent(parent + name, k -> new TreeSet<>()).add(index);
                parent.append(segment).append('/');
            }
        }
        return indices;
    }

    /** The path with each index replaced by its rank among the indices in use for that element under its parent. */
    private static String renumber(final String path, final Map<String, TreeSet<Integer>> indices) {
        final StringBuilder parent = new StringBuilder();
        final StringBuilder renumbered = new StringBuilder();
        for (final String segment : path.split("/")) {
            if (!renumbered.isEmpty()) {
                renumbered.append('/');
            }
            final int colon = indexColon(segment);
            if (colon < 0) {
                renumbered.append(segment);
            } else {
                final String name = segment.substring(0, colon);
                final TreeSet<Integer> inUse = indices.get(parent + name);
                final int index = Integer.parseInt(segment.substring(colon + 1));
                renumbered.append(name).append(':').append(inUse == null ? index : inUse.headSet(index).size());
            }
            parent.append(segment).append('/');
        }
        return renumbered.toString();
    }

    /**
     * The path with every {@code :0} index left out: the SDK reads a segment without an index as index 0, so
     * {@code x:0} and {@code x} name the same element, whether {@code x} repeats or not.
     */
    private static String withoutZeroIndices(final String path) {
        final StringBuilder canonical = new StringBuilder();
        for (final String segment : path.split("/")) {
            if (!canonical.isEmpty()) {
                canonical.append('/');
            }
            final int colon = indexColon(segment);
            canonical.append(colon >= 0 && Integer.parseInt(segment.substring(colon + 1)) == 0
                                     ? segment.substring(0, colon) : segment);
        }
        return canonical.toString();
    }

    /** @return the position of the {@code :} before a segment's index, or -1 if it has none */
    private static int indexColon(final String segment) {
        final int colon = segment.lastIndexOf(':');
        if (colon <= 0 || colon == segment.length() - 1) {
            return -1;
        }
        for (int i = colon + 1; i < segment.length(); i++) {
            if (!Character.isDigit(segment.charAt(i))) {
                return -1;
            }
        }
        return colon;
    }

    /**
     * The SDK's flat marshalling walk, noting the flat path of every coded text it writes. (A term mapping's target
     * is a CODE_PHRASE, whose {@code |preferred_term} the flat format already carries.)
     */
    private static final class CodedTextWalker extends StdFromCompositionWalker {

        private final boolean addPreferredTerms;
        private final Map<String, DvCodedText> codedTexts = new HashMap<>();

        private CodedTextWalker(final boolean addPreferredTerms) {
            this.addPreferredTerms = addPreferredTerms;
        }

        @Override
        protected void preHandle(final Context<Map<String, Object>> context) {
            super.preHandle(context);
            if (visitChildren(context.getNodeDeque().peek()) || context.getFlatHelper().skip(context)
                    || !(context.getRmObjectDeque().peek() instanceof DvCodedText codedText)) {
                return;
            }
            final String path = context.getFlatHelper().buildNamePath(context, true);
            codedTexts.putIfAbsent(withoutZeroIndices(path), codedText);
            final String preferredTerm = codedText.getDefiningCode() == null ? null
                    : codedText.getDefiningCode().getPreferredTerm();
            if (addPreferredTerms && StringUtils.isNotEmpty(preferredTerm)) {
                context.getObjectDeque().peek().put(path + FLAT_SUFFIX, preferredTerm);
            }
        }
    }
}
