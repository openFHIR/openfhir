package com.syntaric.openfhir.mapping.helpers.parser;

import com.google.gson.JsonObject;

import com.syntaric.openfhir.fc.FhirConnectConst;
import com.syntaric.openfhir.mapping.helpers.DataWithIndex;
import java.time.Duration;
import java.util.Date;
import java.util.List;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.hl7.fhir.r4.model.BooleanType;
import org.hl7.fhir.r4.model.DateTimeType;
import org.hl7.fhir.r4.model.DateType;
import org.hl7.fhir.r4.model.Period;
import org.hl7.fhir.r4.model.Quantity;
import org.hl7.fhir.r4.model.Range;
import org.hl7.fhir.r4.model.TimeType;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

@Slf4j
@Component
public class TemporalParser {

    private final FhirValueReaders fhirValueReaders;

    @Autowired
    public TemporalParser(FhirValueReaders readers) {
        this.fhirValueReaders = readers;
    }

    public DataWithIndex dateTime(JsonObject valueHolder, Integer lastIndex, String path) {
        String raw = fhirValueReaders.get(valueHolder, path);
        if (raw == null && !path.contains("/" + FhirConnectConst.LEAF_TYPE_DATE_TIME_VALUE)) {
            return dateTime(valueHolder, lastIndex, path + "/" + FhirConnectConst.LEAF_TYPE_DATE_TIME_VALUE);
        }
        return new DataWithIndex(toDateTimeType(raw), lastIndex, path, FhirConnectConst.DV_DATE_TIME);
    }

    /**
     * Builds a {@link DateTimeType} that keeps the timezone offset the openEHR value was authored
     * with — or no offset at all, when the source had none.
     * <p>
     * openEHR's DV_DATE_TIME carries its own offset. Going via {@code setValue(java.util.Date)}
     * threw it away twice over: the string was parsed in the server's default zone, and {@code Date}
     * is a bare instant that cannot hold an offset — so a zone-less source silently acquired the
     * host's offset, and a source with one had its wall clock shifted. Handing the lexical form
     * straight to HAPI preserves the offset as written and the precision with it.
     * <p>
     * Falls back to the previous {@code Date}-based parse when the string is not a valid FHIR
     * dateTime, so anything the old path accepted still maps rather than becoming a hard failure.
     */
    private DateTimeType toDateTimeType(final String raw) {
        final DateTimeType dt = new DateTimeType();
        if (StringUtils.isNotBlank(raw)) {
            try {
                dt.setValueAsString(raw.trim());
                return dt;
            } catch (final IllegalArgumentException e) {
                log.debug("Not a lexical FHIR dateTime, falling back to date parsing: {}", raw);
            }
        }
        dt.setValue(fhirValueReaders.date(raw));
        return dt;
    }

    public DataWithIndex time(JsonObject valueHolder, Integer lastIndex, String path) {
        String raw = fhirValueReaders.get(valueHolder, path);
        if (raw == null && !path.contains("/" + FhirConnectConst.LEAF_TYPE_TIME_VALUE)) {
            return time(valueHolder, lastIndex, path + "/" + FhirConnectConst.LEAF_TYPE_TIME_VALUE);
        }
        TimeType t = new TimeType();
        t.setValue(raw);
        return new DataWithIndex(t, lastIndex, path, FhirConnectConst.DV_TIME);
    }

    public DataWithIndex bool(JsonObject valueHolder, Integer lastIndex, String path) {
        String raw = fhirValueReaders.get(valueHolder, path);
        if (raw == null && !path.contains("/" + FhirConnectConst.LEAF_TYPE_BOOLEAN_VALUE)) {
            return bool(valueHolder, lastIndex, path + "/" + FhirConnectConst.LEAF_TYPE_BOOLEAN_VALUE);
        }
        BooleanType b = new BooleanType();
        b.setValue(Boolean.valueOf(raw));
        return new DataWithIndex(b, lastIndex, path, FhirConnectConst.DV_BOOL);
    }

