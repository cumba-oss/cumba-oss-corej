package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import net.cumba.cdisc.metadata.store.CodetableFixtures;
import net.cumba.cdisc.metadata.store.CodetableRole;
import net.cumba.cdisc.metadata.store.StoredCodelist;
import net.cumba.cdisc.metadata.store.StoredCodetables;
import net.cumba.cdisc.metadata.store.StoredCtPackage;
import net.cumba.cdisc.metadata.store.StoredProduct;
import net.cumba.cdisc.metadata.store.StoredTerm;
import net.cumba.corej.core.RulePackageLoader;
import net.cumba.corej.core.expr.eval.EvalRun;
import net.cumba.corej.core.expr.eval.UnusableProviderAnswerException;
import net.cumba.corej.core.expr.eval.Vector;
import net.cumba.corej.core.metadata.MetadataLibraryProvider;
import net.cumba.corej.core.model.Rule;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.study.CdiscLibraryMetadataLibrary;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/**
 * {@code codetable_terms(codetable=, key=, role=)} — {@code PLAN-corej-engine-sdtm-increment-gaps}
 * G-350 (U2-21, U2-22, U2-31): the per-record function and its language surface, over the
 * production provider bound to the store module's fixture part ({@link CodetableFixtures#seeded()}:
 * DD with XXTEST2 → NY {N, Y}, XXTEST1 → AGEU {YEARS} as a UNIT, XXTEST3 → the whole SETTING
 * codelist; ONCOLOGY 2026-09-25 RS) and a real bound CT.
 *
 * <p>
 * The provider truth table (arms 1–6, extensibility, roles, editions) is
 * {@code MetadataLibraryProviderCodetableTest}'s; this class pins what the function adds: each row
 * answers its OWN tuple (the per-row registration), a missing key value and an absent key column
 * answer empty, arm 0 (no provider), the SKIP reason the rule carries, the load-time vocabularies,
 * and the §11.4 authoring form end to end.
 * </p>
 */
class CodetableTermsTest
{

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static final StoredCtPackage CT = new StoredCtPackage("sdtmct-2026-03-27", List.of(
            codelist("NY", "C66742", false, term("N", "C49487"), term("Y", "C49488"),
                    term("U", "C17998")),
            codelist("AGEU", "C66781", false, term("YEARS", "C29848"), term("DAYS", "C25301")),
            codelist("SETTING", "C127262", true, term("HOSPITAL", "C16696")),
            codelist("ONCRSR", "C96785", true, term("CR", "C4870"))));

    /** The §11.4 contract's authoring form, on DDSTRESC. */
    private static final String CHECK = "count($t) > 0 and not empty(DDSTRESC)"
            + " and DDSTRESC not in $t";

    private static final String BINDING = "codetable_terms(codetable=\"DD\", key=DDTESTCD)";

    // -----------------------------------------------------------------------
    // per row
    // -----------------------------------------------------------------------

    @Test
    void eachRowAnswersItsOwnKeyTuple()
    {
        // red first (per-row registration): two rows with different key values get different
        // answers — a broadcast of row 0's answer would give XXTEST2's list to XXTEST1 too
        IDataTable dd = RealTables.of("DD").str("DDTESTCD", "XXTEST2", "XXTEST1", "XXTEST3")
                .build();
        assertEquals(List.of(List.of("N", "Y"), List.of(), List.of()),
                rows(dd, List.of("DDTESTCD"), CodetableRole.RESULT));
        // role=unit answers the unit pairing and leaves the result one out
        assertEquals(List.of(List.of(), List.of("YEARS"), List.of()),
                rows(dd, List.of("DDTESTCD"), CodetableRole.UNIT));
    }


    @Test
    void aMissingKeyValueAnswersEmpty()
    {
        IDataTable dd = RealTables.of("DD").str("DDTESTCD", nullString(), "XXTEST2", "").build();
        assertEquals(List.of(List.of(), List.of("N", "Y"), List.of()),
                rows(dd, List.of("DDTESTCD"), CodetableRole.RESULT));
    }


