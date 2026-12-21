package com.syntaric.openfhir.mapping.helpers;

import com.syntaric.openfhir.fc.FhirConnectConst;
import com.syntaric.openfhir.terminology.OfCoding;
import com.syntaric.openfhir.util.OpenFhirStringUtils;
import lombok.RequiredArgsConstructor;
import org.apache.commons.lang3.StringUtils;
import org.ehrbase.openehr.sdk.webtemplate.model.WebTemplate;
import org.ehrbase.openehr.sdk.webtemplate.model.WebTemplateNode;
import org.springframework.stereotype.Component;

import java.util.*;

import static com.syntaric.openfhir.fc.FhirConnectConst.OPENEHR_INVALID_PATH_RM_TYPES;
import static com.syntaric.openfhir.fc.FhirConnectConst.OPENEHR_UNDERSCORABLES;
import static com.syntaric.openfhir.util.OpenFhirStringUtils.RECURRING_SYNTAX;

/**
 * Converts an AQL-style openEHR path (as stored on a MappingHelper) into the simplified flat path
 * used in flat JSON (EHRbase FLAT format), and detects the RM type of the leaf node.
 */
@Component
@RequiredArgsConstructor
public class AqlToFlatPathConverter {

    /**
     * Result of converting an AQL path to a flat path.
     *
     * @param flatPath          the flat JSON path, e.g. {@code growth_chart/body_weight/any_event[n]/weight}; when
     *                          {@code unresolvedSegment} is set, only the prefix that was resolved
     * @param rmType            the detected RM type of the leaf node, or {@code null} if not resolved
     * @param valid             {@code false} when no RM type was resolved for the path (also the case for
     *                          CLUSTER / slot / bare archetype paths) or when {@code unresolvedSegment} is set
     * @param unresolvedSegment the AQL segment addressing an archetype node (e.g. {@code items[at0004]}) that
     *                          does not exist in the template below the node matched before it; {@code null}
     *                          when every such segment was found. A trailing RM attribute ({@code value},
     *                          {@code defining_code/code_string} ...) has no template node and is not reported
     * @param node              the template node the path ends at, null when it ends at none
     */
    public record Result(String flatPath, String rmType, boolean valid, List<String> possibleTypes,
                         List<OfCoding> availableCodings, String unresolvedSegment, WebTemplateNode node) {

    }

    public record WalkSegmentsResult(String rmType, List<String> possibleRmTypes, List<OfCoding> availableCodings,
                                     String unresolvedSegment, WebTemplateNode node) {

    }

    /** The step {@link #splitPath} returns for an empty step ({@code //}); it addresses no node. */
    static final String DOUBLE_SLASH = "//";

    private final OpenFhirStringUtils openFhirStringUtils;

    /**
     * Converts the {@code fullOpenEhrPath} stored on a {@link MappingHelper} to a flat path,
     * also setting {@link MappingHelper#setFullOpenEhrFlatPath}, {@link MappingHelper#setDetectedType} and
     * {@link MappingHelper#setOpenEhrPathUnresolved} as a side effect.
     */
    public Result convert(final MappingHelper mappingHelper, final WebTemplate webTemplate, final Boolean isManualCodedText) {
        final Result pinned = convertAttribute(mappingHelper, webTemplate);
        if (pinned != null) {
            return pinned;
        }
        // a pipe no data value type has (|function of a participation) is passed on as written, after the node;
        // a path with '//' is converted as written, which reports it
        final RmAttributePins.PathPipe pathPipe = containsDoubleSlash(mappingHelper.getFullOpenEhrPath())
                ? null
                : RmAttributePins.pathPipe(mappingHelper.getFullOpenEhrPath());
        final Result result = convert(pathPipe == null ? mappingHelper.getFullOpenEhrPath() : pathPipe.path(),
                                      webTemplate);
        final String flatPath = result.flatPath();
        mappingHelper.setFullOpenEhrFlatPath(flatPath);
        mappingHelper.setOpenEhrNodeRmType(result.node() == null ? null : result.node().getRmType());
        mappingHelper.setOpenEhrPathUnresolved(result.unresolvedSegment() != null);

        mappingHelper.setFullOpenEhrFlatPathWithMatchingRegex(toMatchingRegex(flatPath));

        if(mappingHelper.getPossibleRmTypes() == null) {
            mappingHelper.setPossibleRmTypes(result.possibleTypes());

            final List<String> possibleRmTypes = mappingHelper.getPossibleRmTypes();
            if (shouldAddManualCodedText(possibleRmTypes, isManualCodedText)) {
                mappingHelper.setPossibleRmTypes(List.of(FhirConnectConst.DV_CODED_TEXT));
            }
        }


        mappingHelper.setAvailableCodings(result.availableCodings());

        mappingHelper.setFlatPathPipeSuffix(pathPipe == null ? "" : "|" + pathPipe.pipe());

        // if multiple rm types are here and children are really only manual mappings,
        // then rm types need to be propagated on
        if (mappingHelper.getChildren() != null) {
            boolean childrenAreManuals = mappingHelper.getChildren().stream().allMatch(ch -> ch.getManualOpenEhrValue() != null);
            if(childrenAreManuals) {
                mappingHelper.getChildren().forEach(ch -> ch.setPossibleRmTypes(mappingHelper.getPossibleRmTypes()));
            }
        }

        return result;
    }

