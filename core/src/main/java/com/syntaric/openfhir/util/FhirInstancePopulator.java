package com.syntaric.openfhir.util;

import com.syntaric.openfhir.fc.schema.terminology.Terminology;
import com.syntaric.openfhir.mapping.helpers.CodedTextPreferredTerms;
import com.syntaric.openfhir.mapping.helpers.DataWithIndex;
import com.syntaric.openfhir.mapping.helpers.MappingHelper;
import com.syntaric.openfhir.producers.FhirContextRegistry;
import com.syntaric.openfhir.terminology.TerminologyTranslatorInterface;

import java.lang.reflect.InvocationTargetException;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.Date;
import java.util.List;

import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.hl7.fhir.instance.model.api.IBase;
import org.hl7.fhir.instance.model.api.IBaseDatatype;
import org.hl7.fhir.instance.model.api.IBaseEnumeration;
import org.hl7.fhir.r4.model.*;
import org.hl7.fhir.r4.model.Timing.TimingRepeatComponent;
import org.hl7.fhir.utilities.xhtml.XhtmlNode;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * Used for populating a FHIR Base.
 *
 * <p>{@code data} is always an R4 {@link Base} (the internal representation produced by the
 * openEHR extraction pipeline). {@code toPopulate} may be any FHIR version's type
 * (STU3 / R4 / R4B / R5). Each {@code populate*} method first handles the R4 case
 * (same-version copy) and then falls through to version-aware helpers that apply the
 * extracted scalar values to the target object regardless of its FHIR version.
 */
@Slf4j
@Component
public class FhirInstancePopulator {

    private static final String UCUM_SYSTEM = "http://unitsofmeasure.org";

    private final PrePostFhirInstancePopulatorInterface prePostFhirInstancePopulatorInterface;
    private final TerminologyTranslatorInterface terminologyTranslator;
    private final FhirConditionEvaluator fhirConditionEvaluator;

    /**
     * Source of the R4 FHIRPath engine ({@code data} is always R4). The registry builds it exactly once; building
     * one parses every R4 StructureDefinition, so it must never be created per caller or per request thread.
     */
    private final FhirContextRegistry fhirContextRegistry;

    @Autowired
    public FhirInstancePopulator(final PrePostFhirInstancePopulatorInterface prePostFhirInstancePopulatorInterface,
                                 final TerminologyTranslatorInterface terminologyTranslator,
                                 final FhirConditionEvaluator fhirConditionEvaluator,
                                 final FhirContextRegistry fhirContextRegistry) {
        this.prePostFhirInstancePopulatorInterface = prePostFhirInstancePopulatorInterface;
        this.terminologyTranslator = terminologyTranslator;
        this.fhirConditionEvaluator = fhirConditionEvaluator;
        this.fhirContextRegistry = fhirContextRegistry;
    }

    public FhirInstancePopulator(final PrePostFhirInstancePopulatorInterface prePostFhirInstancePopulatorInterface,
                                 final TerminologyTranslatorInterface terminologyTranslator,
                                 final FhirConditionEvaluator fhirConditionEvaluator) {
        this(prePostFhirInstancePopulatorInterface, terminologyTranslator, fhirConditionEvaluator,
                new FhirContextRegistry());
    }

    public FhirInstancePopulator(final PrePostFhirInstancePopulatorInterface prePostFhirInstancePopulatorInterface,
                                 final TerminologyTranslatorInterface terminologyTranslator) {
        this(prePostFhirInstancePopulatorInterface, terminologyTranslator,
                new FhirConditionEvaluator(new OpenFhirStringUtils()));
    }

    /**
     * data can be anything from OpenEhrToFhir.valueToDataPoint, a limited set of things.
     * <p>
     * Populates an element with the data. Population logic depends on the type of toPopulate object
     */
    public void populateElement(final MappingHelper mappingHelper,
                                final Object toPopulate,
                                final DataWithIndex dataH,
                                final String modelName,
                                final String mappingName,
                                final String fromPath,
                                final String toPath,
                                final Terminology terminology) {
        populateElement(mappingHelper, toPopulate, dataH.getData(), modelName, mappingName, fromPath, toPath, dataH.getIndex(),
                terminology);
    }

    public void populateElement(final MappingHelper mappingHelper,
                                final Object toPopulate,
                                final Base data,
                                final String modelName,
                                final String mappingName,
                                final String fromPath,
                                final String toPath,
                                final int index,
                                final Terminology terminology) {
        prePostFhirInstancePopulatorInterface.prePopulateElement(mappingHelper, toPopulate, data, modelName, mappingName, fromPath, toPath, index, terminology);

        if (toPopulate instanceof Extension && data instanceof IBaseDatatype) {
            setExtensionValue((Extension) toPopulate, (IBaseDatatype) data);
            return;
        }

        if (toPopulate instanceof List) {
            populateListElement(mappingHelper, (List<?>) toPopulate, data, modelName, mappingName, fromPath, toPath, index,
                    terminology);
            return;
        }

        handleSpecificTypePopulation(toPopulate, data, terminology, mappingHelper);

        prePostFhirInstancePopulatorInterface.postPopulateElement(mappingHelper, toPopulate, data, modelName, mappingName, fromPath, toPath, index, terminology);
    }

    private Boolean objectIsEmpty(final Object lastElement) {
        try {
            return (Boolean) lastElement.getClass().getMethod("isEmpty").invoke(lastElement);
        } catch (InvocationTargetException | NoSuchMethodException | IllegalAccessException e) {
            return false;
        }
    }

    private void setExtensionValue(final Extension extension, final IBaseDatatype data) {
        extension.setValue(data);
    }

    private void populateListElement(final MappingHelper mappingHelper,
                                     final List<?> toPopulate, final Base data, final String modelName,
                                     final String mappingName,
                                     final String fromPath, final String toPath, final int index,
                                     final Terminology terminology) {
        final Object lastElement = toPopulate.get(toPopulate.size() - 1);
        if (lastElement.toString() == null || objectIsEmpty(lastElement)) {
            populateElement(mappingHelper, lastElement, data, modelName, mappingName, fromPath, toPath,
                    index,
                    terminology); // Populate last element if empty
        } else {
            ((List<Object>) toPopulate).add(data); // Otherwise, add new entry
        }
    }