    /**
     * Every empty answer of a run — a missing key value, a blank one, a key tuple the codetable
     * does not pair — is the answer's one shared empty list, never a per-row copy.
     */
    @Test
    void everyEmptyAnswerIsTheOneSharedEmptyList()
    {
        IDataTable dd = RealTables.of("DD").str("DDTESTCD", nullString(), "", "XYZ").build();
        Vector v = CodetableTerms.evaluate(run(dd, provider()), "DD", List.of("DDTESTCD"),
                CodetableRole.RESULT);
        Object unpaired = v.value(2).present();
        assertEquals(List.of(), unpaired);
        assertSame(unpaired, v.value(0).present(), "a missing key value");
        assertSame(unpaired, v.value(1).present(), "a blank key value");
    }


    @Test
    void anAbsentKeyColumnIsAConstantMissingSoEveryRowAnswersEmpty()
    {
        // a two-key sheet so the absent column is a member of a sheet's key set (arm 5 passes)
        IDataTable rs = RealTables.of("RS").str("RSTESTCD", "XXTEST4", "XXTEST4").build();
        MetadataProvider p = provider(new StoredCtPackage("sdtmct-2026-09-26", CT.codelists()));
        EvalRun run = run(rs, p);
        Vector v = CodetableTerms.evaluate(run, "ONCOLOGY", List.of("RSCAT", "RSTESTCD"),
                CodetableRole.RESULT);
        assertEquals(List.of(List.of(), List.of()), values(v, 2));
    }


    @Test
    void noProviderSkipsAsEveryLibraryFunction()
    {
        IDataTable dd = RealTables.of("DD").str("DDTESTCD", "XXTEST2").build();
        assertThrows(UnusableProviderAnswerException.class, () -> CodetableTerms
                .evaluate(run(dd, null), "DD", List.of("DDTESTCD"), CodetableRole.RESULT));
    }


    @Test
    void anUnservableAnswerSkipsBeforeAnyRowIsRead()
    {
        IDataTable empty = RealTables.of("DD").str("DDTESTCD").build();
        UnusableProviderAnswerException e = assertThrows(UnusableProviderAnswerException.class,
                () -> CodetableTerms.evaluate(run(empty, provider(StoredCodetables.notSeeded())),
                        "DD", List.of("DDTESTCD"), CodetableRole.RESULT));
        assertEquals("codetable_terms: " + CodetableAnswer.NOT_SEEDED, e.getMessage());
    }

    // -----------------------------------------------------------------------
    // the rule: the authoring form and its SKIP
    // -----------------------------------------------------------------------


    @Test
    void theAuthoringFormFiresOnlyOnAnUnpairedResultOfAPairedTest() throws Exception
    {
        Rule rule = load(BINDING, CHECK);
        assertNull(rule.getLoadError());
        IDataTable dd = RealTables.of("DD")
                .str("DDTESTCD", "XXTEST2", "XXTEST2", "XXTEST1", "XXTEST3", "XYZ", "XXTEST2")
                .str("DDSTRESC", "Y", "MAYBE", "65", "HOSPITAL", "ANY", nullString()).build();
        RuleExecutionResult r = RuleRunnerCalls.execute(rule, dd, _ -> null, "DD", provider());
        assertFalse(r.isSkipped(), r.getStatusMessage());
        List<Long> rows = new ArrayList<>();
        r.getViolations().forEach(v -> rows.add(v.getRowNumber()));
        // only XXTEST2/MAYBE: XXTEST1 is unit-only, XXTEST3 extensible, XYZ unpaired, a blank
        // result
        assertEquals(List.of(2L), rows);
    }


