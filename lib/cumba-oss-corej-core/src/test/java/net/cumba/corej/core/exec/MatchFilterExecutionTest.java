package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import net.cumba.corej.core.KeyedJoinFixtures;
import net.cumba.corej.core.RulePackageLoader;
import net.cumba.corej.core.model.Rule;
import net.cumba.corej.core.model.VariableRequirement;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.merge.KeyDropWarning;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * End-to-end execution of the {@code Match_Datasets} pre-merge {@code Filter} (phase 5b-J — spec
 * §3.3 / D88c, {@code PLAN-join-match-flag.md} §8): the filter restricts the joined dataset's own
 * rows <b>before</b> the key index is built, so together with {@code D._matched_} it expresses
 * <i>"does this row have a QUALIFYING partner"</i> — the composed shape the 2026-08 plan calls the
 * strongest argument for building both halves.
 */
class MatchFilterExecutionTest
{

    private static Rule rule(String matchJson, String checkExpression) throws IOException
    {
        String body = "{\"rules\":{\"R1\":{\"Core\":{\"Id\":\"TEST-FLT\"},"
                + "\"Sensitivity\":\"Record\"," + "\"Match_Datasets\":[" + matchJson + "],"
                + "\"Check\":{\"expression\":\"" + checkExpression.replace("\"", "\\\"") + "\"},"
                + "\"Outcome\":{\"Message\":\"m\",\"Output_Variables\":[\"USUBJID\"]}}}}";
        Rule rule = RulePackageLoader.loadFromString(KeyedJoinFixtures.declared(body)).getRules()
                .get("R1");
        assertNotNull(rule);
        return rule;
    }


    private static String aeJoin(@Nullable String filter)
    {
        return "{\"Name\":\"AE\",\"Keys\":[\"USUBJID\"],\"Join_Type\":\"left\""
                + (filter == null ? "" : ",\"Filter\":\"" + filter.replace("\"", "\\\"") + "\"")
                + "}";
    }


    private static DatasetResolver.WithInventory inventory(Map<String, IDataTable> byName)
    {
        return new DatasetResolver.WithInventory()
        {

            @Override
            public @Nullable IDataTable resolve(String name)
            {
                return name == null ? null : byName.get(name);
            }


            @Override
            public Set<String> availableDatasets()
            {
                return byName.keySet();
            }
        };
    }


    private static Map<String, IDataTable> study(IDataTable... tables)
    {
        Map<String, IDataTable> byName = new LinkedHashMap<>();
        for (IDataTable t : tables)
        {
            byName.put(t.getMetaData().getName(), t);
        }
        return byName;
    }


    private static List<String> firedSubjects(RuleExecutionResult result, IDataTable primary)
    {
        int col = primary.getMetaData().getColumnIndex("USUBJID");
        return result.getViolations().stream()
                .map(v -> String.valueOf(primary.getValue(v.getRow(), col))).distinct()
                .collect(Collectors.toList());
    }


    private static IDataTable dm()
    {
        return RealTables.of("DM").str("USUBJID", "P1", "P2", "P3").str("DTHFL", "", "Y", "")
                .build();
    }


    private static IDataTable ae()
    {
        // P1: MILD + FATAL; P2: FATAL; P3: MILD only.
        return RealTables.of("AE").str("USUBJID", "P1", "P1", "P2", "P3")
                .str("AEOUT", "MILD", "FATAL", "FATAL", "MILD").build();
    }


    @Test
    @DisplayName("the composed shape: Filter + AE._matched_ asks 'has a QUALIFYING partner'")
    void filterComposesWithTheFlag() throws IOException
    {
        // "subject has a FATAL AE and DTHFL is not Y" — the owner's CG0134 example shape.
        Rule r = rule(aeJoin("AEOUT == \"FATAL\""), "AE._matched_ and DTHFL != \"Y\"");
        assertNull(r.getLoadError(), "filtered join must load cleanly");
        IDataTable primary = dm();
        RuleExecutionResult result = RuleRunnerCalls.execute(r, primary,
                inventory(study(primary, ae())), "DM", null, null, null);
        assertEquals(RuleExecutionStatus.EXECUTED, result.getStatus(), result.getStatusMessage());
        // P1 has a FATAL AE and DTHFL != Y -> fires; P2 has FATAL but DTHFL=Y; P3 has only MILD.
        assertEquals(List.of("P1"), firedSubjects(result, primary));
    }


