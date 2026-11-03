package net.cumba.corej.ruletest.cdt.ruletest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import net.cumba.cdisc.metadata.store.CodetableEdition;
import net.cumba.cdisc.metadata.store.CodetablePairing;
import net.cumba.cdisc.metadata.store.CodetableRole;
import net.cumba.cdisc.metadata.store.CodetableSheet;
import net.cumba.cdisc.metadata.store.MetadataStoreWriter;
import net.cumba.cdisc.metadata.store.StoredClass;
import net.cumba.cdisc.metadata.store.StoredCodelist;
import net.cumba.cdisc.metadata.store.StoredCodetables;
import net.cumba.cdisc.metadata.store.StoredCtPackage;
import net.cumba.cdisc.metadata.store.StoredDataStructure;
import net.cumba.cdisc.metadata.store.StoredDataset;
import net.cumba.cdisc.metadata.store.StoredProduct;
import net.cumba.cdisc.metadata.store.StoredTerm;
import net.cumba.cdisc.metadata.store.seed.codetable.CodetableFolderReader;
import net.cumba.corej.core.RulePackageLoader;
import net.cumba.corej.core.exec.CodetableAnswer;
import net.cumba.corej.core.metadata.store.StoreMetadataProviderFactory;
import net.cumba.corej.core.model.Rule;
import net.cumba.corej.ruletest.cdt.ruletest.RunEnvironment.StoreAvailability;
import net.cumba.corej.ruletest.cdt.ruletest.ScenarioRunner.Outcome;
import net.cumba.corej.ruletest.cdt.ruletest.ScenarioRunner.ScenarioRunResult;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The {@code #codetable} directive ({@code PLAN-corej-engine-sdtm-increment-gaps} G-350, ENG-D26,
 * U2-27 / U2-31): its parser and writer, and the scenario run it feeds — a {@code #library-ref}
 * scenario over a real (ZIP) metadata store whose {@code #codetable} lines replace the store's
 * codetable part, so the run goes through {@code StoreMetadataProviderFactory.withCodetables} and
 * the production {@code MetadataLibraryProvider} (edition in force by the bound CT's date,
 * extensibility and whole-codelist terms from the bound CT, roles).
 */
class ScenarioCodetablesTest
{

    private static final String CT = "sdtmct-2026-03-27";

    private static final String PACKAGE = """
            {"rules":{"CODETABLE-1":{"Core":{"Id":"CODETABLE-1","Status":"Published",
            "Version":"1"},"Executability":"Fully Executable",
            "Scope":{"Domains":{"Include":["DD","RS"]}},
            "Bindings":[{"name":"$t","expression":"@BINDING@"}],
            "Check":{"expression":"count($t) > 0 and not empty(@RESULT@) and @RESULT@ not in $t"},
            "Outcome":{"Message":"the result is not a term the codetable pairs with the test"}}}}
            """;

    private static final String DD = """
            dataset DD
            col STUDYID type=Char
            col USUBJID type=Char
            col DDTESTCD type=Char
            col DDSTRESC type=Char
            ---
            S1 | 01 | AUTOPIND | MAYBE
            S1 | 02 | AUTOPIND | Y
            S1 | 03 | AGEDTH | 65
            ---
            """;

    private static final String RS = """
            dataset RS
            col STUDYID type=Char
            col USUBJID type=Char
            col RSCAT type=Char
            col RSTESTCD type=Char
            col RSORRES type=Char
            ---
            S1 | 01 | "RECIST 1.1" | OVRLRESP | N
            S1 | 02 | "RECIST 1.1" | OVRLRESP | Y
            S1 | 03 | IRECIST | OVRLRESP | N
            ---
            """;

    private static final String REF = "#library-ref standard=sdtmig version=3-4 ct=" + CT + "\n";

    @TempDir
    Path tempDir;

    // -----------------------------------------------------------------------
    // the parser and the writer
    // -----------------------------------------------------------------------

    @Test
    void aLineParsesIntoItsPairing()
    {
        RuleTestScenario s = parse(DD,
                "#test CODETABLE-1 expect=violation domain=DD\n" + REF
                        + "#codetable dd edition=2023-06-30 domain=dd key=ddtestcd value=AUTOPIND"
                        + " codelist=C66742 terms=N,U,Y\n"
                        + "#codetable ONCOLOGY edition=2025-09-26 domain=RS key=RSCAT,RSTESTCD"
                        + " value=\"RECIST 1.1\",OVRLRESP codelist=C96785 terms=* role=unit\n");
        assertEquals(List.of(
                new ScenarioCodetables.Line("DD", "2023-06-30", "DD", List.of("DDTESTCD"),
                        List.of("AUTOPIND"), "C66742", List.of("N", "U", "Y"),
                        CodetableRole.RESULT),
                new ScenarioCodetables.Line("ONCOLOGY", "2025-09-26", "RS",
                        List.of("RSCAT", "RSTESTCD"), List.of("RECIST 1.1", "OVRLRESP"), "C96785",
                        List.of(), CodetableRole.UNIT)),
                s.getCodetables());
        StoredCodetables.Seeded part = ScenarioCodetables.toPart(s.getCodetables());
        assertEquals(CodetableFolderReader.REVISION, part.readerRevision());
        assertEquals(List.of("DD@2023-06-30", "ONCOLOGY@2025-09-26"),
                part.editions().stream().map(e -> e.id() + "@" + e.edition()).toList());
        CodetableSheet rs = part.editionsOf("ONCOLOGY").get(0).sheets().get(0);
        assertEquals(List.of("RSCAT", "RSTESTCD"), rs.keyVariables());
        assertTrue(rs.pairings().get(0).wholeCodelist(), "terms=* pairs the whole codelist");
    }


    @Test
    void theWriterRoundTripsTheLines()
    {
        String file = "#!RuleTest\n#test CODETABLE-1 expect=violation domain=DD\n" + REF
                + "#codetable DD edition=2023-06-30 domain=DD key=DDTESTCD value=AUTOPIND"
                + " codelist=C66742 terms=N,U,Y\n"
                + "#codetable ONCOLOGY edition=2025-09-26 domain=RS key=RSCAT,RSTESTCD"
                + " value=\"RECIST 1.1,OVRLRESP\" codelist=C96785 terms=* role=unit\n" + DD;
        RuleTestScenario s = RuleTestCdt.parse(file, "s.cdt", null);
        String written = RuleTestCdt.toString(s);
        assertTrue(written.contains("\n#codetable DD edition=2023-06-30 domain=DD key=DDTESTCD"
                + " value=AUTOPIND codelist=C66742 terms=N,U,Y\n"), written);
        assertTrue(written.contains("\n#codetable ONCOLOGY edition=2025-09-26 domain=RS"
                + " key=RSCAT,RSTESTCD value=\"RECIST 1.1,OVRLRESP\" codelist=C96785 terms=*"
                + " role=unit\n"), written);
        assertEquals(s.getCodetables(), RuleTestCdt.parse(written, "s.cdt", null).getCodetables());
    }


    @Test
    void aMalformedLineIsRefusedNamingItsLine()
    {
        String head = "#test CODETABLE-1 expect=violation domain=DD\n" + REF;
        assertEquals(
                "s.cdt:3: #codetable requires #library-ref (a hermetic #library serves no"
                        + " codetables)",
                refusal("#test CODETABLE-1 expect=violation domain=DD\n"
                        + "#codetable DD edition=2023-06-30 domain=DD key=DDTESTCD"
                        + " value=AUTOPIND codelist=C66742 terms=N"));
        assertRefused(head + "#codetable edition=2023-06-30", "the codetable id first");
        assertRefused(
                head + "#codetable DD edition=2023-06-30 domain=DD key=DDTESTCD"
                        + " value=AUTOPIND codelist=C66742 terms=N colour=red",
                "unknown key 'colour'");
        assertRefused(head + "#codetable DD edition=2023-06-30 domain=DD key=DDTESTCD"
                + " value=AUTOPIND terms=N", "missing required codelist=");
        assertRefused(head + "#codetable DD edition=30.06.2023 domain=DD key=DDTESTCD"
                + " value=AUTOPIND codelist=C66742 terms=N", "not a yyyy-MM-dd date");
        assertRefused(head + "#codetable DD edition=2023-06-30 domain=DD key=DDTESTCD"
                + " value=AUTOPIND codelist=NY terms=N", "codelist=NY is not a C-code");
        assertRefused(
                head + "#codetable DD edition=2023-06-30 domain=DD key=DDCAT,DDTESTCD"
                        + " value=AUTOPIND codelist=C66742 terms=N",
                "2 key variable(s) but 1 value(s)");
        assertRefused(head + "#codetable DD edition=2023-06-30 domain=DD key=DDTESTCD"
                + " value=AUTOPIND codelist=C66742 terms=N role=decode", "role=decode");
        assertRefused(head + "#codetable DD edition=2023-06-30 domain=DD key=DDTESTCD"
                + " value=AUTOPIND codelist=C66742 terms=N,,Y", "an empty item");
        assertRefused(head + "#codetable DD edition=2023-06-30 edition=2023-06-30 domain=DD"
                + " key=DDTESTCD value=AUTOPIND codelist=C66742 terms=N", "duplicate key");
    }


    @Test
    void theUnknownDirectiveMessageListsCodetable()
    {
        assertTrue(refusal("#test CODETABLE-1 expect=violation domain=DD\n#codetables x")
                .contains("or #codetable)"));
    }

    // -----------------------------------------------------------------------
    // the run
    // -----------------------------------------------------------------------


    @Test
    void theDeclaredPairingIsJudgedThroughTheStoreProvider() throws IOException
    {
        // AUTOPIND -> NY {N, U, Y}: MAYBE fires, Y does not; AGEDTH is unpaired here
        ScenarioRunResult r = run(
                rule("codetable_terms(codetable=\\\"DD\\\", key=DDTESTCD)", "DDSTRESC"), DD,
                "#test CODETABLE-1 expect=violation domain=DD\n" + REF
                        + "#codetable DD edition=2023-06-30 domain=DD key=DDTESTCD"
                        + " value=AUTOPIND codelist=C66742 terms=N,U,Y\n",
                StoredCodetables.notSeeded());
        assertEquals(Outcome.PASS, r.outcome(), r.code() + " " + r.detail());
        assertNotNull(r.evaluation());
        assertEquals(1, r.evaluation().totalCount(), "only the MAYBE record");
    }


    @Test
    void theLinesReplaceTheStoresPart() throws IOException
    {
        // the store's own part pairs AUTOPIND with Y only; the scenario's line with MAYBE too —
        // the scenario's part wins, so nothing fires
        StoredCodetables storePart = part(new CodetablePairing(List.of("AUTOPIND"), "C66742", "NY",
                "C49488", "Y", CodetableRole.RESULT));
        Rule rule = rule("codetable_terms(codetable=\\\"DD\\\", key=DDTESTCD)", "DDSTRESC");
        ScenarioRunResult viaStore = run(rule, DD,
                "#test CODETABLE-1 expect=violation domain=DD\n" + REF, storePart);
        assertEquals(Outcome.PASS, viaStore.outcome(),
                "the store's part is read without a line: " + viaStore.detail());
        ScenarioRunResult replaced = run(rule, DD,
                "#test CODETABLE-1 expect=noViolation domain=DD\n" + REF
                        + "#codetable DD edition=2023-06-30 domain=DD key=DDTESTCD"
                        + " value=AUTOPIND codelist=C66742 terms=MAYBE,Y\n",
                storePart);
        assertEquals(Outcome.PASS, replaced.outcome(), replaced.code() + " " + replaced.detail());
    }


    @Test
    void withoutALineOrAPartTheRuleIsSkippedNotSeeded() throws IOException
    {
        ScenarioRunResult r = run(
                rule("codetable_terms(codetable=\\\"DD\\\", key=DDTESTCD)", "DDSTRESC"), DD,
                "#test CODETABLE-1 expect=skipped domain=DD\n" + REF, StoredCodetables.notSeeded());
        assertEquals(Outcome.PASS, r.outcome(), r.code() + " " + r.detail());
        assertNotNull(r.skip());
        assertTrue(r.skip().text().contains(CodetableAnswer.NOT_SEEDED), r.skip().text());
    }


    @Test
    void anEditionNewerThanTheBoundCtIsSkippedArm4() throws IOException
    {
        ScenarioRunResult r = run(
                rule("codetable_terms(codetable=\\\"DD\\\", key=DDTESTCD)", "DDSTRESC"), DD,
                "#test CODETABLE-1 expect=skipped domain=DD\n" + REF
                        + "#codetable DD edition=2026-09-25 domain=DD key=DDTESTCD"
                        + " value=AUTOPIND codelist=C66742 terms=N,U,Y\n",
                StoredCodetables.notSeeded());
        assertEquals(Outcome.PASS, r.outcome(), r.code() + " " + r.detail());
        assertNotNull(r.skip());
        assertTrue(r.skip().text().contains("DD@2026-09-25"), r.skip().text());
    }


    @Test
    void aQuotedKeyValueListReadsTheTwoKeySheet() throws IOException
    {
        // RECIST 1.1 / OVRLRESP -> {Y}: its N fires; IRECIST / OVRLRESP is unpaired
        ScenarioRunResult r = run(
                rule("codetable_terms(codetable=\\\"ONCOLOGY\\\", key=[RSCAT, RSTESTCD])",
                        "RSORRES"),
                RS,
                "#test CODETABLE-1 expect=violation domain=RS\n" + REF
                        + "#codetable ONCOLOGY edition=2025-09-26 domain=RS key=RSCAT,RSTESTCD"
                        + " value=\"RECIST 1.1\",OVRLRESP codelist=C66742 terms=Y\n",
                StoredCodetables.notSeeded());
        assertEquals(Outcome.PASS, r.outcome(), r.code() + " " + r.detail());
        assertNotNull(r.evaluation());
        assertEquals(1, r.evaluation().totalCount());
    }


    @Test
    void aWholeCodelistLineExpandsThroughTheBoundCtAndAUnitLineAnswersRoleUnit() throws IOException
    {
        // terms=* on NY: N and Y are terms, MAYBE fires
        ScenarioRunResult whole = run(
                rule("codetable_terms(codetable=\\\"DD\\\", key=DDTESTCD)", "DDSTRESC"), DD,
                "#test CODETABLE-1 expect=violation domain=DD\n" + REF
                        + "#codetable DD edition=2023-06-30 domain=DD key=DDTESTCD"
                        + " value=AUTOPIND codelist=C66742 terms=*\n",
                StoredCodetables.notSeeded());
        assertEquals(Outcome.PASS, whole.outcome(), whole.code() + " " + whole.detail());
        assertEquals(1, java.util.Objects.requireNonNull(whole.evaluation()).totalCount());
        // a unit line is not a result: role=result answers nothing for AGEDTH (65 never fires) …
        String unitLine = "#codetable DD edition=2023-06-30 domain=DD key=DDTESTCD value=AGEDTH"
                + " codelist=C66781 terms=YEARS role=unit\n";
        ScenarioRunResult asResult = run(
                rule("codetable_terms(codetable=\\\"DD\\\", key=DDTESTCD)", "DDSTRESC"), DD,
                "#test CODETABLE-1 expect=noViolation domain=DD\n" + REF + unitLine,
                StoredCodetables.notSeeded());
        assertEquals(Outcome.PASS, asResult.outcome(), asResult.code() + " " + asResult.detail());
        // … and role="unit" judges it: 65 is not a unit term
        ScenarioRunResult asUnit = run(
                rule("codetable_terms(codetable=\\\"DD\\\", key=DDTESTCD, role=\\\"unit\\\")",
                        "DDSTRESC"),
                DD, "#test CODETABLE-1 expect=violation domain=DD\n" + REF + unitLine,
                StoredCodetables.notSeeded());
        assertEquals(Outcome.PASS, asUnit.outcome(), asUnit.code() + " " + asUnit.detail());
    }

    // -----------------------------------------------------------------------
    // helpers
    // -----------------------------------------------------------------------


    private static RuleTestScenario parse(String aBody, String aDirectives)
    {
        return RuleTestCdt.parse("#!RuleTest\n" + aDirectives + aBody, "s.cdt", null);
    }


    private static String refusal(String aDirectives)
    {
        return assertThrows(RuleTestCdtException.class,
                () -> RuleTestCdt.parse("#!RuleTest\n" + aDirectives + "\n" + DD, "s.cdt", null))
                        .getMessage();
    }


    private static void assertRefused(String aDirectives, String aFragment)
    {
        String message = refusal(aDirectives);
        assertTrue(message.contains(aFragment), message + " // missing " + aFragment);
    }


    private static Rule rule(String aBinding, String aResult) throws IOException
    {
        Rule rule = RulePackageLoader
                .loadFromString(PACKAGE.replace("@BINDING@", aBinding).replace("@RESULT@", aResult))
                .getRules().get("CODETABLE-1");
        assertNotNull(rule);
        assertNull(rule.getLoadError(), rule.getLoadError());
        return rule;
    }


    private ScenarioRunResult run(Rule aRule, String aBody, String aDirectives,
            StoredCodetables aStorePart)
        throws IOException
    {
        RuleTestScenario scenario = parse(aBody, aDirectives);
        return ScenarioRunner.run(aRule, scenario, null, new RunEnvironment(
                StoreAvailability.of(store(aStorePart), "the test store"), null, null), null);
    }


    /** A ZIP store: SDTMIG 3-4 and one CT package holding NY and AGEU (non-extensible). */
    private StoreMetadataProviderFactory store(@Nullable StoredCodetables aPart) throws IOException
    {
        StoredProduct ig = StoredProduct.builder().key("standards/sdtmig/3-4").name("SDTMIG")
                .version("3-4").classes(List.<StoredClass> of()).datasets(List.<StoredDataset> of())
                .dataStructures(List.<StoredDataStructure> of()).build();
        StoredCtPackage ct = new StoredCtPackage(CT, List.of(
                new StoredCodelist("NY", "C66742", "No Yes Response", null, null, null,
                        Boolean.FALSE,
                        List.of(new StoredTerm("N", "C49487", "No", null, null),
                                new StoredTerm("Y", "C49488", "Yes", null, null))),
                new StoredCodelist("AGEU", "C66781", "Age Unit", null, null, null, Boolean.FALSE,
                        List.of(new StoredTerm("YEARS", "C29848", "Years", null, null)))));
        MetadataStoreWriter writer = new MetadataStoreWriter().addProduct(ig).addCtPackage(ct)
                .publishedCtPackages(List.of(CT)).productCatalogue(List.of("standards/sdtmig/3-4"));
        if (aPart != null && !(aPart instanceof StoredCodetables.NotSeeded))
        {
            writer.codetables(aPart);
        }
        Path file = tempDir.resolve("store-" + System.nanoTime() + ".zip");
        writer.write(file);
        return StoreMetadataProviderFactory.open(file);
    }


    private static StoredCodetables part(CodetablePairing... aPairings)
    {
        return new StoredCodetables.Seeded(CodetableFolderReader.REVISION,
                List.of(new CodetableEdition("DD", "2023-06-30", List.of(new CodetableSheet("DD",
                        "DD", List.of("DDTESTCD"), null, List.of(aPairings))))),
                List.of());
    }
}