    @Test
    void theInlineFormFiresTheSameRows() throws Exception
    {
        Rule rule = load(null, "count(" + BINDING + ") > 0 and not empty(DDSTRESC) and DDSTRESC"
                + " not in " + BINDING);
        assertNull(rule.getLoadError());
        IDataTable dd = RealTables.of("DD").str("DDTESTCD", "XXTEST1", "XXTEST2", "XXTEST2")
                .str("DDSTRESC", "65", "MAYBE", "N").build();
        RuleExecutionResult r = RuleRunnerCalls.execute(rule, dd, _ -> null, "DD", provider());
        assertFalse(r.isSkipped(), r.getStatusMessage());
        List<Long> rows = new ArrayList<>();
        r.getViolations().forEach(v -> rows.add(v.getRowNumber()));
        // the first row's empty answer does not decide the rule's availability (G-415's shape)
        assertEquals(List.of(2L), rows);
    }


    @Test
    void anUnservableCodetableSkipsTheRuleWithItsArmsReason() throws Exception
    {
        Rule rule = load(BINDING, CHECK);
        IDataTable dd = RealTables.of("DD").str("DDTESTCD", "XXTEST2").str("DDSTRESC", "MAYBE")
                .build();
        RuleExecutionResult notSeeded = RuleRunnerCalls.execute(rule, dd, _ -> null, "DD",
                provider(StoredCodetables.notSeeded()));
        assertTrue(notSeeded.isSkipped());
        assertEquals("Rule skipped — codetable_terms: " + CodetableAnswer.NOT_SEEDED,
                notSeeded.getStatusMessage());
        RuleExecutionResult outdated = RuleRunnerCalls.execute(rule, dd, _ -> null, "DD",
                provider(CodetableFixtures.seeded(0)));
        assertTrue(outdated.isSkipped());
        assertEquals("Rule skipped — codetable_terms: " + CodetableAnswer.OUTDATED,
                outdated.getStatusMessage());
        // PLAN-engine-corpus-unowned-gaps UG-4: a part a newer build's reader wrote is not bound
        // and the reason says so, naming both revisions, never "not seeded"
        int newer = net.cumba.cdisc.metadata.store.seed.codetable.CodetableFolderReader.REVISION
                + 1;
        RuleExecutionResult fromNewer = RuleRunnerCalls.execute(rule, dd, _ -> null, "DD",
                provider(StoredCodetables.fromNewerReader(newer)));
        assertTrue(fromNewer.isSkipped());
        assertEquals(
                "Rule skipped — codetable_terms: " + CodetableAnswer.NEWER_READER + newer + " > "
                        + (newer - 1) + "), which this build cannot read",
                fromNewer.getStatusMessage());
        // no library provider at all (arm 0): SKIPPED too, never an empty pass
        assertTrue(RuleRunnerCalls.execute(rule, dd, _ -> null, "DD").isSkipped());
        // an empty dataset SKIPs as loudly
        IDataTable empty = RealTables.of("DD").str("DDTESTCD").str("DDSTRESC").build();
        assertTrue(RuleRunnerCalls
                .execute(rule, empty, _ -> null, "DD", provider(StoredCodetables.notSeeded()))
                .isSkipped());
    }


