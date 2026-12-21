package com.syntaric.openfhir.util;

import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import com.syntaric.openfhir.fc.FhirConnectConst;
import com.syntaric.openfhir.fc.schema.terminology.Terminology;
import com.syntaric.openfhir.mapping.helpers.CodedTextPreferredTerms;
import com.syntaric.openfhir.mapping.helpers.MappingHelper;
import com.syntaric.openfhir.terminology.OfCoding;
import com.syntaric.openfhir.terminology.TerminologyTranslatorInterface;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.hl7.fhir.instance.model.api.*;
import org.hl7.fhir.r4.model.Coding;
import org.hl7.fhir.r4.model.Reference;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.util.*;

import static com.syntaric.openfhir.fc.FhirConnectConst.OPENEHR_TYPE_CLUSTER;
import static com.syntaric.openfhir.fc.FhirConnectConst.OPENEHR_TYPE_NONE;
import static com.syntaric.openfhir.mapping.helpers.parser.QuantityParser.PROPORTION_DENOMINATOR_EXTENSION;
import static com.syntaric.openfhir.mapping.helpers.parser.QuantityParser.PROPORTION_KIND_EXTENSION;
import static com.syntaric.openfhir.util.OpenFhirStringUtils.RECURRING_SYNTAX;

/**
 * Class used for populating openEHR flat path Composition
 */
@Slf4j
@Component
public class OpenEhrPopulator {

    private final OpenFhirMapperUtils openFhirMapperUtils;
    private final TerminologyTranslatorInterface terminologyTranslator;
    private final PrePostOpenEhrPopulatorInterface prePostOpenEhrPopulatorInterface;
    private final OpenFhirStringUtils openFhirStringUtils;

    public static final String DATA_ABSENT_REASON_URL = "http://hl7.org/fhir/StructureDefinition/data-absent-reason";
    private static final Set<String> DATA_ABSENT_REASON_SYSTEMS = Set.of(
            "http://terminology.hl7.org/CodeSystem/data-absent-reason",
            "http://hl7.org/fhir/data-absent-reason",
            "http://terminology.hl7.org/CodeSystem/dataabsentreason"
    );
    private static final String NULL_FLAVOUR_TERMINOLOGY = "openehr";
    /** The units system openEHR assumes for a DV_QUANTITY that names none. */
    private static final String UCUM_SYSTEM = "http://unitsofmeasure.org";

    /**
     * Prefix of the placeholder systems {@code IdentifierParser} invents on the openEHR → FHIR leg
     * for DV_IDENTIFIER parts that carry no system of their own. It marks "no real system", so it has
     * to be stripped again on the way back rather than surfacing in the openEHR value.
     */
    private static final String OPENEHR_IDENTIFIER_SENTINEL_PREFIX = "http://openehr.org/identifier";

    private enum NullFlavourAttributes {
        UNKNOWN("unknown", "253"),
        NO_INFORMATION("no information", "271"),
        MASKED("masked", "272"),
        NOT_APPLICABLE("not applicable", "273");

        private final String value;
        private final String code;

        NullFlavourAttributes(String value, String code) {
            this.value = value;
            this.code = code;
        }

        public String getValue() {
            return value;
        }

        public String getCode() {
            return code;
        }
    }

    @Autowired
    public OpenEhrPopulator(final OpenFhirMapperUtils openFhirMapperUtils,
                            final TerminologyTranslatorInterface terminologyTranslator,
                            final PrePostOpenEhrPopulatorInterface prePostOpenEhrPopulatorInterface,
                            final OpenFhirStringUtils openFhirStringUtils) {
        this.openFhirMapperUtils = openFhirMapperUtils;
        this.terminologyTranslator = terminologyTranslator;
        this.prePostOpenEhrPopulatorInterface = prePostOpenEhrPopulatorInterface;
        this.openFhirStringUtils = openFhirStringUtils;
    }

    /**
     * Adds extracted value to the openEHR flat path composition represented with the 'constructingFlat' variable
     *
     * @param openEhrPath path that should be used in the flat path composition
     * @param extractedValue value as extracted from a FHIR object
     * @param openEhrType openEHR type as defined in the fhir connect model mapping
     * @param constructingFlat composition in a flat path format that's being constructed
     */
    public void setOpenEhrValue(final MappingHelper mappingHelper,
                                String openEhrPath,
                                final IBase extractedValue,
                                final String openEhrType,
                                final boolean isMultipleTypes,
                                // true if there can be multiple types for a certain field, in which case we need to add the leaf type suffix (i.e. quantity_value)
                                final JsonObject constructingFlat,
                                final Terminology terminology,
                                final List<OfCoding> availableCodings) {
        // a caller without the call's preferred terms: a CodeableConcept's display is not kept as one
        setOpenEhrValue(mappingHelper, openEhrPath, extractedValue, openEhrType, isMultipleTypes, constructingFlat,
                        terminology, availableCodings, new CodedTextPreferredTerms());
    }

    /**
     * As {@link #setOpenEhrValue(MappingHelper, String, IBase, String, boolean, JsonObject, Terminology, List)},
     * holding the preferred term of a DV_CODED_TEXT written from a CodeableConcept in {@code preferredTerms}, which
     * the flat format has no place for; see {@link CodedTextPreferredTerms}. A write over a coded text's defining
     * code drops the term held for it.
     */
    public void setOpenEhrValue(final MappingHelper mappingHelper,
                                String openEhrPath,
                                final IBase extractedValue,
                                final String openEhrType,
                                final boolean isMultipleTypes,
                                final JsonObject constructingFlat,
                                final Terminology terminology,
                                final List<OfCoding> availableCodings,
                                final CodedTextPreferredTerms preferredTerms) {
        final CodedTextPreferredTerms.Snapshot termsBefore = preferredTerms.snapshot(constructingFlat, openEhrPath);

        prePostOpenEhrPopulatorInterface.prePopulateElement(mappingHelper,
                                                            openEhrPath,
                                                            extractedValue,
                                                            openEhrType,
                                                            constructingFlat,
                                                            terminology,
                                                            availableCodings);

        final Set<String> keysBefore = new HashSet<>(constructingFlat.keySet());

        setOpenEhrValueInternal(mappingHelper, openEhrPath, extractedValue, openEhrType, isMultipleTypes,
                                constructingFlat, terminology,
                                availableCodings, preferredTerms);

        final List<String> toPaths = constructingFlat.keySet().stream()
                .filter(k -> !keysBefore.contains(k))
                .collect(java.util.stream.Collectors.toList());
        final List<String> added = toPaths.stream()
                .map(k -> constructingFlat.get(k).getAsString())
                .collect(java.util.stream.Collectors.toList());

        prePostOpenEhrPopulatorInterface.postPopulateElement(mappingHelper,
                                                             openEhrPath,
                                                             extractedValue,
                                                             openEhrType,
                                                             constructingFlat,
                                                             terminology,
                                                             availableCodings,
                                                             toPaths,
                                                             added);

        preferredTerms.clearOverwritten(constructingFlat, termsBefore);
    }


    private void setOpenEhrValueInternal(final MappingHelper mappingHelper,
                                         String openEhrPath,
                                         final IBase extractedValue,
                                         final String openEhrType,
                                         final boolean isMultipleTypes,
                                         final JsonObject constructingFlat,
                                         final Terminology terminology,
                                         final List<OfCoding> availableCodings,
                                         final CodedTextPreferredTerms preferredTerms) {


        if (openEhrType == null) {
            return;
        }
        if (OPENEHR_TYPE_NONE.equals(openEhrType) || OPENEHR_TYPE_CLUSTER.equals(openEhrType)) {
            log.warn("Adding nothing on path {} as type is marked as NONE / CLUSTER", openEhrPath);
            return;
        }
        if (extractedValue == null) {
            log.warn("Extracted value is null");
            return;
        }
        if (openEhrPath.contains(RECURRING_SYNTAX)) {
            // still has recurring syntax due to the fact some recurring elements were not aligned or simply couldn't have been
            // in this case just set all to 0th
            openEhrPath = openEhrPath.replace(RECURRING_SYNTAX, ":0");
        }

        if (openEhrPath.contains("null_flavour")) {
            final boolean handledNullFlavour = setNullFlavourForDataAbsentReason(openEhrPath,
                                                                                 extractedValue,
                                                                                 constructingFlat);
            if (handledNullFlavour) {
                return;
            }
        }

        if (openEhrPath.contains("|")) {
            // can only be a string, ignore the actual type
            addPrimitive(extractedValue, openEhrPath, constructingFlat, terminology);
            return;
        }

        switch (openEhrType) {
            case FhirConnectConst.DV_MULTIMEDIA:
                handleDvMultimedia(openEhrPath, extractedValue, isMultipleTypes, constructingFlat);
                return;
            case FhirConnectConst.DV_QUANTITY:
                final boolean addedQuantity = handleDvQuantity(mappingHelper, openEhrPath, extractedValue,
                                                               constructingFlat,
                                                               terminology, isMultipleTypes, availableCodings);
                if (addedQuantity) {
                    return;
                }
            case FhirConnectConst.DV_ORDINAL:
                boolean addedOrdinal = handleDvOrdinal(openEhrPath, extractedValue, isMultipleTypes, constructingFlat,
                                                       terminology);
                if (addedOrdinal) {
                    return;
                }
            case FhirConnectConst.DV_PROPORTION:
                boolean addedProportion = handleDvProportion(openEhrPath, extractedValue, isMultipleTypes,
                                                             constructingFlat);
                if (addedProportion) {
                    return;
                }
            case FhirConnectConst.DV_COUNT:
                final boolean addedCount = handleDvCount(openEhrPath, extractedValue, isMultipleTypes,
                                                         constructingFlat);
                if (addedCount) {
                    return;
                }
            case FhirConnectConst.DV_DATE_TIME:
                final boolean addedDateTime = handleDvDateTime(openEhrPath, extractedValue, isMultipleTypes,
                                                               constructingFlat);
                if (addedDateTime) {
                    return;
                }
            case FhirConnectConst.DV_INTERVAL:
                final boolean addedInterval = handleDvInterval(mappingHelper, openEhrPath, extractedValue,
                                                               constructingFlat, terminology, isMultipleTypes,
                                                               availableCodings);
                if (addedInterval) {
                    return;
                }
            case FhirConnectConst.DV_DURATION:
                final boolean addedDuration = handleDvDuration(openEhrPath, extractedValue, isMultipleTypes,
                                                               constructingFlat,
                                                               terminology);
                if (addedDuration) {
                    return;
                }
            case FhirConnectConst.DV_DATE:
                final boolean addedDate = handleDvDate(openEhrPath, extractedValue, isMultipleTypes, constructingFlat);
                if (addedDate) {
                    return;
                }
            case FhirConnectConst.DV_TIME:
                final boolean addedTime = handleDvTime(openEhrPath, extractedValue, isMultipleTypes, constructingFlat);
                if (addedTime) {
                    return;
                }
            case FhirConnectConst.DV_CODED_TEXT:
                final boolean addedCodeText = handleDvCodedText(mappingHelper, openEhrPath, extractedValue,
                                                                isMultipleTypes, constructingFlat,
                                                                terminology, preferredTerms);
                if (addedCodeText) {
                    return;
                }
            case FhirConnectConst.DV_IDENTIFIER:
                final boolean addedIdentifier = handleIdentifier(openEhrPath, extractedValue, isMultipleTypes,
                                                                 constructingFlat,
                                                                 terminology);
                if (addedIdentifier) {
                    return;
                }
            case FhirConnectConst.CODE_PHRASE:
                final boolean addedCode = handleCodePhrase(mappingHelper, openEhrPath, extractedValue, isMultipleTypes,
                                                           constructingFlat, openEhrType,
                                                           terminology, availableCodings, preferredTerms);
                if (addedCode) {
                    return;
                }
            case FhirConnectConst.DV_TEXT:
                if (isCodeableConcept(extractedValue) && !getCodeableConceptCodings(extractedValue).isEmpty()) {
                    handleDvCodedText(mappingHelper, openEhrPath, extractedValue, isMultipleTypes, constructingFlat,
                                      terminology, preferredTerms);
                } else if (isCodeableConcept(extractedValue) && StringUtils.isNotEmpty(
                        getCodeableConceptText(extractedValue))) {
                    addValuePerFhirType(mappingHelper, primitiveStringValue(getCodeableConceptText(extractedValue)),
                                        openEhrPath, isMultipleTypes, constructingFlat, FhirConnectConst.DV_TEXT,
                                        terminology, availableCodings);
                } else {
                    addValuePerFhirType(mappingHelper, extractedValue, openEhrPath, isMultipleTypes, constructingFlat,
                                        FhirConnectConst.DV_TEXT,
                                        terminology, availableCodings);
                }
                return;
            case FhirConnectConst.EVENT_CONTEXT:
                addValuePerFhirType(mappingHelper, extractedValue, openEhrPath, isMultipleTypes, constructingFlat,
                                    FhirConnectConst.DV_TEXT,
                                    terminology, availableCodings);
                return;
            case FhirConnectConst.DV_BOOL:
                final boolean addedBool = handleDvBool(openEhrPath, extractedValue, isMultipleTypes, constructingFlat);
                if (addedBool) {
                    return;
                }
            case FhirConnectConst.DV_PARTY_IDENTIFIED:
            case FhirConnectConst.DV_PARTY_PROXY:
                final boolean addedPartyIdentified = handlePartyIdentifier(openEhrPath, extractedValue,
                                                                           isMultipleTypes, constructingFlat,
                                                                           terminology);
                if (addedPartyIdentified) {
                    return;
                }
            case FhirConnectConst.DV_PARTICIPATION:
                final boolean addedParticipation = handleParticipation(openEhrPath, extractedValue,
                                                                       isMultipleTypes, constructingFlat, terminology);
                if (addedParticipation) {
                    return;
                }
            case FhirConnectConst.DV_PARSABLE:
                addValuePerFhirType(mappingHelper, extractedValue, openEhrPath, isMultipleTypes, constructingFlat,
                                    FhirConnectConst.DV_TEXT,
                                    terminology, availableCodings);
                addToConstructingFlat(String.format("%s|formalism", openEhrPath), "text/html",
                                      constructingFlat); // todo: should detect proper type
                return;
            case FhirConnectConst.DV_EVENT:
                final boolean addedDvEvent = handleDateTimeEvent(openEhrPath, extractedValue, isMultipleTypes,
                                                                 constructingFlat);
                if (addedDvEvent) {
                    return;
                }
//            default:
//                addValuePerFhirType(extractedValue, openEhrPath, constructingFlat, openEhrType);

        }
    }

