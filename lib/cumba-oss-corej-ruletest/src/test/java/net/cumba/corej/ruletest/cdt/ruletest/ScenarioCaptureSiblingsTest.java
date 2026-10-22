package net.cumba.corej.ruletest.cdt.ruletest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;
import net.cumba.corej.core.RulePackageLoader;
import net.cumba.corej.core.exec.DatasetResolver;
import net.cumba.corej.core.expr.CheckExpressionParser;
import net.cumba.corej.core.model.CheckCondition;
import net.cumba.corej.core.model.CheckConditionAll;
import net.cumba.corej.core.model.CheckConditionAny;
import net.cumba.corej.core.model.CheckConditionExpression;
import net.cumba.corej.core.model.CheckConditionNot;
import net.cumba.corej.core.model.CompiledBinding;
import net.cumba.corej.core.model.MatchDataset;
import net.cumba.corej.core.model.Rule;
import net.cumba.corej.ruletest.cdt.ruletest.RuleTestScenario.Verdict;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.impl.support.OverlayDataTable;
import net.cumba.datatable.values.DataValueSupport;
import net.cumba.datatable.values.DataValueType;
import net.cumba.datatable.values.MissingValue;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestTemplate;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.extension.ExtensionContext;
import org.junit.jupiter.api.extension.TestTemplateInvocationContext;
import org.junit.jupiter.api.extension.TestTemplateInvocationContextProvider;
import org.junit.jupiter.api.io.TempDir;

/**
 * What {@link ScenarioCapture#captureWithSiblings} writes: the primary's relabelling, the sibling
 * datasets each source contributes (resolver overrides and drops, {@code Match_Datasets} join-key
 * filtering, binding {@code domain=} reads, presence probes in the Check and in bindings, inventory
 * calls), the shape of a filtered sibling, the location directives a {@code VIOLATION} capture
 * re-derives by running the rule, the representability guards, and the capture's report line.
 *
 * <p>
 * Every capturing method is named after its rule ({@code CDISC_L501_valid} for {@code CDISC-L501}):
 * {@code ScenarioCapture.findTestFrame} takes the file name's verdict token from it. Captures land
 * in a temp {@code projectBasedir} holding the {@code cdisc} family directory.
 * </p>
 */
class ScenarioCaptureSiblingsTest
{

    @TempDir
    Path tempDir;

    private @Nullable String oldFlag;

    private @Nullable String oldBasedir;

    @BeforeEach
    void enableCaptureIntoTempDir() throws IOException
    {
        oldFlag = System.getProperty(ScenarioCapture.FLAG);
        oldBasedir = System.getProperty("projectBasedir");
        System.setProperty(ScenarioCapture.FLAG, "true");
        System.setProperty("projectBasedir", tempDir.toString());
        Files.createDirectories(suitesRoot().resolve("cdisc"));
    }


    @AfterEach
    void restoreProperties()
    {
        restore(ScenarioCapture.FLAG, oldFlag);
        restore("projectBasedir", oldBasedir);
    }


    private static void restore(String aKey, @Nullable String aOld)
    {
        if (aOld == null)
        {
            System.clearProperty(aKey);
        }
        else
        {
            System.setProperty(aKey, aOld);
        }
    }


    private Path suitesRoot()
    {
        return tempDir.resolve("src/test/resources/net/cumba/corej/core/ruletestsuites");
    }


    private List<Path> captured() throws IOException
    {
        try (Stream<Path> walk = Files.walk(tempDir))
        {
            return walk.filter(p -> p.getFileName().toString().endsWith(".cdt")).sorted().toList();
        }
    }


    /** The one captured scenario, parsed back. */
    private RuleTestScenario capturedScenario() throws IOException
    {
        List<Path> files = captured();
        assertEquals(1, files.size(), "exactly one scenario is captured: " + files);
        return RuleTestCdt.parse(Files.readString(files.get(0)), files.get(0).toString(), null);
    }


    /** The captured scenario's dataset names, in file order. */
    private List<String> capturedDatasets() throws IOException
    {
        return capturedScenario().getDatasets().stream().map(t -> t.getMetaData().getName())
                .toList();
    }


