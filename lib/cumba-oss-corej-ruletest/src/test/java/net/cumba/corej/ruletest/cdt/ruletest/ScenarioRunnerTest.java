package net.cumba.corej.ruletest.cdt.ruletest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import net.cumba.corej.core.RulePackageLoader;
import net.cumba.corej.core.exec.ProviderSkipCause;
import net.cumba.corej.core.metadata.store.MetadataStore;
import net.cumba.corej.core.metadata.store.MetadataStoreWriter;
import net.cumba.corej.core.metadata.store.Presence;
import net.cumba.corej.core.metadata.store.StoreManifest;
import net.cumba.corej.core.metadata.store.StoreMetadataProviderFactory;
import net.cumba.corej.core.metadata.store.StoredClass;
import net.cumba.corej.core.metadata.store.StoredCtPackage;
import net.cumba.corej.core.metadata.store.StoredDataStructure;
import net.cumba.corej.core.metadata.store.StoredDataset;
import net.cumba.corej.core.metadata.store.StoredProduct;
import net.cumba.corej.core.metadata.store.StoredVariable;
import net.cumba.corej.core.metadata.store.StoredVariableSet;
import net.cumba.corej.core.model.Rule;
import net.cumba.corej.ruletest.cdt.ruletest.RunEnvironment.StoreAvailability;
import net.cumba.corej.ruletest.cdt.ruletest.ScenarioRunner.Outcome;
import net.cumba.corej.ruletest.cdt.ruletest.ScenarioRunner.ScenarioRunResult;
import net.cumba.corej.ruletest.cdt.ruletest.ScenarioRunner.SkipReason;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * {@link ScenarioRunner} over an inline rule and inline scenarios: the three outcomes and the
 * mapping table on the class — every row the old JUnit harness reached through an assertion or an
 * assumption is an explicit outcome here.
 */
class ScenarioRunnerTest
{

    private static final String PACKAGE = """
            {"rules":{"CDISC-XX0001":{"Core":{"Id":"CDISC-XX0001","Status":"Published",
            "Version":"1"},"Executability":"Fully Executable",
            "Scope":{"Domains":{"Include":["AE"]}},
            "Check":{"expression":"AESEV == \\"MILD\\" and AESER == \\"Y\\""},
            "Outcome":{"Message":"a mild serious event"}}}}
            """;

    private static final String AE = """
            dataset AE label="Adverse Events"
            col STUDYID type=Char
            col USUBJID type=Char
            col AESEV type=Char
            col AESER type=Char
            ---
            S1 | 01 | MILD | Y
            S1 | 02 | SEVERE | N
            ---
            """;

    private static Rule rule() throws IOException
    {
        Rule rule = RulePackageLoader.loadFromString(PACKAGE).getRules().get("CDISC-XX0001");
        assertNotNull(rule);
        assertNull(rule.getLoadError(), rule.getLoadError());
        return rule;
    }


    private static RuleTestScenario scenario(String aPrelude, String aBody)
    {
        return RuleTestCdt.parse("#!RuleTest\n" + aPrelude + aBody, "inline.cdt", null);
    }


    private static RunEnvironment environment(StoreAvailability aStore)
    {
        return new RunEnvironment(aStore, null, null);
    }

    private static final StoreAvailability NO_STORE = StoreAvailability.unavailable("no store",
            "no CDISC metadata store in this test", false);

    @Test
    void anExpectedViolationPasses() throws IOException
    {
        List<String> seen = new ArrayList<>();
        ScenarioRunResult r = ScenarioRunner.run(rule(),
                scenario("#test CDISC-XX0001 expect=violation domain=AE\n", AE), null,
                environment(NO_STORE), (ctx, rule, result) -> seen.add(ctx));
        assertEquals(Outcome.PASS, r.outcome(), r.detail());
        assertEquals("OK", r.code());
        assertTrue(r.scopeGate().inScope());
        assertNotNull(r.evaluation());
        assertTrue(r.evaluation().violated());
        assertEquals(1, r.evaluation().totalCount());
        assertEquals(1, r.results().size());
        assertNull(r.skip());
        assertEquals(List.of("scenario AE / AE"), seen, "the observer saw the one execution");
    }


    @Test
    void aWrongExpectationFailsWithTheVerdictDetail() throws IOException
    {
        ScenarioRunResult r = ScenarioRunner.run(rule(),
                scenario("#test CDISC-XX0001 expect=noViolation domain=AE\n", AE), null,
                environment(NO_STORE), null);
        assertEquals(Outcome.FAIL, r.outcome());
        assertEquals("VERDICT", r.code());
        assertNotNull(r.verdict());
        assertFalse(r.verdict().pass());
        assertEquals(r.verdict().detail(), r.detail());
    }