    /**
     * An attribute of a data value a path ends in, resolved against the template.
     *
     * @param attribute         the attribute, null when the path addresses one the holder's types do not have
     *                          ({@code items[at0004]/value/magnitude} on a coded text); for a holder the template
     *                          does not have, whichever data value type's attribute it is spelled like
     * @param flatPath          the flat path of the node holding the attribute, with the type segment of a choice
     *                          element ({@code .../quantity_value}); the attribute's pipe goes on it
     * @param aqlPath           the attribute's strict AQL path ({@code .../items[at0130]/value/defining_code/code_string})
     * @param holder            the holder's own conversion
     * @param availableCodings  the codes the template allows the attribute's data value
     * @param unresolvedSegment what of the path does not exist: the holder, or the attribute when {@code attribute}
     *                          is null; null when it all exists
     */
    record AttributeResult(RmAttributePins.Attribute attribute, String flatPath, String aqlPath, Result holder,
                           List<OfCoding> availableCodings, String unresolvedSegment) {

        /** The flat key below {@code flatPath} the attribute is: its pipe, or nothing for the node itself. */
        String pipe() {
            return attribute.isElementItself() ? "" : "|" + attribute.flatAttribute();
        }
    }

    /**
     * The attribute of a data value {@code path} ends in, in any of its spellings (see {@link RmAttributePins}):
     * {@code items[at0004]/value/magnitude}, {@code items[at0130]/defining_code/code_string},
     * {@code null_flavour/value}, {@code items[at0130]/|code} ...
     *
     * <p>An attribute several of a choice element's types have ({@code value}, {@code magnitude} ...) is that of the
     * types {@code preferredType} (the mapping's {@code with.type}) names, when it names some of them; otherwise the
     * first type, in template order, that has it.
     *
     * @return null when the path ends in no attribute or (spelled any other way than strict AQL) none of the
     * holder's types has it: the path is then an ordinary one. A path through an ELEMENT's value whose types do not
     * have the attribute, or whose holder is not in the template, does not exist: see
     * {@link AttributeResult#unresolvedSegment()}.
     */
    AttributeResult resolveAttribute(final String path, final String preferredType, final WebTemplate webTemplate) {
        // splitting off the attribute would turn a '//' before it into a trailing '/'; the path is an ordinary one
        if (webTemplate == null || containsDoubleSlash(path)) {
            return null;
        }
        for (final RmAttributePins.Pin pin : RmAttributePins.parse(path)) {
            final Result holder = convert(pin.holderPath(), webTemplate);
            if (holder.unresolvedSegment() != null) {
                // the path does not exist, but still names its attribute (for AQL, which does not need the template)
                final RmAttributePins.Attribute anyTypes = pin.pipe() == null
                        ? RmAttributePins.anyTypes(pin.rmPath())
                        : null;
                if (anyTypes == null) {
                    return null;
                }
                final boolean element = pin.throughValue() || pin.holderPath().endsWith("]");
                return new AttributeResult(anyTypes, holder.flatPath(),
                                           RmAttributePins.aqlPath(pin.holderPath(), element, anyTypes), holder,
                                           null, holder.unresolvedSegment());
            }
            final boolean holderIsElement = FhirConnectConst.ELEMENT.equals(holder.rmType());
            final List<String> types = holderIsElement ? holder.possibleTypes()
                    : holder.rmType() == null ? null : List.of(holder.rmType());
            if (types == null || types.isEmpty()) {
                continue;
            }
            final List<String> candidates = RmTypes.preferred(types, preferredType);
            final RmAttributePins.Attribute attribute = RmAttributePins.resolve(pin, holderIsElement, candidates);
            if (attribute == null) {
                if (pin.throughValue() && holderIsElement) {
                    return new AttributeResult(null, holder.flatPath(), null, holder, holder.availableCodings(),
                                               "value/" + pin.rmPath());
                }
                continue;
            }
            final String typeSegment = holderIsElement
                    ? RmAttributePins.typeSegment(types, attribute.rmType())
                    : null;
            final String flatPath = typeSegment == null ? holder.flatPath() : holder.flatPath() + "/" + typeSegment;
            return new AttributeResult(attribute, flatPath,
                                       RmAttributePins.aqlPath(pin.holderPath(), holderIsElement, attribute),
                                       holder, dataValueCodings(holder.node(), holderIsElement, attribute.rmType()),
                                       null);
        }
        return null;
    }