    private static OverlayDataTable table(String aName, String... aColumnsAndValues)
    {
        OverlayDataTable t = OverlayDataTable.empty(aName, aName, 1);
        for (int i = 0; i < aColumnsAndValues.length; i += 2)
        {
            t.addColumn(aColumnsAndValues[i], DataValueType.STRING, aColumnsAndValues[i]);
            t.setValue(0, aColumnsAndValues[i], aColumnsAndValues[i + 1]);
        }
        return t;
    }


    private static OverlayDataTable ae()
    {
        return table("AE", "USUBJID", "SUBJ-A", "AETERM", "HEADACHE");
    }


    /** A resolver over fixed tables (by upper-cased name), with their inventory. */
    private static DatasetResolver.WithInventory resolver(IDataTable... aTables)
    {
        Map<String, IDataTable> byName = new LinkedHashMap<>();
        for (IDataTable t : aTables)
        {
            byName.put(t.getMetaData().getName().toUpperCase(java.util.Locale.ROOT), t);
        }
        return new DatasetResolver.WithInventory()
        {

            @Override
            public @Nullable IDataTable resolve(String aName)
            {
                return byName.get(aName.toUpperCase(java.util.Locale.ROOT));
            }


            @Override
            public Set<String> availableDatasets()
            {
                return byName.keySet();
            }
        };
    }


    private static Rule matching(String aName, @Nullable List<String> aKeys)
    {
        MatchDataset md = new MatchDataset();
        md.setName(aName);
        md.setKeys(aKeys);
        Rule rule = new Rule();
        rule.setMatchDatasets(List.of(md));
        return rule;
    }


    private static Rule binding(String aExpression)
    {
        Rule rule = new Rule();
        rule.setCompiledBindings(List.of(new CompiledBinding("$b",
                CheckExpressionParser.parse(aExpression), List.of(), null)));
        return rule;
    }


    private static CheckCondition expression(String aExpression)
    {
        return new CheckConditionExpression(CheckExpressionParser.parse(aExpression), aExpression);
    }


    private static Rule check(CheckCondition aCheck)
    {
        Rule rule = new Rule();
        rule.setCheck(aCheck);
        return rule;
    }

    // ---- the primary -------------------------------------------------------------------


    @Test
    void CDISC_L501_valid() throws IOException
    {
        // A primary named other than the scenario domain is emitted under the domain name.
        OverlayDataTable suppae = table("SUPPAE", "USUBJID", "SUBJ-A", "QVAL", "x");
        ScenarioCapture.captureWithSiblings("CDISC-L501", Verdict.NO_VIOLATION, "AE", suppae, null,
                null);
        assertEquals(List.of("AE"), capturedDatasets());
        assertEquals("SUPPAE", suppae.getMetaData().getName(), "the caller's table is untouched");
    }


    @Test
    void CDISC_L502_valid() throws IOException
    {
        // A primary whose name matches the domain case-insensitively keeps its own spelling.
        ScenarioCapture.captureWithSiblings("CDISC-L502", Verdict.NO_VIOLATION, "AE",
                table("Ae", "USUBJID", "SUBJ-A", "AETERM", "X"), null, null);
        assertEquals(List.of("Ae"), capturedDatasets());
    }


    @Test
    void CDISC_L503_valid() throws IOException
    {
        // A primary without a name takes the domain's.
        ScenarioCapture.captureWithSiblings("CDISC-L503", Verdict.NO_VIOLATION, "AE",
                table(null, "USUBJID", "SUBJ-A", "AETERM", "X"), null, null);
        assertEquals(List.of("AE"), capturedDatasets());
    }


    @Test
    void CDISC_L504_valid() throws IOException
    {
        // The resolver hides the primary's own name (a simulated "domain absent"): the primary is
        // emitted under an absent-proxy name so the replay does not see it as present.
        ScenarioCapture.captureWithSiblings("CDISC-L504", Verdict.NO_VIOLATION, "AE", ae(),
                new Rule(), OverridingResolver.without(resolver(), "ae"));
        assertEquals(List.of("AE_DROPPED"), capturedDatasets());
        assertTrue(captured().get(0).getFileName().toString()
                .equals("CDISC-L504-valid-AE_DROPPED.cdt"), captured().toString());
    }