    @Test
    void theSkipCauseIsTheStoresOnlyWhenNoCodetableProviderIsWired() throws Exception
    {
        // review REV-A H1: arms 1–6 follow from the part and the CT the run was given (a
        // scenario's own #codetable lines) — INPUT_UNRESOLVED, judged; only a provider that serves
        // no codetables is the store's — STORE_UNSERVABLE, the #library-ref rescue's
        Rule rule = load(BINDING, CHECK);
        IDataTable dd = RealTables.of("DD").str("DDTESTCD", "XXTEST2").str("DDSTRESC", "MAYBE")
                .build();
        assertEquals(ProviderSkipCause.INPUT_UNRESOLVED,
                RuleRunnerCalls
                        .execute(rule, dd, _ -> null, "DD", provider(StoredCodetables.notSeeded()))
                        .getProviderSkipCause());
        assertEquals(ProviderSkipCause.INPUT_UNRESOLVED,
                RuleRunnerCalls
                        .execute(rule, dd, _ -> null, "DD", provider(CodetableFixtures.seeded(0)))
                        .getProviderSkipCause());
        // arm 6: a paired codelist the bound CT lacks
        StoredCtPackage withoutNy = new StoredCtPackage(CT.id(), List.of());
        RuleExecutionResult arm6 = RuleRunnerCalls.execute(rule, dd, _ -> null, "DD",
                provider(withoutNy));
        assertTrue(arm6.isSkipped(), arm6.getStatusMessage());
        assertEquals(ProviderSkipCause.INPUT_UNRESOLVED, arm6.getProviderSkipCause());
        // arm 0 and a provider built without a store: the store's
        assertEquals(ProviderSkipCause.STORE_UNSERVABLE,
                RuleRunnerCalls.execute(rule, dd, _ -> null, "DD").getProviderSkipCause());
        StoredProduct ig = StoredProduct.builder().key("standards/sdtmig/3-4").name("SDTMIG")
                .version("3-4").build();
        MetadataProvider bare = MetadataLibraryProvider.forStoredSdtm(CdiscLibraryMetadataLibrary
                .fromStoredSdtm("sdtmig", "3-4", ig, List.of(CT), List.of()), ig, null, "sdtmig",
                "3-4", CT.id(), CT, null);
        assertEquals(ProviderSkipCause.STORE_UNSERVABLE,
                RuleRunnerCalls.execute(rule, dd, _ -> null, "DD", bare).getProviderSkipCause());
        assertTrue(((CodetableAnswer.Unservable) CodetableAnswer.NO_LOOKUP).providerNotWired());
        assertTrue(((CodetableAnswer.Unservable) CodetableAnswer.NO_STORE).providerNotWired());
        assertFalse(new CodetableAnswer.Unservable(CodetableAnswer.NOT_SEEDED).providerNotWired());
    }


    @Test
    void aKeyListBindsTheTwoKeySheet() throws Exception
    {
        Rule rule = load("codetable_terms(codetable=\"ONCOLOGY\", key=[RSCAT, RSTESTCD])",
                "count($t) > 0 and not empty(RSORRES) and RSORRES not in $t");
        assertNull(rule.getLoadError());
        IDataTable rs = RealTables.of("RS").str("RSCAT", "CRIT 1.0", "CRIT 1.0", "OTHER")
                .str("RSTESTCD", "XXTEST4", "XXTEST4", "XXTEST4").str("RSORRES", "CR", "XX", "XX")
                .build();
        // ONCOLOGY 2026-09-25 is in force only from a CT of that date; ONCRSR is extensible in
        // the bound CT, so the pairing is not judged (contract (c)) and nothing fires
        StoredCtPackage ct = new StoredCtPackage("sdtmct-2026-09-26", CT.codelists());
        RuleExecutionResult r = RuleRunnerCalls.execute(rule, rs, _ -> null, "RS", provider(ct));
        assertFalse(r.isSkipped(), r.getStatusMessage());
        assertEquals(0, r.getViolationCount());
        // control: ONCRSR non-extensible ⇒ the CRIT 1.0 / XX record fires, the OTHER one is
        // unpaired
        StoredCtPackage judged = new StoredCtPackage("sdtmct-2026-09-26",
                List.of(codelist("ONCRSR", "C96785", false, term("CR", "C4870"))));
        RuleExecutionResult fired = RuleRunnerCalls.execute(rule, rs, _ -> null, "RS",
                provider(judged));
        List<Long> rows = new ArrayList<>();
        fired.getViolations().forEach(v -> rows.add(v.getRowNumber()));
        assertEquals(List.of(2L), rows);
        // the bound CT older than the only ONCOLOGY edition: arm 4
        RuleExecutionResult old = RuleRunnerCalls.execute(rule, rs, _ -> null, "RS", provider());
        assertTrue(old.isSkipped());
        assertTrue(String.valueOf(old.getStatusMessage()).contains("ONCOLOGY@2026-09-25"),
                old.getStatusMessage());
    }