    /**
     * The codes the template allows a data value of {@code rmType}: on the holder, or on the ELEMENT's value of that
     * type, and the nodes below it ({@code defining_code}).
     */
    private static List<OfCoding> dataValueCodings(final WebTemplateNode holder, final boolean holderIsElement,
                                                   final String rmType) {
        if (holder == null) {
            return null;
        }
        final List<WebTemplateNode> values = holderIsElement
                ? holder.getChildren().stream()
                .filter(c -> rmType.equals(c.getRmType())
                        && ("value".equals(c.getId()) || c.getId().endsWith("_value")))
                .toList()
                : List.of(holder);
        final List<WebTemplateNode> nodes = new ArrayList<>(values);
        values.forEach(v -> collectAll(v.getChildren(), nodes));
        return nodes.stream()
                .flatMap(n -> getPossibleCodings(n).stream())
                .distinct()
                .toList();
    }

    /**
     * A mapping on an attribute of a data value: the helper maps the holder's flat path and that attribute's pipe
     * ({@code |magnitude}), or the node itself where the attribute is the whole value in the flat format
     * ({@code value} of a DV_TEXT).
     *
     * @return null when the path is an ordinary one, see {@link #resolveAttribute}
     */
    private Result convertAttribute(final MappingHelper mappingHelper, final WebTemplate webTemplate) {
        final AttributeResult resolved = resolveAttribute(mappingHelper.getFullOpenEhrPath(),
                                                          mappingHelper.getHardcodedType(), webTemplate);
        if (resolved == null) {
            return null;
        }
        final String flatPath = resolved.flatPath();
        mappingHelper.setFullOpenEhrFlatPath(flatPath);
        final WebTemplateNode holderNode = resolved.holder().node();
        mappingHelper.setOpenEhrNodeRmType(holderNode == null ? null : holderNode.getRmType());
        mappingHelper.setFullOpenEhrFlatPathWithMatchingRegex(toMatchingRegex(flatPath));
        mappingHelper.setAvailableCodings(resolved.availableCodings());
        mappingHelper.setOpenEhrPathUnresolved(resolved.unresolvedSegment() != null);
        final RmAttributePins.Attribute attribute = resolved.attribute();
        if (attribute == null) {
            return new Result(flatPath, null, false, List.of(), resolved.availableCodings(),
                              resolved.unresolvedSegment(), resolved.holder().node());
        }
        // a pipe attribute takes the value as is, whatever the node's type; the node itself has the type
        final String rmType = attribute.isElementItself() ? attribute.rmType() : FhirConnectConst.ELEMENT;
        if (mappingHelper.getPossibleRmTypes() == null) {
            mappingHelper.setPossibleRmTypes(List.of(rmType));
        }
        mappingHelper.setFlatPathPipeSuffix(resolved.pipe());
        mappingHelper.setPinnedAttribute(attribute);
        mappingHelper.setPinnedAqlPath(resolved.aqlPath());
        final boolean valid = resolved.unresolvedSegment() == null;
        return new Result(flatPath, valid ? rmType : null, valid, List.of(rmType), resolved.availableCodings(),
                          resolved.unresolvedSegment(), resolved.holder().node());
    }