    @Test
    void CDISC_L505_valid() throws IOException
    {
        // Two columns with an all-null row ARE representable (the writer's `.` sentinel), so the
        // capture is written and keeps both rows.
        OverlayDataTable t = OverlayDataTable.empty("AE", "AE", 2);
        t.addColumn("USUBJID", DataValueType.STRING, "USUBJID");
        t.addColumn("AETERM", DataValueType.STRING, "AETERM");
        t.setValue(0, "USUBJID", "SUBJ-A");
        t.setValue(0, "AETERM", "X");
        ScenarioCapture.captureWithSiblings("CDISC-L505", Verdict.NO_VIOLATION, "AE", t, null,
                null);
        assertEquals(2L, capturedScenario().primaryTable().getRowCount());
    }


    @Test
    void CDISC_L506_valid() throws IOException
    {
        // One column is fine as long as no row is all-null ...
        ScenarioCapture.captureWithSiblings("CDISC-L506", Verdict.NO_VIOLATION, "AE",
                table("AE", "USUBJID", "SUBJ-A"), null, null);
        assertEquals(List.of("AE"), capturedDatasets());
    }


    @Test
    void CDISC_L507_valid() throws IOException
    {
        // ... and refused when one is: the round trip would drop the row.
        OverlayDataTable t = OverlayDataTable.empty("AE", "AE", 2);
        t.addColumn("USUBJID", DataValueType.STRING, "USUBJID");
        t.setValue(0, "USUBJID", "SUBJ-A");
        ScenarioCapture.captureWithSiblings("CDISC-L507", Verdict.NO_VIOLATION, "AE", t, null,
                null);
        assertEquals(List.of(), captured());
    }

    // ---- siblings ----------------------------------------------------------------------


    @Test
    void CDISC_L508_valid() throws IOException
    {
        // Resolver overrides become siblings, except one standing for the primary itself.
        OverridingResolver r = OverridingResolver.overrides(resolver(),
                Map.of("dm", table("DM", "USUBJID", "SUBJ-A", "AGE", "40"), "ae",
                        table("AE", "USUBJID", "SUBJ-B", "AETERM", "OTHER")));
        ScenarioCapture.captureWithSiblings("CDISC-L508", Verdict.NO_VIOLATION, "AE", ae(),
                new Rule(), r);
        RuleTestScenario s = capturedScenario();
        assertEquals(List.of("AE", "DM"),
                s.getDatasets().stream().map(t -> t.getMetaData().getName()).toList());
        assertEquals("SUBJ-A", s.primaryTable().getValue(0, 0), "the primary is the caller's");
    }


    @Test
    void CDISC_L509_valid() throws IOException
    {
        // A Match_Datasets entry naming the primary is no sibling; a live sibling spelled in
        // lower case is emitted under the upper-cased name.
        Rule rule = new Rule();
        MatchDataset self = new MatchDataset();
        self.setName("AE");
        MatchDataset supp = new MatchDataset();
        supp.setName("suppae");
        rule.setMatchDatasets(List.of(self, supp));
        ScenarioCapture.captureWithSiblings("CDISC-L509", Verdict.NO_VIOLATION, "AE", ae(), rule,
                resolver(table("AE", "USUBJID", "SUBJ-Z", "AETERM", "Z"),
                        table("suppae", "USUBJID", "SUBJ-A", "QVAL", "q")));
        assertEquals(List.of("AE", "SUPPAE"), capturedDatasets());
    }


    @Test
    void CDISC_L510_valid() throws IOException
    {
        // The primary lacks the join key: nothing to filter by, so the whole sibling is kept.
        OverlayDataTable supp = OverlayDataTable.empty("SUPPAE", "SUPPAE", 2);
        supp.addColumn("VISITNUM", DataValueType.STRING, "VISITNUM");
        supp.addColumn("QVAL", DataValueType.STRING, "QVAL");
        supp.setValue(0, "VISITNUM", "1");
        supp.setValue(0, "QVAL", "a");
        supp.setValue(1, "VISITNUM", "2");
        supp.setValue(1, "QVAL", "b");
        ScenarioCapture.captureWithSiblings("CDISC-L510", Verdict.NO_VIOLATION, "AE", ae(),
                matching("SUPPAE", List.of("VISITNUM")), resolver(supp));
        RuleTestScenario s = capturedScenario();
        assertEquals(2L, s.getDatasets().get(1).getRowCount());
    }