    public DataWithIndex date(JsonObject valueHolder, Integer lastIndex, String path) {
        String raw = fhirValueReaders.get(valueHolder, path);
        if (raw == null && !path.contains("/" + FhirConnectConst.LEAF_TYPE_DATE_VALUE)) {
            return date(valueHolder, lastIndex, path + "/" + FhirConnectConst.LEAF_TYPE_DATE_VALUE);
        }
        DateType d = new DateType();
        d.setValue(fhirValueReaders.date(raw));
        return new DataWithIndex(d, lastIndex, path, FhirConnectConst.DV_DATE);
    }

    public DataWithIndex interval(List<String> joinedValues,
                                                      JsonObject valueHolder,
                                                      Integer lastIndex,
                                                      String path) {
        String lowerPath = find(joinedValues, "lower|value");
        String upperPath = find(joinedValues, "upper|value");
        Period period = new Period();
        boolean populated = false;
        if (lowerPath != null) {
            period.setStartElement(toDateTimeType(fhirValueReaders.get(valueHolder, lowerPath)));
            populated = period.getStart() != null;
        }
        if (upperPath != null) {
            period.setEndElement(toDateTimeType(fhirValueReaders.get(valueHolder, upperPath)));
            populated = populated || period.getEnd() != null;
        }
        if (!populated) {
            return null;
        }
        return new DataWithIndex(period, lastIndex, path, FhirConnectConst.DV_INTERVAL);
    }

    public DataWithIndex range(List<String> joinedValues,
                                                   JsonObject valueHolder,
                                                   Integer lastIndex,
                                                   String path) {
        Quantity low = parseIntervalQuantity(joinedValues, valueHolder, "lower");
        Quantity high = parseIntervalQuantity(joinedValues, valueHolder, "upper");

        if (low == null && high == null) {
            return null;
        }

        Range range = new Range();
        if (low != null) {
            range.setLow(low);
        }
        if (high != null) {
            range.setHigh(high);
        }
        return new DataWithIndex(range, lastIndex, path, FhirConnectConst.DV_INTERVAL);
    }

    private Quantity parseIntervalQuantity(List<String> joinedValues, JsonObject valueHolder, String side) {
        String magnitudePath = find(joinedValues, side + "|magnitude");
        String unitPath = find(joinedValues, side + "|unit");
        String codePath = find(joinedValues, side + "|code");
        String valuePath = find(joinedValues, side + "|value");

        Quantity q = new Quantity();
        boolean populated = false;

        if (magnitudePath != null) {
            Object n = fhirValueReaders.number(fhirValueReaders.get(valueHolder, magnitudePath));
            if (n instanceof Long l) {
                q.setValue(l);
                populated = true;
            }
            if (n instanceof Double d) {
                q.setValue(d);
                populated = true;
            }
        }
        if (unitPath != null) {
            String unit = fhirValueReaders.get(valueHolder, unitPath);
            if (StringUtils.isNotBlank(unit)) {
                q.setUnit(unit);
                populated = true;
            }
        }
        if (valuePath != null) {
            String unit = fhirValueReaders.get(valueHolder, valuePath);
            if (StringUtils.isNotBlank(unit)) {
                q.setUnit(unit);
                populated = true;
            }
        }
        if (codePath != null) {
            String code = fhirValueReaders.get(valueHolder, codePath);
            if (StringUtils.isNotBlank(code)) {
                q.setCode(code);
                populated = true;
            }
        }
        // a DV_QUANTITY bound (one with a magnitude): its units_system is the Quantity's system, and UCUM when it
        // names none. Bounds of other intervals (a DV_DURATION's |value) get no system.
        String unitsSystemPath = find(joinedValues, side + "|units_system");
        String unitsSystem = unitsSystemPath == null ? null : fhirValueReaders.get(valueHolder, unitsSystemPath);
        if (q.hasValue() && StringUtils.isNotBlank(unitsSystem)) {
            q.setSystem(unitsSystem);
        } else if (q.hasValue() && (q.hasCode() || q.hasUnit())) {
            q.setSystem("http://unitsofmeasure.org");
        }

        return populated ? q : null;
    }

