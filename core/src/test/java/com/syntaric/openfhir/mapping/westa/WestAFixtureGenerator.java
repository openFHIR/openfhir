package com.syntaric.openfhir.mapping.westa;

import com.nedap.archie.rm.composition.Composition;
import lombok.SneakyThrows;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.io.IOUtils;
import org.ehrbase.openehr.sdk.examplegenerator.ExampleGeneratorConfig;
import org.ehrbase.openehr.sdk.examplegenerator.ExampleGeneratorToCompositionWalker;
import org.ehrbase.openehr.sdk.generator.commons.shareddefinition.Language;
import org.ehrbase.openehr.sdk.generator.commons.shareddefinition.Setting;
import org.ehrbase.openehr.sdk.generator.commons.shareddefinition.Territory;
import org.ehrbase.openehr.sdk.serialisation.flatencoding.std.marshal.FlatJsonMarshaller;
import org.ehrbase.openehr.sdk.serialisation.walker.FlatHelper;
import org.ehrbase.openehr.sdk.serialisation.walker.defaultvalues.DefaultValuePath;
import org.ehrbase.openehr.sdk.serialisation.walker.defaultvalues.DefaultValues;
import org.ehrbase.openehr.sdk.webtemplate.model.WebTemplate;
import org.ehrbase.openehr.sdk.webtemplate.parser.OPTParser;
import org.junit.Ignore;
import org.junit.Test;
import org.openehr.schemas.v1.OPERATIONALTEMPLATE;
import org.openehr.schemas.v1.TemplateDocument;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.OffsetDateTime;

/**
 * Regenerates {@code westa/west.flat.json}, the openEHR fixture that instantiates everything WEST.opt
 * allows — which is what makes the coverage test's path diff measurable.
 * <p>
 * Not part of the normal test run: the fixture is committed so the tests stay deterministic. Un-{@code
 * @Ignore} and run this whenever the OPT changes, then commit the regenerated file:
 * <pre>mvn -pl core test -Dtest=WestAFixtureGenerator</pre>
 * <p>
 * WEST.opt declares no territory, hence the explicit {@code setTerritory} — Sweden, the region the IG is
 * modelled for. The generator emits three repetitions of each unbounded event, so the Dyspnea screening
 * (its EVENT is 0..*) yields three Observations while NEWS2 and triage, both 0..1, yield one each.
 */
@Slf4j
public class WestAFixtureGenerator {

    private static final String RESOURCES = WestATemplates.RESOURCES;
    private static final Path TARGET_DIR = Paths.get("src", "test", "resources", "westa");

    @Test
    @Ignore("fixture generator - run manually when the OPT changes, then commit the regenerated west.flat.json")
    public void generateFixture() {
        generate(WestATemplates.WEST_OPT, WestATemplates.WEST_FLAT);
    }

    @SneakyThrows
    private void generate(final String optFile, final String flatFile) {
        final String serialized = IOUtils.toString(
                getClass().getResourceAsStream(RESOURCES + optFile), StandardCharsets.UTF_8);
        final OPERATIONALTEMPLATE operationaltemplate = TemplateDocument.Factory.parse(serialized).getTemplate();
        final WebTemplate webTemplate = new OPTParser(operationaltemplate).parse();

        final Composition composition = org.ehrbase.openehr.sdk.webtemplate.webtemplateskeletonbuilder
                .WebTemplateSkeletonBuilder.build(webTemplate, false);

        final DefaultValues defaultValues = new DefaultValues();
        defaultValues.addDefaultValue(DefaultValuePath.TIME, OffsetDateTime.parse("2026-11-19T08:40:00+01:00"));
        defaultValues.addDefaultValue(DefaultValuePath.LANGUAGE,
                                      FlatHelper.findEnumValueOrThrow(webTemplate.getDefaultLanguage(),
                                                                      Language.class));
        defaultValues.addDefaultValue(DefaultValuePath.TERRITORY, Territory.SE);
        defaultValues.addDefaultValue(DefaultValuePath.SETTING, Setting.EMERGENCY_CARE);
        defaultValues.addDefaultValue(DefaultValuePath.COMPOSER_NAME, "WEST-A_Test");

        new ExampleGeneratorToCompositionWalker()
                .walk(composition, new ExampleGeneratorConfig(), webTemplate, defaultValues,
                      webTemplate.getTemplateId());

        // the OPT declares no territory, so it has to be set explicitly or the flat marshalling fails
        composition.setTerritory(Territory.SE.toCodePhrase());

        final String flat = new FlatJsonMarshaller().toFlatJson(composition, webTemplate);
        final File target = TARGET_DIR.resolve(flatFile).toFile();
        Files.createDirectories(target.toPath().getParent());
        Files.writeString(target.toPath(), flat, StandardCharsets.UTF_8);
        log.info("Wrote fixture {} ({} bytes)", target.getAbsolutePath(), flat.length());
    }
}