    @Test
    void CDISC_L511_valid() throws IOException
    {
        // Join-key filtering: a missing key joins nothing, on either side; the kept rows keep
        // their order, the table's label, every column's label, length and display format.
        OverlayDataTable primary = OverlayDataTable.empty("AE", "AE", 3);
        primary.addColumn("USUBJID", DataValueType.STRING, "USUBJID");
        primary.addColumn("AETERM", DataValueType.STRING, "AETERM");
        primary.setValue(0, "USUBJID", "SUBJ-A");
        primary.setValue(0, "AETERM", "X");
        primary.setValue(1, "USUBJID", "SUBJ-B");
        primary.setValue(1, "AETERM", "Y");
        // row 2: no USUBJID
        primary.setValue(2, "AETERM", "Z");

        OverlayDataTable supp = OverlayDataTable.empty("SUPPAE", "Supplemental AE", 4);
        supp.addColumn("USUBJID", DataValueType.STRING, "Unique Subject Identifier");
        supp.addColumn("QVAL", DataValueType.STRING, "Data Value");
        supp.addColumn("QDT", DataValueType.STRING, "QDT");
        supp.setColumnLength("QVAL", 200);
        supp.setColumnFormat("QDT", "$CHAR10.");
        supp.setValue(0, "USUBJID", "SUBJ-B");
        supp.setValue(0, "QVAL", "keep-first");
        supp.setValue(1, "USUBJID", "SUBJ-C");
        supp.setValue(1, "QVAL", "drop-unjoined");
        // row 2: no USUBJID — must not join the primary's keyless row 2
        supp.setValue(2, "QVAL", "drop-keyless");
        supp.setValue(3, "USUBJID", "SUBJ-A");
        supp.setValue(3, "QVAL", "keep-second");
        supp.setValue(3, "QDT", "2024-01-01");

        ScenarioCapture.captureWithSiblings("CDISC-L511", Verdict.NO_VIOLATION, "AE", primary,
                matching("SUPPAE", List.of("USUBJID")), resolver(supp));
        RuleTestScenario s = capturedScenario();
        IDataTable out = s.getDatasets().get(1);
        assertEquals("SUPPAE", out.getMetaData().getName());
        assertEquals("Supplemental AE", out.getMetaData().getLabel());
        assertEquals(2L, out.getRowCount());
        assertEquals("keep-first", out.getValue(0, 1));
        assertEquals("keep-second", out.getValue(1, 1));
        assertEquals("2024-01-01", out.getValue(1, 2));
        assertEquals("Unique Subject Identifier", out.getMetaData().getColumn(0).getLabel());
        assertEquals("Data Value", out.getMetaData().getColumn(1).getLabel());
        assertEquals(200, out.getMetaData().getColumn(1).getLength());
        assertEquals("$CHAR10.", out.getMetaData().getColumn(2).getDisplayFormat());
    }


    @Test
    void CDISC_L512_valid() throws IOException
    {
        // Cell values stored as data values are unwrapped: a present one is written, a missing
        // one (an IDataValue or a bare MissingValue) is not a join key.
        OverlayDataTable supp = OverlayDataTable.empty("SUPPAE", "SUPPAE", 3);
        supp.addColumn("USUBJID", DataValueType.STRING, "USUBJID");
        supp.addColumn("QVAL", DataValueType.STRING, "QVAL");
        supp.setValue(0, "USUBJID",
                DataValueSupport.getAsDataValue("SUBJ-A", DataValueType.STRING));
        supp.setValue(0, "QVAL", DataValueSupport.getAsDataValue("wrapped", DataValueType.STRING));
        supp.setValue(1, "USUBJID", DataValueSupport.getAsDataValue(null, DataValueType.STRING));
        supp.setValue(1, "QVAL", "keyless-wrapped");
        supp.setValue(2, "USUBJID", MissingValue.MIS);
        supp.setValue(2, "QVAL", "keyless-marker");

        OverlayDataTable primary = OverlayDataTable.empty("AE", "AE", 2);
        primary.addColumn("USUBJID", DataValueType.STRING, "USUBJID");
        primary.addColumn("AETERM", DataValueType.STRING, "AETERM");
        primary.setValue(0, "USUBJID", "SUBJ-A");
        primary.setValue(0, "AETERM", "X");
        primary.setValue(1, "USUBJID", MissingValue.MIS);
        primary.setValue(1, "AETERM", "Y");

        ScenarioCapture.captureWithSiblings("CDISC-L512", Verdict.NO_VIOLATION, "AE", primary,
                matching("SUPPAE", List.of("USUBJID")), resolver(supp));
        IDataTable out = capturedScenario().getDatasets().get(1);
        assertEquals(1L, out.getRowCount());
        assertEquals("SUBJ-A", out.getValue(0, 0));
        assertEquals("wrapped", out.getValue(0, 1));
    }