    @Test
    void aMissingPrimaryDatasetFails() throws IOException
    {
        // The parser refuses a domain= that names no dataset, so the runner's own guard is only
        // reachable with a scenario rebuilt around the parser: a NO_PRIMARY stop, never a crash.
        RuleTestScenario s = scenario("#test CDISC-XX0001 expect=violation domain=AE\n", AE)
                .toBuilder().domain("DM").build();
        ScenarioRunResult r = ScenarioRunner.run(rule(), s, null, environment(NO_STORE), null);
        assertEquals(Outcome.FAIL, r.outcome());
        assertEquals("NO_PRIMARY", r.code());
        assertTrue(r.detail().contains("declares domain=DM"), r.detail());
    }


    @Test
    void theScopeGateRejectsViolationAndNoViolationAndAcceptsSkipped() throws IOException
    {
        String cm = AE.replace("dataset AE label=\"Adverse Events\"", "dataset CM label=\"CM\"");
        ScenarioRunResult violation = ScenarioRunner.run(rule(),
                scenario("#test CDISC-XX0001 expect=violation domain=CM\n", cm), null,
                environment(NO_STORE), null);
        assertEquals(Outcome.FAIL, violation.outcome());
        assertEquals("SCOPE", violation.code());
        assertFalse(violation.scopeGate().inScope());
        assertNotNull(violation.scopeGate().mismatch());

        ScenarioRunResult none = ScenarioRunner.run(rule(),
                scenario("#test CDISC-XX0001 expect=noViolation domain=CM\n", cm), null,
                environment(NO_STORE), null);
        assertEquals(Outcome.FAIL, none.outcome());
        assertEquals("SCOPE", none.code());
        assertTrue(none.detail().contains("declare 'expect=skipped'"), none.detail());

        ScenarioRunResult skipped = ScenarioRunner.run(rule(),
                scenario("#test CDISC-XX0001 expect=skipped domain=CM\n", cm), null,
                environment(NO_STORE), null);
        assertEquals(Outcome.PASS, skipped.outcome());
        assertFalse(skipped.scopeGate().inScope());
        assertNotNull(skipped.skip());
        assertEquals(SkipReason.Kind.SCOPE, skipped.skip().kind());
        assertNull(skipped.evaluation(), "the rule never ran");
    }


    /**
     * {@code PLAN-scenario-scope-gate-execution-error} C1: an out-of-scope primary with
     * {@code expect=executionError} is a {@code SCOPE} failure — the rule never runs, so it cannot
     * error; before the plan it passed while asserting nothing (the hole this test used to pin).
     */
    @Test
    void theScopeGateRejectsExecutionErrorOnAnOutOfScopePrimary() throws IOException
    {
        String cm = AE.replace("dataset AE label=\"Adverse Events\"", "dataset CM label=\"CM\"");
        ScenarioRunResult r = ScenarioRunner.run(rule(),
                scenario("#test CDISC-XX0001 expect=executionError domain=CM\n", cm), null,
                environment(NO_STORE), null);
        assertEquals(Outcome.FAIL, r.outcome(), r.detail());
        assertEquals("SCOPE", r.code());
        assertFalse(r.scopeGate().inScope());
        assertTrue(r.detail().contains("declares expect=executionError"), r.detail());
    }


    @Test
    void aLibraryRefWithoutAStoreAbortsAndAFatalStoreFails() throws IOException
    {
        String ref = "#test CDISC-XX0001 expect=violation domain=AE\n"
                + "#library-ref standard=sdtmig version=3-4\n";
        ScenarioRunResult aborted = ScenarioRunner.run(rule(), scenario(ref, AE), null,
                environment(NO_STORE), null);
        assertEquals(Outcome.ABORTED, aborted.outcome());
        assertEquals("NO_STORE", aborted.code());
        assertTrue(aborted.detail().endsWith("— skipping CDISC-XX0001"), aborted.detail());

        ScenarioRunResult failed = ScenarioRunner.run(rule(), scenario(ref, AE), null,
                environment(StoreAvailability.unavailable("the configured store x",
                        "the configured store x cannot serve #library-ref scenarios", true)),
                null);
        assertEquals(Outcome.FAIL, failed.outcome());
        assertEquals("STORE", failed.code());
        assertTrue(failed.detail().endsWith("— failing CDISC-XX0001"), failed.detail());

        // a plain scenario never consults the store
        ScenarioRunResult plain = ScenarioRunner.run(rule(),
                scenario("#test CDISC-XX0001 expect=violation domain=AE\n", AE), null,
                environment(StoreAvailability.unavailable("x", "y", true)), null);
        assertEquals(Outcome.PASS, plain.outcome());
    }