    /**
     * B5 S13 ({@code BACKLOG.md}, found by the B3 confirmation look): a {@code Match_Datasets}
     * Filter is evaluated with the run's CDISC Library — {@link MatchFilter#mask}'s javadoc always
     * said so, but {@code MergedEvaluation.keyedSpecs} handed it {@code null}, so a Library call in
     * a Filter saw no library. {@code required_variables()} reads the Library for the joined
     * dataset's domain (AE), and the fake answers {@code FATAL} for it.
     */
    @Test
    @DisplayName("S13: a Library call inside a Filter reads the run's library")
    void aFilterReadingTheLibrarySeesTheRunsLibrary() throws IOException
    {
        Rule r = rule(aeJoin("AEOUT in required_variables()"), "AE._matched_ and DTHFL != \"Y\"");
        assertNull(r.getLoadError(), "the filter loads: " + r.getLoadError());
        IDataTable primary = dm();
        MetadataProvider library = new RequiredVariablesLibrary(Map.of("AE", List.of("FATAL")));
        RuleExecutionResult result = RuleRunnerCalls.execute(r, primary,
                inventory(study(primary, ae())), "DM", library);
        assertEquals(RuleExecutionStatus.EXECUTED, result.getStatus(), result.getStatusMessage());
        // the Filter kept the FATAL rows only, so the verdict is filterComposesWithTheFlag's
        assertEquals(List.of("P1"), firedSubjects(result, primary));
    }


    /**
     * B5 review ① MED-2 (PACK H fold; coordinator ruling by parity with the same call in a Check,
     * which {@code eagerCompiledBindingSkip} / {@code available()} turn into SKIPPED — "unservable
     * rules stay visibly SKIPPED"): a Library call inside a Filter when the run has NO library is
     * the rule's SKIPPED, worded as the eager binding arm words it. RED before: the
     * {@code UnusableProviderAnswerException} escaped {@code MergedEvaluation.build} and the
     * per-rule catch alike. Since {@code PLAN-corej-engine-pack-l-gaps} T2fix3 the no-Library half
     * is the loader's {@code library_available()} gate, decided before the view is built ("no
     * Library access", the eager binding arm's and the Check-path gate's wording — the catch's
     * "returned no data" misnamed a Library the run never had); the catch keeps the
     * answered-but-unusable half, a refusal by a Library the run can ask.
     */
    @Test
    @DisplayName("a Library call inside a Filter with no library skips the rule")
    void aFilterReadingTheLibraryWithoutOneSkipsTheRule() throws IOException
    {
        Rule r = rule(aeJoin("AEOUT in required_variables()"), "AE._matched_ and DTHFL != \"Y\"");
        assertNull(r.getLoadError(), "the filter loads: " + r.getLoadError());
        IDataTable primary = dm();
        RuleExecutionResult result = RuleRunnerCalls.execute(r, primary,
                inventory(study(primary, ae())), "DM", null);
        assertEquals(RuleExecutionStatus.SKIPPED, result.getStatus(), result.getStatusMessage());
        assertEquals("Rule skipped — no Library access", result.getStatusMessage());
        assertEquals(0, result.getViolationCount());
    }

    /** A Library answering {@code getRequiredVariables} from a map; everything else is empty. */
    private static final class RequiredVariablesLibrary implements MetadataProvider
    {

        private final Map<String, List<String>> required;

        RequiredVariablesLibrary(Map<String, List<String>> aRequired)
        {
            required = aRequired;
        }


        @Override
        public List<String> getRequiredVariables(String domain)
        {
            return required.getOrDefault(domain, List.of());
        }


        @Override
        public List<String> getExpectedVariables(String domain)
        {
            return List.of();
        }


        @Override
        public List<String> getColumnOrder(String domain)
        {
            return List.of();
        }


        @Override
        public boolean isDomainCustom(String domain)
        {
            return false;
        }


        @Override
        public List<String> getCodelistTerms(String codelistCode)
        {
            return List.of();
        }


        @Override
        public Map<String, String> getVariableMetadata(String domain, String variable)
        {
            return Map.of();
        }