    protected void handleSpecificTypePopulation(final Object toPopulate, final Base data, final Terminology terminology) {
        handleSpecificTypePopulation(toPopulate, data, terminology, null);
    }

    /**
     * @param mappingHelper the mapping being populated, or {@code null} when unknown; only its
     *                      coding-level fhirConditions are consulted (see
     *                      {@link FhirConditionEvaluator#selectCodings})
     */
    protected void handleSpecificTypePopulation(final Object toPopulate,
                                                final Base data,
                                                final Terminology terminology,
                                                final MappingHelper mappingHelper) {
        if (data instanceof Quantity) {
            populateQuantity(toPopulate, (Quantity) data, terminology);
        } else if (data instanceof IntegerType) {
            populateIntegerType(toPopulate, (IntegerType) data, terminology);
        } else if (data instanceof DateTimeType) {
            populateDateTime(toPopulate, (DateTimeType) data);
        } else if (data instanceof TimeType) {
            populateTimeType(toPopulate, (TimeType) data);
        } else if (data instanceof Timing) {
            populateTiming(toPopulate, (Timing) data, terminology);
        } else if (data instanceof Identifier) {
            populateIdentifier(toPopulate, (Identifier) data, terminology);
        } else if (data instanceof DateType) {
            populateDateType(toPopulate, (DateType) data);
        } else if (data instanceof CodeableConcept) {
            populateCodeableConcept(toPopulate, (CodeableConcept) data, terminology, mappingHelper);
        } else if (data instanceof Coding) {
            populateCoding(toPopulate, (Coding) data, terminology);
        } else if (data instanceof Attachment) {
            populateAttachment(toPopulate, (Attachment) data);
        } else if (data instanceof StringType) {
            populateStringType(toPopulate, (StringType) data, terminology);
        } else if (data instanceof BooleanType) {
            populateBooleanType(toPopulate, (BooleanType) data);
        } else if (data instanceof Period) {
            populatePeriodType(toPopulate, (Period) data);
        } else if (data instanceof Range) {
            populateRangeType(toPopulate, (Range) data, terminology);
        } else if (data instanceof Reference reference) {
            populateReference(toPopulate, reference);
        }
    }

    private void populateTiming(Object toPopulate, Timing data, Terminology terminology) {
        if (data.hasCode()) {
            data.getCode().getCoding().replaceAll(coding -> {
                final Coding translated = terminologyTranslator.translateToFhir(coding.getCode(), coding.getSystem(),
                                                                                coding.getDisplay(), null, terminology);
                return translated != null ? translated : coding;
            });
        }
        if (toPopulate instanceof Timing timingToPopulate) {
            data.copyValues(timingToPopulate);
        } else if (toPopulate instanceof TimingRepeatComponent timingRepeatComponent) {
            final TimingRepeatComponent repeat = data.getRepeat();
            repeat.copyValues(timingRepeatComponent);
        } else {
            populateTimingCrossVersion(toPopulate, data, terminology);
        }
    }

    private void populateQuantity(Object toPopulate, Quantity data, Terminology terminology) {
        final Coding translated = terminologyTranslator.translateToFhir(data.getCode(), data.getSystem(), data.getUnit(),
                                                                        null, terminology);
        if (translated != null) {
            if (StringUtils.isNotBlank(translated.getCode())) {
                data.setCode(translated.getCode());
            }
            if (StringUtils.isNotBlank(translated.getSystem())) {
                data.setSystem(translated.getSystem());
            }
            if (StringUtils.isNotBlank(translated.getDisplay())) {
                data.setUnit(translated.getDisplay());
            }
        }
        if (toPopulate instanceof Quantity) {
            data.copyValues((Quantity) toPopulate);
        } else if (toPopulate instanceof Ratio ratioToPopulate) {
            ratioToPopulate.setNumerator(data);
        } else if (toPopulate instanceof IntegerType integerTypeToPopulate) {
            integerTypeToPopulate.setValue(data.getValue().intValue());
        } else {
            populateQuantityCrossVersion(toPopulate, data.getValue(), data.getCode(), data.getSystem(), data.getUnit());
        }
    }

    private void populateDateTime(Object toPopulate, DateTimeType data) {
        if (toPopulate instanceof DateTimeType) {
            // Copy the lexical form rather than going through getValue(): a java.util.Date is a bare
            // instant, so it cannot carry an offset, and re-rendering it lands the value in the
            // server's default zone. That both dropped the offset the source was authored with and
            // shifted the wall clock ('09:15+01:00' became '10:15+02:00' on a +02:00 host), so the
            // same input mapped in two zones produced two different readings.
            // Preserve the offset when the source has one, and do not invent one when it does not —
            // setValueAsString keeps the offset exactly as written, and the precision with it.
            ((DateTimeType) toPopulate).setValueAsString(data.getValueAsString());
        } else if (toPopulate instanceof InstantType) {
            // same contract as DateTimeType above: keep the lexical form so the source's offset
            // (and sub-second precision) survives instead of being re-rendered in the server zone
            ((InstantType) toPopulate).setValueAsString(data.getValueAsString());
        } else if (toPopulate instanceof DateType) {
            // date-only, no offset to lose; going through java.util.Date can in theory shift the
            // day across midnight when source and server zones differ, but a DateType source has
            // no time component to shift on
            ((DateType) toPopulate).setValue(data.getValue());
        } else {
            populateDateTimeCrossVersion(toPopulate, data.getValue(), data.getValueAsString());
        }
    }

    private void populateIntegerType(Object toPopulate, IntegerType data, Terminology terminology) {
        final Coding translated = terminologyTranslator.translateToFhir(String.valueOf(data.getValue()), null, null, terminology);
        if (translated != null && StringUtils.isNotBlank(translated.getCode())) {
            data.setValue(Integer.valueOf(translated.getCode()));
        }
        if (toPopulate instanceof IntegerType) {
            ((IntegerType) toPopulate).setValue(data.getValue());
        } else if (toPopulate instanceof Quantity) {
            ((Quantity) toPopulate).setValue(data.getValue());
        } else {
            populateIntegerTypeCrossVersion(toPopulate, data.getValue());
        }
    }