    public DataWithIndex eventInterval(List<String> joinedValues,
                                       JsonObject valueHolder,
                                       Integer lastIndex,
                                       String path) {
        String timePath = resolveEventPartPath(joinedValues, valueHolder, path, "/time");
        if (timePath == null) {
            return null;
        }
        final String rawStart = fhirValueReaders.get(valueHolder, timePath);
        Date start = fhirValueReaders.date(rawStart);
        if (start == null) {
            return null;
        }
        Period period = new Period();
        final DateTimeType startElement = toDateTimeType(rawStart);
        period.setStartElement(startElement);

        String widthPath = resolveEventPartPath(joinedValues, valueHolder, path, "/width");
        if (widthPath != null) {
            String width = fhirValueReaders.get(valueHolder, widthPath);
            if (StringUtils.isNotBlank(width)) {
                try {
                    Duration duration = Duration.parse(width);
                    if (!duration.isNegative() && !duration.isZero()) {
                        // The end is derived, not read, so it has no lexical form of its own; give it
                        // the start's timezone (or lack of one) so both halves of the period read the
                        // same way rather than the end silently picking up the server's offset.
                        final DateTimeType endElement =
                                new DateTimeType(Date.from(start.toInstant().plus(duration)));
                        endElement.setTimeZone(startElement.getTimeZone());
                        endElement.setPrecision(startElement.getPrecision());
                        period.setEndElement(endElement);
                    }
                } catch (Exception ignored) {
                    // invalid duration - leave end unset
                }
            }
        }
        return new DataWithIndex(period, lastIndex, path, FhirConnectConst.DV_INTERVAL);
    }

    public DataWithIndex eventPoint(List<String> joinedValues,
                                                        JsonObject valueHolder,
                                                        Integer lastIndex,
                                                        String path) {
        String timePath = resolveEventPartPath(joinedValues, valueHolder, path, "/time");
        if (timePath == null) {
            return null;
        }
        final String rawTime = fhirValueReaders.get(valueHolder, timePath);
        if (fhirValueReaders.date(rawTime) == null) {
            return null;
        }
        return new DataWithIndex(toDateTimeType(rawTime), lastIndex, path, FhirConnectConst.DV_DATE_TIME);
    }

    public DataWithIndex eventByWidth(List<String> joinedValues,
                                                          JsonObject valueHolder,
                                                          Integer lastIndex,
                                                          String path) {
        String widthPath = resolveEventPartPath(joinedValues, valueHolder, path, "/width");
        boolean hasMathFunction = joinedValues != null && joinedValues.stream()
                .anyMatch(s -> s.contains("/math_function"));
        if (!hasMathFunction && valueHolder != null && path != null) {
            String basePath = path.contains("|") ? path.substring(0, path.indexOf("|")) : path;
            String eventRoot = basePath.replaceAll("/(math_function|width|time).*", "");
            String mathFunctionPrefix = eventRoot + "/math_function";
            hasMathFunction = valueHolder.keySet().stream().anyMatch(k -> k.startsWith(mathFunctionPrefix));
        }
        if (widthPath != null || hasMathFunction) {
            return eventInterval(joinedValues, valueHolder, lastIndex, path);
        }
        return eventPoint(joinedValues, valueHolder, lastIndex, path);
    }

    private String find(final List<String> joinedValues, final String suffix) {
        if (joinedValues == null) {
            return null;
        }
        return joinedValues.stream().filter(s -> s.endsWith(suffix)).findFirst().orElse(null);
    }

    private String findEventPart(final List<String> joinedValues, final String suffix) {
        if (joinedValues == null) {
            return null;
        }
        return joinedValues.stream()
                .filter(s -> s.endsWith(suffix))
                .findFirst()
                .orElse(null);
    }

    private String resolveEventPartPath(final List<String> joinedValues,
                                        final JsonObject valueHolder,
                                        final String path,
                                        final String suffix) {
        String direct = findEventPart(joinedValues, suffix);
        if (direct != null) {
            return direct;
        }
        if (valueHolder == null || path == null) {
            return null;
        }
        String basePath = path.contains("|") ? path.substring(0, path.indexOf("|")) : path;
        String eventRoot = basePath.replaceAll("/(math_function|width|time).*", "");
        String candidate = eventRoot + suffix;
        return valueHolder.has(candidate) ? candidate : null;
    }
}