    private static boolean hasPrimitiveValue(final IBase value) {
        if (value instanceof org.hl7.fhir.r4.model.Base r4Base) {
            return r4Base.hasPrimitiveValue();
        } else if (value instanceof org.hl7.fhir.dstu3.model.Base stu3Base) {
            return stu3Base.hasPrimitiveValue();
        } else if (value instanceof org.hl7.fhir.r4b.model.Base r4bBase) {
            return r4bBase.hasPrimitiveValue();
        } else if (value instanceof org.hl7.fhir.r5.model.Base r5Base) {
            return r5Base.hasPrimitiveValue();
        }
        return false;
    }

    private static String getPrimitiveValue(final IBase value) {
        if (value instanceof org.hl7.fhir.r4.model.Base r4Base) {
            return r4Base.primitiveValue();
        } else if (value instanceof org.hl7.fhir.dstu3.model.Base stu3Base) {
            return stu3Base.primitiveValue();
        } else if (value instanceof org.hl7.fhir.r4b.model.Base r4bBase) {
            return r4bBase.primitiveValue();
        } else if (value instanceof org.hl7.fhir.r5.model.Base r5Base) {
            return r5Base.primitiveValue();
        }
        return null;
    }

    private void addPrimitive(final IBase fhirValue, final String openEhrPath,
                              final JsonObject constructingFlat, final Terminology terminology) {
        final String primitiveValue = getPrimitiveValue(fhirValue);
        addToConstructingFlat(openEhrPath, translate(primitiveValue, null, terminology), constructingFlat);
    }

    private void handleDvMultimedia(String path, final IBase value, final boolean isMultipleTypes,
                                    final JsonObject flat) {
        if (isMultipleTypes && !path.endsWith(FhirConnectConst.LEAF_TYPE_MULTIMEDIA_DATA)) {
            path = path + "/" + FhirConnectConst.LEAF_TYPE_MULTIMEDIA_DATA;
        }
        final byte[] data;
        final int size;
        final String contentType;
        final String url;
        if (value instanceof org.hl7.fhir.r4.model.Attachment a) {
            data = a.getData();
            size = a.getSize();
            contentType = a.getContentType();
            url = a.getUrl();
        } else if (value instanceof org.hl7.fhir.dstu3.model.Attachment a) {
            data = a.getData();
            size = a.getSize();
            contentType = a.getContentType();
            url = a.getUrl();
        } else if (value instanceof org.hl7.fhir.r4b.model.Attachment a) {
            data = a.getData();
            size = (int) a.getSize();
            contentType = a.getContentType();
            url = a.getUrl();
        } else if (value instanceof org.hl7.fhir.r5.model.Attachment a) {
            data = a.getData();
            size = (int) a.getSize();
            contentType = a.getContentType();
            url = a.getUrl();
        } else {
            log.warn("openEhrType is MULTIMEDIA but extracted value is not Attachment; is {}", value.getClass());
            return;
        }
        final int effectiveSize = (size == 0 && data != null) ? data.length : size;
        addToConstructingFlat(path + "|size", String.valueOf(effectiveSize), flat);
        addToConstructingFlat(path + "|mediatype", contentType, flat);
        if (StringUtils.isNotEmpty(url)) {
            addToConstructingFlat(path + "|url", url, flat);
        } else if (data != null) {
            final String dataString = new String(data, StandardCharsets.UTF_8);
            final String dataToStore = isLikelyBase64(dataString) ? dataString
                    : Base64.getEncoder().encodeToString(data);
            addToConstructingFlat(path + "|data", dataToStore, flat);
        }
    }

    private boolean isLikelyBase64(final String value) {
        if (StringUtils.isBlank(value)) {
            return false;
        }
        final String trimmed = value.trim();
        if (trimmed.length() % 4 != 0) {
            return false;
        }
        for (int i = 0; i < trimmed.length(); i++) {
            final char c = trimmed.charAt(i);
            final boolean ok = (c >= 'A' && c <= 'Z')
                    || (c >= 'a' && c <= 'z')
                    || (c >= '0' && c <= '9')
                    || c == '+' || c == '/' || c == '=';
            if (!ok) {
                return false;
            }
        }
        return true;
    }

    private boolean handleDvQuantity(final MappingHelper helper,
                                     String path,
                                     final IBase value,
                                     final JsonObject flat,
                                     final Terminology terminology,
                                     final boolean isMultipleTypes,
                                     final List<OfCoding> availableCodings) {
        if (isMultipleTypes && !path.endsWith(FhirConnectConst.LEAF_TYPE_QUANTITY_VALUE)) {
            path = path + "/" + FhirConnectConst.LEAF_TYPE_QUANTITY_VALUE;
        }
        if (isQuantity(value)) {
            final java.math.BigDecimal qValue = getQuantityValue(value);
            if (qValue != null) {
                addToConstructingFlatDouble(path + "|magnitude", qValue.doubleValue(), flat);
            }
            // openEHR DV_QUANTITY.units expects the canonical unit code (UCUM by default),
            // therefore prefer FHIR Quantity.code and fall back to unit display text.
            String unit = getQuantityCode(value);
            if (StringUtils.isBlank(unit)) {
                unit = getQuantityUnit(value);
            }
            final String system = getQuantitySystem(value);
            final Coding translated = translateCoding(unit, system, terminology);
            final boolean codeTranslated = translated != null && StringUtils.isNotBlank(translated.getCode())
                    && !translated.getCode().equals(unit);
            addToConstructingFlat(path + "|unit",
                                  translated != null && StringUtils.isNotBlank(translated.getCode())
                                          ? translated.getCode() : unit, flat);
            // FHIRConnect pairs Quantity.system with units_system. A unit the terminology translated takes the
            // system of the translation; if the translation names none, no units_system is written, which
            // openEHR reads as UCUM. The source system is not kept for it, as it does not describe the
            // translated code. Otherwise a system the translation supplies wins over the given one. UCUM is
            // not written: openEHR assumes it when units_system is absent, and to FHIR fills it in then. A
            // system with no unit to qualify is not written either.
            final String translatedSystem = translated != null && StringUtils.isNotBlank(translated.getSystem())
                    ? translated.getSystem() : null;
            final String unitsSystem = translatedSystem != null || codeTranslated ? translatedSystem : system;
            if (StringUtils.isNotBlank(unit) && StringUtils.isNotBlank(unitsSystem)
                    && !UCUM_SYSTEM.equals(unitsSystem)) {
                addToConstructingFlat(path + "|units_system", unitsSystem, flat);
            }
            return true;
        } else if (isRatio(value)) {
            setOpenEhrValue(helper, path, getRatioNumerator(value), FhirConnectConst.DV_QUANTITY, isMultipleTypes, flat,
                            terminology,
                            availableCodings);
            return true;
        } else if (value instanceof IPrimitiveType<?> prim && prim.getValueAsString() != null) {
            try {
                addToConstructingFlatDouble(path + "|magnitude", Double.valueOf(prim.getValueAsString()), flat);
                return true;
            } catch (NumberFormatException ignored) {
                // fall through
            }
        }
        log.warn("openEhrType is DV_QUANTITY but extracted value is not Quantity and not Ratio; is {}",
                 value.getClass());
        return false;
    }

    private boolean handleDvDuration(String path, final IBase value, final boolean isMultipleTypes,
                                     final JsonObject flat,
                                     final Terminology terminology) {
        if (isMultipleTypes && !path.endsWith(FhirConnectConst.LEAF_TYPE_DURATION_VALUE)) {
            path = path + "/" + FhirConnectConst.LEAF_TYPE_DURATION_VALUE;
        }
        if (value instanceof IPrimitiveType<?> prim) {
            final String v = prim.getValueAsString();
            if (StringUtils.isNotBlank(v)) {
                addToConstructingFlat(path, translate(v, null, terminology), flat);
                return true;
            }
        } else if (isQuantity(value) || isDuration(value)) {
            // A FHIR Duration carries its unit in the UCUM code. Writing the bare magnitude would
            // lose it: "30" cannot say whether it meant 30 minutes or 30 seconds.
            final String iso = quantityToIso8601Duration(value);
            if (iso != null) {
                addToConstructingFlat(path, iso, flat);
                return true;
            }
            final java.math.BigDecimal qValue = getQuantityValue(value);
            if (qValue != null) {
                addToConstructingFlat(path, qValue.toPlainString(), flat);
                return true;
            }
        } else if (value != null && hasPrimitiveValue(value)) {
            addToConstructingFlat(path, translate(getPrimitiveValue(value), null, terminology), flat);
            return true;
        }
        return false;
    }