    @Test
    void CDISC_L513_valid() throws IOException
    {
        // A sibling with two columns and an all-null row is representable: it is written.
        OverlayDataTable supp = OverlayDataTable.empty("SUPPAE", "SUPPAE", 2);
        supp.addColumn("QNAM", DataValueType.STRING, "QNAM");
        supp.addColumn("QVAL", DataValueType.STRING, "QVAL");
        supp.setValue(0, "QNAM", "N");
        supp.setValue(0, "QVAL", "V");
        ScenarioCapture.captureWithSiblings("CDISC-L513", Verdict.NO_VIOLATION, "AE", ae(),
                matching("SUPPAE", null), resolver(supp));
        assertEquals(List.of("AE", "SUPPAE"), capturedDatasets());
        assertEquals(2L, capturedScenario().getDatasets().get(1).getRowCount());
    }


    @Test
    void CDISC_L514_valid() throws IOException
    {
        // Presence probes in every Check shape — All, Any, Not, and in each operand position of
        // an expression — are stubbed when the resolver has the dataset.
        Rule rule = check(new CheckConditionAll(List.of(
                new CheckConditionAny(List.of(expression("ds_exists(TA)"),
                        new CheckConditionNot(expression("ds_not_exists(\"TE\")")))),
                expression("ds_exists(TI) and (ds_exists(TV) or not ds_exists(TS))"),
                expression("count(ds_exists(SE)) == ds_exists(SV)"),
                expression("f(USUBJID, by=ds_exists(SM))"))));
        ScenarioCapture.captureWithSiblings("CDISC-L514", Verdict.NO_VIOLATION, "AE", ae(), rule,
                resolver(table("TA", "A", "1"), table("TE", "A", "1"), table("TI", "A", "1"),
                        table("TV", "A", "1"), table("TS", "A", "1"), table("SE", "A", "1"),
                        table("SV", "A", "1"), table("SM", "A", "1"), table("DM", "A", "1")));
        assertEquals(List.of("AE", "TA", "TE", "TI", "TV", "TS", "SE", "SV", "SM"),
                capturedDatasets());
    }


    @Test
    void CDISC_L515_valid() throws IOException
    {
        // A call that is no presence probe does not make its first operand a dataset, and a
        // presence call without an operand names nothing.
        Rule rule = check(expression("length(DM) > 0 and ds_exists()"));
        ScenarioCapture.captureWithSiblings("CDISC-L515", Verdict.NO_VIOLATION, "AE", ae(), rule,
                resolver(table("DM", "A", "1")));
        assertEquals(List.of("AE"), capturedDatasets());
    }


    @Test
    void CDISC_L516_valid() throws IOException
    {
        // An inventory call under `and` stubs every dataset the resolver knows.
        ScenarioCapture.captureWithSiblings("CDISC-L516", Verdict.NO_VIOLATION, "AE", ae(),
                binding("USUBJID == \"X\" and count(dataset_names()) > 0"),
                resolver(table("DM", "A", "1"), table("LB", "A", "1")));
        assertEquals(List.of("AE", "DM", "LB"), capturedDatasets());
    }


    @Test
    void CDISC_L517_valid() throws IOException
    {
        // ... under `or`, as the right operand after a non-inventory part.
        ScenarioCapture.captureWithSiblings("CDISC-L517", Verdict.NO_VIOLATION, "AE", ae(),
                binding("USUBJID == \"X\" or count(study_domains()) > 0"),
                resolver(table("DM", "A", "1"), table("LB", "A", "1")));
        assertEquals(List.of("AE", "DM", "LB"), capturedDatasets());
    }