    private boolean shouldAddManualCodedText(final List<String> possibleRmTypes,
                                             final Boolean isManualCodedText) {
        if (isManualCodedText == null || !isManualCodedText) {
            return false;
        }
        if (possibleRmTypes == null || possibleRmTypes.isEmpty()) {
            return true;
        }
        return !possibleRmTypes.contains(FhirConnectConst.DV_CODED_TEXT)
                && !possibleRmTypes.contains(FhirConnectConst.CODE_PHRASE)
                && !possibleRmTypes.contains(FhirConnectConst.ELEMENT)
                && !possibleRmTypes.contains(FhirConnectConst.OPENEHR_TYPE_CLUSTER);
    }

    /**
     * Derives the regex-matching form of a flat path by stripping {@code [n]} occurrence markers
     * and then applying {@link OpenFhirStringUtils#addRegexPatternToSimplifiedFlatFormat}.
     */
    public String toMatchingRegex(final String flatPath) {
        if (StringUtils.isBlank(flatPath)) {
            return flatPath;
        }
        final String withoutN = flatPath.replace(RECURRING_SYNTAX, "");
        return openFhirStringUtils.addRegexPatternToSimplifiedFlatFormat(withoutN);
    }

    /**
     * Converts an AQL-style openEHR path to a simplified flat path.
     *
     * @param aqlPath     full AQL path, e.g.
     *                    {@code openEHR-EHR-OBSERVATION.body_weight.v2/data[at0002]/events[at0003]/data[at0001]/items[at0004]}
     * @param webTemplate the parsed OPT web template to walk
     * @return conversion result with flat path, detected type, and validity flag
     */
    public Result convert(final String aqlPath, final WebTemplate webTemplate) {
        if (StringUtils.isBlank(aqlPath)) {
            return new Result(aqlPath, null, false, null, null, null, null);
        }

        // $composition paths: strip the $composition prefix and walk the remaining segments through the web template
        if (aqlPath.startsWith(FhirConnectConst.OPENEHR_COMPOSITION_FC)) {
            return convertCompositionPath(aqlPath, webTemplate);
        }

        // The first segment is the archetype id (e.g. openEHR-EHR-OBSERVATION.body_weight.v2).
        // It is not in the web-template tree — the tree's direct children already represent archetypes.
        final int firstSlash = aqlPath.indexOf("/");
        final String archetypeId = firstSlash < 0 ? aqlPath : aqlPath.substring(0, firstSlash);
        // split from the slash on, so a '//' right after the archetype id is seen too
        final String[] segments = firstSlash < 0 ? new String[0] : splitPath(aqlPath.substring(firstSlash));

        final WebTemplateNode tree = webTemplate.getTree();
        final StringJoiner flat = new StringJoiner("/");

        // Find the composition-level node for this archetype (e.g. id="body_weight").
        // It contributes the first flat segment even though it is absent from the AQL segments.
        final WebTemplateNode archetypeRoot = tree.getChildren().stream()
                .filter(n -> n.getAqlPath(true).contains("[" + archetypeId + "]")
                        || n.getAqlPath(false).contains("[" + archetypeId + "]"))
                .findFirst().orElse(null);

        if (archetypeRoot == null) {
            // Archetype not found in this template — return as-is (invalid)
            final String flatPath = firstSlash < 0 ? aqlPath : tree.getId() + "/" + String.join("/", segments);
            return new Result(fixFlatPath(flatPath), null, false,
                    null, null, null, null);
        }

        flat.add(archetypeRoot.isMulti() ? flatId(archetypeRoot) + RECURRING_SYNTAX : flatId(archetypeRoot));

        final WalkSegmentsResult result = walkSegments(archetypeRoot, segments, flat);

        final String flatPath = removeStructuralSegments(tree.getId() + "/" + flat);
        final String amendedFlatPath = fixFlatPath(flatPath);
        // Valid when every archetype node of the path exists in the template and an rmType was resolved
        final boolean valid = result.unresolvedSegment() == null && !result.possibleRmTypes().isEmpty();

        return new Result(amendedFlatPath, valid ? result.rmType() : null, valid, result.possibleRmTypes(),
                result.availableCodings(), result.unresolvedSegment(), result.node());
    }

    private String fixFlatPath(final String flatPath) {
        if (flatPath != null && flatPath.contains("other_participations")) {
            return flatPath.replace("other_participations", "_other_participation");
        }
        return flatPath;
    }