    @Test
    void anUnresolvableDefineXmlSidecarFails(@TempDir Path aDir) throws IOException
    {
        Path file = aDir.resolve("s.cdt");
        Files.writeString(file, "#!RuleTest\n", StandardCharsets.UTF_8);
        RuleTestScenario s = scenario(
                "#test CDISC-XX0001 expect=violation domain=AE\n#define-xml define.xml\n", AE);
        // no sidecar resolver at all
        ScenarioRunResult none = ScenarioRunner.run(rule(), s, file, environment(NO_STORE), null);
        assertEquals(Outcome.FAIL, none.outcome());
        assertEquals("SIDECAR", none.code());
        // a resolver, but the sidecar is absent
        ScenarioRunResult absent = ScenarioRunner.run(rule(), s, file,
                new RunEnvironment(NO_STORE, null, SidecarResolver.rootedAt(aDir)), null);
        assertEquals(Outcome.FAIL, absent.outcome());
        assertEquals("SIDECAR", absent.code());
        assertTrue(absent.detail().contains("define.xml"), absent.detail());
    }


    /**
     * Review 8a-B L5: a refused {@code #define-xml} sidecar used to surface as "could not parse
     * #define-xml sidecar /abs/path" — the refusal's reason hidden, a server path shown. The
     * resolver's own words pass through now, tree-relative.
     */
    @Test
    void aRefusedDefineXmlSidecarSaysWhyAndNamesNoAbsolutePath(@TempDir Path aDir)
        throws IOException
    {
        Path dir = Files.createDirectories(aDir.resolve("suites").resolve("fam").resolve("R1"));
        Files.writeString(aDir.resolve("define.xml"), "<ODM/>", StandardCharsets.UTF_8);
        RuleTestScenario s = scenario("#test CDISC-XX0001 expect=violation domain=AE\n"
                + "#define-xml ../../../define.xml\n", AE);
        ScenarioRunResult r = ScenarioRunner.run(rule(), s, dir.resolve("s.cdt"),
                new RunEnvironment(NO_STORE, null,
                        SidecarResolver.rootedAt(aDir.resolve("suites"))),
                null);
        assertEquals(Outcome.FAIL, r.outcome());
        assertEquals("SIDECAR", r.code());
        assertTrue(r.detail().contains("escapes the scenario tree"), r.detail());
        assertFalse(r.detail().contains(aDir.toString()), r.detail());
        assertFalse(r.detail().contains(aDir.toRealPath().toString()), r.detail());
    }

    /** A store that serves one SDTMIG product (no datasets) and no CT package. */
    private static final class OneProductStore implements MetadataStore
    {

        private final boolean failing;

        OneProductStore(boolean aFailing)
        {
            failing = aFailing;
        }


        @Override
        public Optional<StoredProduct> product(String aKey)
        {
            if (failing)
            {
                throw new IllegalStateException("store defect in this test");
            }
            if (!"standards/sdtmig/3-4".equals(aKey))
            {
                return Optional.empty();
            }
            return Optional.of(StoredProduct.builder().key(aKey).name("SDTMIG").version("3.4")
                    .classes(List.<StoredClass> of()).datasets(List.<StoredDataset> of())
                    .dataStructures(List.<StoredDataStructure> of()).build());
        }


        @Override
        public Optional<StoredCtPackage> ctPackage(String aId)
        {
            return Optional.empty();
        }


        @Override
        public List<String> publishedCtPackages()
        {
            return List.of();
        }


        @Override
        public Presence presence(String aCtPackageId)
        {
            return Presence.ABSENT;
        }


        @Override
        public List<String> productCatalogue()
        {
            return List.of("standards/sdtmig/3-4");
        }


        @Override
        public StoreManifest manifest()
        {
            throw new UnsupportedOperationException("no manifest in the fake");
        }


        @Override
        public void close()
        {
            // nothing to release
        }
    }

    private static StoreAvailability store(boolean aFailing)
    {
        return StoreAvailability.of(new StoreMetadataProviderFactory(new OneProductStore(aFailing)),
                "the test store");
    }