    /**
     * Renders a FHIR {@code Duration} (a {@link org.hl7.fhir.r4.model.Quantity} carrying a UCUM time
     * code) as the ISO 8601 string an openEHR {@code DV_DURATION} expects. This is the inverse of the
     * conversion {@code FhirInstancePopulator} applies on the way out.
     *
     * <p>Only the UCUM time codes of FHIR's {@code CommonUCUMCodesForDuration} are accepted; a
     * Quantity carrying any other code is not a duration and yields null so the caller can fall back.
     * A zero value is a duration in its own right and renders as {@code PT0S}, rather than being
     * treated as an absent value.
     *
     * @return the ISO 8601 duration, or null if this Quantity does not carry a UCUM time code
     */
    private static String quantityToIso8601Duration(final IBase value) {
        final java.math.BigDecimal magnitude = getQuantityValue(value);
        if (magnitude == null) {
            return null;
        }
        // The unit is only trusted as a fallback: code is the coded form, unit is a display string.
        final String rawCode = StringUtils.isNotBlank(getQuantityCode(value))
                ? getQuantityCode(value)
                : getQuantityUnit(value);
        if (StringUtils.isBlank(rawCode)) {
            return null;
        }
        final String code = rawCode.trim();
        // Sub-second precision has no integer ISO component, so fractional values are carried on the
        // seconds field, which ISO 8601 allows to be fractional.
        final boolean whole = magnitude.stripTrailingZeros().scale() <= 0;
        return switch (code) {
            case "s" -> "PT" + magnitude.stripTrailingZeros().toPlainString() + "S";
            case "min" -> whole
                    ? "PT" + magnitude.toBigInteger() + "M"
                    : "PT" + magnitude.multiply(java.math.BigDecimal.valueOf(60))
                            .stripTrailingZeros().toPlainString() + "S";
            case "h" -> whole
                    ? "PT" + magnitude.toBigInteger() + "H"
                    : "PT" + magnitude.multiply(java.math.BigDecimal.valueOf(3600))
                            .stripTrailingZeros().toPlainString() + "S";
            case "d" -> whole ? "P" + magnitude.toBigInteger() + "D" : null;
            case "wk" -> whole ? "P" + magnitude.toBigInteger() + "W" : null;
            // Months and years are not fixed-length, so a fractional one cannot be expanded into
            // smaller components without inventing a month length.
            case "mo" -> whole ? "P" + magnitude.toBigInteger() + "M" : null;
            case "a" -> whole ? "P" + magnitude.toBigInteger() + "Y" : null;
            default -> null;
        };
    }

    private boolean handleDvOrdinal(String path, final IBase value, final boolean isMultipleTypes,
                                    final JsonObject flat,
                                    final Terminology terminology) {
        if (isMultipleTypes && !path.endsWith(FhirConnectConst.LEAF_TYPE_ORDINAL_VALUE)) {
            path = path + "/" + FhirConnectConst.LEAF_TYPE_ORDINAL_VALUE;
        }
        if (isQuantity(value)) {
            final java.math.BigDecimal qValue = getQuantityValue(value);
            if (qValue != null) {
                addToConstructingFlat(path + "|ordinal", qValue.toPlainString(), flat);
            }
            addToConstructingFlat(path + "|value",
                                  translate(getQuantityUnit(value), getQuantitySystem(value), terminology), flat);
            addToConstructingFlat(path + "|code",
                                  translate(getQuantityCode(value), getQuantitySystem(value), terminology), flat);
            return true;
        } else if (isCodeableConcept(value)) {
            List<IBaseCoding> codings = getCodeableConceptCodings(value).stream()
                    .filter(coding -> StringUtils.isNotBlank(coding.getCode()))
                    .toList();
            if (!codings.isEmpty()) {
                // Handle the first coding as the primary coded text
                IBaseCoding primaryCoding = codings.get(0);
                addToConstructingFlat(path + "|code",
                                      translate(primaryCoding.getCode(), primaryCoding.getSystem(), terminology), flat);
                addToConstructingFlat(path + "|value", "None", flat);
                try {
                    addToConstructingFlatInteger(path + "|ordinal",
                                                 Integer.valueOf(translate(primaryCoding.getDisplay(),
                                                                           primaryCoding.getSystem(), terminology)),
                                                 flat);
                } catch (NumberFormatException e) {
                    log.error("Ordinal has to be an integer");
                }

            }
            return true;
        } else {
            log.warn("openEhrType is DV_ORDINAL but extracted value is not Quantity; is {}", value.getClass());
        }
        return false;
    }

    /**
     * FHIR carries no equivalent of a DV_PROPORTION's {@code |type}: a {@code Quantity} has a value,
     * a unit and a code, and nothing that names the <em>kind</em> of proportion. That is not an edge
     * case on this leg — it is every case, and emphatically so when the source is a FHIR device,
     * which will never supply one. So {@code |type} is derived here from the parts that do arrive.
     * <p>
     * PROPORTION_KIND is a validity contract, not a label, and the denominator decides which member
     * of it the data actually satisfies:
     * <ul>
     *   <li>{@code 100} → {@code 2} (percent) — required denominator for a percent</li>
     *   <li>{@code 1}   → {@code 1} (unitary) — required denominator for a unitary</li>
     *   <li>otherwise, both parts integral → {@code 4} (integer fraction)</li>
     *   <li>otherwise → {@code 0} (ratio), the kind that constrains least</li>
     * </ul>
     * Never {@code 3} (fraction): a fraction is an integral proportion conventionally read as
     * "n out of d" parts, and nothing in a bare Quantity distinguishes that reading from the
     * integer fraction at {@code 4}. Choosing the weaker claim keeps the output valid.
     * <p>
     * {@code |type} is written only alongside a denominator. Previously it was hardcoded to
     * {@code 2}, which asserted "percent" even when the code was not {@code %} and no denominator
     * had been written at all — an invalid DV_PROPORTION a strict server is entitled to reject.
     */
    private boolean handleDvProportion(String path, final IBase value, final boolean isMultipleTypes,
                                       final JsonObject flat) {
        if (isMultipleTypes && !path.endsWith(FhirConnectConst.LEAF_TYPE_PROPORTION_VALUE)) {
            path = path + "/" + FhirConnectConst.LEAF_TYPE_PROPORTION_VALUE;
        }
        if (isQuantity(value)) {
            final java.math.BigDecimal qValue = getQuantityValue(value);
            if (qValue != null) {
                addToConstructingFlatDouble(path + "|numerator", qValue.doubleValue(), flat);
            }
            final java.math.BigDecimal denominator = proportionDenominator(value);
            if (denominator != null) {
                addToConstructingFlatDouble(path + "|denominator", denominator.doubleValue(), flat);
                final String declaredKind = extensionValue(value, PROPORTION_KIND_EXTENSION);
                addToConstructingFlat(path + "|type",
                                      StringUtils.isNotBlank(declaredKind)
                                              ? declaredKind
                                              : proportionKind(qValue, denominator),
                                      flat);
            }
            return true;
        } else {
            log.warn("openEhrType is DV_PROPORTION but extracted value is not Quantity; is {}", value.getClass());
        }
        return false;
    }

    /**
     * The denominator implied by a Quantity's unit. A percent is the only proportion a FHIR Quantity
     * states outright, via the UCUM code {@code %}; {@code null} means the Quantity does not describe
     * a proportion at all, in which case no denominator and no {@code |type} are written.
     */
    private static java.math.BigDecimal proportionDenominator(final IBase value) {
        if ("%".equals(getQuantityCode(value)) || "%".equals(getQuantityUnit(value))) {
            return java.math.BigDecimal.valueOf(100);
        }
        final String carried = extensionValue(value, PROPORTION_DENOMINATOR_EXTENSION);
        if (StringUtils.isNotBlank(carried)) {
            try {
                return new java.math.BigDecimal(carried);
            } catch (NumberFormatException e) {
                log.warn("DV_PROPORTION denominator extension is not a number; is {}", carried);
            }
        }
        return null;
    }

    /**
     * The primitive value of the named extension on a Quantity, across FHIR versions. Used for the
     * DV_PROPORTION parts FHIR has no field for; {@code null} when absent, which is the normal case
     * for a Quantity that did not originate from openFHIR.
     */
    private static String extensionValue(final IBase value, final String url) {
        if (value instanceof org.hl7.fhir.r4.model.Quantity q) {
            final org.hl7.fhir.r4.model.Extension e = q.getExtensionByUrl(url);
            return e == null || e.getValue() == null ? null : e.getValue().primitiveValue();
        }
        if (value instanceof org.hl7.fhir.dstu3.model.Quantity q) {
            final org.hl7.fhir.dstu3.model.Extension e = q.getExtensionByUrl(url);
            return e == null || e.getValue() == null ? null : e.getValue().primitiveValue();
        }
        if (value instanceof org.hl7.fhir.r4b.model.Quantity q) {
            final org.hl7.fhir.r4b.model.Extension e = q.getExtensionByUrl(url);
            return e == null || e.getValue() == null ? null : e.getValue().primitiveValue();
        }
        if (value instanceof org.hl7.fhir.r5.model.Quantity q) {
            final org.hl7.fhir.r5.model.Extension e = q.getExtensionByUrl(url);
            return e == null || e.getValue() == null ? null : e.getValue().primitiveValue();
        }
        return null;
    }

    /**
     * The PROPORTION_KIND the given parts satisfy. See {@link #handleDvProportion} for why a
     * fraction ({@code 3}) is never inferred.
     */
    private static String proportionKind(final java.math.BigDecimal numerator,
                                         final java.math.BigDecimal denominator) {
        if (denominator.compareTo(java.math.BigDecimal.valueOf(100)) == 0) {
            return "2";
        }
        if (denominator.compareTo(java.math.BigDecimal.ONE) == 0) {
            return "1";
        }
        if (isIntegral(numerator) && isIntegral(denominator)) {
            return "4";
        }
        return "0";
    }

    private static boolean isIntegral(final java.math.BigDecimal value) {
        return value != null && value.stripTrailingZeros().scale() <= 0;
    }

    private boolean handleDvCount(String path, final IBase value, final boolean isMultipleTypes,
                                  final JsonObject flat) {
        if (isMultipleTypes && !path.endsWith(FhirConnectConst.LEAF_TYPE_COUNT_VALUE)) {
            path = path + "/" + FhirConnectConst.LEAF_TYPE_COUNT_VALUE;
        }
        if (isQuantity(value)) {
            final java.math.BigDecimal qValue = getQuantityValue(value);
            if (qValue != null) {
                addToConstructingFlatInteger(path, qValue.intValueExact(), flat);
            }
            return true;
        } else if (value instanceof IBaseIntegerDatatype integerType) {
            if (integerType.getValue() != null) {
                addToConstructingFlatInteger(path, integerType.getValue(), flat);
            }
            return true;
        } else {
            log.warn("openEhrType is DV_COUNT but extracted value is not Quantity and not IntegerType; is {}",
                     value.getClass());
        }
        return false;
    }

    private boolean handleDvDateTime(String path, final IBase value, final boolean isMultipleTypes,
                                     final JsonObject flat) {
        if (isMultipleTypes && !path.endsWith(FhirConnectConst.LEAF_TYPE_DATE_TIME_VALUE)) {
            path = path + "/" + FhirConnectConst.LEAF_TYPE_DATE_TIME_VALUE;
        }
        final String fhirType = value != null ? value.fhirType() : null;
        if ("dateTime".equals(fhirType) || "instant".equals(fhirType)) {
            final String withOffset = getOffsetPreservingDateTimeString(value);
            if (withOffset != null) {
                addToConstructingFlat(path, withOffset, flat);
                return true;
            }
            final java.util.Date date = getDateValue(value);
            if (date != null) {
                addToConstructingFlat(path, openFhirMapperUtils.dateTimeToString(date), flat);
            }
            return true;
        } else if ("date".equals(fhirType)) {
            final java.util.Date date = getDateValue(value);
            if (date != null) {
                addToConstructingFlat(path, openFhirMapperUtils.dateToString(date), flat);
            }
            return true;
        } else if ("time".equals(fhirType)) {
            final String timeStr = getPrimitiveValue(value);
            if (timeStr != null) {
                addToConstructingFlat(path, timeStr, flat);
            }
            return true;
        }
        return false;
    }