        @Override
        public List<Map<String, String>> getDomainVariables(String domain)
        {
            return List.of();
        }


        @Override
        public Map<String, String> getDatasetMetadata(String domain)
        {
            return Map.of();
        }


        @Override
        public java.util.Optional<Boolean> isCodelistExtensible(String codelistName)
        {
            return java.util.Optional.empty();
        }


        @Override
        public String getStandard()
        {
            return "sdtmig";
        }
    }

    @Test
    @DisplayName("without the filter the same rule matches on ANY partner — the filter is live")
    void withoutTheFilterEveryPartnerCounts() throws IOException
    {
        Rule r = rule(aeJoin(null), "AE._matched_ and DTHFL != \"Y\"");
        IDataTable primary = dm();
        RuleExecutionResult result = RuleRunnerCalls.execute(r, primary,
                inventory(study(primary, ae())), "DM", null, null, null);
        assertEquals(List.of("P1", "P3"), firedSubjects(result, primary));
    }


    @Test
    @DisplayName("a filter dropping every right row leaves every left row unmatched")
    void filterRemovingAllRowsUnmatchesEverything() throws IOException
    {
        Rule r = rule(aeJoin("AEOUT == \"NEVER\""), "not AE._matched_");
        IDataTable primary = dm();
        RuleExecutionResult result = RuleRunnerCalls.execute(r, primary,
                inventory(study(primary, ae())), "DM", null, null, null);
        assertEquals(RuleExecutionStatus.EXECUTED, result.getStatus(), result.getStatusMessage());
        assertEquals(List.of("P1", "P2", "P3"), firedSubjects(result, primary));
    }


    @Test
    @DisplayName("a filter dropping nothing is verdict-identical to no filter")
    void filterRemovingNothingChangesNothing() throws IOException
    {
        IDataTable primary = dm();
        RuleExecutionResult filtered = RuleRunnerCalls.execute(
                rule(aeJoin("not empty(AEOUT)"), "not AE._matched_"), primary,
                inventory(study(primary, ae())), "DM", null, null, null);
        RuleExecutionResult plain = RuleRunnerCalls.execute(rule(aeJoin(null), "not AE._matched_"),
                primary, inventory(study(primary, ae())), "DM", null, null, null);
        assertEquals(plain.getStatus(), filtered.getStatus());
        assertEquals(firedSubjects(plain, primary), firedSubjects(filtered, primary));
    }


    @Test
    @DisplayName("the DatasetLookup path filters too (SUPP entry bypasses row expansion)")
    void datasetLookupPathAppliesTheFilter() throws IOException
    {
        String join = "{\"Name\":\"SUPPAE\",\"Keys\":[\"USUBJID\"],\"Join_Type\":\"left\","
                + "\"Filter\":\"QNAM == \\\"AESI\\\"\"}";
        Rule r = rule(join, "not SUPPAE._matched_");
        IDataTable primary = RealTables.of("AE").str("USUBJID", "P1", "P2").build();
        // P1 has only a non-AESI qualifier row -> filtered away -> unmatched; P2 has AESI.
        IDataTable supp = RealTables.of("SUPPAE").str("USUBJID", "P1", "P2")
                .str("QNAM", "OTHER", "AESI").build();
        RuleExecutionResult result = RuleRunnerCalls.execute(r, primary,
                inventory(study(primary, supp)), "AE", null, null, null);
        assertEquals(RuleExecutionStatus.EXECUTED, result.getStatus(), result.getStatusMessage());
        assertEquals(List.of("P1"), firedSubjects(result, primary));
    }


    @Test
    @DisplayName("an undeclared filter column the joined dataset lacks is a bind ERROR (D89)")
    void unresolvableFilterColumnErrs() throws IOException
    {
        Rule r = rule(aeJoin("AEBOGUS == \"X\""), "not AE._matched_");
        IDataTable primary = dm();
        RuleExecutionResult result = RuleRunnerCalls.execute(r, primary,
                inventory(study(primary, ae())), "DM", null, null, null);
        assertEquals(RuleExecutionStatus.ERROR, result.getStatus());
        assertTrue(String.valueOf(result.getStatusMessage()).contains("AE.AEBOGUS"),
                result.getStatusMessage());
    }


