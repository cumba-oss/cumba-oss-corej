package net.cumba.corej.define.conformance.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import net.cumba.cdisc.define.DefineDomIo;
import net.cumba.corej.define.conformance.report.Category;
import net.cumba.corej.define.conformance.report.ConformanceFinding;
import net.cumba.corej.define.conformance.rule.ConformanceRule;
import net.cumba.corej.define.conformance.rule.DefineRulePackageManifest;
import net.cumba.corej.define.conformance.rule.DefineRuleSelectionException;
import net.cumba.corej.define.conformance.rule.RuleRepository;
import net.cumba.corej.define.conformance.xsd.DefinePrePass;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * {@link DefineConformanceEngine} edges beyond the selection tests: the unparseable report's XSD
 * fallback (added only when no pre-pass finding already reports the failure), the report's finding
 * sum over every source, a 2.0 document's version label, the missing rules directory, and the
 * every-published family log line.
 */
class DefineConformanceEngineEdgesTest
{

    private static final String DEFINE_21 = """
            <?xml version="1.0" encoding="UTF-8"?>
            <ODM xmlns="http://www.cdisc.org/ns/odm/v1.3"
                 xmlns:def="http://www.cdisc.org/ns/def/v2.1" FileOID="F1" ODMVersion="1.3.2">
              <Study OID="S1">
                <MetaDataVersion OID="M1" Name="m" def:DefineVersion="2.1.0"/>
              </Study>
            </ODM>
            """;

    /** An {@code exists} rule on ODM for the attribute {@code aAttribute}. */
    private static ConformanceRule exists(String aAttribute, String aVersion)
    {
        return RuleRepository.parse("""
                Rule_Id: "DEFINE-XML-9999"
                Sheet_Rule_Identifier: "9999"
                Rule_Set: "CDISC"
                Element: "ODM"
                Applicable_Versions: ["%s"]
                Source_Type: "Specification"
                Plain_Text_Rule: "t"
                Message: "m"
                Check:
                  kind: "exists"
                  target: "@%s"
                """.formatted(aVersion, aAttribute), "test");
    }


    private static String fixture(String aName) throws IOException
    {
        try (InputStream in = DefineConformanceEngineEdgesTest.class
                .getResourceAsStream("/fixtures/" + aName))
        {
            return new String(Objects.requireNonNull(in, aName).readAllBytes(),
                    StandardCharsets.UTF_8);
        }
    }


    private static List<String> ruleIds(DefineConformanceEngine aEngine, Path aDefine)
    {
        DefineConformanceReport report = aEngine.validate(
                DefineConformanceInput.builder(aDefine).useDefaultSubmissionFolder(false).build());
        return report.findings().stream().map(ConformanceFinding::getRuleId).toList();
    }


    private static Path write(Path aDir, String aName, String aXml) throws IOException
    {
        return Files.writeString(aDir.resolve(aName), aXml, StandardCharsets.UTF_8);
    }


    /**
     * A document that is parsed by the schema validator but refused by the DOM parser (it disallows
     * a DOCTYPE; the validator does not) reaches the unparseable report, and the report must say
     * the document was refused whatever the pre-pass found: an XSD-category finding is present,
     * after any raw pre-pass finding, and no rule ran. A document whose pre-pass already reports
     * the fatal gets nothing more.
     *
     * <p>
     * The fallback's text for a DOCTYPE refusal is pinned by {@link #aDoctypeRefusalNamesItsCause}
     * (CJ-2 D1); this one asserts the shape every refusal shares.
     * </p>
     */
    @Test
    void aRefusedDocumentIsReportedAsAnXsdFindingAndNothingElseRuns(@TempDir Path aDir)
        throws IOException
    {
        DefineConformanceEngine engine = new DefineConformanceEngine(
                List.of(exists("NoSuchAttribute", "2.1")));
        String clean = fixture("xsd-clean-21.xml");
        String doctype = clean.replaceFirst("(<\\?xml[^>]*\\?>)", "$1\n<!DOCTYPE ODM [ ]>");
        assertRefused(engine, write(aDir, "doctype.xml", doctype), List.of());
        String undeclared = "<!DOCTYPE ODM [ ]>\n" + clean.replaceFirst("<\\?xml[^>]*\\?>\\s*", "");
        assertRefused(engine, write(aDir, "undeclared.xml", undeclared), List.of("PMDA-OD0010"));
        // exactly [PMDA-OD0001]: this is what kills an always-true isDoctypeRefusal (a refusal
        // without a DOCTYPE must get no DOCTYPE finding)
        assertEquals(List.of("PMDA-OD0001"),
                ruleIds(engine, write(aDir, "broken.xml", fixture("xsd-not-well-formed-21.xml"))));
    }