    private boolean handleDvDate(String path, final IBase value, final boolean isMultipleTypes, final JsonObject flat) {
        if (isMultipleTypes && !path.endsWith(FhirConnectConst.LEAF_TYPE_DATE_VALUE)) {
            path = path + "/" + FhirConnectConst.LEAF_TYPE_DATE_VALUE;
        }
        final String fhirType = value != null ? value.fhirType() : null;
        if ("dateTime".equals(fhirType) || "date".equals(fhirType)) {
            final java.util.Date date = getDateValue(value);
            if (date != null) {
                addToConstructingFlat(path, openFhirMapperUtils.dateToString(date), flat);
            }
            return true;
        }
        return false;
    }

    private boolean handleDvInterval(final MappingHelper mappingHelper, final String path, final IBase value,
                                     final JsonObject flat,
                                     final Terminology terminology, final boolean isMultipleTypes,
                                     final List<OfCoding> availableCodings) {
        if (isPeriod(value)) {
            final java.util.Date start = getPeriodStart(value);
            final java.util.Date end = getPeriodEnd(value);
            if (start != null) {
                final String startWithOffset = getOffsetPreservingDateTimeString(getPeriodStartElement(value));
                addToConstructingFlat(path + "/lower|value",
                                      startWithOffset != null ? startWithOffset
                                                              : openFhirMapperUtils.dateTimeToString(start), flat);
//                addToConstructingFlat(path + "/lower|_type", FhirConnectConst.DV_DATE_TIME, flat);
//                addToConstructingFlat(path + "/lower_included", "true", flat); unsupported in flat
            }
            if (end != null) {
                final String endWithOffset = getOffsetPreservingDateTimeString(getPeriodEndElement(value));
                addToConstructingFlat(path + "/upper|value",
                                      endWithOffset != null ? endWithOffset
                                                            : openFhirMapperUtils.dateTimeToString(end), flat);
//                addToConstructingFlat(path + "/upper|_type", FhirConnectConst.DV_DATE_TIME, flat);
                //               addToConstructingFlat(path + "/upper_included", "true", flat); unsupported in flat
            }
            if (start != null || end != null) {
//                addToConstructingFlat(path + "|_type", FhirConnectConst.DV_INTERVAL, flat);
            }
            return true;
        } else if (isRange(value)) {
            boolean lowerPopulated = false;
            boolean upperPopulated = false;

            IBase low = getRangeLow(value);
            if (low != null && isQuantityWithContent(low)) {
                handleDvQuantity(mappingHelper, path + "/lower", low, flat, terminology, isMultipleTypes,
                                 availableCodings);
                //               addToConstructingFlat(path + "/lower|_type", FhirConnectConst.DV_QUANTITY, flat);
                //               addToConstructingFlat(path + "/lower_included", "true", flat); unsupported in flat
                lowerPopulated = true;
            }

            IBase high = getRangeHigh(value);
            if (high != null && isQuantityWithContent(high)) {
                handleDvQuantity(mappingHelper, path + "/upper", high, flat, terminology, isMultipleTypes,
                                 availableCodings);
//                addToConstructingFlat(path + "/upper|_type", FhirConnectConst.DV_QUANTITY, flat);
//                addToConstructingFlat(path + "/upper_included", "true", flat); unsupported in flat
                upperPopulated = true;
            }

            if (lowerPopulated || upperPopulated) {
                //               addToConstructingFlat(path + "|_type", FhirConnectConst.DV_INTERVAL, flat);
                return true;
            }
        }
        return false;
    }

    private boolean isQuantityWithContent(final IBase value) {
        if (!isQuantity(value)) {
            return false;
        }
        return getQuantityValue(value) != null
                || StringUtils.isNotBlank(getQuantityUnit(value))
                || StringUtils.isNotBlank(getQuantityCode(value));
    }

    private boolean handleDvTime(String path, final IBase value, final boolean isMultipleTypes, final JsonObject flat) {
        if (isMultipleTypes && !path.endsWith(FhirConnectConst.LEAF_TYPE_TIME_VALUE)) {
            path = path + "/" + FhirConnectConst.LEAF_TYPE_TIME_VALUE;
        }
        final String fhirType = value != null ? value.fhirType() : null;
        if ("dateTime".equals(fhirType) || "date".equals(fhirType)) {
            final java.util.Date date = getDateValue(value);
            if (date != null) {
                addToConstructingFlat(path, openFhirMapperUtils.timeToString(date), flat);
            }
            return true;
        } else if ("time".equals(fhirType)) {
            final String timeStr = getPrimitiveValue(value);
            if (timeStr != null) {
                addToConstructingFlat(path, timeStr, flat);
            }
            return true;
        }
        return false;
    }

    /**
     * Whether the element's value is exactly a choice of DV_CODED_TEXT and DV_TEXT. The flat format collapses that
     * pair into one coded text node at the element's own id, with an {@code |other} input for free text (ehrbase
     * {@code Filter.mergeDVText}); every other choice keeps its {@code coded_text_value} / {@code text_value} / ...
     * leaves.
     */
    private static boolean isMergedCodedTextChoice(final MappingHelper mappingHelper) {
        final List<String> types = mappingHelper == null ? null : mappingHelper.getPossibleRmTypes();
        return types != null && types.size() == 2
                && types.contains(FhirConnectConst.DV_CODED_TEXT) && types.contains(FhirConnectConst.DV_TEXT);
    }

    private static boolean offersRmType(final MappingHelper mappingHelper, final String rmType) {
        return mappingHelper != null && mappingHelper.getPossibleRmTypes() != null
                && mappingHelper.getPossibleRmTypes().contains(rmType);
    }

    private boolean handleDvCodedText(final MappingHelper mappingHelper, final String elementPath,
                                      final IBase value, final boolean isMultipleTypes,
                                      final JsonObject flat,
                                      final Terminology terminology,
                                      final CodedTextPreferredTerms preferredTerms) {
        final boolean mergedPair = isMultipleTypes && isMergedCodedTextChoice(mappingHelper);
        final boolean isChoice = isMultipleTypes && !mergedPair;
        String path = elementPath;
        if (isChoice && !path.endsWith(FhirConnectConst.LEAF_TYPE_CODED_TEXT_VALUE)) {
            path = path + "/" + FhirConnectConst.LEAF_TYPE_CODED_TEXT_VALUE;
        }
        if (isCodeableConcept(value)) {
            List<IBaseCoding> codings = getCodeableConceptCodings(value).stream()
                    .filter(coding -> StringUtils.isNotBlank(coding.getCode()))
                    .toList();
            if (!codings.isEmpty()) {
                // Handle the first coding as the primary coded text
                IBaseCoding primaryCoding = codings.get(0);
                final Coding translated = translateCoding(primaryCoding.getCode(), primaryCoding.getSystem(),
                                                          primaryCoding.getDisplay(), terminology);
                final boolean codeTranslated = translated != null && StringUtils.isNotBlank(translated.getCode());
                addToConstructingFlat(path + "|code",
                                      codeTranslated ? translated.getCode() : primaryCoding.getCode(), flat);
                setTerminology(path + "|terminology", primaryCoding, flat, terminology);
                if (StringUtils.isNotBlank(primaryCoding.getDisplay())) {
                    addToConstructingFlat(path + "|value",
                                          translate(primaryCoding.getDisplay(), primaryCoding.getSystem(), terminology),
                                          flat);
                } else if (StringUtils.isNotBlank(primaryCoding.getCode())) {
                    addToConstructingFlat(path + "|value",
                                          translate(primaryCoding.getCode(), primaryCoding.getSystem(), terminology),
                                          flat);
                }
                // coding.display is the defining code's preferred term (spec, DV_CODED_TEXT); the flat format
                // has no input for it, so it is held next to the flat json. A translated code takes the term of
                // the translation's target, if it has one: the source coding's display names the source code
                preferredTerms.put(path,
                                   codeTranslated ? translated.getDisplay() : primaryCoding.getDisplay(),
                                   stringAt(flat, path + "|code"), stringAt(flat, path + "|terminology"));

                // Handle additional codings as mappings
                addAdditionalCodingsAsMappings(path, codings, flat, terminology);
                addToConstructingFlat(path + "|value", translate(getCodeableConceptText(value), null, terminology),
                                      flat);
            } else if (mergedPair) {
                addToConstructingFlat(path + "|other", translate(getCodeableConceptText(value), null, terminology),
                                      flat);
            } else if (isChoice && offersRmType(mappingHelper, FhirConnectConst.DV_TEXT)) {
                // a choice that is not the merged pair has no |other; free text goes to its text_value leaf
                addToConstructingFlat(elementPath + "/" + FhirConnectConst.LEAF_TYPE_TEXT_VALUE,
                                      translate(getCodeableConceptText(value), null, terminology), flat);
            }
            return true;
        } else if (value instanceof IBaseCoding coding) {
            if (StringUtils.isBlank(coding.getCode())) {
                return true;
            }
            addToConstructingFlat(path + "|code",
                                  translate(coding.getCode(), coding.getSystem(), coding.getDisplay(), terminology), flat);
            setTerminology(path + "|terminology", coding, flat, terminology);
            setDisplay(path, coding, flat, terminology);
            addToConstructingFlat(path + "|value", translate(coding.getDisplay(), coding.getSystem(), terminology),
                                  flat);
            return true;
        } else if (value instanceof IPrimitiveType<?> prim && path.contains("|")) {
            addToConstructingFlat(path, translate(prim.getValueAsString(), null, terminology), flat);
            return true;
        } else if (isIdentifier(value)) {
            addToConstructingFlat(path + "|code",
                                  translate(getIdentifierValue(value), getIdentifierSystem(value), terminology),
                                  flat);
            addToConstructingFlat(path + "|terminology", getIdentifierSystem(value), flat);
            addToConstructingFlat(path + "|value",
                                  translate(getIdentifierValue(value), getIdentifierSystem(value), terminology), flat);
            return true;
        } else if (value instanceof IBaseEnumeration<?> enumeration) {
            setEnumeration(path, enumeration, true, flat, terminology);
            return true;
        } else if (value instanceof IPrimitiveType<?> prim) {
            addToConstructingFlat(path + "|value", translate(prim.getValueAsString(), null, terminology), flat);
            return true;
        } else {
            log.warn("openEhrType is DV_CODED_TEXT but extracted value is not CodeableConcept; is {}",
                     value.getClass());
        }
        return false;
    }


    private void setDisplay(String path, IBaseCoding coding, JsonObject flat, Terminology terminology) {
        if (StringUtils.isNotBlank(coding.getDisplay())) {
            addToConstructingFlat(path + "|value", translate(coding.getDisplay(), coding.getSystem(), terminology),
                                  flat);
        } else if (StringUtils.isNotBlank(coding.getCode())) {
            addToConstructingFlat(path + "|value", translate(coding.getCode(), coding.getSystem(), terminology), flat);
        }
    }


    private void setTerminology(String path, IBaseCoding coding, JsonObject flat,
                                final Terminology terminology) {
        final String translatedSystem = translateSystem(coding.getCode(),
                                                        coding.getSystem(),
                                                        coding.getDisplay(),
                                                        terminology);
        final String version = coding.getVersion();
        if (translatedSystem == null && StringUtils.isNotBlank(version)) {
            // TERMINOLOGY_ID lexical form: name(version), no space. The version is kept whole (also a SNOMED
            // edition/version URI), so the way back gives the same Coding.version.
            addToConstructingFlat(path, coding.getSystem() + "(" + version + ")", flat);
        } else {
            addToConstructingFlat(path, translatedSystem == null ? coding.getSystem() : translatedSystem, flat);
        }
    }