    /** Review 8a-B L6: the library-axis stops, each one reached. */
    @Test
    void theLibraryAxisStopsAreEachReached() throws IOException
    {
        ScenarioRunResult notServed = ScenarioRunner.run(rule(),
                scenario("#test CDISC-XX0001 expect=violation domain=AE\n"
                        + "#library-ref standard=sdtmig version=3-3\n", AE),
                null, environment(store(false)), null);
        assertEquals(Outcome.ABORTED, notServed.outcome(), notServed.detail());
        assertEquals("PRODUCT_NOT_SERVED", notServed.code());
        assertTrue(notServed.detail().contains("the test store does not serve sdtmig 3-3"),
                notServed.detail());

        ScenarioRunResult ct = ScenarioRunner.run(rule(),
                scenario(
                        "#test CDISC-XX0001 expect=violation domain=AE\n"
                                + "#library-ref standard=sdtmig version=3-4 ct=sdtmct-2024-09-27\n",
                        AE),
                null, environment(store(false)), null);
        assertEquals(Outcome.FAIL, ct.outcome(), ct.detail());
        assertEquals("CT_PACKAGE", ct.code());
        assertTrue(ct.detail().contains("pins ct=sdtmct-2024-09-27"), ct.detail());
    }


    /**
     * {@code PLAN-engine-limits-unowned} EL-R1: a {@code #library-ref} scenario whose rule was
     * SKIPPED by its own {@code Requirements} is judged, not aborted — the store served the
     * scenario, so not executing is the rule's answer and an {@code expect=violation} /
     * {@code expect=noViolation} scenario is RED, naming the gate. Before EL-R1 every non-executed
     * {@code #library-ref} run aborted ({@code REF_NOT_EXECUTED}) and read as JUnit-skipped, so a
     * rule that gained a gate went unseen. An errored run is judged too
     * ({@link #aLibraryRefScenarioWhoseRuleErroredIsJudged}); only a store that cannot serve the
     * rule still aborts ({@link #aLibraryRefScenarioTheStoreCannotServeAborts}).
     */
    @Test
    void aLibraryRefScenarioSkippedByItsRequirementsFailsNamingTheGate() throws IOException
    {
        Rule needsAbsent = RulePackageLoader
                .loadFromString(PACKAGE.replace("\"Check\":",
                        "\"Requirements\":{\"Variables\":{\"All\":[\"AEXXX\"]}},\"Check\":"))
                .getRules().get("CDISC-XX0001");
        assertNull(needsAbsent.getLoadError(), needsAbsent.getLoadError());
        for (String expect : List.of("violation", "noViolation"))
        {
            ScenarioRunResult r = ScenarioRunner.run(needsAbsent,
                    scenario("#test CDISC-XX0001 expect=" + expect + " domain=AE\n"
                            + "#library-ref standard=sdtmig version=3-4\n", AE),
                    null, environment(store(false)), null);
            assertEquals(Outcome.FAIL, r.outcome(), expect + ": " + r.code() + " " + r.detail());
            assertEquals("VERDICT", r.code(), r.detail());
            assertTrue(
                    r.detail()
                            .contains("declares expect=" + expect + " but the rule never executed"),
                    r.detail());
            assertTrue(r.detail().contains("AEXXX"), "the failure names the gate: " + r.detail());
            assertNotNull(r.skip());
            assertEquals(SkipReason.Kind.REQUIREMENTS, r.skip().kind(), r.skip().text());
        }

        // the positive form still passes: not executing IS the contract under test
        ScenarioRunResult skipped = ScenarioRunner.run(needsAbsent,
                scenario("#test CDISC-XX0001 expect=skipped domain=AE\n"
                        + "#library-ref standard=sdtmig version=3-4\n", AE),
                null, environment(store(false)), null);
        assertEquals(Outcome.PASS, skipped.outcome(), skipped.code() + " " + skipped.detail());
    }


    /**
     * EL-R1's other arm: a {@code #library-ref} scenario whose rule was SKIPPED because the store
     * could not answer what it asked (the engine's "library returned no data", "no Library access",
     * a Library that could not be consulted) still aborts {@code REF_NOT_EXECUTED} — the unservable
     * case the rescue exists for — and the abort says why; the same skip judged with
     * {@code expect=skipped} passes. Judged directly: the fake store cannot be made to answer "no
     * data" through a real rule without a CT fixture, and the branch under test is the judge's.
     */
    @Test
    void aLibraryRefScenarioTheStoreCannotServeAborts() throws IOException
    {
        String why = "SKIPPED: Rule skipped — library returned no data for get_codelist_attributes";
        ScenarioRunner.ScenarioEvaluation skippedByTheStore = new ScenarioRunner.ScenarioEvaluation(
                ScenarioRunner.ScopeGate.IN, new ScenarioRunner.EvalOutcome(false, false, false,
                        List.of(), 0, false, why, ProviderSkipCause.STORE_UNSERVABLE),
                List.of(), null);
        RuleTestScenario ref = scenario("#test CDISC-XX0001 expect=violation domain=AE\n"
                + "#library-ref standard=sdtmig version=3-4\n", AE);
        ScenarioRunResult r = ScenarioRunner.judge(ref, skippedByTheStore, ref.primaryTable());
        assertEquals(Outcome.ABORTED, r.outcome(), r.code() + " " + r.detail());
        assertEquals("REF_NOT_EXECUTED", r.code());
        assertNotNull(r.skip());
        assertEquals(SkipReason.Kind.NO_DATA, r.skip().kind(), r.skip().text());
        assertTrue(r.detail().contains("library returned no data for get_codelist_attributes"),
                r.detail());
        assertTrue(r.detail().endsWith("— skipping CDISC-XX0001"), r.detail());

        RuleTestScenario skipped = scenario("#test CDISC-XX0001 expect=skipped domain=AE\n"
                + "#library-ref standard=sdtmig version=3-4\n", AE);
        assertEquals(Outcome.PASS,
                ScenarioRunner.judge(skipped, skippedByTheStore, skipped.primaryTable()).outcome());
    }