    /**
     * {@code PLAN-stage-a-parameter-type-arming} C6 / review r1 seams L2: a {@code Filter} is
     * compiled at run time and never parameter-checked by stage A, so the R1 seam is run over it AT
     * LOAD by the loader's seam pass — a quoted name at a column-reference slot inside a Filter is
     * a load error, never a silent constant string and never a run-time exception.
     */
    @Test
    @DisplayName("a quoted name at a column slot inside a Filter is a load error (C6)")
    void aQuotedColumnNameInsideAFilterIsALoadError() throws IOException
    {
        Rule r = rule(aeJoin("dy(\"AEOUT\", AEOUT) > 0"), "not AE._matched_");
        assertNotNull(r.getLoadError(), "the Filter's literal is judged at load");
        assertTrue(r.getLoadError().contains("takes a column reference, not the literal AEOUT"),
                r.getLoadError());
        // the bare spelling loads
        assertNull(rule(aeJoin("dy(AEOUT, AEOUT) > 0"), "not AE._matched_").getLoadError());
    }


    @Test
    @DisplayName("declaring the filter column in Requirements.Variables skips cleanly (D89a)")
    void declaredUnresolvableFilterColumnSkips() throws IOException
    {
        String body = "{\"rules\":{\"R1\":{\"Core\":{\"Id\":\"TEST-FLT\"},"
                + "\"Sensitivity\":\"Record\","
                + "\"Requirements\":{\"Variables\":{\"All\":[\"AE.AEBOGUS\"]}},"
                + "\"Match_Datasets\":[" + aeJoin("AEBOGUS == \"X\"") + "],"
                + "\"Check\":{\"expression\":\"not AE._matched_\"},"
                + "\"Outcome\":{\"Message\":\"m\",\"Output_Variables\":[\"USUBJID\"]}}}}";
        Rule r = RulePackageLoader.loadFromString(KeyedJoinFixtures.declared(body)).getRules()
                .get("R1");
        assertNotNull(r);
        assertNull(r.getLoadError());
        IDataTable primary = dm();
        RuleExecutionResult result = RuleRunnerCalls.execute(r, primary,
                inventory(study(primary, ae())), "DM", null, null, null);
        assertEquals(RuleExecutionStatus.SKIPPED, result.getStatus(), result.getStatusMessage());
    }


    /**
     * T2 L3 (D40, "cannot run beats is wrong"): a rule whose Stage B would SKIP by declaration —
     * the filter column AEBOGUS is absent and declared (an {@code Any} leg, so the upstream
     * Requirements gate is satisfied by DTHFL and does not skip first) — while the datatable
     * refuses its merge ({@code Cardinality: n:1}, P1 has two AE records the filter keeps). The
     * declared skip wins; the refusal is the answer only where nothing declares a skip (control).
     */
    @Test
    @DisplayName("a declared Stage B skip beats a merge refusal (D40, T2 L3)")
    void aDeclaredStageBSkipBeatsAMergeRefusal() throws IOException
    {
        RuleExecutionResult declared = runRefused("AEBOGUS != \"X\"",
                "\"Any\":[\"AE.AEBOGUS\",\"DTHFL\"]");
        assertEquals(RuleExecutionStatus.SKIPPED, declared.getStatus(),
                String.valueOf(declared.getStatusMessage()));
        assertTrue(String.valueOf(declared.getStatusMessage()).contains("AE.AEBOGUS"),
                declared.getStatusMessage());
        RuleExecutionResult refused = runRefused("AEOUT != \"X\"",
                "\"Any\":[\"AE.AEBOGUS\",\"DTHFL\"]");
        assertEquals(RuleExecutionStatus.ERROR, refused.getStatus(),
                String.valueOf(refused.getStatusMessage()));
        assertTrue(String.valueOf(refused.getStatusMessage()).startsWith(
                MergedEvaluation.MERGE_REFUSED_MESSAGE_PREFIX), refused.getStatusMessage());
    }