    /**
     * Adds additional codings from a CodeableConcept as mappings in the openEHR flat format
     *
     * @param path The base path for the mappings
     * @param codings The list of codings (first one is skipped as it's the primary coding)
     * @param flat The JSON object to add the mappings to
     */
    private void addAdditionalCodingsAsMappings(String path, List<IBaseCoding> codings, JsonObject flat,
                                                Terminology terminology) {
        int mappingIndex = 0;
        for (int i = 1; i < codings.size(); i++) {
            IBaseCoding coding = codings.get(i);
            if (StringUtils.isBlank(coding.getCode())) {
                continue;
            }
            String mappingPath = path + "/_mapping:" + mappingIndex++;

            addToConstructingFlat(mappingPath + "|match", "=", flat);
            addToConstructingFlat(mappingPath + "/target|preferred_term",
                                  translate(coding.getDisplay(), coding.getSystem(), terminology), flat);
            addToConstructingFlat(mappingPath + "/target|code",
                                  translate(coding.getCode(), coding.getSystem(), coding.getDisplay(), terminology), flat);
            setTerminology(mappingPath + "/target|terminology", coding, flat, terminology);
        }
    }

    public boolean setNullFlavourForDataAbsentReason(final String openEhrPath,
                                                     final IBase dataAbsentReasonValue,
                                                     final JsonObject constructingFlat) {
        if (constructingFlat == null || StringUtils.isBlank(openEhrPath) || dataAbsentReasonValue == null) {
            return false;
        }
        final String basePath = extractNullFlavourBasePath(openEhrPath);
        if (StringUtils.isBlank(basePath)) {
            return false;
        }
        final NullFlavourAttributes attributes = resolveNullFlavour(dataAbsentReasonValue);
        if (attributes == null) {
            return false;
        }

        addToConstructingFlat(basePath + "|value", attributes.getValue(), constructingFlat);
        addToConstructingFlat(basePath + "|code", attributes.getCode(), constructingFlat);
        addToConstructingFlat(basePath + "|terminology", NULL_FLAVOUR_TERMINOLOGY, constructingFlat);
        return true;
    }

    private String extractNullFlavourBasePath(final String openEhrPath) {
        final int pipeIndex = openEhrPath.indexOf('|');
        if (pipeIndex >= 0) {
            return openEhrPath.substring(0, pipeIndex);
        }
        return openEhrPath;
    }

    private NullFlavourAttributes resolveNullFlavour(final IBase value) {
        if (value == null) {
            return null;
        }
        if (value instanceof IBaseExtension<?, ?> extension) {
            if (!DATA_ABSENT_REASON_URL.equals(extension.getUrl())) {
                return null;
            }
            return resolveNullFlavour(extension.getValue());
        }
        if (isCodeableConcept(value)) {
            for (IBaseCoding coding : getCodeableConceptCodings(value)) {
                final NullFlavourAttributes mapped = resolveNullFlavourFromCoding(coding);
                if (mapped != null) {
                    return mapped;
                }
            }
            return mapDataAbsentReasonCode(getCodeableConceptText(value));
        }
        if (value instanceof IBaseCoding coding) {
            return resolveNullFlavourFromCoding(coding);
        }
        if (value instanceof IBaseEnumeration<?> enumeration) {
            return mapDataAbsentReasonCode(enumeration.getValueAsString());
        }
        if (hasPrimitiveValue(value)) {
            return mapDataAbsentReasonCode(getPrimitiveValue(value));
        }
        return null;
    }

    private NullFlavourAttributes resolveNullFlavourFromCoding(final IBaseCoding coding) {
        if (coding == null) {
            return null;
        }
        if (StringUtils.isNotBlank(coding.getSystem())
                && !DATA_ABSENT_REASON_SYSTEMS.contains(coding.getSystem())) {
            return null;
        }
        return mapDataAbsentReasonCode(coding.getCode());
    }

    private NullFlavourAttributes mapDataAbsentReasonCode(final String code) {
        if (StringUtils.isBlank(code)) {
            return null;
        }
        final String normalized = code.toLowerCase(Locale.ROOT);
        switch (normalized) {
            case "unknown":
            case "asked-unknown":
            case "temp-unknown":
            case "not-asked":
            case "not-a-number":
            case "negative-infinity":
            case "positive-infinity":
            case "not-performed":
            case "other":
                return NullFlavourAttributes.UNKNOWN;
            case "asked-declined":
            case "masked":
            case "not-permitted":
                return NullFlavourAttributes.MASKED;
            case "not-applicable":
            case "unsupported":
                return NullFlavourAttributes.NOT_APPLICABLE;
            case "as-text":
            case "error":
            default:
                return NullFlavourAttributes.NO_INFORMATION;
        }
    }

    private boolean handleIdentifier(String path, final IBase value, final boolean isMultipleTypes,
                                     final JsonObject flat,
                                     final Terminology terminology) {
        if (isMultipleTypes && !path.endsWith(FhirConnectConst.LEAF_TYPE_IDENTIFIER_VALUE)) {
            path = path + "/" + FhirConnectConst.LEAF_TYPE_IDENTIFIER_VALUE;
        }
        if (isIdentifier(value)) {
            addToConstructingFlat(path + "|id",
                                  translate(getIdentifierValue(value), getIdentifierSystem(value), terminology),
                                  flat);
            addToConstructingFlat(path + "|issuer", normalizeIdentifierSystem(getIdentifierSystem(value)), flat);
            addToConstructingFlat(path + "|type", buildIdentifierTypeString(value), flat);
            addToConstructingFlat(path + "|assigner", buildIdentifierAssignerString(value), flat);
            return true;
        } else if (value instanceof IPrimitiveType<?> prim) {
            addToConstructingFlat(path + "|id", translate(prim.getValueAsString(), null, terminology), flat);
            return true;
        } else {
            log.warn("openEhrType is IDENTIFIER but extracted value is not Identifier; is {}", value.getClass());
        }
        return false;
    }

    private String normalizeIdentifierSystem(final String system) {
        if (StringUtils.isBlank(system)) {
            return system;
        }
        if (system.startsWith(OPENEHR_IDENTIFIER_SENTINEL_PREFIX)) {
            String trimmed = system.substring(OPENEHR_IDENTIFIER_SENTINEL_PREFIX.length());
            while (trimmed.startsWith("/") || trimmed.startsWith("#")) {
                trimmed = trimmed.substring(1);
            }
            return trimmed;
        }
        return system;
    }

    private String buildIdentifierTypeString(final IBase value) {
        final IBaseCoding coding = getIdentifierTypeCodingFirstRep(value);
        if (coding == null) {
            return null;
        }
        final String code = coding.getCode();
        if (StringUtils.isBlank(code)) {
            return null;
        }
        final String system = stripIdentifierSentinelSystem(coding.getSystem());
        if (StringUtils.isNotBlank(system)) {
            return system + "::" + code;
        }
        return code;
    }

    /**
     * Drops the {@code http://openehr.org/identifier/...} placeholder system that
     * {@code IdentifierParser} invents on the openEHR → FHIR leg for a DV_IDENTIFIER {@code |type} or
     * {@code |assigner} that carried no system of its own.
     * <p>
     * The placeholder means "there was no real system here", so re-emitting it as
     * {@code system::value} would corrupt the value on the way back: {@code Prescription number}
     * would return as {@code http://openehr.org/identifier/type::Prescription number}. This mirrors
     * what {@link #normalizeIdentifierSystem(String)} already does for {@code |issuer}, which is why
     * that field round-tripped correctly while these two did not. A genuine system set by the source
     * FHIR is not affected and is still preserved.
     */
    private String stripIdentifierSentinelSystem(final String system) {
        if (StringUtils.isBlank(system)) {
            return system;
        }
        return system.startsWith(OPENEHR_IDENTIFIER_SENTINEL_PREFIX) ? null : system;
    }

    private String buildIdentifierAssignerString(final IBase value) {
        final String[] assignerInfo = getIdentifierAssignerInfo(value);
        if (assignerInfo == null) {
            return null;
        }
        // assignerInfo[0] = display, assignerInfo[1] = assignerIdentifierSystem, assignerInfo[2] = assignerIdentifierValue
        final String display = assignerInfo[0];
        final String assignerIdSystem = assignerInfo[1];
        final String assignerIdValue = assignerInfo[2];
        if (assignerIdSystem == null && assignerIdValue == null) {
            return display;
        }
        final String chosenValue = StringUtils.isNotBlank(assignerIdValue) ? assignerIdValue : display;
        if (StringUtils.isBlank(chosenValue)) {
            return null;
        }
        final String system = stripIdentifierSentinelSystem(assignerIdSystem);
        if (StringUtils.isNotBlank(system)) {
            return system + "::" + chosenValue;
        }
        return chosenValue;
    }

    private boolean handlePartyIdentifier(final String path, final IBase value, final boolean isMultipleTypes,
                                          final JsonObject flat,
                                          final Terminology terminology) {
        if (isEmptyReference(value)) {
            return true; // no party to add; an id_scheme without an id is rejected by the flat unmarshaller
        }
        if (value instanceof IPrimitiveType<?> prim) {
            addToConstructingFlat(path + "|name", translate(prim.getValueAsString(), null, terminology), flat);
            return true;
        } else if (isIdentifier(value)) {
            if (path.endsWith("_external_ref")) {
                final String noExternalRef = path.replace("/_external_ref", "");
                addToConstructingFlat(noExternalRef + "|id", getIdentifierValue(value), flat);
                final String identifierSystem = getIdentifierSystem(value);
                addToConstructingFlat(noExternalRef + "|id_scheme", identifierSystem == null ? "N/A" : identifierSystem,
                                      flat);
                addToConstructingFlat(noExternalRef + "|id_namespace", identifierSystem == null ? "N/A" : identifierSystem,
                                      flat);
            } else {
                addToConstructingFlat(path + "/_identifier:0|id",
                                      translate(getIdentifierValue(value), getIdentifierSystem(value), terminology),
                                      flat);
                addToConstructingFlat(path + "/_identifier:0|assigner", getIdentifierSystem(value), flat);
                addToConstructingFlat(path + "/_identifier:0|type", getIdentifierTypeText(value), flat);
                // if coding.code exists, it should override the type
                final IBaseCoding typeCoding = getIdentifierTypeCodingFirstRep(value);
                if (typeCoding != null) {
                    addToConstructingFlat(path + "/_identifier:0|type", typeCoding.getCode(), flat);
                }
            }
            return true;
        } else if (value instanceof IBaseReference reference) {
            final String id = reference.getReferenceElement().getValue();
            if (StringUtils.isEmpty(id)) {
                // no reference: the party is named by its display and identified by its logical identifier, if any.
                // An |id_scheme without an |id is rejected by the flat unmarshaller.
                addToConstructingFlat(path + "|name", reference.getDisplayElement().getValueAsString(), flat);
                final String[] identifier = referenceIdentifier(reference);
                if (StringUtils.isNotEmpty(identifier[0])) {
                    addToConstructingFlat(path + "|id", identifier[0], flat);
                    addToConstructingFlat(path + "|id_scheme", identifier[1] == null ? "N/A" : identifier[1], flat);
                    addToConstructingFlat(path + "|id_namespace", identifier[1] == null ? "N/A" : identifier[1], flat);
                }
                return true;
            }
            addToConstructingFlat(path + "|id", id, flat);
            final String baseUrl = reference.getReferenceElement().getBaseUrl();
            addToConstructingFlat(path + "|id_scheme", baseUrl == null ? "N/A" : baseUrl,
                                  flat);
            addToConstructingFlat(path + "|id_namespace", baseUrl == null ? "N/A" : baseUrl,
                                  flat);
            return true;
        } else {
            log.warn(
                    "openEhrType is DV_PARTY_IDENTIFIED but extracted value is not primitive or Identifier; is {}",
                    value.getClass());
        }
        return false;
    }