    private void populateTimeType(Object toPopulate, TimeType data) {
        if (toPopulate instanceof TimeType) {
            ((TimeType) toPopulate).setValue(data.getValue());
        } else if (toPopulate instanceof DateTimeType) {
            LocalDateTime localDateTime = LocalDateTime.of(LocalDate.now(),
                    LocalTime.of(data.getHour(), data.getMinute(),
                            (int) data.getSecond()));
            ((DateTimeType) toPopulate).setValue(Date.from(localDateTime.atZone(ZoneId.systemDefault()).toInstant()));
        } else {
            populateTimeTypeCrossVersion(toPopulate, data.getValue(), data.getHour(), data.getMinute(), (int) data.getSecond());
        }
    }

    private void populateIdentifier(Object toPopulate, Identifier data, Terminology terminology) {
        final Coding translated = terminologyTranslator.translateToFhir(data.getValue(), data.getSystem(), null, terminology);
        if (translated != null) {
            if (StringUtils.isNotBlank(translated.getCode())) {
                data.setValue(translated.getCode());
            }
            if (StringUtils.isNotBlank(translated.getSystem())) {
                data.setSystem(translated.getSystem());
            }
        }
        if (toPopulate instanceof Identifier) {
            data.copyValues((Identifier) toPopulate);
        } else if (toPopulate instanceof StringType stringType) {
            stringType.setValue(data.getValue());
        } else {
            populateIdentifierCrossVersion(toPopulate, data.getValue(), data.getSystem());
        }
    }

    private void populateDateType(Object toPopulate, DateType data) {
        if (toPopulate instanceof DateType) {
            ((DateType) toPopulate).setValue(data.getValue());
        } else if (toPopulate instanceof DateTimeType) {
            // a date is a valid dateTime at day precision; copy the lexical form so no time of day or
            // server offset is invented for a value that never had one
            ((DateTimeType) toPopulate).setValueAsString(data.getValueAsString());
        } else {
            populateDateTypeCrossVersion(toPopulate, data.getValue(), data.getValueAsString());
        }
    }

    private void populateCodeableConcept(final Object toPopulate,
                                         final CodeableConcept data,
                                         final Terminology terminology,
                                         final MappingHelper mappingHelper) {
        // a CodeableConcept target takes a coded text's preferred term as the display (else its value), any other
        // target its value (spec, DV_CODED_TEXT); see CodedTextPreferredTerms
        final boolean toCodeableConcept = toPopulate instanceof IBase target
                && "CodeableConcept".equals(target.fhirType());
        data.getCoding().replaceAll(coding -> {
            final Coding translated = terminologyTranslator.translateToFhir(coding.getCode(), coding.getSystem(),
                                                                            toCodeableConcept ? coding.getDisplay()
                                                                                    : CodedTextPreferredTerms.codingDisplay(coding),
                                                                            null, terminology);
            return translated != null ? translated : coding;
        });
        // after translation, so the condition matches the FHIR systems that are actually written; the
        // first-rep branches below then pick the first surviving coding
        if (mappingHelper != null) {
            fhirConditionEvaluator.selectCodings(data, mappingHelper, toPopulate instanceof Coding,
                                                 fhirContextRegistry.getDefaultFhirPath());
        }
        final String firstDisplayAsCoding = data.hasCoding()
                ? CodedTextPreferredTerms.codingDisplay(data.getCodingFirstRep()) : null;
        if (toPopulate instanceof CodeableConcept) {
            data.copyValues((CodeableConcept) toPopulate);
        } else if (toPopulate instanceof Coding coding) {
            data.getCodingFirstRep().copyValues(coding);
            coding.setDisplay(firstDisplayAsCoding);
        } else if (toPopulate instanceof Quantity q) {
            q.setValue(Long.parseLong(data.getText()));
            q.setCode(data.getCodingFirstRep().getCode());
            q.setUnit(firstDisplayAsCoding);
        } else if (toPopulate instanceof Enumeration<?>) {
            ((Enumeration<?>) toPopulate).setValueAsString(data.getCodingFirstRep().getCode());
        } else if (toPopulate instanceof Identifier identifier) {
            identifier.setSystem(data.getCodingFirstRep().getSystem());
            identifier.setValue(
                    data.getCodingFirstRep().getCode() == null ? data.getText() : data.getCodingFirstRep().getCode());
        } else {
            final String firstCode = data.getCodingFirstRep().getCode();
            final String firstSystem = data.getCodingFirstRep().getSystem();
            final String firstDisplay = toCodeableConcept ? data.getCodingFirstRep().getDisplay() : firstDisplayAsCoding;
            final String text = data.getText();
            populateCodeableConceptCrossVersion(toPopulate, firstCode, firstSystem, firstDisplay, text);
        }
    }

    private void populateCoding(Object toPopulate, Coding data, Terminology terminology) {
        final Coding translated = terminologyTranslator.translateToFhir(data.getCode(), data.getSystem(), data.getDisplay(),
                                                                        null, terminology);
        if (translated != null) {
            data = translated;
        }
        if (toPopulate instanceof Coding) {
            data.copyValues((Coding) toPopulate);
        } else if (toPopulate instanceof Enumeration<?>) {
            ((Enumeration<?>) toPopulate).setValueAsString(data.getCode());
        } else {
            populateCodingCrossVersion(toPopulate, data.getCode(), data.getSystem(), data.getDisplay());
        }
    }

    private void populateAttachment(Object toPopulate, Attachment data) {
        if (toPopulate instanceof Attachment) {
            data.copyValues((Attachment) toPopulate);
        } else {
            populateAttachmentCrossVersion(toPopulate, data.getContentType(), data.getData(), data.getUrl(), data.getTitle());
        }
    }

    private void populateStringType(Object toPopulate, StringType data, Terminology terminology) {
        final Coding translated = terminologyTranslator.translateToFhir(data.getValue(), null, null, terminology);
        final String value = translated != null && StringUtils.isNotBlank(translated.getCode())
                ? translated.getCode()
                : data.getValue();
        if (toPopulate instanceof Enumeration<?> enumeration) {
            enumeration.setValueAsString(value);
        } else if (toPopulate instanceof DateTimeType dateTimeType) {
            dateTimeType.setValueAsString(data.getValueAsString());
        } else if (toPopulate instanceof CodeableConcept codeableConcept) {
            codeableConcept.setText(data.getValue());
        } else if (toPopulate instanceof InstantType instantType) {
            instantType.setValueAsString(data.getValueAsString());
        } else if (toPopulate instanceof IntegerType integerType) {
            integerType.setValue(Integer.valueOf(data.getValue()));
        } else if (toPopulate instanceof BooleanType booleanType) {
            booleanType.setValue(Boolean.valueOf(data.getValue()));
        } else if (toPopulate instanceof Duration duration) {
            populateDurationFromIso8601(duration, data.getValue());
        } else if (toPopulate instanceof PrimitiveType<?> primitiveType) {
            // parsed by the target type: text read from a flat attribute (|magnitude) can land in a decimal, date ...
            primitiveType.setValueAsString(value);
        } else if (toPopulate instanceof XhtmlNode xhtmlNode) {
            xhtmlNode.setValueAsString(value);
        } else {
            populateStringTypeCrossVersion(toPopulate, value, data.getValueAsString());
        }
    }