    private static final String DOCTYPE_MESSAGE = "refused: the document carries a DOCTYPE"
            + " declaration (not accepted, XXE hardening)";

    /**
     * A7-6 ({@code PLAN-bugfix-define-doctype-refusal} E2): a well-formed document refused for its
     * DOCTYPE that ALSO has schema findings is still reported as refused — the pre-pass findings
     * (computed in-test from the same document without its DOCTYPE, non-empty and all XSD-category)
     * followed by exactly one {@code DEFINE-XML-XSD} naming the DOCTYPE; no rule ran. Red before
     * the fix: the schema finding suppressed the refusal. Second arm, a {@code SYSTEM} DOCTYPE: the
     * pre-pass reports the schema validator's own external-DTD refusal (DD-R1: a
     * {@code DEFINE-XML-XSD} Error, never {@code PMDA-OD0001}), and the DOCTYPE finding still
     * appears exactly once, last.
     */
    @Test
    void aDoctypeRefusalIsNamedBesideASchemaFinding(@TempDir Path aDir) throws IOException
    {
        DefineConformanceEngine engine = new DefineConformanceEngine(
                List.of(exists("NoSuchAttribute", "2.1")));
        String invalid = fixture("xsd-invalid-enum-value-21.xml");
        List<ConformanceFinding> baseline = DefinePrePass
                .run(invalid.getBytes(StandardCharsets.UTF_8)).findings();
        assertTrue(!baseline.isEmpty(), "the fixture must carry a schema finding");
        assertTrue(baseline.stream().allMatch(f -> Category.XSD.equals(f.getCategory())),
                baseline::toString);
        List<String> expected = new ArrayList<>(
                baseline.stream().map(ConformanceFinding::getRuleId).toList());
        expected.add("DEFINE-XML-XSD");
        DefineConformanceReport report = engine
                .validate(DefineConformanceInput
                        .builder(write(aDir, "doctype-invalid.xml",
                                invalid.replaceFirst("(<\\?xml[^>]*\\?>)",
                                        "$1\n<!DOCTYPE ODM [ ]>")))
                        .useDefaultSubmissionFolder(false).build());
        List<ConformanceFinding> findings = report.findings();
        assertEquals(expected, findings.stream().map(ConformanceFinding::getRuleId).toList(),
                findings::toString);
        assertEquals(DOCTYPE_MESSAGE, findings.get(findings.size() - 1).getMessage());
        assertEquals(List.of(), report.executions(), "a refused document runs no rule");

        DefineConformanceReport system = engine.validate(DefineConformanceInput
                .builder(write(aDir, "doctype-system.xml",
                        fixture("xsd-clean-21.xml").replaceFirst("(<\\?xml[^>]*\\?>)",
                                "$1\n<!DOCTYPE ODM SYSTEM \"http://example.invalid/define.dtd\">")))
                .useDefaultSubmissionFolder(false).build());
        List<ConformanceFinding> systemFindings = system.findings();
        assertEquals(1,
                systemFindings.stream().filter(f -> DOCTYPE_MESSAGE.equals(f.getMessage())).count(),
                systemFindings::toString);
        // DD-R1: the validator's external-DTD refusal is no well-formedness fault — a clean
        // define behind a SYSTEM DOCTYPE carries no PMDA-OD0001
        assertTrue(systemFindings.stream().noneMatch(f -> "PMDA-OD0001".equals(f.getRuleId())),
                systemFindings::toString);
        assertTrue(
                systemFindings.stream()
                        .anyMatch(f -> "DEFINE-XML-XSD".equals(f.getRuleId())
                                && f.getMessage().startsWith("external DTD/entity not loaded")),
                systemFindings::toString);
        assertEquals(DOCTYPE_MESSAGE, systemFindings.get(systemFindings.size() - 1).getMessage(),
                systemFindings::toString);
        assertEquals(List.of(), system.executions(), "a refused document runs no rule");
    }