    @Test
    void CDISC_L518_valid() throws IOException
    {
        // ... and as a keyword argument's value.
        ScenarioCapture.captureWithSiblings("CDISC-L518", Verdict.NO_VIOLATION, "AE", ae(),
                binding("distinct(USUBJID, within=dataset_names())"),
                resolver(table("DM", "A", "1"), table("LB", "A", "1")));
        assertEquals(List.of("AE", "DM", "LB"), capturedDatasets());
    }

    // ---- location directives of a VIOLATION capture -----------------------------------


    private static Rule loaded(String aId, String aExpression) throws IOException
    {
        Rule rule = RulePackageLoader.loadFromString("""
                {"rules":{"%s":{"Core":{"Id":"%s","Status":"Published",
                "Version":"1"},"Executability":"Fully Executable",
                "Scope":{"Domains":{"Include":["AE"]}},
                "Check":{"expression":"%s"},
                "Outcome":{"Message":"m"}}}}
                """.formatted(aId, aId, aExpression)).getRules().get(aId);
        assertNotNull(rule);
        assertNull(rule.getLoadError(), rule.getLoadError());
        return rule;
    }


    private static OverlayDataTable twoSubjects()
    {
        OverlayDataTable t = OverlayDataTable.empty("AE", "AE", 2);
        t.addColumn("USUBJID", DataValueType.STRING, "USUBJID");
        t.addColumn("AESER", DataValueType.STRING, "AESER");
        t.setValue(0, "USUBJID", "SUBJ-A");
        t.setValue(0, "AESER", "N");
        t.setValue(1, "USUBJID", "SUBJ-B");
        t.setValue(1, "AESER", "Y");
        return t;
    }


    @Test
    void CDISC_L520_invalid() throws IOException
    {
        // A row rule: the capture re-runs it and pins the firing row with its identity.
        Rule rule = loaded("CDISC-L520", "AESER == \\\"Y\\\"");
        ScenarioCapture.captureWithSiblings("CDISC-L520", Verdict.VIOLATION, "AE", twoSubjects(),
                rule, resolver());
        RuleTestScenario s = capturedScenario();
        assertEquals(1, s.getExpectViolationCount());
        assertEquals(1, s.getExpectedViolations().size());
        assertEquals(2, s.getExpectedViolations().get(0).getRow());
        assertEquals(Map.of("USUBJID", "SUBJ-B"),
                s.getExpectedViolations().get(0).getConstraints());
    }


    @Test
    void CDISC_L521_invalid() throws IOException
    {
        // A dataset-level rule: its verdict has no row, so only the count is pinned.
        Rule rule = loaded("CDISC-L521", "not var_exists(\\\"AEDECOD\\\")");
        ScenarioCapture.captureWithSiblings("CDISC-L521", Verdict.VIOLATION, "AE", twoSubjects(),
                rule, resolver());
        RuleTestScenario s = capturedScenario();
        assertEquals(1, s.getExpectViolationCount());
        assertEquals(List.of(), s.getExpectedViolations());
    }


    @Test
    void CDISC_L522_invalid() throws IOException
    {
        // The rule does not fire on the captured data: no location directive at all (a zero
        // count would contradict expect=violation).
        Rule rule = loaded("CDISC-L522", "AESER == \\\"MAYBE\\\"");
        ScenarioCapture.captureWithSiblings("CDISC-L522", Verdict.VIOLATION, "AE", twoSubjects(),
                rule, resolver());
        RuleTestScenario s = capturedScenario();
        assertNull(s.getExpectViolationCount());
        assertEquals(List.of(), s.getExpectedViolations());
    }


    @Test
    void CDISC_L523_valid() throws IOException
    {
        // A NO_VIOLATION capture never runs the rule for locations, even one that would fire.
        Rule rule = loaded("CDISC-L523", "AESER == \\\"Y\\\"");
        ScenarioCapture.captureWithSiblings("CDISC-L523", Verdict.NO_VIOLATION, "AE", twoSubjects(),
                rule, resolver());
        assertNull(capturedScenario().getExpectViolationCount());
    }


    @Test
    void CDISC_L524_valid() throws IOException
    {
        // A map-backed library is written into the scenario as #library directives.
        MapBackedLibraryMetadataProvider library = MapBackedLibraryMetadataProvider.builder()
                .standard("SDTMIG").version("3.4").requiredVariables("AE", "USUBJID").build();
        ScenarioCapture.captureWithSiblings("CDISC-L524", Verdict.NO_VIOLATION, "AE", ae(), null,
                null, library);
        MapBackedLibraryMetadataProvider written = capturedScenario().getLibrary();
        assertNotNull(written);
        assertEquals("SDTMIG", written.getStandard());
        assertEquals(List.of("USUBJID"), written.getRequiredVariables("AE"));
    }