    /**
     * Populates a FHIR {@link Duration} from an openEHR {@code DV_DURATION}, whose value is an
     * ISO 8601 duration string (e.g. {@code PT0S}, {@code PT30M}, {@code P1Y}).
     *
     * <p>FHIR has no ISO 8601 duration primitive: {@code Duration} is a {@link Quantity} carrying a
     * single value plus a UCUM time code (invariant {@code drt-1}). The conversion therefore has to
     * pick one unit, which is only lossless when the source names exactly one component.
     *
     * <ul>
     *   <li>Single-component durations keep their own unit ({@code PT30M} -> {@code 30 min}), so the
     *       authored granularity survives a round trip.</li>
     *   <li>Compound time-only durations are normalised to seconds ({@code PT1H30M} -> {@code 5400 s}),
     *       which is exact because hours, minutes and seconds are fixed-length.</li>
     *   <li>Year, month and week components are never converted into smaller units: a month is not a
     *       fixed number of seconds, so {@code P1M} maps to {@code 1 mo} rather than an invented
     *       day count. Compound durations mixing these with time components have no single honest
     *       unit and are left unpopulated.</li>
     * </ul>
     *
     * <p>A zero duration is a value, not an absence: {@code PT0S} populates {@code 0 s}. Guarding
     * this with a truthiness check would silently drop the element, which is the usual way zero
     * durations get lost.
     */
    private void populateDurationFromIso8601(final Duration toPopulate, final String isoDuration) {
        final SingleUnit single = iso8601ToSingleUnit(isoDuration);
        if (single == null) {
            return;
        }
        toPopulate.setValue(single.value());
        toPopulate.setUnit(single.code());
        toPopulate.setCode(single.code());
        toPopulate.setSystem(UCUM_SYSTEM);
    }

    /**
     * Reduces an ISO 8601 duration to the single value/UCUM-code pair a FHIR Duration can hold, per the
     * rules described on {@link #populateDurationFromIso8601}. Version-agnostic, so every FHIR version's
     * Duration is populated from the same conversion.
     *
     * @return the value and UCUM code, or null if the duration has no single honest unit
     */
    private SingleUnit iso8601ToSingleUnit(final String isoDuration) {
        if (StringUtils.isBlank(isoDuration)) {
            return null;
        }
        final String iso = isoDuration.trim().toUpperCase();
        final BigDecimal value;
        final String code;
        try {
            if (iso.contains("T")) {
                // Time-based, possibly with a leading date part (P1DT2H). java.time.Duration handles
                // days here because it treats them as exactly 24h, which is the same assumption FHIR
                // would force on us anyway once a single unit has to be chosen.
                final java.time.Duration parsed = java.time.Duration.parse(iso);
                final SingleUnit single = singleTimeUnit(iso, parsed);
                value = single != null ? single.value() : toSeconds(parsed);
                code = single != null ? single.code() : "s";
            } else {
                // Date-only: P1Y / P2M / P3W / P4D. Weeks, months and years are not reducible to
                // seconds, so each keeps its own UCUM code and only single-component forms convert.
                final java.time.Period parsed = java.time.Period.parse(iso);
                final SingleUnit single = singleDateUnit(parsed, iso);
                if (single == null) {
                    log.warn("Cannot map compound ISO 8601 duration '{}' to a single UCUM unit; leaving Duration unset.",
                            isoDuration);
                    return null;
                }
                value = single.value();
                code = single.code();
            }
        } catch (final java.time.format.DateTimeParseException e) {
            log.warn("Could not parse '{}' as an ISO 8601 duration; leaving Duration unset.", isoDuration);
            return null;
        }
        return new SingleUnit(value, code);
    }

    /**
     * Returns the value/UCUM code when a time-based duration names exactly one component, else null.
     * Fractional seconds are reported as seconds so sub-second precision is not truncated.
     */
    private SingleUnit singleTimeUnit(final String iso, final java.time.Duration parsed) {
        if (iso.contains("D") || parsed.toDaysPart() > 0) {
            return null;
        }
        final int hours = parsed.toHoursPart();
        final int minutes = parsed.toMinutesPart();
        final int seconds = parsed.toSecondsPart();
        final int nanos = parsed.toNanosPart();
        if (hours > 0 && minutes == 0 && seconds == 0 && nanos == 0) {
            return new SingleUnit(BigDecimal.valueOf(hours), "h");
        }
        if (hours == 0 && minutes > 0 && seconds == 0 && nanos == 0) {
            return new SingleUnit(BigDecimal.valueOf(minutes), "min");
        }
        if (hours == 0 && minutes == 0) {
            // Covers PT0S, whose components are all zero and which must still populate as 0 s.
            return new SingleUnit(toSeconds(parsed), "s");
        }
        return null;
    }

    /**
     * Returns the value/UCUM code when a date-based duration names exactly one component, else null.
     * {@code java.time.Period} stores weeks as days, so the week form is detected from the literal.
     */
    private SingleUnit singleDateUnit(final java.time.Period parsed, final String iso) {
        if (parsed.isZero()) {
            return new SingleUnit(BigDecimal.ZERO, iso.contains("W") ? "wk" : "d");
        }
        final int years = parsed.getYears();
        final int months = parsed.getMonths();
        final int days = parsed.getDays();
        if (years != 0 && months == 0 && days == 0) {
            return new SingleUnit(BigDecimal.valueOf(years), "a");
        }
        if (months != 0 && years == 0 && days == 0) {
            return new SingleUnit(BigDecimal.valueOf(months), "mo");
        }
        if (days != 0 && years == 0 && months == 0) {
            return iso.contains("W")
                    ? new SingleUnit(BigDecimal.valueOf(days / 7L), "wk")
                    : new SingleUnit(BigDecimal.valueOf(days), "d");
        }
        return null;
    }