    /**
     * Engine-language terminal review B MED-2: a {@code #library-ref} scenario whose rule was
     * SKIPPED because its OWN INPUT resolved nothing to ask the store —
     * {@code get_codelist_attributes} over a fixture without {@code TSVCDVER}, so no CT package
     * resolves and the store is never consulted — is JUDGED, not aborted: the store served the
     * scenario, not executing is the rule's answer, and an {@code expect=violation} scenario is
     * RED. The engine words the skip as it words a store that answered nothing ("library returned
     * no data"), which is why the rescue aborted it ({@code REF_NOT_EXECUTED}); it decides on the
     * engine's structured cause now.
     */
    @Test
    void aLibraryRefScenarioWhoseInputResolvesNothingIsJudged() throws IOException
    {
        Rule rule = RulePackageLoader
                .loadFromString(
                        """
                                {"rules":{"CDISC-XX0002":{"Core":{"Id":"CDISC-XX0002","Status":"Published",
                                "Version":"1"},"Executability":"Fully Executable",
                                "Scope":{"Domains":{"Include":["TS"]}},
                                "Bindings":[{"name":"$codes","expression":"get_codelist_attributes(TSVCDREF, TSVCDVER, ct_attribute=\\"Term CCODE\\")"}],
                                "Check":{"expression":"not empty($codes) and TSVALCD not in $codes"},
                                "Outcome":{"Message":"a term code outside its codelist"}}}}
                                """)
                .getRules().get("CDISC-XX0002");
        assertNull(rule.getLoadError(), rule.getLoadError());
        String ts = """
                dataset TS label="Trial Summary"
                col STUDYID type=Char
                col TSPARMCD type=Char
                col TSVALCD type=Char
                col TSVCDREF type=Char
                ---
                S1 | AGEU | C99999 | CDISC
                ---
                """;
        ScenarioRunResult r = ScenarioRunner.run(rule,
                scenario("#test CDISC-XX0002 expect=violation domain=TS\n"
                        + "#library-ref standard=sdtmig version=3-4\n", ts),
                null, environment(store(false)), null);
        assertEquals(Outcome.FAIL, r.outcome(), r.code() + " " + r.detail());
        assertEquals("VERDICT", r.code(), r.detail());
        assertTrue(r.detail().contains("never executed"), r.detail());
    }


    /**
     * EL-R1 + review B MED-2: which engine skips the {@code #library-ref} rescue treats as
     * unservable — exactly the engine's {@link ProviderSkipCause#STORE_UNSERVABLE}, whatever the
     * status text says; the text alone, an input that resolved nothing and an error never are.
     */
    @Test
    void onlyAStoreThatCannotAnswerIsUnservable()
    {
        String noData = "SKIPPED: Rule skipped — library returned no data for get_codelist_attributes";
        assertTrue(SkipReason.classify(noData, false, ProviderSkipCause.STORE_UNSERVABLE)
                .storeUnservable());
        assertFalse(SkipReason.classify(noData, false, ProviderSkipCause.INPUT_UNRESOLVED)
                .storeUnservable(), "the rule's input resolved nothing: judged");
        for (String text : List.of("SKIPPED: Rule skipped — no Library access",
                "SKIPPED: Rule skipped — the CDISC Library could not be consulted for this run",
                noData,
                "SKIPPED: Rule skipped — no Library metadata (rule requires library_* operands)",
                "SKIPPED: Rule skipped — Requirements.Variables not met: AEXXX"))
        {
            assertFalse(SkipReason.classify(text, false).storeUnservable(),
                    "the words without the engine's cause: " + text);
        }
        assertFalse(
                SkipReason.classify("ERROR: library returned no data", true,
                        ProviderSkipCause.STORE_UNSERVABLE).storeUnservable(),
                "an error is judged, never rescued");
    }