    /**
     * {@code PLAN-merge-followups} item 4, the KeyGates / D40 probe: the four
     * {@code KeyGates.check} refusals (a D4 key-type mismatch here) are thrown from inside
     * {@code MergedEvaluation.build} — before the merge itself. They are the engine's own
     * {@code RuntimeException}s, NOT the datatable's {@code MergeException}s, so the T2 L3 catch
     * that lets a DECLARED Stage B skip beat a merge refusal names the four of them besides
     * {@code MergeException}: the skip wins, and without a declared skip the D4 refusal stands as
     * the rule's ERROR (the control proves the probe reached KeyGates: the message is D4's, not the
     * Cardinality refusal's).
     */
    @Test
    @DisplayName("a declared Stage B skip beats a KeyGates refusal too (D40)")
    void aDeclaredStageBSkipBeatsAKeyGatesRefusal() throws IOException
    {
        // AE.USUBJID numeric against DM's character USUBJID: JoinKeyTypeMismatchException (D4-R2)
        IDataTable aeNumericKey = RealTables.of("AE").lng("USUBJID", 1L, 1L, 2L, 3L)
                .str("AEOUT", "MILD", "FATAL", "FATAL", "MILD").build();
        RuleExecutionResult declared = runRefused("AEBOGUS != \"X\"",
                "\"Any\":[\"AE.AEBOGUS\",\"DTHFL\"]", aeNumericKey);
        assertEquals(RuleExecutionStatus.SKIPPED, declared.getStatus(),
                String.valueOf(declared.getStatusMessage()));
        assertTrue(String.valueOf(declared.getStatusMessage()).contains("AE.AEBOGUS"),
                declared.getStatusMessage());
        RuleExecutionResult refused = runRefused("AEOUT != \"X\"",
                "\"Any\":[\"AE.AEBOGUS\",\"DTHFL\"]", aeNumericKey);
        assertEquals(RuleExecutionStatus.ERROR, refused.getStatus(),
                String.valueOf(refused.getStatusMessage()));
        String message = String.valueOf(refused.getStatusMessage());
        assertTrue(message.contains("Character") && message.contains("Numeric"),
                "the D4 key-type refusal, not the Cardinality one: " + message);
    }


    /**
     * T2 review (lane 1 L6): the {@code REG-Q3} key-drop WARNING is logged only for an execution
     * Stage B does not skip. AE keyed on {@code [USUBJID, AESPID]} over a DM without {@code AESPID}
     * drops AESPID (its {@code All_Or_None} declaration removed, so the upstream gate does not skip
     * first); the Filter column AEBOGUS is absent and declared in an {@code Any} leg DTHFL
     * satisfies upstream, so Stage B SKIPS — and the rule, which never ran, reports no key it
     * "ignored". Control: a present filter column runs the rule, and the WARNING is logged, once.
     */
    @Test
    @DisplayName("a declared Stage B skip logs no key-drop WARNING (REG-Q3, T2 review L6)")
    void aDeclaredStageBSkipLogsNoKeyDropWarning() throws IOException
    {
        IDataTable ae = RealTables.of("AE").str("USUBJID", "P1", "P2").str("AESPID", "S1", "S2")
                .str("AEOUT", "MILD", "FATAL").build();
        List<RuleExecutionResult> skipped = new ArrayList<>(1);
        List<String> skipWarnings = JoinKeyDropWarningTest
                .warnings(() -> skipped.add(runOneSideKey("AEBOGUS != \"X\"", ae)));
        assertEquals(RuleExecutionStatus.SKIPPED, skipped.get(0).getStatus(),
                String.valueOf(skipped.get(0).getStatusMessage()));
        assertEquals(List.of(), skipWarnings, "a skipped rule logs no key-drop WARNING");
        List<RuleExecutionResult> ran = new ArrayList<>(1);
        List<String> ranWarnings = JoinKeyDropWarningTest
                .warnings(() -> ran.add(runOneSideKey("AEOUT != \"X\"", ae)));
        assertEquals(RuleExecutionStatus.EXECUTED, ran.get(0).getStatus(),
                String.valueOf(ran.get(0).getStatusMessage()));
        assertEquals(
                List.of("[TEST-FLT] Match_Datasets AE: "
                        + KeyDropWarning.format("AE", "AESPID", "AE")),
                ranWarnings, "control: the rule ran, so the dropped key is reported");
    }