    private BigDecimal toSeconds(final java.time.Duration parsed) {
        return BigDecimal.valueOf(parsed.getSeconds())
                .add(BigDecimal.valueOf(parsed.getNano(), 9))
                .stripTrailingZeros();
    }

    /**
     * A duration reduced to a single magnitude and its UCUM time code.
     */
    private record SingleUnit(BigDecimal value, String code) {
    }

    private void populateBooleanType(Object toPopulate, BooleanType data) {
        if (toPopulate instanceof BooleanType) {
            ((BooleanType) toPopulate).setValue(data.getValue());
        } else {
            populateBooleanTypeCrossVersion(toPopulate, data.getValue());
        }
    }

    private void populatePeriodType(Object toPopulate, Period data) {
        if (toPopulate instanceof Period period) {
            data.copyValues(period);
        } else {
            populatePeriodTypeCrossVersion(toPopulate, data.getStart(), data.getEnd());
        }
    }

    private void populateReference(Object toPopulate, Reference data) {
        if (toPopulate instanceof Reference ref) {
            data.copyValues(ref);
        }
    }

    /**
     * Populates a Range (e.g. {@code Dosage.doseAndRate.dose[x]} as a Range), translating the
     * terminology of each bound the same way a standalone Quantity would be translated.
     */
    private void populateRangeType(final Object toPopulate, final Range data, final Terminology terminology) {
        translateQuantityTerminology(data.hasLow() ? data.getLow() : null, terminology);
        translateQuantityTerminology(data.hasHigh() ? data.getHigh() : null, terminology);
        if (toPopulate instanceof Range range) {
            data.copyValues(range);
        } else {
            populateRangeTypeCrossVersion(toPopulate, data);
        }
    }

    /**
     * Applies the configured terminology mapping to a Quantity's code/system, in place.
     */
    private void translateQuantityTerminology(final Quantity quantity, final Terminology terminology) {
        if (quantity == null) {
            return;
        }
        final Coding translated = terminologyTranslator.translateToFhir(quantity.getCode(), quantity.getSystem(),
                quantity.getUnit(), null, terminology);
        if (translated == null) {
            return;
        }
        if (StringUtils.isNotBlank(translated.getCode())) {
            quantity.setCode(translated.getCode());
        }
        if (StringUtils.isNotBlank(translated.getSystem())) {
            quantity.setSystem(translated.getSystem());
        }
    }

    // -------------------------------------------------------------------------
    // Cross-version helpers
    // Each helper receives only Java primitives / java.util types extracted from
    // the R4 source, and applies them to STU3 / R4B / R5 target objects.
    // -------------------------------------------------------------------------

    private void populateQuantityCrossVersion(final Object toPopulate,
                                              final BigDecimal value,
                                              final String code,
                                              final String system,
                                              final String unit) {
        if (toPopulate instanceof org.hl7.fhir.dstu3.model.Quantity q) {
            if (value != null) q.setValue(value);
            if (code != null) q.setCode(code);
            if (system != null) q.setSystem(system);
            if (unit != null) q.setUnit(unit);
        } else if (toPopulate instanceof org.hl7.fhir.dstu3.model.IntegerType i) {
            if (value != null) i.setValue(value.intValue());
        } else if (toPopulate instanceof org.hl7.fhir.dstu3.model.Ratio r) {
            final org.hl7.fhir.dstu3.model.Quantity num = new org.hl7.fhir.dstu3.model.Quantity();
            if (value != null) num.setValue(value);
            if (code != null) num.setCode(code);
            if (system != null) num.setSystem(system);
            if (unit != null) num.setUnit(unit);
            r.setNumerator(num);
        } else if (toPopulate instanceof org.hl7.fhir.r4b.model.Quantity q) {
            if (value != null) q.setValue(value);
            if (code != null) q.setCode(code);
            if (system != null) q.setSystem(system);
            if (unit != null) q.setUnit(unit);
        } else if (toPopulate instanceof org.hl7.fhir.r4b.model.IntegerType i) {
            if (value != null) i.setValue(value.intValue());
        } else if (toPopulate instanceof org.hl7.fhir.r4b.model.Ratio r) {
            final org.hl7.fhir.r4b.model.Quantity num = new org.hl7.fhir.r4b.model.Quantity();
            if (value != null) num.setValue(value);
            if (code != null) num.setCode(code);
            if (system != null) num.setSystem(system);
            if (unit != null) num.setUnit(unit);
            r.setNumerator(num);
        } else if (toPopulate instanceof org.hl7.fhir.r5.model.Quantity q) {
            if (value != null) q.setValue(value);
            if (code != null) q.setCode(code);
            if (system != null) q.setSystem(system);
            if (unit != null) q.setUnit(unit);
        } else if (toPopulate instanceof org.hl7.fhir.r5.model.IntegerType i) {
            if (value != null) i.setValue(value.intValue());
        } else if (toPopulate instanceof org.hl7.fhir.r5.model.Ratio r) {
            final org.hl7.fhir.r5.model.Quantity num = new org.hl7.fhir.r5.model.Quantity();
            if (value != null) num.setValue(value);
            if (code != null) num.setCode(code);
            if (system != null) num.setSystem(system);
            if (unit != null) num.setUnit(unit);
            r.setNumerator(num);
        }
    }

    private void populateDateTimeCrossVersion(final Object toPopulate,
                                              final Date value,
                                              final String valueAsString) {
        if (toPopulate instanceof org.hl7.fhir.dstu3.model.DateTimeType dt) {
            if (value != null) dt.setValue(value); else dt.setValueAsString(valueAsString);
        } else if (toPopulate instanceof org.hl7.fhir.dstu3.model.InstantType it) {
            if (value != null) it.setValue(value); else it.setValueAsString(valueAsString);
        } else if (toPopulate instanceof org.hl7.fhir.dstu3.model.DateType it) {
            if (value != null) it.setValue(value); else it.setValueAsString(valueAsString);
        }

        else if (toPopulate instanceof org.hl7.fhir.r4b.model.DateTimeType dt) {
            if (value != null) dt.setValue(value); else dt.setValueAsString(valueAsString);
        } else if (toPopulate instanceof org.hl7.fhir.r4b.model.InstantType it) {
            if (value != null) it.setValue(value); else it.setValueAsString(valueAsString);
        } else if (toPopulate instanceof org.hl7.fhir.r4b.model.DateType it) {
            if (value != null) it.setValue(value); else it.setValueAsString(valueAsString);
        }

        else if (toPopulate instanceof org.hl7.fhir.r5.model.DateTimeType dt) {
            if (value != null) dt.setValue(value); else dt.setValueAsString(valueAsString);
        } else if (toPopulate instanceof org.hl7.fhir.r5.model.InstantType it) {
            if (value != null) it.setValue(value); else it.setValueAsString(valueAsString);
        }else if (toPopulate instanceof org.hl7.fhir.r5.model.DateType it) {
            if (value != null) it.setValue(value); else it.setValueAsString(valueAsString);
        }
    }