    // ---- naming, collisions and the report line ---------------------------------------


    @Test
    void CDISC_L530_valid() throws IOException
    {
        // The JVM's own stdout, put back afterwards; this test must never close it.
        @SuppressWarnings("PMD.CloseResource")
        PrintStream original = System.out;
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        try (PrintStream capture = new PrintStream(buffer, true, StandardCharsets.UTF_8))
        {
            System.setOut(capture);
            ScenarioCapture.captureWithSiblings("CDISC-L530", Verdict.NO_VIOLATION, "AE", ae(),
                    null, null);
        }
        finally
        {
            System.setOut(original);
        }
        Path file = suitesRoot().resolve("cdisc/CDISC-L530/CDISC-L530-valid-AE.cdt");
        assertEquals(List.of(file), captured());
        assertEquals(
                "ScenarioCapture: migrated CDISC_L530_valid -> " + file + System.lineSeparator(),
                buffer.toString(StandardCharsets.UTF_8));

        IllegalStateException e = assertThrows(IllegalStateException.class, () -> ScenarioCapture
                .captureWithSiblings("CDISC-L530", Verdict.NO_VIOLATION, "AE", ae(), null, null));
        assertEquals(
                "scenario capture collision: " + file + " was already written in this JVM;"
                        + " each capture needs its own test method (or its own parameterized"
                        + " invocation), and CDISC_L530_valid captured onto a name already taken",
                e.getMessage());
    }

    /** One invocation of a bare {@code @TestTemplate}. */
    static final class OneInvocation implements TestTemplateInvocationContextProvider
    {

        @Override
        public boolean supportsTestTemplate(ExtensionContext aContext)
        {
            return true;
        }


        @Override
        public Stream<TestTemplateInvocationContext> provideTestTemplateInvocationContexts(
                ExtensionContext aContext)
        {
            return Stream.of(new TestTemplateInvocationContext()
            {
            });
        }
    }

    @TestTemplate
    @ExtendWith(
    {
            OneInvocation.class, ScenarioCaptureFamilyTest.InvocationIndex.class
    })
    void CDISC_L531_valid() throws IOException
    {
        // A method annotated with @TestTemplate itself (not through @ParameterizedTest) is a
        // template too: its capture carries the invocation index.
        ScenarioCapture.captureWithSiblings("CDISC-L531", Verdict.NO_VIOLATION, "AE", ae(), null,
                null);
        assertEquals(List.of(suitesRoot().resolve("cdisc/CDISC-L531/CDISC-L531-valid_1-AE.cdt")),
                captured());
    }


    @Test
    void familyDirectoryReadsTheWholeLetterRunAtEitherEndOfBothAlphabets() throws IOException
    {
        Path root = suitesRoot();
        for (String family : List.of("draft", "a", "z", "abc", "xyz", "q"))
        {
            Files.createDirectories(root.resolve(family));
        }
        assertEquals(root.resolve("draft"), ScenarioCapture.familyDirectory(root, "DRAFT"));
        assertEquals(root.resolve("a"), ScenarioCapture.familyDirectory(root, "A-1"));
        assertEquals(root.resolve("z"), ScenarioCapture.familyDirectory(root, "Z-1"));
        assertEquals(root.resolve("abc"), ScenarioCapture.familyDirectory(root, "abc-1"));
        assertEquals(root.resolve("xyz"), ScenarioCapture.familyDirectory(root, "xyz-1"));
        // The characters just outside each range end the run.
        assertEquals(root.resolve("q"), ScenarioCapture.familyDirectory(root, "Q@1"));
        assertEquals(root.resolve("q"), ScenarioCapture.familyDirectory(root, "Q[1"));
        assertEquals(root.resolve("q"), ScenarioCapture.familyDirectory(root, "Q`1"));
        assertEquals(root.resolve("q"), ScenarioCapture.familyDirectory(root, "Q{1"));
        assertFalse(Files.exists(root.resolve("q@1")));
    }
}