    /**
     * CJ-2 C59: the unusable-provider SKIP of a Filter's provider read follows the same principle —
     * the rule never ran, so it reports no key it "ignored". Same one-side key as above; the Filter
     * reads the Library and the run has none.
     */
    @Test
    @DisplayName("an unusable-provider SKIP logs no key-drop WARNING (C59)")
    void anUnusableProviderSkipLogsNoKeyDropWarning() throws IOException
    {
        IDataTable ae = RealTables.of("AE").str("USUBJID", "P1", "P2").str("AESPID", "S1", "S2")
                .str("AEOUT", "MILD", "FATAL").build();
        List<RuleExecutionResult> skipped = new ArrayList<>(1);
        List<String> warnings = JoinKeyDropWarningTest
                .warnings(() -> skipped.add(runOneSideKey("AEOUT in required_variables()", ae)));
        assertEquals(RuleExecutionStatus.SKIPPED, skipped.get(0).getStatus(),
                String.valueOf(skipped.get(0).getStatusMessage()));
        assertEquals("Rule skipped — no Library access", skipped.get(0).getStatusMessage());
        assertEquals(List.of(), warnings, "a skipped rule logs no key-drop WARNING");
        // the later skip arms keep the same silence: a binding reading the Library the run lacks
        List<RuleExecutionResult> noLibrary = new ArrayList<>(1);
        List<String> noLibraryWarnings = JoinKeyDropWarningTest.warnings(
                () -> noLibrary.add(runOneSideKey("AEOUT != \"X\"", ae, "required_variables()")));
        assertEquals(RuleExecutionStatus.SKIPPED, noLibrary.get(0).getStatus(),
                String.valueOf(noLibrary.get(0).getStatusMessage()));
        assertEquals(List.of(), noLibraryWarnings, "a skipped rule logs no key-drop WARNING");
    }


    /** DM over AE keyed {@code [USUBJID, AESPID]} — AESPID on AE only — with {@code filter}. */
    private static RuleExecutionResult runOneSideKey(String filter, IDataTable ae)
    {
        return runOneSideKey(filter, ae, null);
    }


    /** As above, with a binding {@code $r} of {@code binding}, read by the Check, when given. */
    private static RuleExecutionResult runOneSideKey(String filter, IDataTable ae,
            @Nullable String binding)
    {
        String body = "{\"rules\":{\"R1\":{\"Core\":{\"Id\":\"TEST-FLT\"},"
                + "\"Sensitivity\":\"Record\","
                + (binding == null ? ""
                        : "\"Bindings\":[{\"name\":\"$r\",\"expression\":\"" + binding + "\"}],")
                + "\"Requirements\":{\"Variables\":{\"Any\":[\"AE.AEBOGUS\",\"DTHFL\"]}},"
                + "\"Match_Datasets\":[{\"Name\":\"AE\",\"Keys\":[\"USUBJID\",\"AESPID\"],"
                + "\"Join_Type\":\"left\",\"Filter\":\"" + filter.replace("\"", "\\\"") + "\"}],"
                + "\"Check\":{\"expression\":\"not AE._matched_"
                + (binding == null ? "" : " and DTHFL in $r") + "\"},"
                + "\"Outcome\":{\"Message\":\"m\",\"Output_Variables\":[\"USUBJID\"]}}}}";
        Rule r;
        try
        {
            r = RulePackageLoader.loadFromString(KeyedJoinFixtures.declared(body)).getRules()
                    .get("R1");
        }
        catch (IOException e)
        {
            throw new UncheckedIOException(e);
        }
        assertNotNull(r);
        assertNull(r.getLoadError());
        // the study lacks DM.AESPID: without its All_Or_None pair the upstream gate lets it run
        VariableRequirement variables = r.effectiveVariableRequirement();
        assertNotNull(variables);
        variables.setAllOrNoneGroups(List.of(List.of("USUBJID", "AE.USUBJID")));
        IDataTable primary = dm();
        return RuleRunnerCalls.execute(r, primary, inventory(study(primary, ae)), "DM", null, null,
                null);
    }


    /** DM over AE {@code n:1} with {@code filter} — refused on P1's two AE records. */
    private static RuleExecutionResult runRefused(String filter, String variables)
        throws IOException
    {
        return runRefused(filter, variables, ae());
    }