    /**
     * The value and system of a Reference's logical identifier, on any supported FHIR version; nulls if it has none.
     */
    private static String[] referenceIdentifier(final IBaseReference reference) {
        if (reference instanceof Reference r4Reference) {
            return new String[]{r4Reference.getIdentifier().getValue(), r4Reference.getIdentifier().getSystem()};
        } else if (reference instanceof org.hl7.fhir.r5.model.Reference r5Reference) {
            return new String[]{r5Reference.getIdentifier().getValue(), r5Reference.getIdentifier().getSystem()};
        } else if (reference instanceof org.hl7.fhir.dstu3.model.Reference r3Reference) {
            return new String[]{r3Reference.getIdentifier().getValue(), r3Reference.getIdentifier().getSystem()};
        } else if (reference instanceof org.hl7.fhir.r4b.model.Reference r4bReference) {
            return new String[]{r4bReference.getIdentifier().getValue(), r4bReference.getIdentifier().getSystem()};
        }
        return new String[]{null, null};
    }

    /**
     * A Reference with no reference, identifier, display or extension, e.g. Procedure.performer.actor of a performer
     * that was created empty.
     */
    private static boolean isEmptyReference(final IBase value) {
        return value instanceof IBaseReference && value.isEmpty();
    }

    private boolean handleParticipation(final String path, final IBase value, final boolean isMultipleTypes,
                                        final JsonObject flat,
                                        final Terminology terminology) {
        if (isEmptyReference(value)) {
            return true; // no participant to add; an id_scheme without an id is rejected by the flat unmarshaller
        }
        final String participationPath = path.replace("other_participations", "_other_participation");
        if (value instanceof IBaseReference reference) {
            addToConstructingFlat(participationPath + "|name", reference.getDisplayElement().getValueAsString(), flat);
            IIdType referenceElement = reference.getReferenceElement();
            if (referenceElement != null && !referenceElement.isEmpty()) {
                addToConstructingFlat(participationPath + "|id", referenceElement.getValue(), flat);
                final String baseUrl =
                        referenceElement.getBaseUrl() == null ? "http://hl7.org/fhir" : referenceElement.getBaseUrl();
                addToConstructingFlat(participationPath + "|id_namespace", translate(baseUrl, null, terminology), flat);
                addToConstructingFlat(participationPath + "|id_scheme", referenceElement.getResourceType(), flat);
            } else {
                final String[] identifier = referenceIdentifier(reference);
                final String identifierValue = identifier[0];
                final String identifierSystem = identifier[1];
                // no id to qualify: an |id_scheme without an |id is rejected by the flat unmarshaller
                if (StringUtils.isNotEmpty(identifierValue)) {
                    addToConstructingFlat(participationPath + "|id", identifierValue, flat);
                    addToConstructingFlat(participationPath + "|id_namespace",
                                          translate(identifierSystem, null, terminology), flat);
                    addToConstructingFlat(participationPath + "|id_scheme", "Base", flat);
                }
            }
            return true;
        } else if (isCodeableConcept(value)) {
            // first text, else the rest
            final String codeableConceptText = getCodeableConceptText(value);
            addToConstructingFlat(participationPath + "|function", codeableConceptText, flat);
            for (IBaseCoding coding : getCodeableConceptCodings(value)) {
                if (coding.isEmpty()) {
                    continue;
                }
                final String code = coding.getCode();
                addToConstructingFlat(participationPath + "|function", code, flat);
            }

            return true;
        } else {
            log.warn(
                    "openEhrType is DV_PARTICIPATION but extracted value is not Reference; is {}",
                    value.getClass());
        }
        return false;
    }

    private boolean handlePartyProxy(final String path, final IBase value, final boolean isMultipleTypes,
                                     final JsonObject flat,
                                     final Terminology terminology) {
        if (value instanceof IPrimitiveType<?> prim) {
            addToConstructingFlat(path + "|name", translate(prim.getValueAsString(), null, terminology), flat);
            return true;
        } else if (isIdentifier(value)) {
            addToConstructingFlat(path + "|id", getIdentifierValue(value), flat);
            addToConstructingFlat(path + "|id_scheme", getIdentifierSystem(value), flat);
            addToConstructingFlat(path + "|id_namespace", getIdentifierSystem(value), flat);
            return true;
        } else {
            log.warn(
                    "openEhrType is CODE_PHRASE but extracted value is not Coding, Extension, CodeableConcept or Enumeration; is {}",
                    value.getClass());
        }
        return false;
    }

    private boolean handleDateTimeEvent(final String path, final IBase value, final boolean isMultipleTypes,
                                        final JsonObject flat) {
        if (value != null && "dateTime".equals(value.fhirType())) {
            final String withOffset = getOffsetPreservingDateTimeString(value);
            if (withOffset != null) {
                addToConstructingFlat(path + "/time", withOffset, flat);
                return true;
            }
            final java.util.Date date = getDateValue(value);
            if (date != null) {
                addToConstructingFlat(path + "/time", openFhirMapperUtils.dateTimeToString(date), flat);
            }
            return true;
        } else {
            log.warn(
                    "openEhrType is EVENT but extracted value is not DateTimeType; is {}",
                    value != null ? value.getClass() : "null");
        }
        return false;
    }

    private boolean handleCodePhrase(final MappingHelper mappingHelper, String path, final IBase value,
                                     final boolean isMultipleTypes, final JsonObject flat,
                                     final String openEhrType, final Terminology terminology,
                                     final List<OfCoding> availableCodes,
                                     final CodedTextPreferredTerms preferredTerms) {
        if (isMultipleTypes && !path.endsWith(FhirConnectConst.LEAF_TYPE_CODED_TEXT_VALUE)) {
            path = path + "/" + FhirConnectConst.LEAF_TYPE_CODED_TEXT_VALUE;
        }
        if (value instanceof IBaseCoding coding) {
            addToConstructingFlat(path + "|code",
                                  translate(coding.getCode(), coding.getSystem(), coding.getDisplay(), terminology), flat);
            addToConstructingFlat(path + "|value",
                                  translate(coding.getCode(), coding.getSystem(), coding.getDisplay(), terminology), flat);
            setTerminology(path + "|terminology", coding, flat, terminology);
            return true;
        } else if (value instanceof IBaseExtension<?, ?> extension) {
            setOpenEhrValue(mappingHelper, path, extension.getValue(), openEhrType, isMultipleTypes, flat, terminology,
                            availableCodes, preferredTerms);
            return true;
        } else if (isCodeableConcept(value)) {
            setOpenEhrValue(mappingHelper, path, getCodeableConceptCodingFirstRep(value), openEhrType, isMultipleTypes,
                            flat, terminology, availableCodes, preferredTerms);
            return true;
        } else if (value instanceof IBaseEnumeration<?> enumeration) {
            setEnumeration(path, enumeration, false, flat, terminology);
            return true;
        } else {
            log.warn(
                    "openEhrType is CODE_PHRASE but extracted value is not Coding, Extension, CodeableConcept or Enumeration; is {}",
                    value.getClass());
        }
        return false;
    }

    private boolean handleDvBool(String path, final IBase value, final boolean isMultipleTypes, final JsonObject flat) {
        if (isMultipleTypes && !path.endsWith(FhirConnectConst.LEAF_TYPE_BOOLEAN_VALUE)) {
            path = path + "/" + FhirConnectConst.LEAF_TYPE_BOOLEAN_VALUE;
        }
        if (value instanceof IBaseBooleanDatatype booleanType) {
            addToConstructingBoolean(path, booleanType.getValue(), flat);
            return true;
        } else {
            log.warn("openEhrType is DV_BOOL but extracted value is not BooleanType; is {}", value.getClass());
        }
        return false;
    }

    private void addValuePerFhirType(final MappingHelper mappingHelper, final IBase fhirValue, String openEhrPath,
                                     final boolean isMultipleTypes, final JsonObject constructingFlat,
                                     final String openehrType, final Terminology terminology,
                                     final List<OfCoding> availableCodes) {
        if (isMultipleTypes) {
            openEhrPath = openEhrPath + "/" + FhirConnectConst.getLeafTypeForRmType(openehrType);
        }

        if (isQuantity(fhirValue) || isDuration(fhirValue)) {
            // A Duration reaching a text node keeps its unit: "PT30M" reads back as a duration,
            // whereas the bare magnitude "30" no longer says what it measured.
            final String isoDuration = isDuration(fhirValue) ? quantityToIso8601Duration(fhirValue) : null;
            final java.math.BigDecimal qValue = getQuantityValue(fhirValue);
            if (isoDuration != null) {
                addToConstructingFlat(openEhrPath, isoDuration, constructingFlat);
            } else if (qValue != null) {
                addToConstructingFlat(openEhrPath, qValue.toPlainString(), constructingFlat);
            }
        } else if (fhirValue instanceof IBaseCoding extractedCoding) {
            // a Coding here and in the branch below, which has no preferred term to hold
            handleCodePhrase(mappingHelper, openEhrPath, extractedCoding, false, constructingFlat, openehrType,
                             terminology, availableCodes, new CodedTextPreferredTerms());
        } else if (isCodeableConcept(fhirValue)) {
            handleDvCodedText(mappingHelper, openEhrPath, getCodeableConceptCodingFirstRep(fhirValue), false,
                              constructingFlat, terminology, new CodedTextPreferredTerms());
        } else if (fhirValue != null && "dateTime".equals(fhirValue.fhirType())) {
            final String withOffset = getOffsetPreservingDateTimeString(fhirValue);
            if (withOffset != null) {
                addToConstructingFlat(openEhrPath, withOffset, constructingFlat);
            } else {
                final java.util.Date date = getDateValue(fhirValue);
                if (date != null) {
                    addToConstructingFlat(openEhrPath, openFhirMapperUtils.dateTimeToString(date), constructingFlat);
                }
            }
        } else if (fhirValue != null && "Annotation".equals(fhirValue.fhirType())) {
            addToConstructingFlat(openEhrPath, translate(getAnnotationText(fhirValue), null, terminology),
                                  constructingFlat);
        } else if (fhirValue != null && "Address".equals(fhirValue.fhirType())) {
            addToConstructingFlat(openEhrPath, translate(getAddressText(fhirValue), null, terminology),
                                  constructingFlat);
        } else if (fhirValue != null && "HumanName".equals(fhirValue.fhirType())) {
            addToConstructingFlat(openEhrPath, translate(getHumanNameText(fhirValue), null, terminology),
                                  constructingFlat);
        } else if (fhirValue instanceof IBaseExtension<?, ?> extracted) {
            if (hasPrimitiveValue(extracted.getValue())) {
                addValuePerFhirType(mappingHelper, extracted.getValue(), openEhrPath, false, constructingFlat,
                                    openehrType, terminology,
                                    availableCodes);
            }
        } else if (hasPrimitiveValue(fhirValue)) {
            addToConstructingFlat(openEhrPath, translate(getPrimitiveValue(fhirValue), null, terminology),
                                  constructingFlat);
        } else {
            log.error("Unsupported fhir value toString!: {}", fhirValue);
        }
    }

