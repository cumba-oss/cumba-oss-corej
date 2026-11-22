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
import net.cumba.cdisc.metadata.store.MetadataStore;
import net.cumba.cdisc.metadata.store.MetadataStoreWriter;
import net.cumba.cdisc.metadata.store.Presence;
import net.cumba.cdisc.metadata.store.StoreManifest;
import net.cumba.cdisc.metadata.store.StoredClass;
import net.cumba.cdisc.metadata.store.StoredCodelist;
import net.cumba.cdisc.metadata.store.StoredCtPackage;
import net.cumba.cdisc.metadata.store.StoredDataStructure;
import net.cumba.cdisc.metadata.store.StoredDataset;
import net.cumba.cdisc.metadata.store.StoredProduct;
import net.cumba.cdisc.metadata.store.StoredTerm;
import net.cumba.cdisc.metadata.store.StoredVariable;
import net.cumba.cdisc.metadata.store.StoredVariableSet;
import net.cumba.corej.core.RulePackageLoader;
import net.cumba.corej.core.exec.ProviderSkipCause;
import net.cumba.corej.core.metadata.store.StoreMetadataProviderFactory;
import net.cumba.corej.core.model.Rule;
import net.cumba.corej.ruletest.cdt.ruletest.RunEnvironment.StoreAvailability;
import net.cumba.corej.ruletest.cdt.ruletest.ScenarioRunner.Outcome;
import net.cumba.corej.ruletest.cdt.ruletest.ScenarioRunner.ScenarioRunResult;
import net.cumba.corej.ruletest.cdt.ruletest.ScenarioRunner.SkipReason;
import org.jspecify.annotations.Nullable;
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

    /** A rule scoped to the FINDINGS class only, over every domain. */
    private static final String FINDINGS_ONLY = """
            {"rules":{"CDISC-XX0002":{"Core":{"Id":"CDISC-XX0002","Status":"Published",
            "Version":"1"},"Executability":"Fully Executable",
            "Scope":{"Domains":{"Include":["ALL"]},"Classes":{"Include":["FINDINGS"]}},
            "Check":{"expression":"ZZVAL == \\"X\\""},
            "Outcome":{"Message":"an X"}}}}
            """;

    /** A dataset nothing but the scenario's library slot places in a class. */
    private static final String ZZ = """
            dataset ZZ label="ZZ"
            col STUDYID type=Char
            col USUBJID type=Char
            col ZZVAL type=Char
            ---
            S1 | 01 | X
            ---
            """;

    /**
     * RV-T2d LOW-3 (P44 scope-gate unit {@code a792da4b}): the runner judges the class axis on the
     * class the scenario's library slot gives the primary, not on the primary alone. {@code ZZ} has
     * no curated class and nothing the sniffer reads, so only the inline
     * {@code #library dataset-class} places it: in EVENTS the FINDINGS rule never runs (a SCOPE
     * failure for {@code expect=violation}); in FINDINGS it runs and fires; without the line it has
     * no class verdict and runs. A runner that judged without the slot (a {@code null} provider)
     * would run the EVENTS scenario and pass it.
     */
    @Test
    void theScopeGateJudgesTheClassTheLibrarySlotGives() throws IOException
    {
        Rule rule = RulePackageLoader.loadFromString(FINDINGS_ONLY).getRules().get("CDISC-XX0002");
        assertNotNull(rule);
        assertNull(rule.getLoadError(), rule.getLoadError());

        ScenarioRunResult events = ScenarioRunner.run(rule,
                scenario("#test CDISC-XX0002 expect=violation domain=ZZ\n"
                        + "#library dataset-class ZZ EVENTS\n", ZZ),
                null, environment(NO_STORE), null);
        assertEquals(Outcome.FAIL, events.outcome(), events.detail());
        assertEquals("SCOPE", events.code(), events.detail());
        assertFalse(events.scopeGate().inScope());
        assertEquals("class EVENTS not in Scope.Classes.Include [FINDINGS]",
                events.scopeGate().mismatch());

        ScenarioRunResult findings = ScenarioRunner.run(rule,
                scenario("#test CDISC-XX0002 expect=violation domain=ZZ\n"
                        + "#library dataset-class ZZ FINDINGS\n", ZZ),
                null, environment(NO_STORE), null);
        assertEquals(Outcome.PASS, findings.outcome(), findings.detail());
        assertTrue(findings.scopeGate().inScope());

        ScenarioRunResult unplaced = ScenarioRunner.run(rule,
                scenario("#test CDISC-XX0002 expect=violation domain=ZZ\n", ZZ), null,
                environment(NO_STORE), null);
        assertEquals(Outcome.PASS, unplaced.outcome(), unplaced.detail());
        assertTrue(unplaced.scopeGate().inScope(), "nothing places ZZ: no class verdict");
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

    /**
     * A store that serves one SDTMIG product (no datasets) and at most one CT package
     * ({@link #NY_ONLY}, built only for {@link #storeWithNyOnly}).
     */
    private static final class OneProductStore implements MetadataStore
    {

        private final boolean failing;

        private final @Nullable StoredCtPackage ct;

        OneProductStore(boolean aFailing)
        {
            this(aFailing, null);
        }


        OneProductStore(boolean aFailing, @Nullable StoredCtPackage aCt)
        {
            failing = aFailing;
            ct = aCt;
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
            return ct != null && aId.equals(ct.id()) ? Optional.of(ct) : Optional.empty();
        }


        @Override
        public List<String> publishedCtPackages()
        {
            return ct == null ? List.of() : List.of(String.valueOf(ct.id()));
        }


        @Override
        public Presence presence(String aCtPackageId)
        {
            return ct != null && aCtPackageId.equals(ct.id()) ? Presence.PRESENT : Presence.ABSENT;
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

    /** The one CT package of {@link #storeWithNyOnly}: the NY codelist (C66742), and no other. */
    private static final String NY_ONLY = "sdtmct-2024-03-29";

    /**
     * {@link #store} serving {@link #NY_ONLY}: a product and a CT package the store does serve,
     * holding the NY codelist and nothing else, so a {@code codelist_terms} read of another
     * codelist is a request the store cannot answer while the product and the package resolve.
     */
    private static StoreAvailability storeWithNyOnly()
    {
        StoredCtPackage ny = new StoredCtPackage(NY_ONLY,
                List.of(new StoredCodelist("NY", "C66742", "No Yes Response", "No Yes Response",
                        null, null, Boolean.FALSE,
                        List.of(new StoredTerm("N", "C49487", "No", null, null),
                                new StoredTerm("Y", "C49488", "Yes", null, null)))));
        return StoreAvailability.of(
                new StoreMetadataProviderFactory(new OneProductStore(false, ny)), "the test store");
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
     * ({@link #aLibraryRefScenarioWhoseRuleErroredIsJudged}), and so, since EG-D3, is a store that
     * cannot serve the rule ({@link #aLibraryRefScenarioTheStoreCannotServeFailsPointingAtThePin}).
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
     * EL-R1's other arm, judged since {@code PLAN-corej-engine-coverage-gaps} EG-D3: a
     * {@code #library-ref} scenario whose rule was SKIPPED because the store could not answer what
     * it asked (the engine's "library returned no data", "no Library access", a Library that could
     * not be consulted) FAILS the verdict — it used to abort {@code REF_NOT_EXECUTED}, a JUnit SKIP
     * that proved nothing. The failure names the request and points at the pin; the same skip
     * judged with {@code expect=skipped} passes. Judged directly, so every engine wording of the
     * cause is reachable; {@link #aLibraryRefScenarioAskingTheStoreForACodelistItLacksFails} is the
     * same contract through a real rule and a real store read.
     */
    @Test
    void aLibraryRefScenarioTheStoreCannotServeFailsPointingAtThePin() throws IOException
    {
        String why = "SKIPPED: Rule skipped — library returned no data for get_codelist_attributes";
        ScenarioRunner.ScenarioEvaluation skippedByTheStore = new ScenarioRunner.ScenarioEvaluation(
                ScenarioRunner.ScopeGate.IN, new ScenarioRunner.EvalOutcome(false, false, false,
                        List.of(), 0, false, why, ProviderSkipCause.STORE_UNSERVABLE),
                List.of(), null);
        RuleTestScenario ref = scenario("#test CDISC-XX0001 expect=violation domain=AE\n"
                + "#library-ref standard=sdtmig version=3-4\n", AE);
        ScenarioRunResult r = ScenarioRunner.judge(ref, skippedByTheStore, ref.primaryTable());
        assertEquals(Outcome.FAIL, r.outcome(), r.code() + " " + r.detail());
        assertEquals("VERDICT", r.code());
        assertNotNull(r.skip());
        assertEquals(SkipReason.Kind.NO_DATA, r.skip().kind(), r.skip().text());
        assertNotNull(r.verdict());
        assertFalse(r.verdict().pass());
        assertEquals(r.verdict().detail(), r.detail());
        assertTrue(r.detail().contains("library returned no data for get_codelist_attributes"),
                r.detail());
        assertTrue(r.detail().contains("serves sdtmig 3-4"), r.detail());
        assertTrue(r.detail().contains("'expect=skipped'"), r.detail());
        assertTrue(r.detail().contains(
                "#expect-skip-reason \"library returned no data for get_codelist_attributes\""),
                r.detail());

        RuleTestScenario skipped = scenario("#test CDISC-XX0001 expect=skipped domain=AE\n"
                + "#library-ref standard=sdtmig version=3-4\n"
                + "#expect-skip-reason \"library returned no data for get_codelist_attributes\"\n",
                AE);
        assertEquals(Outcome.PASS,
                ScenarioRunner.judge(skipped, skippedByTheStore, skipped.primaryTable()).outcome());
    }


    /**
     * {@code PLAN-corej-engine-coverage-gaps} EG-D3, red first: a {@code #library-ref}
     * {@code expect=noViolation} scenario whose rule asks {@code codelist_terms} for a codelist the
     * bound CT package lacks. The store serves the product and the {@code ct=} package (so neither
     * {@code PRODUCT_NOT_SERVED} nor {@code CT_PACKAGE} stops it); the rule is SKIPPED with the
     * engine's {@code STORE_UNSERVABLE} cause. Before EG-D3 this ABORTED {@code REF_NOT_EXECUTED} —
     * a JUnit SKIP, so the scenario passed CI while exercising nothing. Now it FAILS the verdict,
     * naming the request and the reason pin. The planted control: the same rule asking for the
     * codelist the package holds executes, so the failure is the request's, not the fixture's.
     */
    @Test
    void aLibraryRefScenarioAskingTheStoreForACodelistItLacksFails() throws IOException
    {
        String ref = "#library-ref standard=sdtmig version=3-4 ct=" + NY_ONLY + "\n";
        ScenarioRunResult r = ScenarioRunner.run(codelistRule("NONNEO"),
                scenario("#test CDISC-XX0003 expect=noViolation domain=AE\n" + ref, AE), null,
                environment(storeWithNyOnly()), null);
        assertEquals(Outcome.FAIL, r.outcome(), r.code() + " " + r.detail());
        assertEquals("VERDICT", r.code(), r.detail());
        assertNotNull(r.skip());
        assertTrue(r.skip().storeUnservable(), r.skip().toString());
        assertTrue(r.detail().startsWith("CDISC-XX0003 declares expect=noViolation but"),
                r.detail());
        assertTrue(r.detail().contains("library returned no data for codelist_terms"), r.detail());
        assertTrue(r.detail().contains("serves sdtmig 3-4 (ct=" + NY_ONLY + ")"), r.detail());
        assertTrue(
                r.detail().contains(
                        "#expect-skip-reason \"library returned no data for codelist_terms\""),
                r.detail());

        // the pin the failure points at passes
        ScenarioRunResult pinned = ScenarioRunner.run(codelistRule("NONNEO"),
                scenario("#test CDISC-XX0003 expect=skipped domain=AE\n" + ref
                        + "#expect-skip-reason \"library returned no data for codelist_terms\"\n",
                        AE),
                null, environment(storeWithNyOnly()), null);
        assertEquals(Outcome.PASS, pinned.outcome(), pinned.code() + " " + pinned.detail());

        // planted control: the codelist the package holds is served, and the rule is judged
        ScenarioRunResult served = ScenarioRunner.run(codelistRule("NY"),
                scenario("#test CDISC-XX0003 expect=noViolation domain=AE\n" + ref, AE), null,
                environment(storeWithNyOnly()), null);
        assertEquals(Outcome.PASS, served.outcome(), served.code() + " " + served.detail());
        assertNull(served.skip(), "the rule executed on the served codelist");
    }


    /**
     * {@code PLAN-corej-engine-coverage-gaps} EG-C8: after EG-D3 no engine skip of a rule that the
     * scope gate admitted ABORTS a {@code #library-ref} scenario — every provider skip cause (the
     * store's, the input's, none), an errored run, and every engine wording of an unservable
     * Library (no data, no Library access, a Library that could not be consulted mid-run) is
     * judged. An {@code ABORTED} outcome remains only for the stops before {@code judge}
     * ({@code NO_STORE}, {@code PRODUCT_NOT_SERVED}), which
     * {@link #aLibraryRefWithoutAStoreAbortsAndAFatalStoreFails} and its neighbour pin.
     */
    @Test
    void noEngineSkipAbortsAJudgedLibraryRefScenario()
    {
        List<String> texts = List.of(
                "SKIPPED: Rule skipped — library returned no data for codelist_terms",
                "SKIPPED: Rule skipped — no Library access",
                "SKIPPED: Rule skipped — the CDISC Library could not be consulted for this run,"
                        + " and codelist_terms may not be answered from a non-library source",
                "SKIPPED: Rule skipped — Requirements.Variables not met: AEXXX",
                "ERROR: library returned no data");
        List<@Nullable ProviderSkipCause> causes = new ArrayList<>(
                List.of(ProviderSkipCause.values()));
        causes.add(null);
        for (String expect : List.of("violation", "noViolation", "executionError"))
        {
            RuleTestScenario s = scenario("#test CDISC-XX0001 expect=" + expect + " domain=AE\n"
                    + "#library-ref standard=sdtmig version=3-4\n", AE);
            for (String text : texts)
            {
                boolean errored = text.startsWith("ERROR");
                for (ProviderSkipCause cause : causes)
                {
                    ScenarioRunResult r = ScenarioRunner.judge(s,
                            new ScenarioRunner.ScenarioEvaluation(ScenarioRunner.ScopeGate.IN,
                                    new ScenarioRunner.EvalOutcome(false, false, errored, List.of(),
                                            0, false, text, cause),
                                    List.of(), null),
                            s.primaryTable());
                    String where = expect + " / " + cause + " / " + text + ": " + r.code() + " "
                            + r.detail();
                    if (errored && "executionError".equals(expect))
                    {
                        assertEquals(Outcome.PASS, r.outcome(), where);
                    }
                    else
                    {
                        assertEquals(Outcome.FAIL, r.outcome(), where);
                        assertEquals("VERDICT", r.code(), where);
                    }
                }
            }
        }
    }


    /** A rule over AE whose binding reads {@code codelist_terms} of one codelist. */
    private static Rule codelistRule(String aCodelist) throws IOException
    {
        Rule rule = RulePackageLoader.loadFromString(
                """
                        {"rules":{"CDISC-XX0003":{"Core":{"Id":"CDISC-XX0003","Status":"Published",
                        "Version":"1"},"Executability":"Fully Executable",
                        "Scope":{"Domains":{"Include":["AE"]}},
                        "Bindings":[{"name":"$terms","expression":"codelist_terms(codelists=[\\"%s\\"], level=\\"term\\", returntype=\\"value\\")"}],
                        "Check":{"expression":"AESER == \\"X\\" and AESER not in $terms"},
                        "Outcome":{"Message":"a seriousness flag outside its codelist"}}}}
                        """
                        .formatted(aCodelist))
                .getRules().get("CDISC-XX0003");
        assertNotNull(rule);
        assertNull(rule.getLoadError(), rule.getLoadError());
        return rule;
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
     * EL-R1 + review B MED-2: which engine skips count as unservable on a {@code #library-ref}
     * scenario (since EG-D3 a FAIL of the verdict naming the pin; before, an abort) — exactly the
     * engine's {@link ProviderSkipCause#STORE_UNSERVABLE}, whatever the status text says; the text
     * alone, an input that resolved nothing and an error never are.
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
     * {@code PLAN-scenario-scope-gate-execution-error} C6 / C7: the {@code #library-ref} store
     * check (an abort then; since EG-D3 a FAIL of the verdict) applies only to a run that neither
     * executed nor errored. A rule that ERRORED is judged: an {@code expect=executionError}
     * scenario passes (before the plan it was aborted {@code REF_NOT_EXECUTED} and could never
     * pass), an {@code expect=violation} one fails the verdict (before, an ERROR showed as a skip,
     * not a red).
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