    /** DM over {@code ae} {@code n:1} with {@code filter}. */
    private static RuleExecutionResult runRefused(String filter, String variables, IDataTable ae)
        throws IOException
    {
        String body = "{\"rules\":{\"R1\":{\"Core\":{\"Id\":\"TEST-FLT\"},"
                + "\"Sensitivity\":\"Record\"," + "\"Requirements\":{\"Variables\":{" + variables
                + "}}," + "\"Match_Datasets\":[{\"Name\":\"AE\",\"Keys\":[\"USUBJID\"],"
                + "\"Join_Type\":\"left\",\"Cardinality\":\"n:1\",\"Filter\":\""
                + filter.replace("\"", "\\\"") + "\"}],"
                + "\"Check\":{\"expression\":\"not AE._matched_\"},"
                + "\"Outcome\":{\"Message\":\"m\",\"Output_Variables\":[\"USUBJID\"]}}}}";
        Rule r = RulePackageLoader.loadFromString(KeyedJoinFixtures.declared(body)).getRules()
                .get("R1");
        assertNotNull(r);
        assertNull(r.getLoadError());
        IDataTable primary = dm();
        return RuleRunnerCalls.execute(r, primary, inventory(study(primary, ae)), "DM", null, null,
                null);
    }


    @Test
    @DisplayName("a filter reading the study inventory sees the run's datasets (W4 L3)")
    void aFilterReadingTheStudyInventorySeesTheRunsDatasets() throws IOException
    {
        // Combined review of runbook W2–W8, W4 L3: the filter's sub-context carried no resolver,
        // so dataset_names() hit the loud no-inventory arm (D-W4-5) and the rule ERRORed. With the
        // run's study handed through it answers as filterComposesWithTheFlag does. RED before the
        // fix: status ERROR.
        Rule r = rule(aeJoin("AEOUT == \"FATAL\" and \"DM\" in dataset_names()"),
                "AE._matched_ and DTHFL != \"Y\"");
        assertNull(r.getLoadError(), "the filter loads: " + r.getLoadError());
        IDataTable primary = dm();
        RuleExecutionResult result = RuleRunnerCalls.execute(r, primary,
                inventory(study(primary, ae())), "DM", null, null, null);
        assertEquals(RuleExecutionStatus.EXECUTED, result.getStatus(), result.getStatusMessage());
        assertEquals(List.of("P1"), firedSubjects(result, primary));
    }


    @Test
    @DisplayName("a computed colref in the Filter takes the absent default of its numeric position")
    void aColrefInTheFilterTakesTheAuthoredAbsentDefault() throws IOException
    {
        // PLAN-dynamic-column-functions §2.3 step 2 (review round 1, lane B M2): the Filter's
        // sub-context carries the colref call sites' numeric expectations. AE has no ZZ, so the
        // COMPUTED `colref(concat("Z", "Z")) < 3` is MIS < 3 — every AE row kept, every subject
        // with an AE matched; without the carry it is "" < 3, keeping none.
        Rule r = rule(aeJoin("colref(concat(\"Z\", \"Z\")) < 3"), "AE._matched_");
        assertNull(r.getLoadError(), r.getLoadError());
        IDataTable primary = dm();
        RuleExecutionResult result = RuleRunnerCalls.execute(r, primary,
                inventory(study(primary, ae())), "DM", null, null, null);
        assertEquals(RuleExecutionStatus.EXECUTED, result.getStatus(), result.getStatusMessage());
        assertEquals(List.of("P1", "P2", "P3"), firedSubjects(result, primary));
    }


    @Test
    @DisplayName("a WRITTEN colref in the Filter is FILTER_UNRESOLVABLE, like the authored name")
    void aWrittenColrefInTheFilterIsUnresolvableLikeTheAuthoredName() throws IOException
    {
        // Review round 2 (M2, coordinator decision (a)): a literal colref("ZZ") names its column
        // as plainly as ZZ does, so stage B holds it to the same D89 contract — an absent filter
        // column is an armed bind error (declare it in Requirements.Variables to skip instead).
        IDataTable primary = dm();
        // Round 3: an authored column read INSIDE a colref argument (`colref(ZZCOL)`) is still a
        // plain filter column — the colref arm must not stop the walk.
        for (String filter : List.of("ZZ < 3", "colref(\"ZZ\") < 3", "colref([\"ZZ\"]) != \"\"",
                "colref(ZZCOL) == \"Y\""))
        {
            RuleExecutionResult result = RuleRunnerCalls.execute(
                    rule(aeJoin(filter), "AE._matched_"), primary, inventory(study(primary, ae())),
                    "DM", null, null, null);
            assertEquals(RuleExecutionStatus.ERROR, result.getStatus(), filter);
            assertTrue(String.valueOf(result.getStatusMessage()).contains("FILTER_UNRESOLVABLE"),
                    filter + " → " + result.getStatusMessage());
        }
    }