    /**
     * Writes a FHIR enumeration (a {@code code} element such as {@code MedicationAdministration.status}) as a
     * coded text. An enumeration carries no display of its own, so {@code |value} takes the display the
     * terminology translation returns (an inline mapping's or a ConceptMap target's) when it has one.
     * <p>
     * Without a display it falls back to the translated <em>code</em>, and only to the enumeration's own
     * value when nothing was translated at all — a mapping that translates {@code permit -> at0035} without
     * naming a term means the openEHR side of that pair, not the FHIR token it came from, which would
     * otherwise leak into the composition.
     *
     * @param withTerminology whether to write {@code |terminology} from the translation (a DV_CODED_TEXT
     *                        does, a CODE_PHRASE does not)
     */
    private void setEnumeration(final String path, final IBaseEnumeration<?> enumeration,
                                final boolean withTerminology, final JsonObject flat,
                                final Terminology terminology) {
        final String enumVal = enumeration.getValueAsString();
        final Coding translated = translateCoding(enumVal, null, terminology);
        final boolean hasCode = translated != null && StringUtils.isNotBlank(translated.getCode());
        final boolean hasDisplay = translated != null && StringUtils.isNotBlank(translated.getDisplay());
        addToConstructingFlat(path + "|code", hasCode ? translated.getCode() : enumVal, flat);
        if (withTerminology && translated != null && StringUtils.isNotBlank(translated.getSystem())) {
            addToConstructingFlat(path + "|terminology", translated.getSystem(), flat);
        }
        final String value = hasDisplay ? translated.getDisplay() : hasCode ? translated.getCode() : enumVal;
        addToConstructingFlat(path + "|value", value, flat);
    }

    private Coding translateCoding(final String value, final String system, final Terminology terminology) {
        return translateCoding(value, system, null, terminology);
    }

    /**
     * @param display the display of the coding {@code value} is the code of, when translating a coding; the
     *                translator hands it back for a system-only rewrite, so the term is not lost
     */
    private Coding translateCoding(final String value, final String system, final String display,
                                   final Terminology terminology) {
        if (StringUtils.isBlank(value) || terminology == null) {
            return null;
        }
        return terminologyTranslator.translateToOpenEhr(value, system, display, null, terminology, null);
    }

    private String translate(final String value, final String system, final Terminology terminology) {
        return translate(value, system, null, terminology);
    }

    private String translate(final String value, final String system, final String display,
                             final Terminology terminology) {
        final Coding translated = translateCoding(value, system, display, terminology);
        if (translated != null && StringUtils.isNotBlank(translated.getCode())) {
            return translated.getCode();
        }
        return value;
    }

    private String translateSystem(final String value, final String system, final String display,
                                   final Terminology terminology) {
        final Coding translated = translateCoding(value, system, display, terminology);
        if (translated != null && StringUtils.isNotBlank(translated.getSystem())) {
            return translated.getSystem();
        }
        return null;
    }

    private static String stringAt(final JsonObject flat, final String key) {
        return flat.has(key) && flat.get(key).isJsonPrimitive() ? flat.get(key).getAsString() : null;
    }

    final void addToConstructingFlat(final String key, final String value, final JsonObject constructingFlat) {
        if (StringUtils.isEmpty(value)) {
            return;
        }

        if (isContextStartKey(key)) {
            toUpdateContextBoundary(key, value, constructingFlat, true);
            return;
        }

        if (isContextEndKey(key)) {
            toUpdateContextBoundary(key, value, constructingFlat, false);
            return;
        }

        log.debug("Setting value {} on path {}", value, key);
        constructingFlat.add(key, new JsonPrimitive(value));
    }

    private boolean isContextStartKey(final String key) {
        return key.contains("/context/") && key.endsWith("start_time");
    }

    private boolean isContextEndKey(final String key) {
        if (!key.contains("/context/")) {
            return false;
        }
        return key.endsWith("_end_time") || key.endsWith("/end_time");
    }

    private void toUpdateContextBoundary(final String key,
                                         final String candidateValue,
                                         final JsonObject constructingFlat,
                                         final boolean pickEarliest) {
        final var existing = constructingFlat.get(key);
        if (existing == null || existing.isJsonNull()) {
            constructingFlat.add(key, new JsonPrimitive(candidateValue));
            return;
        }

        final String existingValue = existing.getAsString();
        final Date existingDate = openFhirMapperUtils.stringToDate(existingValue);
        final Date candidateDate = openFhirMapperUtils.stringToDate(candidateValue);

        if (existingDate == null || candidateDate == null) {
            final boolean shouldReplace = pickEarliest
                    ? candidateValue.compareTo(existingValue) < 0
                    : candidateValue.compareTo(existingValue) > 0;
            if (shouldReplace) {
                constructingFlat.add(key, new JsonPrimitive(candidateValue));
            }
            return;
        }

        final boolean shouldReplace = pickEarliest ? candidateDate.before(existingDate)
                : candidateDate.after(existingDate);
        if (shouldReplace) {
            constructingFlat.add(key, new JsonPrimitive(candidateValue));
        }
    }

    final void addToConstructingBoolean(final String key, final Boolean value, final JsonObject constructingFlat) {
        if (value == null) {
            return;
        }
        constructingFlat.addProperty(key, value);
    }

    final void addToConstructingFlatDouble(final String key, final Double value, final JsonObject constructingFlat) {
        if (value == null) {
            return;
        }
        constructingFlat.add(key, new JsonPrimitive(value));
    }

    final void addToConstructingFlatInteger(final String key, final Integer value, final JsonObject constructingFlat) {
        if (value == null) {
            return;
        }
        constructingFlat.add(key, new JsonPrimitive(value));
    }

    // ── Version-agnostic type helpers ──────────────────────────────────────────

    private static boolean isQuantity(final IBase value) {
        return value != null && "Quantity".equals(value.fhirType());
    }

    /**
     * A FHIR Duration is a Quantity specialisation but reports its own {@code fhirType()}, so it does
     * not satisfy {@link #isQuantity}. The two are kept apart deliberately: a Duration carries a UCUM
     * time code and belongs in a DV_DURATION, not in the {@code |magnitude}/{@code |unit} pair a
     * DV_QUANTITY would write.
     */
    private static boolean isDuration(final IBase value) {
        return value != null && "Duration".equals(value.fhirType());
    }

    private static java.math.BigDecimal getQuantityValue(final IBase value) {
        if (value instanceof org.hl7.fhir.r4.model.Quantity q) {
            return q.getValue();
        }
        if (value instanceof org.hl7.fhir.dstu3.model.Quantity q) {
            return q.getValue();
        }
        if (value instanceof org.hl7.fhir.r4b.model.Quantity q) {
            return q.getValue();
        }
        if (value instanceof org.hl7.fhir.r5.model.Quantity q) {
            return q.getValue();
        }
        return null;
    }

    private static String getQuantityUnit(final IBase value) {
        if (value instanceof org.hl7.fhir.r4.model.Quantity q) {
            return q.getUnit();
        }
        if (value instanceof org.hl7.fhir.dstu3.model.Quantity q) {
            return q.getUnit();
        }
        if (value instanceof org.hl7.fhir.r4b.model.Quantity q) {
            return q.getUnit();
        }
        if (value instanceof org.hl7.fhir.r5.model.Quantity q) {
            return q.getUnit();
        }
        return null;
    }

    private static String getQuantityCode(final IBase value) {
        if (value instanceof org.hl7.fhir.r4.model.Quantity q) {
            return q.getCode();
        }
        if (value instanceof org.hl7.fhir.dstu3.model.Quantity q) {
            return q.getCode();
        }
        if (value instanceof org.hl7.fhir.r4b.model.Quantity q) {
            return q.getCode();
        }
        if (value instanceof org.hl7.fhir.r5.model.Quantity q) {
            return q.getCode();
        }
        return null;
    }

    private static String getQuantitySystem(final IBase value) {
        if (value instanceof org.hl7.fhir.r4.model.Quantity q) {
            return q.getSystem();
        }
        if (value instanceof org.hl7.fhir.dstu3.model.Quantity q) {
            return q.getSystem();
        }
        if (value instanceof org.hl7.fhir.r4b.model.Quantity q) {
            return q.getSystem();
        }
        if (value instanceof org.hl7.fhir.r5.model.Quantity q) {
            return q.getSystem();
        }
        return null;
    }

    private static boolean isRatio(final IBase value) {
        return value != null && "Ratio".equals(value.fhirType());
    }

    private static IBase getRatioNumerator(final IBase value) {
        if (value instanceof org.hl7.fhir.r4.model.Ratio r) {
            return r.getNumerator();
        }
        if (value instanceof org.hl7.fhir.dstu3.model.Ratio r) {
            return r.getNumerator();
        }
        if (value instanceof org.hl7.fhir.r4b.model.Ratio r) {
            return r.getNumerator();
        }
        if (value instanceof org.hl7.fhir.r5.model.Ratio r) {
            return r.getNumerator();
        }
        return null;
    }

    private static boolean isPeriod(final IBase value) {
        return value != null && "Period".equals(value.fhirType());
    }

    private static java.util.Date getPeriodStart(final IBase value) {
        if (value instanceof org.hl7.fhir.r4.model.Period p) {
            return p.getStart();
        }
        if (value instanceof org.hl7.fhir.dstu3.model.Period p) {
            return p.getStart();
        }
        if (value instanceof org.hl7.fhir.r4b.model.Period p) {
            return p.getStart();
        }
        if (value instanceof org.hl7.fhir.r5.model.Period p) {
            return p.getStart();
        }
        return null;
    }

    private static java.util.Date getPeriodEnd(final IBase value) {
        if (value instanceof org.hl7.fhir.r4.model.Period p) {
            return p.getEnd();
        }
        if (value instanceof org.hl7.fhir.dstu3.model.Period p) {
            return p.getEnd();
        }
        if (value instanceof org.hl7.fhir.r4b.model.Period p) {
            return p.getEnd();
        }
        if (value instanceof org.hl7.fhir.r5.model.Period p) {
            return p.getEnd();
        }
        return null;
    }

    private static boolean isRange(final IBase value) {
        return value != null && "Range".equals(value.fhirType());
    }

    private static IBase getRangeLow(final IBase value) {
        if (value instanceof org.hl7.fhir.r4.model.Range r) {
            return r.getLow();
        }
        if (value instanceof org.hl7.fhir.dstu3.model.Range r) {
            return r.getLow();
        }
        if (value instanceof org.hl7.fhir.r4b.model.Range r) {
            return r.getLow();
        }
        if (value instanceof org.hl7.fhir.r5.model.Range r) {
            return r.getLow();
        }
        return null;
    }

    private static IBase getRangeHigh(final IBase value) {
        if (value instanceof org.hl7.fhir.r4.model.Range r) {
            return r.getHigh();
        }
        if (value instanceof org.hl7.fhir.dstu3.model.Range r) {
            return r.getHigh();
        }
        if (value instanceof org.hl7.fhir.r4b.model.Range r) {
            return r.getHigh();
        }
        if (value instanceof org.hl7.fhir.r5.model.Range r) {
            return r.getHigh();
        }
        return null;
    }

    private static boolean isCodeableConcept(final IBase value) {
        return value != null && "CodeableConcept".equals(value.fhirType());
    }

    private static List<IBaseCoding> getCodeableConceptCodings(final IBase value) {
        if (value instanceof org.hl7.fhir.r4.model.CodeableConcept cc) {
            return new java.util.ArrayList<>(cc.getCoding());
        }
        if (value instanceof org.hl7.fhir.dstu3.model.CodeableConcept cc) {
            return new java.util.ArrayList<>(cc.getCoding());
        }
        if (value instanceof org.hl7.fhir.r4b.model.CodeableConcept cc) {
            return new java.util.ArrayList<>(cc.getCoding());
        }
        if (value instanceof org.hl7.fhir.r5.model.CodeableConcept cc) {
            return new java.util.ArrayList<>(cc.getCoding());
        }
        return java.util.Collections.emptyList();
    }