    /**
     * {@code PLAN-scenario-scope-gate-execution-error} C6 / C7: the {@code #library-ref} rescue
     * aborts only a run that neither executed nor errored. A rule that ERRORED is judged: an
     * {@code expect=executionError} scenario passes (before the plan it was aborted
     * {@code REF_NOT_EXECUTED} and could never pass), an {@code expect=violation} one fails the
     * verdict (before, an ERROR showed as a skip, not a red).
     */
    @Test
    void aLibraryRefScenarioWhoseRuleErroredIsJudged() throws IOException
    {
        Rule errors = erroringRule();
        ScenarioRunResult plain = ScenarioRunner.run(errors,
                scenario("#test CDISC-XX0001 expect=executionError domain=AE\n", AE), null,
                environment(NO_STORE), null);
        assertEquals(Outcome.PASS, plain.outcome(),
                "the control: the rule errors " + plain.detail());

        ScenarioRunResult error = ScenarioRunner.run(errors,
                scenario("#test CDISC-XX0001 expect=executionError domain=AE\n"
                        + "#library-ref standard=sdtmig version=3-4\n", AE),
                null, environment(store(false)), null);
        assertEquals(Outcome.PASS, error.outcome(), error.code() + " " + error.detail());
    }


    /** C7's second arm: an errored {@code #library-ref} run fails a violation verdict. */
    @Test
    void aLibraryRefScenarioWhoseRuleErroredFailsAViolationVerdict() throws IOException
    {
        ScenarioRunResult violation = ScenarioRunner.run(erroringRule(),
                scenario("#test CDISC-XX0001 expect=violation domain=AE\n"
                        + "#library-ref standard=sdtmig version=3-4\n", AE),
                null, environment(store(false)), null);
        assertEquals(Outcome.FAIL, violation.outcome(),
                violation.code() + " " + violation.detail());
        assertEquals("VERDICT", violation.code());
        assertTrue(violation.detail().contains("but the rule ERRORED"), violation.detail());
    }


    /** A numeric function over a Char column: a column-type mismatch, so the rule ERRORS. */
    private static Rule erroringRule() throws IOException
    {
        Rule errors = RulePackageLoader.loadFromString(
                PACKAGE.replace("AESEV == \\\"MILD\\\" and AESER == \\\"Y\\\"", "abs(AESEV) > 1"))
                .getRules().get("CDISC-XX0001");
        assertNull(errors.getLoadError(), errors.getLoadError());
        return errors;
    }


    /** Review 8a-B L6: an ADaM axis declared with no carrier block is a NO_CARRIER failure. */
    @Test
    void aDeclaredStructureWithoutACarrierFails() throws IOException
    {
        ScenarioRunResult r = ScenarioRunner.run(rule(),
                scenario("#test CDISC-XX0001 expect=violation domain=AE\n",
                        AE.replace("label=\"Adverse Events\"",
                                "label=\"Adverse Events\" structure=OCCDS")),
                null, environment(NO_STORE), null);
        assertEquals(Outcome.FAIL, r.outcome(), r.detail());
        assertEquals("NO_CARRIER", r.code());
        assertTrue(r.detail().contains("Add a carrier block"), r.detail());
    }


    /** Review 8a-B L6: a location assertion that does not hold is a LOCATION failure. */
    @Test
    void aWrongLocationAssertionFails() throws IOException
    {
        ScenarioRunResult r = ScenarioRunner
                .run(rule(),
                        scenario("#test CDISC-XX0001 expect=violation domain=AE\n"
                                + "#expectViolationCount 2\n", AE),
                        null, environment(NO_STORE), null);
        assertEquals(Outcome.FAIL, r.outcome(), r.detail());
        assertEquals("LOCATION", r.code());
        assertNotNull(r.locations());
        assertFalse(r.locations().pass());
        assertNotNull(r.verdict());
        assertTrue(r.verdict().pass(), "the verdict held; the location did not");
    }


    /**
     * Review 8a-B L7: {@code run} is the editor host's entry and never throws for what a store, the
     * expander or the engine raises — a FAIL {@code INTERNAL} with a generic message instead (the
     * cause goes to the log, not to the anonymous reader).
     */
    @Test
    void aRuntimeFailureInsideTheRunIsAnInternalFailure() throws IOException
    {
        ScenarioRunResult r = ScenarioRunner.run(rule(),
                scenario("#test CDISC-XX0001 expect=violation domain=AE\n"
                        + "#library-ref standard=sdtmig version=3-4\n", AE),
                null, environment(store(true)), null);
        assertEquals(Outcome.FAIL, r.outcome(), r.detail());
        assertEquals("INTERNAL", r.code());
        assertFalse(r.detail().contains("store defect in this test"), r.detail());
    }