    private void populateIntegerTypeCrossVersion(final Object toPopulate, final Integer value) {
        if (toPopulate instanceof org.hl7.fhir.dstu3.model.IntegerType i) {
            if (value != null) i.setValue(value);
        } else if (toPopulate instanceof org.hl7.fhir.dstu3.model.Quantity q) {
            if (value != null) q.setValue(value);
        } else if (toPopulate instanceof org.hl7.fhir.r4b.model.IntegerType i) {
            if (value != null) i.setValue(value);
        } else if (toPopulate instanceof org.hl7.fhir.r4b.model.Quantity q) {
            if (value != null) q.setValue(value);
        } else if (toPopulate instanceof org.hl7.fhir.r5.model.IntegerType i) {
            if (value != null) i.setValue(value);
        } else if (toPopulate instanceof org.hl7.fhir.r5.model.Quantity q) {
            if (value != null) q.setValue(value);
        }
    }

    private void populateTimeTypeCrossVersion(final Object toPopulate,
                                              final String timeValue,
                                              final int hour,
                                              final int minute,
                                              final int second) {
        final Date asDate = Date.from(
                LocalDateTime.of(LocalDate.now(), LocalTime.of(hour, minute, second))
                             .atZone(ZoneId.systemDefault()).toInstant());
        if (toPopulate instanceof org.hl7.fhir.dstu3.model.TimeType t) {
            t.setValue(timeValue);
        } else if (toPopulate instanceof org.hl7.fhir.dstu3.model.DateTimeType dt) {
            dt.setValue(asDate);
        } else if (toPopulate instanceof org.hl7.fhir.r4b.model.TimeType t) {
            t.setValue(timeValue);
        } else if (toPopulate instanceof org.hl7.fhir.r4b.model.DateTimeType dt) {
            dt.setValue(asDate);
        } else if (toPopulate instanceof org.hl7.fhir.r5.model.TimeType t) {
            t.setValue(timeValue);
        } else if (toPopulate instanceof org.hl7.fhir.r5.model.DateTimeType dt) {
            dt.setValue(asDate);
        }
    }

    private void populateIdentifierCrossVersion(final Object toPopulate,
                                                final String value,
                                                final String system) {
        if (toPopulate instanceof org.hl7.fhir.dstu3.model.Identifier id) {
            if (value != null) id.setValue(value);
            if (system != null) id.setSystem(system);
        } else if (toPopulate instanceof org.hl7.fhir.dstu3.model.StringType s) {
            s.setValue(value);
        } else if (toPopulate instanceof org.hl7.fhir.r4b.model.Identifier id) {
            if (value != null) id.setValue(value);
            if (system != null) id.setSystem(system);
        } else if (toPopulate instanceof org.hl7.fhir.r4b.model.StringType s) {
            s.setValue(value);
        } else if (toPopulate instanceof org.hl7.fhir.r5.model.Identifier id) {
            if (value != null) id.setValue(value);
            if (system != null) id.setSystem(system);
        } else if (toPopulate instanceof org.hl7.fhir.r5.model.StringType s) {
            s.setValue(value);
        }
    }

    private void populateDateTypeCrossVersion(final Object toPopulate,
                                              final Date value,
                                              final String valueAsString) {
        if (toPopulate instanceof org.hl7.fhir.dstu3.model.DateType d) {
            if (value != null) d.setValue(value); else d.setValueAsString(valueAsString);
        } else if (toPopulate instanceof org.hl7.fhir.dstu3.model.DateTimeType dt) {
            dt.setValueAsString(valueAsString);
        } else if (toPopulate instanceof org.hl7.fhir.r4b.model.DateType d) {
            if (value != null) d.setValue(value); else d.setValueAsString(valueAsString);
        } else if (toPopulate instanceof org.hl7.fhir.r4b.model.DateTimeType dt) {
            dt.setValueAsString(valueAsString);
        } else if (toPopulate instanceof org.hl7.fhir.r5.model.DateType d) {
            if (value != null) d.setValue(value); else d.setValueAsString(valueAsString);
        } else if (toPopulate instanceof org.hl7.fhir.r5.model.DateTimeType dt) {
            dt.setValueAsString(valueAsString);
        }
    }