    /**
     * A bare {@code <!DOCTYPE ODM>} (no external id, no internal subset; well-formed) is refused
     * exactly like {@code <!DOCTYPE ODM [ ]>} ({@link #aDoctypeRefusalNamesItsCause}): one
     * {@code DEFINE-XML-XSD} naming the DOCTYPE, and no rule runs. Red before the fix: the
     * pre-pass's version sniff let the JDK parser's {@link NullPointerException} escape
     * {@code validate}, so the run failed instead of reporting the refusal.
     */
    @Test
    void aBareDoctypeIsRefusedLikeAnyDoctype(@TempDir Path aDir) throws IOException
    {
        DefineConformanceReport report = new DefineConformanceEngine(
                List.of(exists("NoSuchAttribute", "2.1")))
                        .validate(DefineConformanceInput
                                .builder(write(aDir, "doctype-bare.xml",
                                        fixture("xsd-clean-21.xml").replaceFirst(
                                                "(<\\?xml[^>]*\\?>)", "$1\n<!DOCTYPE ODM>")))
                                .useDefaultSubmissionFolder(false).build());
        List<ConformanceFinding> findings = report.findings();
        assertEquals(List.of(DOCTYPE_MESSAGE),
                findings.stream().filter(f -> "DEFINE-XML-XSD".equals(f.getRuleId()))
                        .map(ConformanceFinding::getMessage).toList(),
                findings::toString);
        assertEquals(List.of(), report.executions(), "a refused document runs no rule");
    }


    /**
     * DD-1 ({@code PLAN-bugfix-define-doctype-refusal} E2): the DOCTYPE refusal is recognised by
     * the feature URI the JDK parser inserts verbatim into its refusal in every locale, so the
     * finding appears whatever the JVM's default locale.
     */
    @Test
    void aDoctypeRefusalIsNamedInEveryJdkLocale(@TempDir Path aDir) throws IOException
    {
        DefineConformanceEngine engine = new DefineConformanceEngine(
                List.of(exists("NoSuchAttribute", "2.1")));
        Path doctype = write(aDir, "doctype.xml", fixture("xsd-clean-21.xml")
                .replaceFirst("(<\\?xml[^>]*\\?>)", "$1\n<!DOCTYPE ODM [ ]>"));
        for (java.util.Locale locale : List.of(java.util.Locale.ROOT, java.util.Locale.GERMAN,
                java.util.Locale.JAPANESE, java.util.Locale.SIMPLIFIED_CHINESE))
        {
            java.util.Locale saved = java.util.Locale.getDefault();
            java.util.Locale savedFormat = java.util.Locale
                    .getDefault(java.util.Locale.Category.FORMAT);
            java.util.Locale savedDisplay = java.util.Locale
                    .getDefault(java.util.Locale.Category.DISPLAY);
            try
            {
                java.util.Locale.setDefault(locale);
                List<ConformanceFinding> findings = engine.validate(DefineConformanceInput
                        .builder(doctype).useDefaultSubmissionFolder(false).build()).findings();
                assertEquals(List.of(DOCTYPE_MESSAGE),
                        findings.stream().filter(f -> "DEFINE-XML-XSD".equals(f.getRuleId()))
                                .map(ConformanceFinding::getMessage).toList(),
                        () -> locale + ": " + findings);
            }
            finally
            {
                java.util.Locale.setDefault(saved);
                java.util.Locale.setDefault(java.util.Locale.Category.FORMAT, savedFormat);
                java.util.Locale.setDefault(java.util.Locale.Category.DISPLAY, savedDisplay);
            }
        }
    }


    /**
     * CJ-2 D1: a well-formed, schema-valid document refused for its DOCTYPE (XXE hardening) is
     * reported as exactly that — the fallback no longer calls it "not well-formed"; the rule id is
     * unchanged.
     */
    @Test
    void aDoctypeRefusalNamesItsCause(@TempDir Path aDir) throws IOException
    {
        DefineConformanceEngine engine = new DefineConformanceEngine(
                List.of(exists("NoSuchAttribute", "2.1")));
        String doctype = fixture("xsd-clean-21.xml").replaceFirst("(<\\?xml[^>]*\\?>)",
                "$1\n<!DOCTYPE ODM [ ]>");
        List<ConformanceFinding> findings = engine
                .validate(DefineConformanceInput.builder(write(aDir, "doctype.xml", doctype))
                        .useDefaultSubmissionFolder(false).build())
                .findings();
        assertEquals(
                List.of("refused: the document carries a DOCTYPE declaration (not accepted,"
                        + " XXE hardening)"),
                findings.stream().filter(f -> "DEFINE-XML-XSD".equals(f.getRuleId()))
                        .map(ConformanceFinding::getMessage).toList(),
                findings.toString());
    }