    /**
     * Review 8a-B M2: the runner's text entry confines the includes the PARSER resolves, so a host
     * holding scenario text never has to remember to — an include that climbs out of the tree is a
     * PARSE failure naming no absolute path; one beside the scenario runs.
     */
    @Test
    void runTextConfinesTheIncludesItParses(@TempDir Path aDir) throws IOException
    {
        Path dir = Files.createDirectories(aDir.resolve("suites").resolve("fam").resolve("R1"));
        Files.writeString(aDir.resolve("outside.yaml"), "standard: sdtmig\nversion: \"3-4\"\n",
                StandardCharsets.UTF_8);
        Files.writeString(dir.resolve("lib.yaml"), "standard: sdtmig\nversion: \"3-4\"\n",
                StandardCharsets.UTF_8);
        RunEnvironment env = new RunEnvironment(NO_STORE, null,
                SidecarResolver.rootedAt(aDir.resolve("suites")));
        Path file = dir.resolve("s.cdt");

        ScenarioRunResult escaped = ScenarioRunner.runText(rule(),
                "#!RuleTest\n#test CDISC-XX0001 expect=violation domain=AE\n"
                        + "#library-include ../../../outside.yaml\n" + AE,
                file, env, null);
        assertEquals(Outcome.FAIL, escaped.outcome(), escaped.detail());
        assertEquals("PARSE", escaped.code());
        assertTrue(escaped.detail().contains("escapes the scenario tree"), escaped.detail());
        assertTrue(escaped.detail().startsWith("fam/R1/s.cdt:"), escaped.detail());
        assertFalse(escaped.detail().contains(aDir.toString()), escaped.detail());

        ScenarioRunResult beside = ScenarioRunner.runText(rule(),
                "#!RuleTest\n#test CDISC-XX0001 expect=violation domain=AE\n"
                        + "#library-include lib.yaml\n" + AE,
                file, env, null);
        assertEquals(Outcome.PASS, beside.outcome(), beside.detail());

        ScenarioRunResult unconfined = ScenarioRunner
                .runText(rule(),
                        "#!RuleTest\n#test CDISC-XX0001 expect=violation domain=AE\n"
                                + "#library-include lib.yaml\n" + AE,
                        file, environment(NO_STORE), null);
        assertEquals("PARSE", unconfined.code(), "no resolver: an include cannot be resolved");
        assertTrue(unconfined.detail().contains("requires loading from a file"),
                unconfined.detail());

        ScenarioRunResult broken = ScenarioRunner.runText(rule(), "not a scenario", file, env,
                null);
        assertEquals("PARSE", broken.code());
    }


    @Test
    void aDictionaryScenarioWithoutABundleFails() throws IOException
    {
        ScenarioRunResult r = ScenarioRunner.run(rule(),
                scenario("#test CDISC-XX0001 expect=violation domain=AE\n#dictionaries dummy\n",
                        AE),
                null, environment(NO_STORE), null);
        assertEquals(Outcome.FAIL, r.outcome());
        assertEquals("DICTIONARIES", r.code());
    }


    @Test
    void skipReasonsAreClassifiedFromTheEnginesWords()
    {
        assertEquals(SkipReason.Kind.LIBRARY_UNAVAILABLE,
                SkipReason.classify("SKIPPED: Rule skipped — no Library access", false).kind());
        assertEquals(SkipReason.Kind.DEFINE_UNAVAILABLE,
                SkipReason
                        .classify("SKIPPED: Rule skipped — no Define-XML metadata available", false)
                        .kind());
        assertEquals(SkipReason.Kind.DICTIONARY_UNAVAILABLE, SkipReason
                .classify("SKIPPED: x (the rule needs this external dictionary)", false).kind());
        assertEquals(SkipReason.Kind.NO_DATA, SkipReason
                .classify("SKIPPED: Rule skipped — library returned no data for x", false).kind());
        assertEquals(SkipReason.Kind.LEVEL, SkipReason.classify(
                "SKIPPED: Rule skipped — every declared check level (Error) is below the run"
                        + " severity threshold Warning",
                false).kind());
        assertEquals(SkipReason.Kind.PRECONDITION,
                SkipReason.classify("SKIPPED: Rule skipped — precondition not met", false).kind());
        assertEquals(SkipReason.Kind.REQUIREMENTS,
                SkipReason.classify(
                        "SKIPPED: Rule skipped — Requirements.Variables.All: AESEQ is absent",
                        false).kind());
        assertEquals(SkipReason.Kind.EXPANSION, SkipReason
                .classify("SKIPPED: no column matches the wildcard --STRESN", false).kind());
        assertEquals(SkipReason.Kind.ERROR,
                SkipReason.classify("ERROR: Cardinality n:1: DM has duplicate key", true).kind());
        assertEquals(SkipReason.Kind.OTHER,
                SkipReason.classify("SKIPPED: something", false).kind());
    }