    private void populateCodeableConceptCrossVersion(final Object toPopulate,
                                                     final String firstCode,
                                                     final String firstSystem,
                                                     final String firstDisplay,
                                                     final String text) {
        if (toPopulate instanceof org.hl7.fhir.dstu3.model.CodeableConcept cc) {
            cc.getCodingFirstRep().setCode(firstCode).setSystem(firstSystem).setDisplay(firstDisplay);
            if (text != null) cc.setText(text);
        } else if (toPopulate instanceof org.hl7.fhir.dstu3.model.Coding c) {
            c.setCode(firstCode).setSystem(firstSystem).setDisplay(firstDisplay);
        } else if (toPopulate instanceof org.hl7.fhir.dstu3.model.Quantity q) {
            if (text != null) q.setValue(Long.parseLong(text));
            q.setCode(firstCode);
            q.setUnit(firstDisplay);
        } else if (toPopulate instanceof IBaseEnumeration<?> e) {
            e.setValueAsString(firstCode);
        } else if (toPopulate instanceof org.hl7.fhir.dstu3.model.Identifier id) {
            id.setSystem(firstSystem);
            id.setValue(firstCode == null ? text : firstCode);
        } else if (toPopulate instanceof org.hl7.fhir.r4b.model.CodeableConcept cc) {
            cc.getCodingFirstRep().setCode(firstCode).setSystem(firstSystem).setDisplay(firstDisplay);
            if (text != null) cc.setText(text);
        } else if (toPopulate instanceof org.hl7.fhir.r4b.model.Coding c) {
            c.setCode(firstCode).setSystem(firstSystem).setDisplay(firstDisplay);
        } else if (toPopulate instanceof org.hl7.fhir.r4b.model.Quantity q) {
            if (text != null) q.setValue(Long.parseLong(text));
            q.setCode(firstCode);
            q.setUnit(firstDisplay);
        } else if (toPopulate instanceof org.hl7.fhir.r4b.model.Identifier id) {
            id.setSystem(firstSystem);
            id.setValue(firstCode == null ? text : firstCode);
        } else if (toPopulate instanceof org.hl7.fhir.r5.model.CodeableConcept cc) {
            cc.getCodingFirstRep().setCode(firstCode).setSystem(firstSystem).setDisplay(firstDisplay);
            if (text != null) cc.setText(text);
        } else if (toPopulate instanceof org.hl7.fhir.r5.model.Coding c) {
            c.setCode(firstCode).setSystem(firstSystem).setDisplay(firstDisplay);
        } else if (toPopulate instanceof org.hl7.fhir.r5.model.Quantity q) {
            if (text != null) q.setValue(Long.parseLong(text));
            q.setCode(firstCode);
            q.setUnit(firstDisplay);
        } else if (toPopulate instanceof org.hl7.fhir.r5.model.Identifier id) {
            id.setSystem(firstSystem);
            id.setValue(firstCode == null ? text : firstCode);
        }
    }

    private void populateCodingCrossVersion(final Object toPopulate,
                                            final String code,
                                            final String system,
                                            final String display) {
        if (toPopulate instanceof org.hl7.fhir.dstu3.model.Coding c) {
            if (code != null) c.setCode(code);
            if (system != null) c.setSystem(system);
            if (display != null) c.setDisplay(display);
        } else if (toPopulate instanceof IBaseEnumeration<?> e) {
            e.setValueAsString(code);
        } else if (toPopulate instanceof org.hl7.fhir.r4b.model.Coding c) {
            if (code != null) c.setCode(code);
            if (system != null) c.setSystem(system);
            if (display != null) c.setDisplay(display);
        } else if (toPopulate instanceof org.hl7.fhir.r5.model.Coding c) {
            if (code != null) c.setCode(code);
            if (system != null) c.setSystem(system);
            if (display != null) c.setDisplay(display);
        }
    }

    private void populateAttachmentCrossVersion(final Object toPopulate,
                                                final String contentType,
                                                final byte[] dataBytes,
                                                final String url,
                                                final String title) {
        if (toPopulate instanceof org.hl7.fhir.dstu3.model.Attachment a) {
            if (contentType != null) a.setContentType(contentType);
            if (dataBytes != null) a.setData(dataBytes);
            if (url != null) a.setUrl(url);
            if (title != null) a.setTitle(title);
        } else if (toPopulate instanceof org.hl7.fhir.r4b.model.Attachment a) {
            if (contentType != null) a.setContentType(contentType);
            if (dataBytes != null) a.setData(dataBytes);
            if (url != null) a.setUrl(url);
            if (title != null) a.setTitle(title);
        } else if (toPopulate instanceof org.hl7.fhir.r5.model.Attachment a) {
            if (contentType != null) a.setContentType(contentType);
            if (dataBytes != null) a.setData(dataBytes);
            if (url != null) a.setUrl(url);
            if (title != null) a.setTitle(title);
        }
    }

    private void populateStringTypeCrossVersion(final Object toPopulate,
                                                final String value,
                                                final String valueAsString) {
        if (toPopulate instanceof IBaseEnumeration<?> e) {
            e.setValueAsString(value);
        } else if (populateDurationCrossVersion(toPopulate, value)) {
            return;
        } else if (toPopulate instanceof org.hl7.fhir.dstu3.model.DateTimeType dt) {
            dt.setValueAsString(valueAsString);
        } else if (toPopulate instanceof org.hl7.fhir.dstu3.model.CodeableConcept cc) {
            cc.setText(value);
        } else if (toPopulate instanceof org.hl7.fhir.dstu3.model.InstantType it) {
            it.setValueAsString(valueAsString);
        } else if (toPopulate instanceof org.hl7.fhir.dstu3.model.IntegerType i) {
            if (value != null) i.setValue(Integer.valueOf(value));
        } else if (toPopulate instanceof org.hl7.fhir.dstu3.model.BooleanType b) {
            b.setValue(Boolean.valueOf(value));
        } else if (toPopulate instanceof org.hl7.fhir.dstu3.model.PrimitiveType<?> pt) {
            ((org.hl7.fhir.dstu3.model.PrimitiveType<String>) pt).setValue(value);
        } else if (toPopulate instanceof org.hl7.fhir.r4b.model.DateTimeType dt) {
            dt.setValueAsString(valueAsString);
        } else if (toPopulate instanceof org.hl7.fhir.r4b.model.CodeableConcept cc) {
            cc.setText(value);
        } else if (toPopulate instanceof org.hl7.fhir.r4b.model.InstantType it) {
            it.setValueAsString(valueAsString);
        } else if (toPopulate instanceof org.hl7.fhir.r4b.model.IntegerType i) {
            if (value != null) i.setValue(Integer.valueOf(value));
        } else if (toPopulate instanceof org.hl7.fhir.r4b.model.BooleanType b) {
            b.setValue(Boolean.valueOf(value));
        } else if (toPopulate instanceof org.hl7.fhir.r4b.model.PrimitiveType<?> pt) {
            ((org.hl7.fhir.r4b.model.PrimitiveType<String>) pt).setValue(value);
        } else if (toPopulate instanceof org.hl7.fhir.r5.model.DateTimeType dt) {
            dt.setValueAsString(valueAsString);
        } else if (toPopulate instanceof org.hl7.fhir.r5.model.CodeableConcept cc) {
            cc.setText(value);
        } else if (toPopulate instanceof org.hl7.fhir.r5.model.InstantType it) {
            it.setValueAsString(valueAsString);
        } else if (toPopulate instanceof org.hl7.fhir.r5.model.IntegerType i) {
            if (value != null) i.setValue(Integer.valueOf(value));
        } else if (toPopulate instanceof org.hl7.fhir.r5.model.BooleanType b) {
            b.setValue(Boolean.valueOf(value));
        } else if (toPopulate instanceof org.hl7.fhir.r5.model.PrimitiveType<?> pt) {
            ((org.hl7.fhir.r5.model.PrimitiveType<String>) pt).setValue(value);
        } else if (toPopulate instanceof XhtmlNode xhtmlNode) {
            xhtmlNode.setValueAsString(value);
        }
    }