    // -----------------------------------------------------------------------------------------------------------------
    // $composition path handling
    // -----------------------------------------------------------------------------------------------------------------

    /**
     * Handles paths starting with {@code $composition/} by stripping the prefix and walking the
     * remaining AQL segments through the web template tree from the composition root.
     */
    private Result convertCompositionPath(final String aqlPath, final WebTemplate webTemplate) {
        final String suffix = aqlPath.substring(FhirConnectConst.OPENEHR_COMPOSITION_FC.length());
        if (suffix.isEmpty()) {
            return new Result(webTemplate.getTree().getId(), null, true, null, null, null, webTemplate.getTree());
        }

        final String[] segments = splitPath(suffix);

        final WebTemplateNode tree = webTemplate.getTree();
        final StringJoiner flat = new StringJoiner("/");

        final WalkSegmentsResult walkResult = walkSegments(tree, segments, flat);

        final String flatPath = removeStructuralSegments(tree.getId() + (flat.length() > 0 ? "/" + flat : ""));
        final String amendedFlatPath = fixFlatPath(flatPath);
        final boolean valid = walkResult.unresolvedSegment() == null
                && walkResult.possibleRmTypes() != null && !walkResult.possibleRmTypes().isEmpty();
        return new Result(amendedFlatPath, valid ? walkResult.rmType() : null, valid, walkResult.possibleRmTypes(),
                walkResult.availableCodings(), walkResult.unresolvedSegment(), walkResult.node());
    }

    /**
     * Whether {@code path} has an empty step: two {@code /} in a row outside a predicate. FHIRConnect openEHR paths
     * are child steps separated by a single {@code /}; {@code //} is no step (see {@link #splitPath}).
     */
    public static boolean containsDoubleSlash(final String path) {
        return Arrays.asList(splitPath(path)).contains(DOUBLE_SLASH);
    }

    /**
     * The steps of an openEHR path, split on the {@code /} outside predicates. A leading (or trailing) {@code /}
     * adds no step; an empty step between two {@code /} is returned as {@link #DOUBLE_SLASH}, which no node matches.
     */
    static String[] splitPath(final String path) {

        final List<String> result = new ArrayList<>();

        if (path == null || path.isEmpty()) {
            return new String[]{};
        }

        final StringBuilder current = new StringBuilder();
        int bracketDepth = 0;
        boolean afterSlash = false;

        for (int i = 0; i < path.length(); i++) {

            final char c = path.charAt(i);

            if (c == '[') {
                bracketDepth++;
                current.append(c);
            } else if (c == ']') {
                bracketDepth--;
                current.append(c);
            } else if (c == '/' && bracketDepth == 0) {

                if (!current.isEmpty()) {
                    result.add(current.toString());
                    current.setLength(0);
                } else if (afterSlash) {
                    result.add(DOUBLE_SLASH);
                }
                afterSlash = true;
                continue;

            } else {
                current.append(c);
            }
            afterSlash = false;
        }

        if (!current.isEmpty()) {
            result.add(current.toString());
        }

        return result.toArray(new String[0]);
    }

    // -----------------------------------------------------------------------------------------------------------------
    // Core walk
    // -----------------------------------------------------------------------------------------------------------------