    /**
     * One hostile, DOCTYPE-free input of
     * {@link #everyDomRefusalWithoutADoctypeCarriesAPrePassFatal}.
     */
    private static final class Hostile
    {

        private final String name;

        private final byte[] bytes;

        Hostile(String aName, byte[] aBytes)
        {
            name = aName;
            bytes = aBytes.clone();
        }


        String name()
        {
            return name;
        }


        byte[] bytes()
        {
            return bytes.clone();
        }
    }

    private static Hostile hostile(String aName, String aXml)
    {
        return new Hostile(aName, aXml.getBytes(StandardCharsets.UTF_8));
    }


    /**
     * The build-time net for the dropped "not well-formed" arm
     * ({@code PLAN-bugfix-define-doctype-refusal} DD-2, A7-1): every document the hardened DOM
     * parse refuses <b>without</b> a DOCTYPE already carries the pre-pass fatal
     * {@code PMDA-OD0001}, so the unparseable report needs no fallback finding of its own. Each
     * input is first proven to BE refused by {@code DefineDomIo.parse} (an input the DOM accepts
     * would prove nothing — the population check), then run through the engine: no exception,
     * {@code PMDA-OD0001} present, no {@code DEFINE-XML-XSD}, no rule run. The last input's parser
     * message quotes the token {@code DOCTYPE} (<code>&amp;DOCTYPE;</code>, an undeclared entity)
     * and must not be labelled a DOCTYPE refusal (review M3).
     */
    @Test
    void everyDomRefusalWithoutADoctypeCarriesAPrePassFatal(@TempDir Path aDir) throws IOException
    {
        String clean = fixture("xsd-clean-21.xml");
        byte[] cleanBytes = clean.getBytes(StandardCharsets.UTF_8);
        int at = clean.indexOf("XSD-STUDY");
        byte[] badUtf8 = new byte[cleanBytes.length + 2];
        System.arraycopy(cleanBytes, 0, badUtf8, 0, at);
        badUtf8[at] = (byte) 0xC3;
        badUtf8[at + 1] = (byte) 0x28;
        System.arraycopy(cleanBytes, at, badUtf8, at + 2, cleanBytes.length - at);
        List<Hostile> roster = List.of(
                hostile("not-well-formed fixture", fixture("xsd-not-well-formed-21.xml")),
                hostile("truncated mid-element", clean.substring(0, clean.indexOf("<Study") + 4)),
                hostile("undeclared namespace prefix",
                        clean.replaceFirst("<ODM ", "<ODM foo:bar=\"x\" ")),
                hostile("two root elements", clean + "<ODM/>\n"),
                hostile("undeclared entity", clean.replace("XSD-STUDY", "&foo;")),
                hostile("raw control character", clean.replace("XSD-STUDY", "XSD\u0001STUDY")),
                new Hostile("invalid UTF-8 byte sequence", badUtf8),
                new Hostile("empty file", new byte[0]),
                hostile("entity quoting the DOCTYPE token", clean.replace(
                        "FileOID=\"www.example.org/define/xsd-min\"", "FileOID=\"&DOCTYPE;\"")));
        assertEquals(9, roster.size());
        DefineConformanceEngine engine = new DefineConformanceEngine(
                List.of(exists("NoSuchAttribute", "2.1")));
        for (Hostile h : roster)
        {
            assertTrue(!new String(h.bytes(), StandardCharsets.ISO_8859_1).contains("<!DOCTYPE"),
                    h.name());
            assertThrows(Exception.class,
                    () -> DefineDomIo.parse(new java.io.ByteArrayInputStream(h.bytes())),
                    () -> h.name() + ": the DOM parse must refuse it, else it proves nothing");
            Path file = Files.write(aDir.resolve("hostile.xml"), h.bytes());
            DefineConformanceReport report = engine.validate(
                    DefineConformanceInput.builder(file).useDefaultSubmissionFolder(false).build());
            List<String> ids = report.findings().stream().map(ConformanceFinding::getRuleId)
                    .toList();
            assertTrue(ids.contains("PMDA-OD0001"), () -> h.name() + ": " + report.findings());
            assertTrue(!ids.contains("DEFINE-XML-XSD"), () -> h.name() + ": " + report.findings());
            assertEquals(List.of(), report.executions(), h.name());
        }
    }