    /**
     * {@code PLAN-bugfix-split-member-row-identity} T2 (RV-P64T2a LOW-1): the codetable sheet is
     * keyed by the run's domain code, not the dataset's name. A split member ({@code RSAB},
     * {@code DOMAIN = RS}, SDTMIG 3.4 §4.1.7) under the ONCOLOGY rule COREJ-SDTM-2524's shape reads
     * the RS sheet as the unsplit {@code RS} does; keyed by {@code RSAB} the provider answers "no
     * sheet keying domain RSAB" and the rule is SKIPPED (INPUT_UNRESOLVED), a silent false
     * negative.
     */
    @Test
    void aSplitMemberReadsTheSheetOfItsDomainCode() throws Exception
    {
        Rule rule = load("codetable_terms(codetable=\"ONCOLOGY\", key=[RSCAT, RSTESTCD])",
                "count($t) > 0 and not empty(RSORRES) and RSORRES not in $t");
        StoredCtPackage judged = new StoredCtPackage("sdtmct-2026-09-26",
                List.of(codelist("ONCRSR", "C96785", false, term("CR", "C4870"))));
        // control: the unsplit RS fires its CRIT 1.0 / XX record
        IDataTable rs = RealTables.of("RS").str("DOMAIN", "RS", "RS", "RS")
                .str("RSCAT", "CRIT 1.0", "CRIT 1.0", "OTHER")
                .str("RSTESTCD", "XXTEST4", "XXTEST4", "XXTEST4").str("RSORRES", "CR", "XX", "XX")
                .build();
        RuleExecutionResult unsplit = RuleRunnerCalls.execute(rule, rs, _ -> null, "RS",
                provider(judged));
        assertFalse(unsplit.isSkipped(), unsplit.getStatusMessage());
        assertEquals(List.of(2L), rowsOf(unsplit));
        // red first: the split member was SKIPPED, "no sheet keying domain RSAB"
        IDataTable rsab = RealTables.of("RSAB").str("DOMAIN", "RS", "RS", "RS")
                .str("RSCAT", "CRIT 1.0", "CRIT 1.0", "OTHER")
                .str("RSTESTCD", "XXTEST4", "XXTEST4", "XXTEST4").str("RSORRES", "CR", "XX", "XX")
                .build();
        RuleExecutionResult split = RuleRunnerCalls.execute(rule, rsab, _ -> null, "RS",
                provider(judged));
        assertFalse(split.isSkipped(), split.getStatusMessage());
        assertEquals(List.of(2L), rowsOf(split));
        // a context with no domain code (synthetic) keys by the name, as before
        Vector byName = CodetableTerms.evaluate(run(rs, provider(judged)), "ONCOLOGY",
                List.of("RSCAT", "RSTESTCD"), CodetableRole.RESULT);
        assertEquals(List.of(List.of("CR"), List.of("CR"), List.of()), values(byName, 3));
    }


    private static List<Long> rowsOf(RuleExecutionResult aResult)
    {
        List<Long> rows = new ArrayList<>();
        aResult.getViolations().forEach(v -> rows.add(v.getRowNumber()));
        return rows;
    }


    @Test
    void theParametersAreHeldAtLoad() throws Exception
    {
        assertNull(loadError("codetable_terms(codetable=\"DD\", key=DDTESTCD, role=\"unit\")"));
        assertNull(loadError("codetable_terms(codetable=\"ONCOLOGY\", key=[RSCAT, RSTESTCD])"));
        assertLoadError("codetable_terms(codetable=\"XX\", key=DDTESTCD)", "codetable", "DD",
                "\"XX\"");
        assertLoadError("codetable_terms(codetable=\"DD\", key=DDTESTCD, role=\"results\")", "role",
                "unit");
        assertLoadError("codetable_terms(codetable=DDTESTCD, key=DDTESTCD)", "codetable",
                "static string literal");
        assertLoadError("codetable_terms(codetable=\"DD\")", "key");
        assertLoadError("codetable_terms(key=DDTESTCD)", "codetable");
        // a quoted column name is not a column (the strict reader, R1)
        assertNotNull(loadError("codetable_terms(codetable=\"DD\", key=\"DDTESTCD\")"));
    }

