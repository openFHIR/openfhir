package com.syntaric.openfhir.mapping.helpers.parser;

import com.google.gson.JsonObject;

import com.syntaric.openfhir.fc.FhirConnectConst;
import com.syntaric.openfhir.mapping.helpers.CodedTextPreferredTerms;
import com.syntaric.openfhir.mapping.helpers.DataWithIndex;
import java.util.List;
import org.apache.commons.lang3.StringUtils;
import org.hl7.fhir.r4.model.CodeableConcept;
import org.hl7.fhir.r4.model.Coding;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

@Component
public class CodedParser {

    private final FhirValueReaders fhirValueReaders;

    @Autowired
    public CodedParser(FhirValueReaders readers) {
        this.fhirValueReaders = readers;
    }

    public DataWithIndex codeableConcept(List<String> joinedValues,
                                         JsonObject valueHolder,
                                         Integer lastIndex,
                                         String path) {
        String base = fhirValueReaders.basePath(path);

        CodeableConcept codeableConcept = new CodeableConcept();

        String fallbackValue = find(joinedValues, "value");
        String fallbackValueOther = find(joinedValues, "other");
        String fallbackCode = find(joinedValues, "code");
        String fallbackTerminology = find(joinedValues, "terminology");
        String fallbackOrdinal = find(joinedValues, "ordinal");

        String text = fhirValueReaders.get(valueHolder, base, "value", StringUtils.isEmpty(fallbackValue) ? fallbackValueOther : fallbackValue);
        String code = fhirValueReaders.get(valueHolder, base, "code", fallbackCode);
        String systemRaw = fhirValueReaders.get(valueHolder, base, "terminology", fallbackTerminology);
        String system = fhirValueReaders.cleanVersionFromSystem(systemRaw);
        String version = fhirValueReaders.version(systemRaw);
        String ordinal = fhirValueReaders.get(valueHolder, base, "ordinal", fallbackOrdinal);

        if (StringUtils.isAllBlank(text, code, system, systemRaw, version, ordinal)
                && !path.endsWith("/"+FhirConnectConst.LEAF_TYPE_CODED_TEXT_VALUE)) {
            return codeableConcept(joinedValues, valueHolder, lastIndex, path + "/"+FhirConnectConst.LEAF_TYPE_CODED_TEXT_VALUE);
        }

        codeableConcept.setText(text);

        if (code != null || system != null) {
            // FHIRConnect pairs coding.display with defining_code/preferred_term and text with value (spec,
            // DV_CODED_TEXT). A DV_ORDINAL is not paired that way; its symbol's value stays the display, as the
            // ordinal takes the text.
            // Without a preferred term the display is the value. That fallback is the engine's decision, not the
            // spec's: the spec marks display-from-value as not for openEHR to FHIR. It is kept on purpose, because a
            // flat input never has a preferred term and would otherwise lose every display; do not remove it.
            final String preferredTerm = fhirValueReaders.get(valueHolder, base,
                                                              CodedTextPreferredTerms.FLAT_ATTRIBUTE, null);
            Coding coding = new Coding(system, code,
                                       ordinal == null && StringUtils.isNotEmpty(preferredTerm) ? preferredTerm : text);
            if (version != null) {
                coding.setVersion(version);
            }
            // a Coding (rather than a CodeableConcept) target takes the value as its display
            CodedTextPreferredTerms.setValue(coding, text);
            codeableConcept.addCoding(coding);
        }

        if (ordinal != null) {
            codeableConcept.setText(ordinal);
        }

        addMappings(valueHolder, base, codeableConcept);
        return new DataWithIndex(codeableConcept, lastIndex, base, FhirConnectConst.DV_CODED_TEXT);
    }

    public DataWithIndex coding(List<String> joinedValues,
                                JsonObject valueHolder,
                                Integer lastIndex,
                                String path) {
        String base = fhirValueReaders.basePath(path);

        String fallbackValue = find(joinedValues, "value");
        String fallbackCode = find(joinedValues, "code");
        String fallbackTerminology = find(joinedValues, "terminology");

        String display = fhirValueReaders.get(valueHolder, base, "value", fallbackValue);
        String code = fhirValueReaders.get(valueHolder, base, "code", fallbackCode);
        String systemRaw = fhirValueReaders.get(valueHolder, base, "terminology", fallbackTerminology);

        if (StringUtils.isAllBlank(display, code, systemRaw) && !path.contains("/" + FhirConnectConst.LEAF_TYPE_CODED_TEXT_VALUE)) {
            return coding(joinedValues, valueHolder, lastIndex, path + "/" + FhirConnectConst.LEAF_TYPE_CODED_TEXT_VALUE);
        }
        String system = fhirValueReaders.cleanVersionFromSystem(systemRaw);
        String version = fhirValueReaders.version(systemRaw);

        // Avoid emitting redundant display values when openEHR text equals the code.
        if (display != null && code != null && display.equals(code)) {
            display = null;
        }

        Coding coding = new Coding(system, code, display);
        if (version != null) {
            coding.setVersion(version);
        }

        return new DataWithIndex(coding, lastIndex, base, FhirConnectConst.CODE_PHRASE);
    }

    private void addMappings(JsonObject valueHolder, String basePath, CodeableConcept cc) {
        for (int i = 0; ; i++) {
            String prefix = basePath + "/_mapping:" + i;
            if (!fhirValueReaders.mappingExists(valueHolder, prefix)) {
                break;
            }

            String systemRaw = fhirValueReaders.get(valueHolder, prefix + "/target|terminology");
            String system = fhirValueReaders.cleanVersionFromSystem(systemRaw);
            String version = fhirValueReaders.version(systemRaw);
            String code = fhirValueReaders.get(valueHolder, prefix + "/target|code");
            String display = fhirValueReaders.get(valueHolder, prefix + "/target|preferred_term");

            if (system != null || code != null) {
                Coding coding = new Coding(system, code, display);
                if (version != null) {
                    coding.setVersion(version);
                }
                cc.addCoding(coding);
            }
        }
    }

    private String find(List<String> joinedValues, String suffix) {
        return joinedValues.stream().filter(s -> s.endsWith(suffix)).findFirst().orElse(null);
    }
}