    @Test
    @DisplayName("a WRITTEN dotted colref in the Filter is FILTER_LEFT_REFERENCE, like DM.SEX")
    void aWrittenDottedColrefInTheFilterIsALeftReference() throws IOException
    {
        // Review round 3: the filter runs on AE's own rows before the join, so a written
        // colref("DM.DTHFL") is the same left-side reference as the authored DM.DTHFL — a load
        // error — never a silent absent default that filters every row out.
        for (String filter : List.of("DM.DTHFL == \"Y\"", "colref(\"DM.DTHFL\") == \"Y\"",
                "colref([\"AEOUT\", \"DM.DTHFL\"]) != \"\""))
        {
            Rule r = rule(aeJoin(filter), "AE._matched_");
            assertNotNull(r.getLoadError(), filter);
            assertTrue(r.getLoadError().contains("FILTER_LEFT_REFERENCE"), r.getLoadError());
        }
        assertNull(rule(aeJoin("colref(\"AEOUT\") == \"FATAL\""), "AE._matched_").getLoadError());
    }


    /**
     * CJ-2 W5 (SIDEFX), T2 confirmation look LOW-2: a merge the datatable refuses with no declared
     * skip is the rule's ERROR, and the key-drop WARNINGs collected before the refusal are still
     * logged — the rule did run into its join. DM over AE keyed {@code [USUBJID, AESPID]} with
     * AESPID on AE only (dropped), {@code Cardinality: n:1}, P1 holding two AE records.
     */
    @Test
    @DisplayName("a refused merge still logs the key-drop WARNING collected before it")
    void aRefusedMergeStillLogsTheKeyDropWarning() throws IOException
    {
        String body = "{\"rules\":{\"R1\":{\"Core\":{\"Id\":\"TEST-FLT\"},"
                + "\"Sensitivity\":\"Record\","
                + "\"Match_Datasets\":[{\"Name\":\"AE\",\"Keys\":[\"USUBJID\",\"AESPID\"],"
                + "\"Join_Type\":\"left\",\"Cardinality\":\"n:1\"}],"
                + "\"Check\":{\"expression\":\"not AE._matched_\"},"
                + "\"Outcome\":{\"Message\":\"m\",\"Output_Variables\":[\"USUBJID\"]}}}}";
        Rule r = RulePackageLoader.loadFromString(KeyedJoinFixtures.declared(body)).getRules()
                .get("R1");
        assertNotNull(r);
        assertNull(r.getLoadError());
        VariableRequirement variables = r.effectiveVariableRequirement();
        assertNotNull(variables);
        variables.setAllOrNoneGroups(List.of(List.of("USUBJID", "AE.USUBJID")));
        IDataTable ae = RealTables.of("AE").str("USUBJID", "P1", "P1", "P2")
                .str("AESPID", "S1", "S2", "S3").str("AEOUT", "MILD", "FATAL", "FATAL").build();
        IDataTable primary = dm();
        List<RuleExecutionResult> refused = new ArrayList<>(1);
        List<String> warnings = JoinKeyDropWarningTest.warnings(() -> refused.add(RuleRunnerCalls
                .execute(r, primary, inventory(study(primary, ae)), "DM", null, null, null)));
        assertEquals(RuleExecutionStatus.ERROR, refused.get(0).getStatus(),
                String.valueOf(refused.get(0).getStatusMessage()));
        assertTrue(
                String.valueOf(refused.get(0).getStatusMessage())
                        .startsWith(MergedEvaluation.MERGE_REFUSED_MESSAGE_PREFIX),
                refused.get(0).getStatusMessage());
        assertEquals(
                List.of("[TEST-FLT] Match_Datasets AE: "
                        + KeyDropWarning.format("AE", "AESPID", "AE")),
                warnings.stream().filter(w -> w.contains("Match_Datasets")).toList(),
                warnings::toString);
    }

}