    /**
     * {@code aDefine} is refused: the raw pre-pass findings {@code aRaw} come first, then at least
     * one XSD-category finding reports the refusal, and no rule was executed.
     */
    private static void assertRefused(DefineConformanceEngine aEngine, Path aDefine,
            List<String> aRaw)
    {
        DefineConformanceReport report = aEngine.validate(
                DefineConformanceInput.builder(aDefine).useDefaultSubmissionFolder(false).build());
        List<ConformanceFinding> findings = report.findings();
        assertEquals(aRaw,
                findings.stream().limit(aRaw.size()).map(ConformanceFinding::getRuleId).toList(),
                findings.toString());
        assertTrue(findings.stream().skip(aRaw.size())
                .anyMatch(f -> Category.XSD.equals(f.getCategory())), findings.toString());
        assertEquals(List.of(), report.executions(), "a refused document runs no rule");
    }


    /** The report holds every source's findings, whichever source holds the most. */
    @Test
    void theReportSumsPrePassOrderingAndRuleFindings(@TempDir Path aDir) throws IOException
    {
        // pre-pass 3 (schema), ordering 6, rules 0
        assertEquals(9, ruleIds(new DefineConformanceEngine(List.of(exists("FileOID", "2.1"))),
                write(aDir, "ordering.xml", fixture("ordering-violations-21.xml"))).size());
        // pre-pass 0, ordering 0, rules 1
        assertEquals(List.of("DEFINE-XML-9999"),
                ruleIds(new DefineConformanceEngine(List.of(exists("NoSuchAttribute", "2.1"))),
                        write(aDir, "clean.xml", fixture("xsd-clean-21.xml"))));
    }


    @Test
    void aTwoPointZeroDocumentIsLabelledTwoPointZero(@TempDir Path aDir) throws IOException
    {
        DefineConformanceReport report = new DefineConformanceEngine(
                List.of(exists("FileOID", "2.0")))
                        .validate(DefineConformanceInput
                                .builder(write(aDir, "d20.xml", fixture("xsd-clean-20.xml")))
                                .useDefaultSubmissionFolder(false).build());
        assertEquals("2.0", report.defineVersion());
    }


    /**
     * DD-Q1 (a) ({@code PLAN-bugfix-define-doctype-refusal} E7): a clean 2.0 document refused for
     * its DOCTYPE is labelled 2.0 (the version sniff ignores the DOCTYPE) and, schema-checked
     * against 2.0, carries exactly the DOCTYPE refusal — no spurious 2.1-schema findings; no rule
     * ran.
     */
    @Test
    void aDoctypeTwoPointZeroDocumentIsLabelledTwoPointZero(@TempDir Path aDir) throws IOException
    {
        DefineConformanceReport report = new DefineConformanceEngine(
                List.of(exists("FileOID", "2.0")))
                        .validate(DefineConformanceInput
                                .builder(write(aDir, "d20-doctype.xml",
                                        fixture("xsd-clean-20.xml").replaceFirst(
                                                "(<\\?xml[^>]*\\?>)", "$1\n<!DOCTYPE ODM [ ]>")))
                                .useDefaultSubmissionFolder(false).build());
        assertEquals("2.0", report.defineVersion());
        assertEquals(List.of("DEFINE-XML-XSD"),
                report.findings().stream().map(ConformanceFinding::getRuleId).toList(),
                report.findings()::toString);
        assertEquals(DOCTYPE_MESSAGE, report.findings().get(0).getMessage());
        assertEquals(List.of(), report.executions(), "a refused document runs no rule");
    }


    @Test
    void noRulesDirectoryAnywhereIsASelectionError(@TempDir Path aDir) throws IOException
    {
        assumeTrue(System.getenv(RuleRepository.ENV_RULES_DIR) == null,
                "the environment configures a rules directory");
        assumeTrue(!Files.isDirectory(Path.of(RuleRepository.DEFAULT_RULES_DIR)),
                "the working directory holds a conventional rules directory");
        String before = System.getProperty(RuleRepository.SP_RULES_DIR);
        System.clearProperty(RuleRepository.SP_RULES_DIR);
        try
        {
            DefineConformanceInput input = DefineConformanceInput
                    .builder(write(aDir, "d.xml", DEFINE_21)).useDefaultSubmissionFolder(false)
                    .families(List.of("CDISC")).build();
            DefineRuleSelectionException e = assertThrows(DefineRuleSelectionException.class,
                    () -> new DefineConformanceEngine().validate(input));
            assertEquals(
                    "no Define-XML rules directory configured. Set --define-rules-dir, "
                            + RuleRepository.ENV_RULES_DIR + ", -D" + RuleRepository.SP_RULES_DIR
                            + ", or create " + RuleRepository.DEFAULT_RULES_DIR + ".",
                    e.getMessage());
        }
        finally
        {
            if (before != null)
            {
                System.setProperty(RuleRepository.SP_RULES_DIR, before);
            }
        }
    }