    /**
     * Iterates over the AQL {@code segments}, finding each one as a child step of the node matched before it
     * ({@code root} for the first one): the node whose absolute AQL path is that node's AQL path followed by
     * {@code "/" + segment}. A path does not skip levels; see {@link #findNode}.
     *
     * @return the resolved RM type of the leaf node ({@code null} if unresolved), and the segment that
     * addresses an archetype node missing from the template, if any
     */
    private WalkSegmentsResult walkSegments(final WebTemplateNode root,
                                            final String[] segments,
                                            final StringJoiner flat) {
        // every node below root, collected only for an RM attribute segment that is not a child step
        final Subtree rootSubtree = new Subtree(root);
        WebTemplateNode lastFound = null;
        String rmType = null;

        for (final String rawSegment : segments) {
            final String segment = rawSegment.replace("*", "/");

            if (StringUtils.isEmpty(rawSegment)) {
                continue;
            }

            if (DOUBLE_SLASH.equals(rawSegment)) {
                // an empty step addresses no node; '//' is not read as '/'
                return new WalkSegmentsResult(null, Collections.emptyList(), null, DOUBLE_SLASH, null);
            }

            if (segment.startsWith("_")) {
                // Pre-formatted flat token — pass through unchanged
                flat.add(segment);
                continue;
            }

            final WebTemplateNode found = lastFound == null
                    ? findNode(rootSubtree, segment, root, true)
                    : findNode(rootSubtree, segment, lastFound, false);
            if (found == null) {
                if (addressesArchetypeNode(segment)) {
                    // The segment addresses an archetype node (items[at0004], items[openEHR-EHR-CLUSTER.x.v1])
                    // that is not in the template below the node matched so far: the path does not exist.
                    return new WalkSegmentsResult(null, Collections.emptyList(), null, segment, null);
                }
                // An RM attribute tail has no template node: one of a data value is resolved before the walk (see
                // resolveAttribute), any other (a participation's function ...) stays on the node it belongs to
                return new WalkSegmentsResult(rmType,
                        Collections.singletonList(rmType),
                        getPossibleCodings(lastFound), null, null);
            }

            lastFound = found;

            // Multi-occurrence nodes always produce a flat segment (e.g. any_event[n]).
            // Non-multi structural types (HISTORY, ITEM_TREE, etc.) are skipped here and
            // removed later by removeStructuralSegments; lastFound is still updated so the
            // next segment is scoped correctly.
            if (found.isMulti()) {
                flat.add(found.getId() + RECURRING_SYNTAX);
            } else if (!OPENEHR_INVALID_PATH_RM_TYPES.contains(found.getRmType())) {
                flat.add(flatId(found));
            }

            rmType = found.getRmType();
        }

        // After all segments, check children of the leaf for auto-appended value sub-paths and type refinement
        final List<String> possibleTypes = new ArrayList<>();
        final List<OfCoding> possibleCodings = new ArrayList<>();
        if (lastFound != null) {
            if (rmType != null &&
                    !FhirConnectConst.ELEMENT.equals(rmType)
                    && !FhirConnectConst.OPENEHR_TYPE_CLUSTER.equals(rmType)) {
                possibleTypes.add(rmType);
            }
            possibleTypes.addAll(getPossibleType(lastFound.getChildren(), rmType));
            possibleCodings.addAll(getPossibleCodings(lastFound));
        }

        return new WalkSegmentsResult(rmType,
                possibleTypes.stream().distinct().toList(),
                possibleCodings, null, lastFound);
    }

    /**
     * Finds the web-template node {@code segment} addresses as a child step of {@code parent}: the child of
     * {@code parent} whose absolute AQL path is {@code parent}'s followed by {@code "/" + segment} (compared with and
     * without name predicates). Of several such children, the first step of a path takes the first in template order,
     * a later step the one with the shortest AQL path. A segment that addresses an archetype node (it carries a node
     * predicate, e.g. {@code items[at0004]}) matches nothing else: neither a deeper descendant of {@code parent} nor a
     * same-named node elsewhere in the template is the node the path addresses. An RM attribute segment
     * ({@code time}, {@code null_flavour} ...) is often not modelled below its parent in the web template, so it falls
     * back to a same-named node, which carries its RM type: the most direct one below {@code parent}, else the first
     * one below the root of the walk.
     */
    private static WebTemplateNode findNode(final Subtree rootSubtree,
                                            final String segment,
                                            final WebTemplateNode parent,
                                            final boolean firstStep) {
        final ChildStep step = new ChildStep(parent, segment);
        final Comparator<WebTemplateNode> shortestAqlPath = Comparator.comparingInt(n -> n.getAqlPath(true).length());
        final List<WebTemplateNode> children = parent.getChildren().stream().filter(step::isAddressedBy).toList();
        final WebTemplateNode child = firstStep
                ? children.stream().findFirst().orElse(null)
                : children.stream().min(shortestAqlPath).orElse(null);
        if (child != null || addressesArchetypeNode(segment)) {
            return child;
        }
        final String suffix = "/" + segment;
        if (!firstStep) {
            final List<WebTemplateNode> parentSubtree = new ArrayList<>();
            collectAll(parent.getChildren(), parentSubtree);
            final WebTemplateNode below = parentSubtree.stream()
                    .filter(n -> endsWithStep(n, suffix))
                    .min(shortestAqlPath)
                    .orElse(null);
            if (below != null) {
                return below;
            }
        }
        return rootSubtree.nodes().stream()
                .filter(n -> endsWithStep(n, suffix))
                .findFirst()
                .orElse(null);
    }