    // -----------------------------------------------------------------------
    // helpers
    // -----------------------------------------------------------------------


    @SuppressWarnings("NullAway")
    private static String nullString()
    {
        return null;
    }


    private static List<List<?>> rows(IDataTable aTable, List<String> aKeys, CodetableRole aRole)
    {
        Vector v = CodetableTerms.evaluate(run(aTable, provider()), "DD", aKeys, aRole);
        return values(v, aTable.getRowCount());
    }


    private static List<List<?>> values(Vector aVector, long aRows)
    {
        List<List<?>> out = new ArrayList<>();
        for (int i = 0; i < aRows; i++)
        {
            out.add((List<?>) Objects.requireNonNull(aVector.value(i).present()));
        }
        return out;
    }


    private static EvalRun run(IDataTable aTable, @Nullable MetadataProvider aProvider)
    {
        return EvalRun.fullRange(EvaluationContext.builder().table(aTable)
                .libraryProvider(aProvider).domainName(aTable.getMetaData().getName()).build());
    }


    private static MetadataProvider provider()
    {
        return provider(CT, CodetableFixtures.seeded());
    }


    private static MetadataProvider provider(StoredCodetables aPart)
    {
        return provider(CT, aPart);
    }


    private static MetadataProvider provider(StoredCtPackage aCt)
    {
        return provider(aCt, CodetableFixtures.seeded());
    }


    private static MetadataProvider provider(StoredCtPackage aCt, StoredCodetables aPart)
    {
        StoredProduct ig = StoredProduct.builder().key("standards/sdtmig/3-4").name("SDTMIG")
                .version("3-4").build();
        CdiscLibraryMetadataLibrary library = CdiscLibraryMetadataLibrary.fromStoredSdtm("sdtmig",
                "3-4", ig, List.of(aCt), List.of());
        return MetadataLibraryProvider
                .forStoredSdtm(library, ig, null, "sdtmig", "3-4", aCt.id(), aCt, null)
                .withCodetables(aPart, aCt.id());
    }


    private static Rule load(@Nullable String aBinding, String aCheck) throws Exception
    {
        Map<String, Object> rule = new LinkedHashMap<>();
        rule.put("Core", Map.of("Id", "CODETABLE"));
        if (aBinding != null)
        {
            rule.put("Bindings", List.of(Map.of("name", "$t", "expression", aBinding)));
        }
        rule.put("Check", Map.of("expression", aCheck));
        rule.put("Outcome", Map.of("Message", "m", "Output_Variables", List.of("DDTESTCD")));
        String json = MAPPER.writeValueAsString(Map.of("rules", Map.of("x", rule)));
        return Objects.requireNonNull(RulePackageLoader.loadFromString(json).getRules().get("x"));
    }


    private static @Nullable String loadError(String aBinding) throws Exception
    {
        return load(aBinding, "count($t) > 0").getLoadError();
    }


    private static void assertLoadError(String aBinding, String... aFragments) throws Exception
    {
        String error = loadError(aBinding);
        assertNotNull(error, aBinding + " must be a load error");
        for (String fragment : aFragments)
        {
            assertTrue(error.contains(fragment),
                    aBinding + " → " + error + " // missing " + fragment);
        }
    }


    private static StoredCodelist codelist(String aSubmissionValue, String aConceptId,
            boolean aExtensible, StoredTerm... aTerms)
    {
        return new StoredCodelist(aSubmissionValue, aConceptId, aSubmissionValue,
                aSubmissionValue + " (preferred)", null, null, aExtensible, List.of(aTerms));
    }


    private static StoredTerm term(String aSubmissionValue, String aConceptId)
    {
        return new StoredTerm(aSubmissionValue, aConceptId, aSubmissionValue + " (preferred)", null,
                null);
    }
}