    // ---- the every-published family log ----------------------------------------------------


    private static String pkg(String aFamily, String aVersion, String aRuleId)
    {
        return "{ \"family\" : \"" + aFamily + "\", \"version\" : \"" + aVersion
                + "\", \"rules\" : { \"" + aRuleId + "\" : { \"Rule_Id\" : \"" + aRuleId
                + "\", \"Rule_Set\" : \"" + aFamily + "\", \"Element\" : \"ODM\","
                + " \"Applicable_Versions\" : [ \"" + aVersion + "\" ],"
                + " \"Plain_Text_Rule\" : \"text\", \"Message\" : \"message\","
                + " \"Check\" : { \"kind\" : \"exists\", \"target\" : \"@FileOID\" } } } }\n";
    }


    private static Path corpus(Path aDir, String... aFamilyVersionPairs) throws IOException
    {
        Path dir = Files.createDirectories(aDir.resolve("rules-define"));
        List<String> entries = new ArrayList<>();
        for (int i = 0; i < aFamilyVersionPairs.length; i += 2)
        {
            String family = aFamilyVersionPairs[i];
            String version = aFamilyVersionPairs[i + 1];
            String file = "rules-define-" + family.toLowerCase(java.util.Locale.ROOT) + "-"
                    + version.replace('.', '-') + ".json";
            String id = family + "-X" + i;
            Files.writeString(dir.resolve(file), pkg(family, version, id), StandardCharsets.UTF_8);
            entries.add("{ \"file\" : \"" + file + "\", \"family\" : \"" + family
                    + "\", \"version\" : \"" + version + "\", \"ruleCount\" : 1 }");
        }
        Files.writeString(dir.resolve(DefineRulePackageManifest.FILE_NAME),
                "{ \"generatedFrom\" : \"test\", \"packages\" : [ " + String.join(",\n", entries)
                        + " ] }\n",
                StandardCharsets.UTF_8);
        return dir;
    }


    /** The INFO lines the engine's logger receives while {@code aRun} runs. */
    private static List<String> infoLines(Runnable aRun)
    {
        Logger logger = Logger.getLogger(DefineConformanceEngine.class.getName());
        List<String> lines = new ArrayList<>();
        Handler handler = new Handler()
        {

            @Override
            public void publish(LogRecord aRecord)
            {
                if (aRecord.getLevel() == Level.INFO)
                {
                    lines.add(aRecord.getMessage());
                }
            }


            @Override
            public void flush()
            {
                // nothing buffered
            }


            @Override
            public void close()
            {
                // nothing held
            }
        };
        logger.addHandler(handler);
        try
        {
            aRun.run();
        }
        finally
        {
            logger.removeHandler(handler);
        }
        return lines;
    }


    @Test
    void everyPublishedModeLogsTheFamiliesItRunsAndSkips(@TempDir Path aDir) throws IOException
    {
        Path define = write(aDir, "d.xml", DEFINE_21);
        Path three = corpus(aDir.resolve("three"), "CDISC", "2.1", "PMDA", "2.0", "FDA", "2.1");
        assertEquals(
                List.of("Define-XML rule families run for 2.1: [CDISC, FDA];"
                        + " skipped (no package for 2.1): [PMDA]"),
                infoLines(() -> new DefineConformanceEngine().validate(
                        DefineConformanceInput.builder(define).useDefaultSubmissionFolder(false)
                                .rulesDir(three).everyPublishedFamily().build())));
        Path one = corpus(aDir.resolve("one"), "CDISC", "2.1");
        assertEquals(List.of("Define-XML rule families run for 2.1: [CDISC]"),
                infoLines(() -> new DefineConformanceEngine().validate(
                        DefineConformanceInput.builder(define).useDefaultSubmissionFolder(false)
                                .rulesDir(one).everyPublishedFamily().build())));
    }
}