    // ---- PLAN-feature-cdt-multi-product-library-ref C7: the product= gate ------------------


    /** A real store serving ADaMIG 1.3 (ADSL) and adam-adae-1-0 (ADAE), nothing else. */
    private static StoreAvailability adamStore(Path aDir) throws IOException
    {
        Path store = aDir.resolve("adam-store.zip");
        StoredDataStructure adsl = new StoredDataStructure("ADSL", null, "1",
                "SUBJECT LEVEL ANALYSIS DATASET", null,
                List.of(new StoredVariableSet("Identifier", null, "1", List.of(
                        StoredVariable.builder().name("USUBJID").ordinal("1").core("Req").build()),
                        null)),
                null);
        StoredDataStructure adae = new StoredDataStructure("ADAE", null, "1", "ADAE", null,
                List.of(new StoredVariableSet("Analysis Event", null, "1", List.of(
                        StoredVariable.builder().name("AETERM").ordinal("1").core("Req").build()),
                        null)),
                null);
        new MetadataStoreWriter()
                .addProduct(StoredProduct.builder().key("standards/adam/adamig-1-3").version("1-3")
                        .dataStructures(List.of(adsl)).build())
                .addProduct(StoredProduct.builder().key("standards/adam/adam-adae-1-0")
                        .version("1-0").dataStructures(List.of(adae)).build())
                .publishedCtPackages(List.of())
                .productCatalogue(
                        List.of("standards/adam/adamig-1-3", "standards/adam/adam-adae-1-0"))
                .write(store);
        return StoreAvailability.of(StoreMetadataProviderFactory.open(store), "the test store");
    }


    private static ScenarioRunner.LibraryResolution resolve(String aRef, StoreAvailability aStore)
    {
        return ScenarioRunner.resolveLibrary(
                scenario("#test CDISC-XX0001 expect=violation domain=AE\n" + aRef + "\n", AE),
                aStore, null);
    }


    /**
     * MP-Q5 (a) / T3: an extra product the store lacks ABORTS the scenario
     * {@code PRODUCT_NOT_SERVED}, naming the extra (not merely the primary); a served extra does
     * not stop; an unserved primary keeps today's message, also when an extra is unserved too (the
     * primary is checked first — the root cause).
     */
    @Test
    void anUnservedExtraProductAbortsNamingIt(@TempDir Path aDir) throws IOException
    {
        StoreAvailability store = adamStore(aDir);
        ScenarioRunner.Stop nca = resolve(
                "#library-ref standard=adamig version=1-3 product=adam/adam-nca-1-0", store).stop();
        assertNotNull(nca);
        assertEquals(Outcome.ABORTED, nca.outcome());
        assertEquals("PRODUCT_NOT_SERVED", nca.code());
        assertTrue(nca.detail().contains("adam/adam-nca-1-0")
                && nca.detail().contains("the test store") && nca.detail().contains("CDISC-XX0001"),
                nca.detail());

        ScenarioRunner.LibraryResolution served = resolve(
                "#library-ref standard=adamig version=1-3 product=adam/adam-adae-1-0", store);
        assertNull(served.stop(), () -> String.valueOf(served.stop()));
        assertNotNull(served.provider());

        ScenarioRunner.Stop primary = resolve(
                "#library-ref standard=adamig version=1-2 product=adam/adam-nca-1-0", store).stop();
        assertNotNull(primary);
        assertEquals("PRODUCT_NOT_SERVED", primary.code());
        assertTrue(primary.detail().contains("does not serve adamig 1-2")
                && !primary.detail().contains("adam-nca"), primary.detail());
    }


    /** C4b: {@code StoreMetadataProviderFactory.servesProduct} — the gate's store question. */
    @Test
    void servesProductAnswersByTheStoresProduct(@TempDir Path aDir) throws IOException
    {
        StoreMetadataProviderFactory factory = adamStore(aDir).factory();
        assertNotNull(factory);
        assertTrue(factory.servesProduct("standards/adam/adam-adae-1-0"));
        assertFalse(factory.servesProduct("standards/adam/adam-nca-1-0"));
    }
}