    private static boolean endsWithStep(final WebTemplateNode node, final String suffix) {
        return node.getAqlPath(true).endsWith(suffix)
                || node.getAqlPath(false).endsWith(suffix)
                || withCommaNamePredicates(node.getAqlPath(true)).endsWith(suffix);
    }

    /**
     * The AQL paths, in each spelling, of the step {@code segment} below {@code parent}. A node is that step when it
     * is a child of {@code parent} in the template and its AQL path is one of them: compared on its AQL path alone, a
     * same-named node elsewhere would match too, since the spelling without name predicates is the same for, e.g.,
     * the same archetype in two differently named sections.
     */
    private record ChildStep(String withNames, String withoutNames, String withCommaNames) {

        ChildStep(final WebTemplateNode parent, final String segment) {
            this(childAqlPath(parent.getAqlPath(true), segment),
                 childAqlPath(parent.getAqlPath(false), segment),
                 childAqlPath(withCommaNamePredicates(parent.getAqlPath(true)), segment));
        }

        boolean isAddressedBy(final WebTemplateNode child) {
            return child.getAqlPath(true).equals(withNames)
                    || child.getAqlPath(false).equals(withoutNames)
                    || withCommaNamePredicates(child.getAqlPath(true)).equals(withCommaNames);
        }
    }

    /** Every node below {@code root}, collected on first use. */
    private static final class Subtree {

        private final WebTemplateNode root;
        private List<WebTemplateNode> nodes;

        private Subtree(final WebTemplateNode root) {
            this.root = root;
        }

        private List<WebTemplateNode> nodes() {
            if (nodes == null) {
                nodes = new ArrayList<>();
                collectAll(root.getChildren(), nodes);
            }
            return nodes;
        }
    }

    private static String childAqlPath(final String parentAqlPath, final String segment) {
        // the composition root's AQL path is empty (or "/")
        return (parentAqlPath.endsWith("/") ? parentAqlPath : parentAqlPath + "/") + segment;
    }

    /** {@code [at0001 and name/value='x']} spelled {@code [at0001, 'x']}. */
    private static String withCommaNamePredicates(final String aqlPath) {
        return aqlPath.replace(" and name/value=", ", ");
    }

    private static boolean addressesArchetypeNode(final String segment) {
        return segment.contains("[");
    }

    // -----------------------------------------------------------------------------------------------------------------
    // Type resolution
    // -----------------------------------------------------------------------------------------------------------------

    private static List<String> getPossibleType(final List<WebTemplateNode> children,
                                                final String currentRmType) {
        if (children == null || children.isEmpty()) {
            return Collections.singletonList(currentRmType);
        }
        return children.stream()
                .filter(n -> "value".equals(n.getId()) || n.getId().endsWith("_value"))
                .filter(child -> !FhirConnectConst.ELEMENT.equals(child.getRmType())
                        && !FhirConnectConst.OPENEHR_TYPE_CLUSTER.equals(child.getRmType()))
                .distinct()
                .map(WebTemplateNode::getRmType).toList();
    }

    private static List<OfCoding> getPossibleCodings(final WebTemplateNode found) {
        if (found == null) {
            return null;
        }
        return found.getInputs().stream()
                .flatMap(input -> input.getList().stream()
                        .map(list -> new OfCoding(input.getTerminology(), list.getValue(), list.getLabel())))
                .toList();
    }

    // -----------------------------------------------------------------------------------------------------------------
    // Helpers
    // -----------------------------------------------------------------------------------------------------------------

    private static String flatId(final WebTemplateNode node) {
        final String id = node.getId();
        return OPENEHR_UNDERSCORABLES.contains(id) ? "_" + id : id;
    }

    private static void collectAll(final List<WebTemplateNode> nodes, final List<WebTemplateNode> out) {
        for (final WebTemplateNode n : nodes) {
            out.add(n);
            collectAll(n.getChildren(), out);
        }
    }

    private static String removeStructuralSegments(final String path) {
        final List<String> kept = new ArrayList<>();
        for (final String part : path.split("/")) {
            if (!OPENEHR_INVALID_PATH_RM_TYPES.contains(part)) {
                kept.add(part);
            }
        }
        return String.join("/", kept);
    }
}