    private static IBaseCoding getCodeableConceptCodingFirstRep(final IBase value) {
        final List<IBaseCoding> codings = getCodeableConceptCodings(value);
        return codings.isEmpty() ? null : codings.get(0);
    }

    private static String getCodeableConceptText(final IBase value) {
        if (value instanceof org.hl7.fhir.r4.model.CodeableConcept cc) {
            return cc.getText();
        }
        if (value instanceof org.hl7.fhir.dstu3.model.CodeableConcept cc) {
            return cc.getText();
        }
        if (value instanceof org.hl7.fhir.r4b.model.CodeableConcept cc) {
            return cc.getText();
        }
        if (value instanceof org.hl7.fhir.r5.model.CodeableConcept cc) {
            return cc.getText();
        }
        return null;
    }

    private static boolean isIdentifier(final IBase value) {
        return value != null && "Identifier".equals(value.fhirType());
    }

    private static String getIdentifierValue(final IBase value) {
        if (value instanceof org.hl7.fhir.r4.model.Identifier id) {
            return id.getValue();
        }
        if (value instanceof org.hl7.fhir.dstu3.model.Identifier id) {
            return id.getValue();
        }
        if (value instanceof org.hl7.fhir.r4b.model.Identifier id) {
            return id.getValue();
        }
        if (value instanceof org.hl7.fhir.r5.model.Identifier id) {
            return id.getValue();
        }
        return null;
    }

    private static String getIdentifierSystem(final IBase value) {
        if (value instanceof org.hl7.fhir.r4.model.Identifier id) {
            return id.getSystem();
        }
        if (value instanceof org.hl7.fhir.dstu3.model.Identifier id) {
            return id.getSystem();
        }
        if (value instanceof org.hl7.fhir.r4b.model.Identifier id) {
            return id.getSystem();
        }
        if (value instanceof org.hl7.fhir.r5.model.Identifier id) {
            return id.getSystem();
        }
        return null;
    }

    private static String getIdentifierTypeText(final IBase value) {
        if (value instanceof org.hl7.fhir.r4.model.Identifier id) {
            return id.getType().getText();
        }
        if (value instanceof org.hl7.fhir.dstu3.model.Identifier id) {
            return id.getType().getText();
        }
        if (value instanceof org.hl7.fhir.r4b.model.Identifier id) {
            return id.getType().getText();
        }
        if (value instanceof org.hl7.fhir.r5.model.Identifier id) {
            return id.getType().getText();
        }
        return null;
    }

    private static IBaseCoding getIdentifierTypeCodingFirstRep(final IBase value) {
        if (value instanceof org.hl7.fhir.r4.model.Identifier id) {
            return id.hasType() && id.getType().hasCoding() ? id.getType().getCodingFirstRep() : null;
        }
        if (value instanceof org.hl7.fhir.dstu3.model.Identifier id) {
            return id.hasType() && id.getType().hasCoding() ? id.getType().getCodingFirstRep() : null;
        }
        if (value instanceof org.hl7.fhir.r4b.model.Identifier id) {
            return id.hasType() && id.getType().hasCoding() ? id.getType().getCodingFirstRep() : null;
        }
        if (value instanceof org.hl7.fhir.r5.model.Identifier id) {
            return id.hasType() && id.getType().hasCoding() ? id.getType().getCodingFirstRep() : null;
        }
        return null;
    }

    /**
     * Returns [display, assignerIdSystem, assignerIdValue] or null if no assigner.
     */
    private static String[] getIdentifierAssignerInfo(final IBase value) {
        if (value instanceof org.hl7.fhir.r4.model.Identifier id) {
            if (!id.hasAssigner()) {
                return null;
            }
            final org.hl7.fhir.r4.model.Reference assigner = id.getAssigner();
            final String display = assigner.getDisplay();
            if (!assigner.hasIdentifier()) {
                return new String[]{display, null, null};
            }
            return new String[]{display, assigner.getIdentifier().getSystem(), assigner.getIdentifier().getValue()};
        }
        if (value instanceof org.hl7.fhir.dstu3.model.Identifier id) {
            if (!id.hasAssigner()) {
                return null;
            }
            final org.hl7.fhir.dstu3.model.Reference assigner = id.getAssigner();
            final String display = assigner.getDisplay();
            if (!assigner.hasIdentifier()) {
                return new String[]{display, null, null};
            }
            return new String[]{display, assigner.getIdentifier().getSystem(), assigner.getIdentifier().getValue()};
        }
        if (value instanceof org.hl7.fhir.r4b.model.Identifier id) {
            if (!id.hasAssigner()) {
                return null;
            }
            final org.hl7.fhir.r4b.model.Reference assigner = id.getAssigner();
            final String display = assigner.getDisplay();
            if (!assigner.hasIdentifier()) {
                return new String[]{display, null, null};
            }
            return new String[]{display, assigner.getIdentifier().getSystem(), assigner.getIdentifier().getValue()};
        }
        if (value instanceof org.hl7.fhir.r5.model.Identifier id) {
            if (!id.hasAssigner()) {
                return null;
            }
            final org.hl7.fhir.r5.model.Reference assigner = id.getAssigner();
            final String display = assigner.getDisplay();
            if (!assigner.hasIdentifier()) {
                return new String[]{display, null, null};
            }
            return new String[]{display, assigner.getIdentifier().getSystem(), assigner.getIdentifier().getValue()};
        }
        return null;
    }

    /**
     * The date/time exactly as the FHIR value spells it, when it carries a timezone offset.
     * <p>
     * openEHR's DV_DATE_TIME keeps the offset it was authored with, and so does the FHIR
     * {@code dateTime}. Going through {@link #getDateValue(IBase)} loses it twice over:
     * {@code java.util.Date} is a bare instant with no zone, and the formatters in
     * {@link OpenFhirMapperUtils} then re-render it in the server's default zone (their format string
     * has no offset field at all). The value came back both stripped of its offset and shifted to
     * whatever zone the server happened to run in. Reading the FHIR value's own lexical form keeps
     * the offset as written — {@code Z} stays {@code Z}, {@code +00:00} stays {@code +00:00} — and
     * the original wall-clock reading with it.
     * <p>
     * A zoneless value is also returned as written when it is at least second-precise: its lexical
     * form is the same string the {@code Date}-based fallback would render — except that the fallback
     * formatter has no fraction field, so sub-seconds ({@code 09:15:00.123}) silently truncated.
     * A source that genuinely carried no offset must not have one invented for it, and reading the
     * string as written cannot invent one.
     * <p>
     * Returns {@code null} when the value is not a date/time at all, or is zoneless at coarser than
     * second precision (e.g. {@code 2026-08}), which is the signal to fall back to the
     * {@code Date}-based formatting.
     */
    private static String getOffsetPreservingDateTimeString(final IBase value) {
        final String asString;
        final java.util.TimeZone timeZone;
        final ca.uhn.fhir.model.api.TemporalPrecisionEnum precision;
        if (value instanceof org.hl7.fhir.r4.model.BaseDateTimeType dt) {
            asString = dt.getValueAsString();
            timeZone = dt.getTimeZone();
            precision = dt.getPrecision();
        } else if (value instanceof org.hl7.fhir.dstu3.model.BaseDateTimeType dt) {
            asString = dt.getValueAsString();
            timeZone = dt.getTimeZone();
            precision = dt.getPrecision();
        } else if (value instanceof org.hl7.fhir.r4b.model.BaseDateTimeType dt) {
            asString = dt.getValueAsString();
            timeZone = dt.getTimeZone();
            precision = dt.getPrecision();
        } else if (value instanceof org.hl7.fhir.r5.model.BaseDateTimeType dt) {
            asString = dt.getValueAsString();
            timeZone = dt.getTimeZone();
            precision = dt.getPrecision();
        } else {
            return null;
        }
        if (timeZone != null) {
            return asString;
        }
        final boolean atLeastSecondPrecise = precision != null
                && precision.ordinal() >= ca.uhn.fhir.model.api.TemporalPrecisionEnum.SECOND.ordinal();
        return atLeastSecondPrecise ? asString : null;
    }

    /**
     * The Period's {@code start}/{@code end} as the elements themselves rather than bare
     * {@code Date}s, so {@link #getOffsetPreservingDateTimeString(IBase)} can read the offset off
     * them. {@code Period.getStart()} returns a {@code java.util.Date} and has already lost it.
     */
    private static IBase getPeriodStartElement(final IBase value) {
        if (value instanceof org.hl7.fhir.r4.model.Period p) {
            return p.getStartElement();
        }
        if (value instanceof org.hl7.fhir.dstu3.model.Period p) {
            return p.getStartElement();
        }
        if (value instanceof org.hl7.fhir.r4b.model.Period p) {
            return p.getStartElement();
        }
        if (value instanceof org.hl7.fhir.r5.model.Period p) {
            return p.getStartElement();
        }
        return null;
    }

    private static IBase getPeriodEndElement(final IBase value) {
        if (value instanceof org.hl7.fhir.r4.model.Period p) {
            return p.getEndElement();
        }
        if (value instanceof org.hl7.fhir.dstu3.model.Period p) {
            return p.getEndElement();
        }
        if (value instanceof org.hl7.fhir.r4b.model.Period p) {
            return p.getEndElement();
        }
        if (value instanceof org.hl7.fhir.r5.model.Period p) {
            return p.getEndElement();
        }
        return null;
    }

    private static java.util.Date getDateValue(final IBase value) {
        if (value instanceof org.hl7.fhir.r4.model.BaseDateTimeType dt) {
            return dt.getValue();
        }
        if (value instanceof org.hl7.fhir.dstu3.model.BaseDateTimeType dt) {
            return dt.getValue();
        }
        if (value instanceof org.hl7.fhir.r4b.model.BaseDateTimeType dt) {
            return dt.getValue();
        }
        if (value instanceof org.hl7.fhir.r5.model.BaseDateTimeType dt) {
            return dt.getValue();
        }
        return null;
    }

    private static String getAnnotationText(final IBase value) {
        if (value instanceof org.hl7.fhir.r4.model.Annotation a) {
            return a.getText();
        }
        if (value instanceof org.hl7.fhir.dstu3.model.Annotation a) {
            return a.getText();
        }
        if (value instanceof org.hl7.fhir.r4b.model.Annotation a) {
            return a.getText();
        }
        if (value instanceof org.hl7.fhir.r5.model.Annotation a) {
            return a.getText();
        }
        return null;
    }

    private static String getAddressText(final IBase value) {
        if (value instanceof org.hl7.fhir.r4.model.Address a) {
            return a.getText();
        }
        if (value instanceof org.hl7.fhir.dstu3.model.Address a) {
            return a.getText();
        }
        if (value instanceof org.hl7.fhir.r4b.model.Address a) {
            return a.getText();
        }
        if (value instanceof org.hl7.fhir.r5.model.Address a) {
            return a.getText();
        }
        return null;
    }

    private static String getHumanNameText(final IBase value) {
        if (value instanceof org.hl7.fhir.r4.model.HumanName n) {
            return n.getNameAsSingleString();
        }
        if (value instanceof org.hl7.fhir.dstu3.model.HumanName n) {
            return n.getNameAsSingleString();
        }
        if (value instanceof org.hl7.fhir.r4b.model.HumanName n) {
            return n.getNameAsSingleString();
        }
        if (value instanceof org.hl7.fhir.r5.model.HumanName n) {
            return n.getNameAsSingleString();
        }
        return null;
    }

    /**
     * Wraps a plain string as a version-agnostic IPrimitiveType for use as IBase.
     */
    private static IPrimitiveType<String> primitiveStringValue(final String value) {
        return new org.hl7.fhir.r4.model.StringType(value);
    }
}