    /**
     * Applies the ISO 8601 -> value/UCUM-code conversion to an STU3, R4B or R5 {@code Duration}. The R4
     * case is handled by {@link #populateDurationFromIso8601}; the conversion itself is shared, only the
     * setters differ per version.
     *
     * @return true if the target was a Duration, whether or not the string could be converted
     */
    private boolean populateDurationCrossVersion(final Object toPopulate, final String isoDuration) {
        final boolean isDuration = toPopulate instanceof org.hl7.fhir.dstu3.model.Duration
                || toPopulate instanceof org.hl7.fhir.r4b.model.Duration
                || toPopulate instanceof org.hl7.fhir.r5.model.Duration;
        if (!isDuration) {
            return false;
        }
        final SingleUnit single = iso8601ToSingleUnit(isoDuration);
        if (single == null) {
            // Already logged; the element stays unset rather than falling through to a string setter
            // that would write the raw ISO value into a Quantity.
            return true;
        }
        if (toPopulate instanceof org.hl7.fhir.dstu3.model.Duration d) {
            d.setValue(single.value());
            d.setUnit(single.code());
            d.setCode(single.code());
            d.setSystem(UCUM_SYSTEM);
        } else if (toPopulate instanceof org.hl7.fhir.r4b.model.Duration d) {
            d.setValue(single.value());
            d.setUnit(single.code());
            d.setCode(single.code());
            d.setSystem(UCUM_SYSTEM);
        } else if (toPopulate instanceof org.hl7.fhir.r5.model.Duration d) {
            d.setValue(single.value());
            d.setUnit(single.code());
            d.setCode(single.code());
            d.setSystem(UCUM_SYSTEM);
        }
        return true;
    }

    private void populateBooleanTypeCrossVersion(final Object toPopulate, final Boolean value) {
        if (toPopulate instanceof org.hl7.fhir.dstu3.model.BooleanType b) {
            b.setValue(value);
        } else if (toPopulate instanceof org.hl7.fhir.r4b.model.BooleanType b) {
            b.setValue(value);
        } else if (toPopulate instanceof org.hl7.fhir.r5.model.BooleanType b) {
            b.setValue(value);
        }
    }

    private void populatePeriodTypeCrossVersion(final Object toPopulate,
                                                final Date start,
                                                final Date end) {
        if (toPopulate instanceof org.hl7.fhir.dstu3.model.Period p) {
            if (start != null) p.setStart(start);
            if (end != null) p.setEnd(end);
        } else if (toPopulate instanceof org.hl7.fhir.r4b.model.Period p) {
            if (start != null) p.setStart(start);
            if (end != null) p.setEnd(end);
        } else if (toPopulate instanceof org.hl7.fhir.r5.model.Period p) {
            if (start != null) p.setStart(start);
            if (end != null) p.setEnd(end);
        }
    }

    private void populateRangeTypeCrossVersion(final Object toPopulate, final Range data) {
        final Quantity low = data.hasLow() ? data.getLow() : null;
        final Quantity high = data.hasHigh() ? data.getHigh() : null;
        if (toPopulate instanceof org.hl7.fhir.dstu3.model.Range r) {
            if (low != null) r.setLow(toDstu3SimpleQuantity(low));
            if (high != null) r.setHigh(toDstu3SimpleQuantity(high));
        } else if (toPopulate instanceof org.hl7.fhir.r4b.model.Range r) {
            if (low != null) r.setLow(toR4bSimpleQuantity(low));
            if (high != null) r.setHigh(toR4bSimpleQuantity(high));
        } else if (toPopulate instanceof org.hl7.fhir.r5.model.Range r) {
            if (low != null) r.setLow(toR5SimpleQuantity(low));
            if (high != null) r.setHigh(toR5SimpleQuantity(high));
        }
    }

    private org.hl7.fhir.dstu3.model.SimpleQuantity toDstu3SimpleQuantity(final Quantity source) {
        final org.hl7.fhir.dstu3.model.SimpleQuantity target = new org.hl7.fhir.dstu3.model.SimpleQuantity();
        if (source.getValue() != null) target.setValue(source.getValue());
        if (source.getCode() != null) target.setCode(source.getCode());
        if (source.getSystem() != null) target.setSystem(source.getSystem());
        if (source.getUnit() != null) target.setUnit(source.getUnit());
        return target;
    }

    private org.hl7.fhir.r4b.model.Quantity toR4bSimpleQuantity(final Quantity source) {
        final org.hl7.fhir.r4b.model.Quantity target = new org.hl7.fhir.r4b.model.Quantity();
        if (source.getValue() != null) target.setValue(source.getValue());
        if (source.getCode() != null) target.setCode(source.getCode());
        if (source.getSystem() != null) target.setSystem(source.getSystem());
        if (source.getUnit() != null) target.setUnit(source.getUnit());
        return target;
    }

    private org.hl7.fhir.r5.model.Quantity toR5SimpleQuantity(final Quantity source) {
        final org.hl7.fhir.r5.model.Quantity target = new org.hl7.fhir.r5.model.Quantity();
        if (source.getValue() != null) target.setValue(source.getValue());
        if (source.getCode() != null) target.setCode(source.getCode());
        if (source.getSystem() != null) target.setSystem(source.getSystem());
        if (source.getUnit() != null) target.setUnit(source.getUnit());
        return target;
    }

    private void populateTimingCrossVersion(final Object toPopulate,
                                            final Timing data,
                                            final Terminology terminology) {
        // Timing is complex — we only handle the common case of the target being an
        // Enumeration/code derived from the timing code's first coding.
        final String code = data.hasCode() && data.getCode().hasCoding()
                ? data.getCode().getCodingFirstRep().getCode()
                : null;
        if (code == null) {
            return;
        }
        if (toPopulate instanceof IBaseEnumeration<?> e) {
            e.setValueAsString(code);
        }
    }

}
