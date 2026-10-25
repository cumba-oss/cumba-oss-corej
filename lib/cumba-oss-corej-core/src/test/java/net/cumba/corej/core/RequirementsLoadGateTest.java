package net.cumba.corej.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.util.List;
import net.cumba.corej.core.model.Rule;
import net.cumba.corej.core.model.Scope;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

/**
 * The load gates of {@code plans/done/PLAN-scope-requirements-split.md} &#167;4.7 — <b>R1</b>
 * (retired {@code Scope.Variables}), <b>R2</b> (unknown key under {@code Scope} /
 * {@code Scope.Datasets} / {@code Requirements} / {@code Requirements.Variables}), <b>R3</b> (empty
 * entry), <b>R4</b> (degenerate {@code Any}), <b>R5</b> (provider {@code declared ⇔ derived}),
 * <b>R6</b> (expansion token in a requirement), <b>R7</b> (undeclared {@code Match_Datasets}
 * secondary) and <b>R8</b> (authored {@code Precondition}).
 *
 * <p>
 * Every case is driven through {@link RulePackageLoader#loadFromString} — the production path, both
 * validator hosts, in the production order — rather than through one host's per-rule entry point. A
 * gate wired into the wrong host, or downstream of the injection pass, reds here and passes a
 * hand-built check; that is the whole reason the harness is the loader.
 * </p>
 */
class RequirementsLoadGateTest
{

    private static final String CHECK = "\"Check\":{\"all\":[{\"expression\": \"var_exists(\\\"AESEV\\\")\"}]}";

    private static String packageOf(String ruleBody)
    {
        return "{\"rules\":{\"rule-1\":{\"Core\":{\"Id\":\"TEST-REQ\"}," + ruleBody + "}}}";
    }


    /** Loads a one-rule corpus package through the production loader. */
    private static Rule load(String ruleBody) throws IOException
    {
        return RulePackageLoader.loadFromString(KeyedJoinFixtures.declared(packageOf(ruleBody)))
                .getRules().values().iterator().next();
    }


    private static String errorOf(String ruleBody) throws IOException
    {
        return load(ruleBody).getLoadError();
    }

    // ---- R1 — the retired Scope.Variables spelling --------------------------

    @Nested
    @DisplayName("R1 — a surviving Scope.Variables after the migration")
    class RetiredScopeVariables
    {

        @Test
        @DisplayName("the key NO LONGER BINDS — it reaches Scope's unknown-key collector")
        void theRetiredKeyNoLongerBinds() throws IOException
        {
            Rule rule = load("\"Scope\":{\"Domains\":{\"Include\":[\"AE\"]},"
                    + "\"Variables\":{\"Include\":[\"AESEV\"]}}," + CHECK);
            Scope scope = rule.getScope();
            assertNotNull(scope);
            assertTrue(scope.getUnknownKeys().contains("Variables"),
                    "phase 5 removed Scope's Variables property, so the authored block must reach"
                            + " the @JsonAnySetter collector — that is what arms R1");
        }


        /**
         * ⚠⚠ <b>This test used to pin the hole open.</b> It asserted only that a misspelled
         * {@code Scope} key is <em>recorded</em>, and stopped there — which read as "recording is
         * the intended behaviour" while {@code Scope: {Varibles: …}} loaded with no error at all.
         * It now asserts both halves: the recorder works (the plumbing R1 needs) <b>and</b> R2's
         * {@code Scope} arm turns the recording into a load error.
         */
        @Test
        @DisplayName("an unbound key under Scope is recorded AND rejected — R1's plumbing, R2's"
                + " gate")
        void anUnboundScopeKeyIsRecordedAndRejected() throws IOException
        {
            Rule rule = load("\"Scope\":{\"Domains\":{\"Include\":[\"AE\"]},"
                    + "\"Varibles\":{\"Include\":[\"AESEV\"]}}," + CHECK);
            assertNotNull(rule.getScope());
            assertTrue(rule.getScope().getUnknownKeys().contains("Varibles"),
                    "without the @JsonAnySetter recorder a stray Scope key is invisible, and R1"
                            + " could never see a surviving Scope.Variables");
            String error = rule.getLoadError();
            assertNotNull(error, "a misspelled Scope facet binds to nothing — recording it and"
                    + " loading anyway is how the rule ends up running unrestricted");
            assertTrue(error.contains("'Varibles'"), error);
            assertTrue(error.contains("under 'Scope'"), error);
        }


        /**
         * ⭐ The gate biting <b>from JSON</b>, through {@link RulePackageLoader#loadFromString} —
         * the production load path, with no reflection anywhere.
         *
         * <p>
         * Until phase 5 this could only be driven by seeding the recorded key into {@link Scope}'s
         * collector reflectively, because the property still bound and <em>there was no way to
         * produce that state from JSON</em>. Dropping the binding is what made the state reachable;
         * the seeding is gone, and so is the risk that this class certifies a gate against a state
         * the loader cannot actually reach.
         * </p>
         */
        @Test
        @DisplayName("a Scope.Variables block on a CORPUS package is a load error, from JSON")
        void retiredSpellingIsRejectedOnACorpusPackage() throws IOException
        {
            String error = errorOf("\"Scope\":{\"Domains\":{\"Include\":[\"AE\"]},"
                    + "\"Variables\":{\"Include\":[\"AESEV\"]}}," + CHECK);
            assertNotNull(error, "a surviving Scope.Variables must not load silently");
            assertTrue(error.contains("Scope.Variables"), error);
            assertTrue(error.contains("Requirements.Variables"), error);
        }


        @Test
        @DisplayName("it fires on the Exclude spelling too — the whole block, not one facet")
        void retiredSpellingIsRejectedWhateverFacetItCarries() throws IOException
        {
            String error = errorOf("\"Scope\":{\"Variables\":{\"Exclude\":[\"POOLID\"]}}," + CHECK);
            assertNotNull(error);
            assertTrue(error.contains("Scope.Variables"), error);
        }


        /**
         * ⚠ The failure R1 exists for: without it the retired block binds to nothing and the rule
         * runs with its requirement <b>deleted</b> — unrestricted, not skipped. This pins that the
         * requirement really is gone, so the error is the only thing standing between the corpus
         * and a silently unscoped rule.
         */
        @Test
        @DisplayName("the retired block contributes NO requirement — the error is the only guard")
        void theRetiredBlockYieldsNoRequirement() throws IOException
        {
            Rule rule = load("\"Scope\":{\"Variables\":{\"Include\":[\"AESEV\"]}}," + CHECK);
            assertNull(rule.effectiveVariableRequirement(),
                    "a retired Scope.Variables block binds to nothing: were R1 not to fire, the"
                            + " rule would run against every dataset");
        }

        // Fix #366 removed the second load path this class used to exercise. Until then the
        // loader had two entry points and one of them - the engine's own rules-templates.json -
        // was exempt from validateRetiredUnderscoreKeys; two tests here pinned that R1 was NOT
        // exempt on it and that the underscore guard was. Both subjects are gone with the file:
        // there is one load path, nothing is exempt from anything, and
        // retiredSpellingIsRejectedOnACorpusPackage above is now the whole guarantee.
    }

    // ---- R1a — retired with the binding it policed --------------------------


    @Nested
    @DisplayName("the single surviving spelling")
    class SingleSpelling
    {

        @Test
        @DisplayName("Requirements.Variables is the conforming shape")
        void newAlone() throws IOException
        {
            assertNull(errorOf("\"Requirements\":{\"Variables\":{\"All\":[\"AESEV\"]}}," + CHECK));
        }


        /**
         * ⛔ Gate <b>R1a</b> ("declares both spellings") retired with the binding it policed. A rule
         * carrying both blocks is now diagnosed by <b>R1</b>: the {@code Scope} half is an unknown
         * key and cannot be silently preferred, because it binds to nothing at all. What this pins
         * is that the surviving diagnosis still names the retired half — a rule reaching here with
         * no error would be a rule running on a requirement its author never wrote.
         */
        @Test
        @DisplayName("declaring both is still a load error — now R1's, naming the retired half")
        void bothIsRejected() throws IOException
        {
            String error = errorOf("\"Scope\":{\"Variables\":{\"Include\":[\"AESEV\"]}},"
                    + "\"Requirements\":{\"Variables\":{\"All\":[\"AEDECOD\"]}}," + CHECK);
            assertNotNull(error);
            assertTrue(error.contains("Scope.Variables"), error);
        }


        @Test
        @DisplayName("declaring neither is legal — the overwhelming majority of the corpus")
        void neitherIsLegal() throws IOException
        {
            assertNull(errorOf("\"Scope\":{\"Domains\":{\"Include\":[\"AE\"]}}," + CHECK));
        }


        @Test
        @DisplayName("effectiveVariableRequirement resolves the one spelling there is")
        void theReaderResolvesTheOneSpelling() throws IOException
        {
            Rule modern = load("\"Requirements\":{\"Variables\":{\"All\":[\"AEDECOD\"],"
                    + "\"Any\":[\"AESTDTC\",\"AEDTC\"],\"None\":[\"POOLID\"]}}," + CHECK);
            assertNotNull(modern.effectiveVariableRequirement());
            assertEquals(List.of("AEDECOD"), modern.effectiveVariableRequirement().getAll());
            assertEquals(List.of(List.of("AESTDTC", "AEDTC")),
                    modern.effectiveVariableRequirement().getAnyGroups(),
                    "a flat authored Any is ONE group");
            assertEquals(List.of("POOLID"), modern.effectiveVariableRequirement().getNone());

            assertNull(load(CHECK).effectiveVariableRequirement());
        }
    }

    // ---- R2 — unknown keys under the new blocks ------------------------------


    @Nested
    @DisplayName("R2 — an unknown key under Requirements / Requirements.Variables / Scope.Datasets")
    class UnknownKeys
    {

        @Test
        @DisplayName("the conforming shape carries no unknown key")
        void conforming() throws IOException
        {
            assertNull(errorOf("\"Requirements\":{\"Variables\":{\"All\":[\"AESEV\"]},"
                    + "\"Datasets\":[\"EX\"]}," + CHECK));
        }


        @Test
        @DisplayName("a misspelled Requirements block is a load error, not a silent no-op")
        void misspelledRequirementsKey() throws IOException
        {
            String error = errorOf("\"Requirements\":{\"Dataset\":[\"EX\"]}," + CHECK);
            assertNotNull(error, "a lenient mapper would drop `Dataset` and require nothing");
            assertTrue(error.contains("'Dataset'"), error);
            assertTrue(error.contains("Requirements"), error);
        }


        @Test
        @DisplayName("a misspelled variable facet is a load error")
        void misspelledFacet() throws IOException
        {
            String error = errorOf(
                    "\"Requirements\":{\"Variables\":{\"AnyOf\":[\"A\",\"B\"]}}," + CHECK);
            assertNotNull(error);
            assertTrue(error.contains("'AnyOf'"), error);
            assertTrue(error.contains("Requirements.Variables"), error);
        }


        @Test
        @DisplayName("include_split_datasets on Scope.Datasets is rejected — the axis has no such"
                + " tri-state")
        void splitFlagOnTheNameAxisIsRejected() throws IOException
        {
            String error = errorOf("\"Scope\":{\"Datasets\":{\"Include\":[\"ADSL\"],"
                    + "\"include_split_datasets\":true}}," + CHECK);
            assertNotNull(error);
            assertTrue(error.contains("include_split_datasets"), error);
            assertTrue(error.contains("Scope.Datasets"), error);
        }


        /**
         * ⭐⭐ The failure this gate's contract names, on the axis it did not cover until now.
         *
         * <p>
         * {@code reportUnknownKeys} was called for {@code Scope.Datasets}, {@code Requirements} and
         * {@code Requirements.Variables} — never for {@code Scope} itself — and the only other
         * reader of {@code Scope.getUnknownKeys()} is gate R1, which tests
         * {@code contains("Variables")}: one literal key. So a misspelled <em>scope</em> facet was
         * the one unbound key in the family that loaded clean.
         * </p>
         *
         * <p>
         * ⚠ It is also the worst one to miss. A misspelled <em>requirement</em> under-restricts a
         * rule by one condition; a misspelled {@code Scope.Domains} removes the restriction that
         * says which datasets the rule is about, so the rule runs against <b>every dataset in the
         * study</b> and reports findings nobody asked for — silently, and looking exactly like a
         * correctly-scoped rule in every artifact.
         * </p>
         */
        @Test
        @DisplayName("⭐ a misspelled Scope facet is a load error — it would otherwise run the rule"
                + " against every dataset")
        void misspelledScopeFacetIsRejected() throws IOException
        {
            String error = errorOf("\"Scope\":{\"Domians\":{\"Include\":[\"AE\"]}}," + CHECK);
            assertNotNull(error, "Scope.Domians binds to nothing: the rule is not narrowed to AE,"
                    + " it is narrowed to nothing at all and therefore runs everywhere");
            assertTrue(error.contains("'Domians'"), error);
            assertTrue(error.contains("under 'Scope'"), error);
        }


        @Test
        @DisplayName("every near-miss of a real Scope facet is caught, not just Domains")
        void theOtherScopeNearMissesAreCaughtToo() throws IOException
        {
            for (String key : List.of("Class", "Use_Cases", "Data_Structure", "Dataset",
                    "Subclass"))
            {
                String error = errorOf(
                        "\"Scope\":{\"" + key + "\":{\"Include\":[\"AE\"]}}," + CHECK);
                assertNotNull(error, "unbound Scope key not rejected: " + key);
                assertTrue(error.contains("'" + key + "'"), key + " -> " + error);
            }
        }


        /**
         * ⚠ R1 owns the retired spelling by name, and must keep owning it: its message tells the
         * author <em>where the block moved to</em>, which the generic unknown-key message cannot.
         * If the {@code Scope} arm ever stops excluding it, this rule would collect two errors and
         * the actionable one would be buried.
         */
        @Test
        @DisplayName("⚠ the retired Variables spelling still reports R1's message, not R2's generic"
                + " one")
        void theRetiredSpellingKeepsItsOwnMessage() throws IOException
        {
            String error = errorOf("\"Scope\":{\"Variables\":{\"Include\":[\"AESEV\"]}}," + CHECK);
            assertNotNull(error);
            assertTrue(error.contains("retired field 'Scope.Variables'"), error);
            assertFalse(error.contains("unknown key 'Variables'"),
                    "R2's generic arm must defer to R1 on this one key: " + error);
        }
    }

    // ---- R3 — empty entries ---------------------------------------------------


    @Nested
    @DisplayName("R3 — an empty or null entry in a requirement list")
    class EmptyEntries
    {

        @Test
        @DisplayName("non-empty entries are the conforming shape")
        void conforming() throws IOException
        {
            assertNull(errorOf("\"Requirements\":{\"Variables\":{\"All\":[\"AESEV\"]},"
                    + "\"Datasets\":[\"EX\"]}," + CHECK));
        }


        @Test
        @DisplayName("an empty entry in a variable facet is rejected")
        void emptyVariableEntry() throws IOException
        {
            String error = errorOf(
                    "\"Requirements\":{\"Variables\":{\"All\":[\"AESEV\",\"\"]}}," + CHECK);
            assertNotNull(error);
            assertTrue(error.contains("Requirements.Variables.All"), error);
            assertTrue(error.contains("empty/null entry"), error);
        }


        /**
         * ⚠⚠ Only the {@code All} and {@code Datasets} arms were covered, so deleting either the
         * {@code Any} or the {@code None} call site red nothing. The {@code Any} arm is the one
         * that matters: R4's minimum counts entries, so {@code ["AESEV",""]} passes it and R3 is
         * the <b>sole</b> gate. Without it the empty entry reaches {@code ScopeMatcher}, whose
         * {@code scopePattern("")} returns null and degrades to an exact compare against a column
         * literally named {@code ""} — so the author's two-entry {@code Any} is really a one-entry
         * one. {@code ["",""]} is worse: it satisfies nothing on any dataset, and the rule is
         * skipped everywhere with no diagnostic at all.
         */
        @Test
        @DisplayName("an empty entry in Any and in None is rejected — R3's two uncovered arms")
        void emptyEntryInAnyAndNone() throws IOException
        {
            String any = errorOf(
                    "\"Requirements\":{\"Variables\":{\"Any\":[\"AESEV\",\"\"]}}," + CHECK);
            assertNotNull(any, "R4's minimum counts this list as two entries, so R3 is the only"
                    + " gate standing between an empty entry and a silently narrowed Any");
            assertTrue(any.contains("Requirements.Variables.Any"), any);
            assertTrue(any.contains("empty/null entry"), any);

            String none = errorOf(
                    "\"Requirements\":{\"Variables\":{\"None\":[\"POOLID\",\"  \"]}}," + CHECK);
            assertNotNull(none);
            assertTrue(none.contains("Requirements.Variables.None"), none);
            assertTrue(none.contains("empty/null entry"), none);
        }


        @Test
        @DisplayName("a null entry in Requirements.Datasets is rejected")
        void nullDatasetEntry() throws IOException
        {
            String error = errorOf("\"Requirements\":{\"Datasets\":[null]}," + CHECK);
            assertNotNull(error);
            assertTrue(error.contains("Requirements.Datasets"), error);
        }


        @Test
        @DisplayName("an empty Scope.Datasets entry is rejected, exactly as Scope.Domains' is")
        void emptyDatasetScopeEntry() throws IOException
        {
            String error = errorOf("\"Scope\":{\"Datasets\":{\"Include\":[\"\"]}}," + CHECK);
            assertNotNull(error);
            assertTrue(error.contains("Scope.Datasets.Include"), error);
        }


        @Test
        @DisplayName("an invalid /regex/ in a requirement fails at load, not at match time")
        void invalidRegexInARequirement() throws IOException
        {
            String error = errorOf("\"Requirements\":{\"Variables\":{\"All\":[\"/[/\"]}}," + CHECK);
            assertNotNull(error);
            assertTrue(error.contains("Requirements.Variables.All"), error);
            assertTrue(error.contains("not a valid pattern"), error);
        }


        @Test
        @DisplayName("an invalid /regex/ in Scope.Datasets fails at load too")
        void invalidRegexInTheDatasetAxis() throws IOException
        {
            String error = errorOf("\"Scope\":{\"Datasets\":{\"Include\":[\"/(/\"]}}," + CHECK);
            assertNotNull(error);
            assertTrue(error.contains("Scope.Datasets.Include"), error);
            assertTrue(error.contains("not a valid pattern"), error);
        }
    }

    // ---- R4 — the degenerate Any shapes (ruling Q9) ---------------------------


    @Nested
    @DisplayName("R4 — the six degenerate Any shapes, all load errors (ruling Q9)")
    class AnyShape
    {

        @Test
        @DisplayName("a two-entry Any is the conforming shape")
        void conforming() throws IOException
        {
            assertNull(errorOf(
                    "\"Requirements\":{\"Variables\":{\"Any\":[\"TEENRL\",\"TEDUR\"]}}," + CHECK));
        }


        @Test
        @DisplayName("All and Any together are legal — they are ANDed")
        void allAndAnyTogetherAreLegal() throws IOException
        {
            assertNull(errorOf("\"Requirements\":{\"Variables\":{\"All\":[\"DSDECOD\"],"
                    + "\"Any\":[\"DSSTDTC\",\"DSDTC\"]}}," + CHECK));
        }


        @Test
        @DisplayName("a one-entry Any is rejected")
        void oneEntryAny() throws IOException
        {
            String error = errorOf(
                    "\"Requirements\":{\"Variables\":{\"Any\":[\"TEENRL\"]}}," + CHECK);
            assertNotNull(error);
            assertTrue(error.contains("at least 2 distinct entries"), error);
        }


        @Test
        @DisplayName("an empty Any is rejected")
        void emptyAny() throws IOException
        {
            String error = errorOf("\"Requirements\":{\"Variables\":{\"Any\":[]}}," + CHECK);
            assertNotNull(error);
            assertTrue(error.contains("at least 2 distinct entries"), error);
        }


        @Test
        @DisplayName("an entry in both Any and All is rejected — the Any leg would be vacuous")
        void anyIntersectsAll() throws IOException
        {
            String error = errorOf("\"Requirements\":{\"Variables\":{\"All\":[\"TEENRL\"],"
                    + "\"Any\":[\"TEENRL\",\"TEDUR\"]}}," + CHECK);
            assertNotNull(error);
            assertTrue(error.contains("both Any and All"), error);
        }


        @Test
        @DisplayName("an entry in both Any and None is rejected — unsatisfiable")
        void anyIntersectsNone() throws IOException
        {
            String error = errorOf("\"Requirements\":{\"Variables\":{\"None\":[\"TEENRL\"],"
                    + "\"Any\":[\"TEENRL\",\"TEDUR\"]}}," + CHECK);
            assertNotNull(error);
            assertTrue(error.contains("both Any and None"), error);
        }


        @Test
        @DisplayName("an entry in both All and None is rejected — unsatisfiable")
        void allIntersectsNone() throws IOException
        {
            String error = errorOf("\"Requirements\":{\"Variables\":{\"All\":[\"POOLID\"],"
                    + "\"None\":[\"POOLID\"]}}," + CHECK);
            assertNotNull(error);
            assertTrue(error.contains("both All and None"), error);
        }

        // ---- the same three overlaps, spelled in DIFFERENT CASE ------------------
        //
        // ⭐⭐ Not one of the six cases above varied case, and the gate compared raw trimmed
        // entries — while every consumer of a variable requirement matches case-blind
        // (ScopeMatcher.scopePattern compiles CASE_INSENSITIVE; the literal arm lands on
        // DataTableMeta.equalsIgnoreCase). So all three overlaps escaped in their lower-case
        // spelling, and the sibling gate R7 in the same plan had folded case all along.


        /**
         * ⚠⚠ The headline failure: the rule requires {@code AESEV} to be <b>present and absent at
         * the same time</b>, so it matches no dataset ever and reports nothing, forever — and R4's
         * own message for exactly this shape ("the entry would have to be both present and absent")
         * was not emitted. A rule that silently never runs is indistinguishable in every artifact
         * from a rule that runs and finds nothing.
         */
        @Test
        @DisplayName("⭐ All and None differing only in CASE is rejected — the rule could never"
                + " match")
        void allIntersectsNoneAcrossCase() throws IOException
        {
            String error = errorOf("\"Requirements\":{\"Variables\":{\"All\":[\"AESEV\"],"
                    + "\"None\":[\"aesev\"]}}," + CHECK);
            assertNotNull(error, "AESEV and aesev are the same column to every consumer: this is"
                    + " an unsatisfiable requirement, not two different columns");
            assertTrue(error.contains("both All and None"), error);
        }


        @Test
        @DisplayName("⭐ Any and All differing only in CASE is rejected — the Any leg goes vacuous")
        void anyIntersectsAllAcrossCase() throws IOException
        {
            String error = errorOf("\"Requirements\":{\"Variables\":{\"All\":[\"teenrl\"],"
                    + "\"Any\":[\"TEENRL\",\"TEDUR\"]}}," + CHECK);
            assertNotNull(error, "the All leg already guarantees TEENRL, so the Any leg is"
                    + " satisfied unconditionally and says nothing — the author's intent is lost");
            assertTrue(error.contains("both Any and All"), error);
        }


        @Test
        @DisplayName("⭐ Any and None differing only in CASE is rejected — unsatisfiable")
        void anyIntersectsNoneAcrossCase() throws IOException
        {
            String error = errorOf("\"Requirements\":{\"Variables\":{\"None\":[\"TEENRL\"],"
                    + "\"Any\":[\"teenrl\",\"TEDUR\"]}}," + CHECK);
            assertNotNull(error);
            assertTrue(error.contains("both Any and None"), error);
        }


        /**
         * The fold must not over-reach: two genuinely different columns stay legal however they are
         * cased. Without this the three tests above would also pass if the gate simply rejected
         * every {@code Any}/{@code All} pair.
         */
        @Test
        @DisplayName("⚠ mixed case on DIFFERENT columns stays legal — the fold is not a blanket"
                + " reject")
        void mixedCaseOnDifferentColumnsIsLegal() throws IOException
        {
            assertNull(errorOf("\"Requirements\":{\"Variables\":{\"All\":[\"dsdecod\"],"
                    + "\"Any\":[\"DSSTDTC\",\"dsdtc\"],\"None\":[\"PoolId\"]}}," + CHECK));
        }


        /**
         * ⚠ The minimum counts <b>distinct</b> entries. {@code ["AESEV","AESEV"]} is precisely the
         * degenerate one-column {@code Any} the message describes — "All with extra ceremony" — and
         * a raw {@code size() >= 2} let it through.
         */
        @Test
        @DisplayName("an Any of one column repeated is rejected — the minimum is distinct entries")
        void anyOfARepeatedEntryIsRejected() throws IOException
        {
            String error = errorOf(
                    "\"Requirements\":{\"Variables\":{\"Any\":[\"AESEV\",\"aesev\"]}}," + CHECK);
            assertNotNull(error, "two spellings of one column are one column to every consumer");
            assertTrue(error.contains("at least 2 distinct entries"), error);
        }
    }

    // ---- R2/R3/R4/R6/R9 over All_Or_None (PLAN-join-key-pairing, ruling D1 (A)) -----


    /**
     * The {@code All_Or_None} facet's load gates — ruling D1: <i>"loader checks exactly as Any has
     * them"</i> — driven through the production loader like every other case here. Plus the two
     * facet-specific arms: a type suffix is rejected (as in {@code None}, and for a cousin of D1's
     * reason: the facet decides presence, and a wrongly typed column is neither present nor
     * absent), and an entry shared with {@code All} or {@code None} makes the group degenerate.
     */
    @Nested
    @DisplayName("All_Or_None — the Any gates, the suffix rejection, the All/None intersections")
    class AllOrNone
    {

        private static final String PAIR = "[[\"VISITDY\",\"TV.VISITDY\"]]";

        private String vars(String facets) throws IOException
        {
            return errorOf("\"Requirements\":{\"Variables\":{" + facets + "}}," + CHECK);
        }


        @Test
        @DisplayName("the conforming shapes — nested pairs, a flat pair, and beside All/Any/None")
        void conforming() throws IOException
        {
            assertNull(vars("\"All_Or_None\":" + PAIR));
            assertNull(vars("\"All_Or_None\":[\"VISITDY\",\"TV.VISITDY\"]"));
            assertNull(vars(
                    "\"All_Or_None\":[[\"VISITDY\",\"TV.VISITDY\"],[\"VISIT\",\"TV.VISIT\"]]"));
            assertNull(
                    vars("\"All\":[\"VISITNUM\",\"TV.VISITNUM\"],\"Any\":[\"VISIT\",\"VISITDY\"],"
                            + "\"None\":[\"POOLID\"],\"All_Or_None\":" + PAIR),
                    "an entry shared with Any is legal: the two facets make independent claims");
            Rule rule = load(
                    "\"Requirements\":{\"Variables\":{\"All_Or_None\":" + PAIR + "}}," + CHECK);
            assertEquals(List.of(List.of("VISITDY", "TV.VISITDY")),
                    rule.effectiveVariableRequirement().getAllOrNoneGroups(),
                    "the facet must reach the single documented reader");
        }


        @Test
        @DisplayName("R2 — the near-miss spelling All_or_None binds to nothing and is rejected")
        void nearMissSpellingIsRejected() throws IOException
        {
            String error = vars("\"All_or_None\":" + PAIR);
            assertNotNull(error, "a pairing that silently does not exist is the flood this facet"
                    + " was built to stop");
            assertTrue(error.contains("'All_or_None'"), error);
            assertTrue(error.contains("under 'Requirements.Variables'"), error);
        }


        @Test
        @DisplayName("R3 — an empty and a null entry inside a group are rejected")
        void emptyAndNullEntries() throws IOException
        {
            String empty = vars("\"All_Or_None\":[[\"VISITDY\",\"\"]]");
            assertNotNull(empty);
            assertTrue(empty.contains("Requirements.Variables.All_Or_None"), empty);
            assertTrue(empty.contains("empty/null entry"), empty);
            String nul = vars("\"All_Or_None\":[[\"VISITDY\",null]]");
            assertNotNull(nul);
            assertTrue(nul.contains("empty/null entry"), nul);
        }


        @Test
        @DisplayName("R4 D3 — a one-entry group, a one-column group in two cases, an empty group")
        void degenerateGroups() throws IOException
        {
            String one = vars("\"All_Or_None\":[[\"VISITDY\",\"TV.VISITDY\"],[\"VISIT\"]]");
            assertNotNull(one);
            assertTrue(one.contains("Requirements.Variables.All_Or_None group 2"), one);
            assertTrue(one.contains("at least 2 distinct entries"), one);
            assertTrue(one.contains("pairs nothing"), one);

            String folded = vars("\"All_Or_None\":[[\"VISITDY\",\"visitdy\"]]");
            assertNotNull(folded, "two spellings of one column are one column");
            assertTrue(folded.contains("at least 2 distinct entries"), folded);

            String empty = vars("\"All_Or_None\":[[],[\"VISITDY\",\"TV.VISITDY\"]]");
            assertNotNull(empty);
            assertTrue(empty.contains("group 1"), empty);
            assertTrue(empty.contains("got 0 (from 0)"), empty);

            String zero = vars("\"All_Or_None\":[]");
            assertNotNull(zero);
            assertTrue(zero.contains("Requirements.Variables.All_Or_None needs at least"), zero);
        }


        @Test
        @DisplayName("R4 D2 — a mixed shape is rejected as mixed, and the D3 arm stands down")
        void mixedShape() throws IOException
        {
            String error = vars("\"All_Or_None\":[\"VISITDY\",[\"VISIT\",\"TV.VISIT\"]]");
            assertNotNull(error);
            assertTrue(error.contains("Requirements.Variables.All_Or_None has a mixed shape"),
                    error);
            assertFalse(error.contains("at least 2 distinct entries"),
                    "the D3 arm must not blame a group the author never typed: " + error);
        }


        @Test
        @DisplayName("R4 D4 — an entry repeated across groups loads, with a warning naming the"
                + " facet")
        void crossGroupDuplicateWarns() throws IOException
        {
            Rule rule = load("\"Requirements\":{\"Variables\":{\"All_Or_None\":"
                    + "[[\"VISITDY\",\"TV.VISITDY\"],[\"VISITDY\",\"SUPPSV.VISITDY\"]]}}," + CHECK);
            assertNull(rule.getLoadError());
            String warning = rule.getLoadWarning();
            assertNotNull(warning, "D4: a WARNING, reachable through the rule, never an error");
            assertTrue(warning.contains("Requirements.Variables.All_Or_None variable 'VISITDY'"),
                    warning);
            assertTrue(warning.contains("appears in group 1 and again in group 2"), warning);
        }


        /**
         * ⛔ The first version of the gate rejected this, and that contradicted ruling Q9 of
         * {@code PLAN-join-key-authoring-gate}: a join's first key is authored bare in {@code All}
         * <em>and</em> in its group, so the bare side is guaranteed and the facet decides the
         * qualified side (review round 1, H1).
         */
        @Test
        @DisplayName("Q9 — an entry shared with All LOADS: the first key sits in both")
        void intersectsAllIsLegal() throws IOException
        {
            assertNull(vars("\"All\":[\"VISITNUM\",\"VISITDY\"],\"All_Or_None\":" + PAIR),
                    "the group is all-present by construction on its bare side, which is what Q9"
                            + " wants — the qualified side is still the facet's to decide");
        }


        /**
         * Review round 1, M3: the matcher compares pattern entries by the concrete names they
         * resolve to, so {@code [["TRTxxP", "TRTxxPN"]]} could never be satisfied when present and
         * would skip on every conformant ADSL. Loud at load, since no rule carries the facet yet.
         */
        @Test
        @DisplayName("R4 — pattern entries of different shape in one group are rejected")
        void mixedPatternShapesAreRejected() throws IOException
        {
            String error = vars("\"All_Or_None\":[[\"TRTxxP\",\"ADSL.TRTxxPN\"]]");
            assertNotNull(error);
            assertTrue(error.contains("group 1 (of 1) pairs pattern entries of different shape"),
                    error);
            assertTrue(error.contains("[TRTxxP, TRTxxPN]"), error);
            String mixedKinds = vars("\"All_Or_None\":[[\"TRTxxP\",\"ADSL.TRT*P\"]]");
            assertNotNull(mixedKinds, "a marker template and a glob are different shapes even"
                    + " when they happen to match the same names");
            assertNull(vars("\"All_Or_None\":[[\"TRTxxP\",\"ADSL.TRTxxP\"]]"),
                    "the same template on both sides is the intended shape");
            assertNull(vars("\"All_Or_None\":[[\"TRT*P\",\"ADSL.TRT*P\",\"ADAE.trt*p\"]]"),
                    "the fold is case-blind, like every other R4 arm");
            assertNull(vars("\"All_Or_None\":[[\"TRTxxP\",\"ADSL.ARM\"]]"),
                    "a literal beside a pattern is legal — it takes part by presence only");
        }


        /**
         * Review round 2, E-L1: a glob / regex is case-blind, so its spellings fold to one shape; a
         * marker template is keyed exactly, because its lowercase markers are what make it a
         * template (it still matches column names ignoring case, CIT §1) — and a mis-cased template
         * is a LITERAL that no dataset carries, which the gate names.
         */
        @Test
        @DisplayName("R4 — shapes are keyed by kind: globs fold, templates are exact, a mis-cased"
                + " template is a literal")
        void shapeIdentityFollowsTheKind() throws IOException
        {
            assertNull(vars("\"All_Or_None\":[[\"trt*p\",\"ADSL.TRT*P\"]]"),
                    "a glob compiles CASE_INSENSITIVE, so the two spellings are one shape");
            String regexCase = vars("\"All_Or_None\":[[\"/^trt0[12]p$/\",\"ADSL./^TRT0[12]P$/\"]]");
            assertNotNull(regexCase,
                    "a regex is keyed EXACTLY (review round 3, R3-2): case-blind"
                            + " matching does not neutralise its escapes or inline flags, so two"
                            + " spellings are two shapes even when they differ only in case");
            assertTrue(regexCase.contains("different shape"), regexCase);
            String regexEscapes = vars(
                    "\"All_Or_None\":[[\"/^TRT\\\\d\\\\dP$/\"," + "\"ADSL./^TRT\\\\D\\\\DP$/\"]]");
            assertNotNull(regexEscapes, "\\d and \\D fold to the same text and match opposite"
                    + " classes — the fold must not equate them");
            assertTrue(regexEscapes.contains("different shape"), regexEscapes);
            String misCased = vars("\"All_Or_None\":[[\"TRTxxP\",\"ADSL.TRTXXP\"]]");
            assertNotNull(misCased, "TRTXXP is a literal: the markers are lowercase by definition");
            assertTrue(misCased.contains("differs from it only in case"), misCased);
            assertTrue(misCased.contains("'TRTxxP'") && misCased.contains("'TRTXXP'"), misCased);
            assertTrue(misCased.contains("spell the markers"), misCased);
            assertNull(vars("\"All_Or_None\":[[\"TRTxxP\",\"ADSL.TRTxxP\"]]"),
                    "the same template, exactly, is one shape");
            // R3-1: the literal is paired with the pattern entry whose fold it matches — not
            // with whichever pattern entry came first.
            String named = vars("\"All_Or_None\":[[\"TRTxxPN\",\"TRTxxP\",\"ADSL.TRTXXP\"]]");
            assertNotNull(named);
            assertTrue(named.contains("pairs the pattern entry 'TRTxxP' with the literal 'TRTXXP'"),
                    "the matching pattern is named, not the first one (TRTxxPN): " + named);
        }


        /**
         * Review round 2, E-L2: the matcher parses the entry raw, so a leading blank is part of the
         * variable half there — and the gate must see the same thing, or it greens a group whose
         * primary side matches nothing.
         */
        @Test
        @DisplayName("R4 — the gate parses exactly what the matcher parses: no trim")
        void leadingBlankIsPartOfTheShape() throws IOException
        {
            String error = vars("\"All_Or_None\":[[\" TRTxxP\",\"ADSL.TRTxxP\"]]");
            assertNotNull(error, "' TRTxxP' compiles to a template that matches no column, so"
                    + " the two sides are different shapes to the matcher");
            assertTrue(error.contains("different shape"), error);
            assertTrue(error.contains("not guaranteed to resolve"), error);
        }


        @Test
        @DisplayName("R4 — an entry shared with None makes the group degenerate: error")
        void intersectsNone() throws IOException
        {
            String error = vars("\"None\":[\"tv.visitdy\"],\"All_Or_None\":" + PAIR);
            assertNotNull(error, "None forbids the entry, so the group can only ever be"
                    + " all-absent — and the fold is case-blind like the other arms");
            assertTrue(error.contains("appears in both All_Or_None and None"), error);
        }


        @Test
        @DisplayName("R9 — a type suffix is rejected, and the message says why")
        void typeSuffixIsRejected() throws IOException
        {
            String error = vars("\"All_Or_None\":[[\"VISITDY:N\",\"TV.VISITDY\"]]");
            assertNotNull(error, "a wrongly typed column is neither present nor absent to a facet"
                    + " that decides presence");
            assertTrue(error.contains("Requirements.Variables.All_Or_None entry 'VISITDY:N'"),
                    error);
            assertTrue(error.contains("which All_Or_None does not accept"), error);
            assertTrue(error.contains("There is no conditional type demand"),
                    "the remedy is the facet's own, not None's (review L1 / E-L3): " + error);
            assertFalse(error.contains("or express the type demand in All or Any"), error);
            String malformed = vars("\"All_Or_None\":[[\"VISITDY:Z\",\"TV.VISITDY\"]]");
            assertNotNull(malformed);
            assertTrue(malformed.contains("Requirements.Variables.All_Or_None"), malformed);
        }


        @Test
        @DisplayName("an invalid /regex/ inside a group fails at load")
        void invalidRegex() throws IOException
        {
            String error = vars("\"All_Or_None\":[[\"/[/\",\"TV.VISITDY\"]]");
            assertNotNull(error);
            assertTrue(error.contains("Requirements.Variables.All_Or_None"), error);
            assertTrue(error.contains("not a valid pattern"), error);
        }


        @Test
        @DisplayName("R6 — an Expansion token inside a group is rejected")
        void expansionToken() throws IOException
        {
            String error = errorOf(
                    "\"Expansion\":[{\"token\":\"&VAR&\",\"over\":\"shared_variables\","
                            + "\"with\":\"ADSL\"}],\"Requirements\":{\"Variables\":{\"All_Or_None\":"
                            + "[[\"&VAR&\",\"ADSL.&VAR&\"]]}},"
                            + "\"Check\":{\"all\":[{\"expression\": \"var_exists(&VAR&)\"}]}");
            assertNotNull(error, "the requirement gate runs BEFORE expansion");
            assertTrue(error.contains("Requirements.Variables.All_Or_None"), error);
        }
    }

    // ---- R3/R4 over GROUPS — Any as an AND of ORs (PLAN-any-variable-sets) -----


    @Nested
    @DisplayName("R3/R4 over groups — the nested Any shapes (rulings D2/D3/D4)")
    class AnyGroups
    {

        @Test
        @DisplayName("two two-entry groups are the conforming nested shape")
        void conformingNested() throws IOException
        {
            assertNull(errorOf("\"Requirements\":{\"Variables\":{\"Any\":"
                    + "[[\"TEENRL\",\"TEDUR\"],[\"TESTDTC\",\"TEDTC\"]]}}," + CHECK));
        }


        @Test
        @DisplayName("D3 — a one-entry group is rejected, and the message names the group")
        void oneEntryGroupIsRejected() throws IOException
        {
            String error = errorOf("\"Requirements\":{\"Variables\":{\"Any\":"
                    + "[[\"TEENRL\",\"TEDUR\"],[\"TESTDTC\"]]}}," + CHECK);
            assertNotNull(error);
            assertTrue(error.contains("group 2"), error);
            assertTrue(error.contains("at least 2 distinct entries"), error);
        }


        @Test
        @DisplayName("D3 — the distinct fold applies per group: one column in two cases")
        void repeatedEntryWithinAGroupIsRejected() throws IOException
        {
            String error = errorOf("\"Requirements\":{\"Variables\":{\"Any\":"
                    + "[[\"TEENRL\",\"TEDUR\"],[\"AESEV\",\"aesev\"]]}}," + CHECK);
            assertNotNull(error, "two spellings of one column are one column to every consumer,"
                    + " inside a group exactly as in a flat Any");
            assertTrue(error.contains("group 2"), error);
            assertTrue(error.contains("at least 2 distinct entries"), error);
        }


        @Test
        @DisplayName("an EMPTY group is rejected as that group, not as an empty facet")
        void emptyGroupIsRejected() throws IOException
        {
            String error = errorOf("\"Requirements\":{\"Variables\":{\"Any\":"
                    + "[[],[\"TEENRL\",\"TEDUR\"]]}}," + CHECK);
            assertNotNull(error);
            assertTrue(error.contains("group 1"), error);
            assertTrue(error.contains("got 0 (from 0)"), error);
        }


        /**
         * D2 is a <b>shape</b> ruling, so the message must say "mixed shape": the parse wraps the
         * stray flat entry as a singleton group to stay parseable at all, and without the dedicated
         * arm the author would read "group 1 needs at least 2 distinct entries" about a group they
         * never typed.
         */
        @Test
        @DisplayName("D2 — a mixed array is rejected with a message that says MIXED")
        void mixedShapeIsRejectedAsMixed() throws IOException
        {
            String error = errorOf("\"Requirements\":{\"Variables\":{\"Any\":"
                    + "[\"TEENRL\",[\"TEDUR\",\"TESTDTC\"]]}}," + CHECK);
            assertNotNull(error);
            assertTrue(error.contains("mixed shape"), error);
            assertFalse(error.contains("at least 2 distinct entries"),
                    "the D3 arm must stand down on a mixed shape — its group indices would blame"
                            + " groups the author never typed: " + error);
        }


        /**
         * D4 — a duplicate <b>across</b> groups is legal and each group stays independently
         * satisfiable, but it is suspicious enough to warn. Asserted on the captured log record —
         * asserting only "no error" would pass with the warning silently deleted.
         */
        @Test
        @DisplayName("D4 — a cross-group duplicate WARNS and still loads")
        void crossGroupDuplicateWarnsButLoads() throws Exception
        {
            List<String> warnings = new java.util.ArrayList<>();
            java.util.logging.Handler handler = new java.util.logging.Handler()
            {

                private final java.util.logging.SimpleFormatter formatter = new java.util.logging.SimpleFormatter();

                @Override
                public void publish(java.util.logging.LogRecord record)
                {
                    if (record.getLevel().intValue() >= java.util.logging.Level.WARNING.intValue())
                    {
                        warnings.add(formatter.formatMessage(record));
                    }
                }


                @Override
                public void flush()
                {
                    // nothing buffered: publish() keeps each formatted message at once
                }


                @Override
                public void close()
                {
                    // no resource held: the handler only collects into the list
                }
            };
            java.util.logging.Logger juli = java.util.logging.Logger
                    .getLogger(RulePackageLoader.class.getName());
            java.util.logging.Level previous = juli.getLevel();
            juli.addHandler(handler);
            juli.setLevel(java.util.logging.Level.ALL);
            String error;
            try
            {
                error = errorOf("\"Requirements\":{\"Variables\":{\"Any\":"
                        + "[[\"TEENRL\",\"TEDUR\"],[\"teenrl\",\"TESTDTC\"]]}}," + CHECK);
            }
            finally
            {
                juli.removeHandler(handler);
                juli.setLevel(previous);
            }
            assertNull(error, "D4: a cross-group duplicate is a warning, never an error");
            List<String> d4 = warnings.stream().filter(w -> w.contains("appears in group"))
                    .toList();
            assertEquals(1, d4.size(), () -> "expected exactly one D4 warning, got " + warnings);
            assertTrue(d4.get(0).contains("teenrl"), d4::toString);
            assertTrue(d4.get(0).contains("group 1"), d4::toString);
            assertTrue(d4.get(0).contains("group 2"), d4::toString);
            assertTrue(d4.get(0).contains("TEST-REQ"),
                    () -> "the warning must name its rule: " + d4);

            // ⭐⭐ The warning must reach Rule.getLoadWarning(), not only the log stream
            // (review F2, 2026-09-17). The house idiom is setLoadWarning + LOGGER, and D4
            // originally had only the logger — which left a duplicate invisible to every corpus
            // lint or report surface that reads load warnings, its one trace a JUL record
            // nobody keeps. Asserting the CHANNEL, not just the text, is what makes that
            // regression visible if the call is ever dropped again.
            Rule loaded = load("\"Requirements\":{\"Variables\":{\"Any\":"
                    + "[[\"TEENRL\",\"TEDUR\"],[\"teenrl\",\"TESTDTC\"]]}}," + CHECK);
            assertNull(loaded.getLoadError(), "still not an error");
            String loadWarning = loaded.getLoadWarning();
            assertNotNull(loadWarning, "D4 must set the rule's load warning, not only log it");
            assertTrue(loadWarning.contains("appears in group"), () -> loadWarning);
            assertTrue(loadWarning.contains("teenrl"), () -> loadWarning);
        }


        /**
         * D4 vs the Q9 overlap arms: <b>within</b> {@code Any} a duplicate warns, <b>across</b>
         * {@code Any} and {@code All} it stays an error — and since the overlap arms read the flat
         * union, an entry duplicated across groups AND present in {@code All} must produce that
         * error <b>once</b>, not once per group.
         */
        @Test
        @DisplayName("Q9 — a group-2 entry shared with All is still an error, emitted ONCE")
        void overlapArmsReadTheUnionAndDedupe() throws IOException
        {
            String error = errorOf("\"Requirements\":{\"Variables\":{\"All\":[\"TEENRL\"],"
                    + "\"Any\":[[\"TEENRL\",\"TEDUR\"],[\"TEENRL\",\"TESTDTC\"]]}}," + CHECK);
            assertNotNull(error);
            assertTrue(error.contains("both Any and All"), error);
            int first = error.indexOf("both Any and All");
            assertEquals(-1, error.indexOf("both Any and All", first + 1),
                    "one distinct offending entry, one error: " + error);
        }


        @Test
        @DisplayName("R3 reaches inside groups — an empty and a null entry in group 2 are"
                + " rejected")
        void emptyAndNullEntriesInsideAGroupAreRejected() throws IOException
        {
            String empty = errorOf("\"Requirements\":{\"Variables\":{\"Any\":"
                    + "[[\"TEENRL\",\"TEDUR\"],[\"TESTDTC\",\"\"]]}}," + CHECK);
            assertNotNull(empty, "anyUnion() must preserve blanks or R3 goes blind on groups");
            assertTrue(empty.contains("Requirements.Variables.Any"), empty);
            assertTrue(empty.contains("empty/null entry"), empty);

            String nul = errorOf("\"Requirements\":{\"Variables\":{\"Any\":"
                    + "[[\"TEENRL\",\"TEDUR\"],[\"TESTDTC\",null]]}}," + CHECK);
            assertNotNull(nul, "anyUnion() must preserve nulls or R3 goes blind on groups");
            assertTrue(nul.contains("empty/null entry"), nul);
        }


        @Test
        @DisplayName("an invalid /regex/ inside group 2 fails at load, exactly as in a flat Any")
        void invalidRegexInsideAGroupIsRejected() throws IOException
        {
            String error = errorOf("\"Requirements\":{\"Variables\":{\"Any\":"
                    + "[[\"TEENRL\",\"TEDUR\"],[\"/[/\",\"TESTDTC\"]]}}," + CHECK);
            assertNotNull(error);
            assertTrue(error.contains("Requirements.Variables.Any"), error);
            assertTrue(error.contains("not a valid pattern"), error);
        }
    }

    // ---- R5 — provider declared ⇔ derived (ruling Q4) -------------------------


    @Nested
    @DisplayName("R5 — Requirements.Library/.Define/.Dictionary ⟺ the derived dependency")
    class ProviderAgreement
    {

        private static final String LIBRARY_OP = "\"Bindings\":[{\"name\": \"$req\", \"expression\": \"required_variables()\"}],"
                + "\"Check\":{\"all\":[{\"expression\": \"empty($req)\"}]}";

        @Test
        @DisplayName("omitting the field is always legal — the corpus's state on day one")
        void omittedIsLegal() throws IOException
        {
            assertNull(errorOf("\"Requirements\":{\"Datasets\":[\"EX\"]}," + LIBRARY_OP));
        }


        @Test
        @DisplayName("a declaration that matches the derivation is legal")
        void declaredMatchingIsLegal() throws IOException
        {
            assertNull(errorOf("\"Requirements\":{\"Library\":true}," + LIBRARY_OP));
        }


        @Test
        @DisplayName("declaring Library on a rule that uses no Library is rejected")
        void declaredTrueWithoutDependency() throws IOException
        {
            String error = errorOf("\"Requirements\":{\"Library\":true}," + CHECK);
            assertNotNull(error);
            assertTrue(error.contains("Requirements.Library is declared true"), error);
            assertTrue(error.contains("does NOT use"), error);
        }


        @Test
        @DisplayName("denying Library on a rule that does use it is rejected")
        void declaredFalseWithDependency() throws IOException
        {
            String error = errorOf("\"Requirements\":{\"Library\":false}," + LIBRARY_OP);
            assertNotNull(error);
            assertTrue(error.contains("Requirements.Library is declared false"), error);
            assertTrue(error.contains("DOES use"), error);
        }


        @Test
        @DisplayName("the operand surface counts too — a library_* operand with no Operation")
        void operandSurfaceCounts() throws IOException
        {
            String body = "\"Requirements\":{\"Library\":true},"
                    + "\"Check\":{\"all\":[{\"expression\": \"var_role(\\\"LIBRARY\\\") == Topic\"}]}";
            assertNull(errorOf(body),
                    "CDISC-CG0010's shape: the dependency exists with no Operations entry at all");
        }


        @Test
        @DisplayName("Define and Dictionary are gated the same way")
        void defineAndDictionary() throws IOException
        {
            String defineOp = "\"Bindings\":[{\"name\": \"$d\", \"expression\": \"define_variable_names()\"}],"
                    + "\"Check\":{\"all\":[{\"expression\": \"empty($d)\"}]}";
            assertNull(errorOf("\"Requirements\":{\"Define\":true}," + defineOp));
            String error = errorOf("\"Requirements\":{\"Define\":false}," + defineOp);
            assertNotNull(error);
            assertTrue(error.contains("Requirements.Define is declared false"), error);

            String dictError = errorOf("\"Requirements\":{\"Dictionary\":true}," + CHECK);
            assertNotNull(dictError);
            assertTrue(dictError.contains("Requirements.Dictionary is declared true"), dictError);
        }
    }

    // ---- R6 — an expansion token in a variable requirement --------------------


    @Nested
    @DisplayName("R6 — a declared Expansion token inside a variable requirement")
    class ExpansionTokenInRequirement
    {

        private static final String EXPANSION = "\"Expansion\":[{\"token\":\"&VAR&\","
                + "\"over\":\"shared_variables\",\"with\":\"ADSL\"}],";

        @Test
        @DisplayName("a requirement with no token is the conforming shape")
        void conforming() throws IOException
        {
            assertNull(errorOf(EXPANSION + "\"Requirements\":{\"Variables\":{\"All\":[\"AESEV\"]}},"
                    + "\"Check\":{\"all\":[{\"expression\": \"var_exists(&VAR&)\"}]}"));
        }


        @Test
        @DisplayName("a token in Requirements.Variables.All is rejected")
        void tokenInAll() throws IOException
        {
            String error = errorOf(
                    EXPANSION + "\"Requirements\":{\"Variables\":{\"All\":[\"&VAR&\"]}},"
                            + "\"Check\":{\"all\":[{\"expression\": \"var_exists(&VAR&)\"}]}");
            assertNotNull(error, "the requirement gate runs BEFORE expansion, so the token would"
                    + " be matched literally and the rule would skip on every dataset");
            assertTrue(error.contains("Requirements.Variables.All"), error);
        }


        @Test
        @DisplayName("a token in Any and in None is rejected too")
        void tokenInAnyAndNone() throws IOException
        {
            String any = errorOf(
                    EXPANSION + "\"Requirements\":{\"Variables\":{\"Any\":[\"&VAR&\",\"AESEV\"]}},"
                            + "\"Check\":{\"all\":[{\"expression\": \"var_exists(&VAR&)\"}]}");
            assertNotNull(any);
            assertTrue(any.contains("Requirements.Variables.Any"), any);

            String none = errorOf(
                    EXPANSION + "\"Requirements\":{\"Variables\":{\"None\":[\"&VAR&\"]}},"
                            + "\"Check\":{\"all\":[{\"expression\": \"var_exists(&VAR&)\"}]}");
            assertNotNull(none);
            assertTrue(none.contains("Requirements.Variables.None"), none);
        }


        /**
         * ⚠ R6 no longer scans {@code Scope}: phase 5 removed the property, so the bar cannot reach
         * a token there — but the rule is still rejected, by <b>R1</b>, and for the stronger
         * reason. This pins that the retirement did not open a hole: a token under the old spelling
         * is a load error either way, and the message names the retired field.
         */
        @Test
        @DisplayName("a token under the RETIRED spelling is still rejected — by R1, not R6")
        void tokenUnderTheRetiredSpellingIsStillRejected() throws IOException
        {
            String error = errorOf(
                    EXPANSION + "\"Scope\":{\"Variables\":{\"Include\":[\"&VAR&\"]}},"
                            + "\"Check\":{\"all\":[{\"expression\": \"var_exists(&VAR&)\"}]}");
            assertNotNull(error);
            assertTrue(error.contains("Scope.Variables"), error);
        }


        /**
         * ⚠ R6 was the only gate in this family whose message did not name its rule. {@code
         * loadError} is per-rule, but a package's diagnostics are read together, and an
         * unattributed finding in a multi-rule package is one a reader cannot act on.
         */
        @Test
        @DisplayName("⚠ R6's message names the offending rule, as every sibling gate's does")
        void theMessageNamesTheRule() throws IOException
        {
            String error = errorOf(
                    EXPANSION + "\"Requirements\":{\"Variables\":{\"All\":[\"&VAR&\"]}},"
                            + "\"Check\":{\"all\":[{\"expression\": \"var_exists(&VAR&)\"}]}");
            assertNotNull(error);
            assertTrue(error.startsWith("[TEST-REQ]"), error);
        }
    }

    // ---- R7 — an undeclared Match_Datasets secondary --------------------------


    @Nested
    @DisplayName("R7 — a Match_Datasets secondary absent from Requirements.Datasets")
    class MatchDatasetGap
    {

        private static final String JOIN = "\"Match_Datasets\":[{\"Name\":\"EX\","
                + "\"Keys\":[\"USUBJID\"]}],";

        @Test
        @DisplayName("declaring the secondary closes the gap")
        void declaredIsClean() throws IOException
        {
            Rule rule = load(JOIN + "\"Requirements\":{\"Datasets\":[\"EX\"]}," + CHECK);
            assertNull(rule.getRequirementsGapWarning());
            assertNull(rule.getLoadWarning());
            assertNull(rule.getLoadError());
        }


        @Test
        @DisplayName("an undeclared secondary is recorded")
        void undeclaredIsRecorded() throws IOException
        {
            Rule rule = load(JOIN + CHECK);
            String gap = rule.getRequirementsGapWarning();
            assertNotNull(gap, "the gap must be countable, not invisible");
            assertTrue(gap.contains("EX"), gap);
        }


        @Test
        @DisplayName("⚠ it is NEVER an error, and never on the loadWarning channel")
        void itIsAdvisoryOnly() throws IOException
        {
            Rule rule = load(JOIN + CHECK);
            assertNull(rule.getLoadError(), "ruling Q5: a missing secondary stays a runtime no-op");
            assertNull(rule.getLoadWarning(),
                    "CrossCorpusDerivationTest holds the shipped corpus to zero loadWarnings, and"
                            + " all 923 carriers (247 ids) trip R7 on day one — routing it there"
                            + " would have forced"
                            + " that assertion to be weakened to accommodate a warning it was built"
                            + " to catch");
        }


        @Test
        @DisplayName("a blank secondary name is ignored; a second validation appends")
        // LibraryRuleMapper calls validateEnumFields on its own, so a rule can be validated
        // twice — the channel must accumulate rather than clobber.
        void blankNamesAreIgnoredAndTheChannelAccumulates() throws IOException
        {
            Rule rule = load("\"Match_Datasets\":[{\"Name\":\"EX\",\"Keys\":[\"USUBJID\"]},"
                    + "{\"Name\":\"  \",\"Keys\":[\"USUBJID\"]}]," + CHECK);
            String first = rule.getRequirementsGapWarning();
            assertNotNull(first);
            assertTrue(first.contains("EX"), first);
            assertFalse(first.contains(", ]") || first.contains("[, "),
                    "a blank name is not a gap: " + first);
            RulePackageLoader.validateEnumFields(rule);
            String second = rule.getRequirementsGapWarning();
            assertNotNull(second);
            assertTrue(second.length() > first.length(), "the channel appends: " + second);
        }


        @Test
        @DisplayName("a rule with no join is silent on this channel")
        void noJoinNoGap() throws IOException
        {
            assertNull(load(CHECK).getRequirementsGapWarning());
        }
    }

    // ---- R8 — an authored Precondition (ruling Q3) ----------------------------


    @Nested
    @DisplayName("R8 — Precondition is not an authorable field (ruling Q3)")
    class AuthoredPrecondition
    {

        @Test
        @DisplayName("a rule with no Precondition is the conforming shape — the whole corpus")
        void conforming() throws IOException
        {
            assertNull(errorOf(CHECK));
        }


        @Test
        @DisplayName("an authored Precondition is a load error")
        void authoredIsRejected() throws IOException
        {
            String error = errorOf(
                    "\"Precondition\":{\"all\":[{\"expression\": \"var_exists(\\\"AESEV\\\")\"}]},"
                            + CHECK);
            assertNotNull(error);
            assertTrue(error.contains("'Precondition' is not an authorable field"), error);
            assertTrue(error.contains("Requirements"), error);
        }


        /**
         * ⚠⚠ <b>This is a hand-authored gate test by construction, and it must be read as one.</b>
         * The shipped corpus inlines <em>zero</em> availability-dependent calls —
         * {@code CrossCorpusDerivationTest} asserts {@code getInjectedPreconditionGates() == null}
         * corpus-wide — so no shipped rule can ever exercise this path. A green here proves the
         * ORDERING works; it proves nothing about a shipped rule carrying it
         * ({@code [[hand-authored-gate-tests-are-vacuous]]}).
         *
         * <p>
         * What it does prove is the one thing that could silently break R8: the gate runs from
         * {@code validateOperandSubstitution}, which {@code finishLoad} calls <em>before</em>
         * {@code injectInlineOperationGates}. Wired downstream of the injection it would red every
         * rule the injection exists for — i.e. exactly the rules the mechanism is for. A test on a
         * hand-built {@link Rule} would pass while the shipped path reds, which is why this one
         * goes through {@link RulePackageLoader#loadFromString} end to end.
         * </p>
         */
        @Test
        @DisplayName("a dictionary-gated rule loads end-to-end with ZERO errors — the ordering pin")
        void theInjectedGateIsNotAnAuthoredPrecondition() throws IOException
        {
            Rule rule = load("\"Check\":{\"expression\":"
                    + "\"valid_external_dictionary_value(AEDECOD, dictionary_term_type="
                    + "\\\"PT\\\", external_dictionary_type=\\\"meddra\\\") == false\"}");
            assertNull(rule.getLoadError(),
                    "the loader's own injected availability gate must never trip R8: "
                            + rule.getLoadError());
            assertNotNull(rule.getInjectedPreconditionGates(),
                    "the fixture must actually inline a dictionary call, or this test is vacuous in"
                            + " a second, undocumented way");
            assertNotNull(rule.getPrecondition(),
                    "the injection writes the gate into Precondition — the very field R8 rejects");
        }


        /**
         * ⚠⚠ <b>This test used to be a duplicate whose name was false of its fixture.</b> Its rule
         * body was byte-identical to {@link #authoredIsRejected}'s — no inline operation call, so
         * injection would have injected nothing and "even when injection would run" described
         * nothing. Its only extra assertion, {@code assertFalse(contains("injected"))}, tested a
         * string no gate emits.
         *
         * <p>
         * The scenario it claimed is the one now driven: an authored {@code Precondition} on a rule
         * whose {@code Check} <em>does</em> trigger injection. That is the collision R8's ordering
         * exists to resolve — and it must resolve towards rejection, because R8 runs on the
         * authored document, before {@code injectInlineOperationGates}. It must also stay rejected
         * now that R8's {@code injectedPreconditionGates != null} bypass is gone.
         * </p>
         */
        @Test
        @DisplayName("⭐ an authored Precondition on a rule that DOES trigger injection is still"
                + " rejected")
        void anAuthoredPreconditionIsRejectedEvenWhenInjectionWouldRun() throws IOException
        {
            Rule rule = load(
                    "\"Precondition\":{\"all\":[{\"expression\": \"var_exists(\\\"AESEV\\\")\"}]},\"Check\":{\"expression\":"
                            + "\"valid_external_dictionary_value(AEDECOD, dictionary_term_type="
                            + "\\\"PT\\\", external_dictionary_type=\\\"meddra\\\") == false\"}");
            String error = rule.getLoadError();
            assertNotNull(error, "the authored half must be diagnosed before the loader writes its"
                    + " own gate into the same field");
            assertTrue(error.contains("'Precondition' is not an authorable field"), error);
            assertNull(rule.getInjectedPreconditionGates(),
                    "injectInlineOperationGates returns early on a rule that already carries a"
                            + " loadError — which is why a second finishLoad pass could never see"
                            + " an injection mixed with an authored term, and why the bypass R8"
                            + " used to carry for that case was redundant as well as unreachable");
        }


        /**
         * ⭐⭐ The escape hatch that keeps R8 an <b>authoring</b> gate rather than a corpus gate,
         * driven for the first time.
         *
         * <p>
         * {@code OperationInliner.addLibraryPreconditionGate} bakes exactly this string into a
         * shipped rule <em>offline</em> ({@code OperationInlinerTest} pins the spelling). Such a
         * rule loads with {@code injectedPreconditionGates == null} — this process did not inject
         * it — so {@link RulePackageLoader}'s {@code isAvailabilityGateOnly} is the <b>only</b>
         * thing standing between it and a load error that says "not an authorable field" about a
         * field the engine itself wrote. Nothing exercised that branch before: no corpus rule
         * carries a {@code Precondition} (0 of 14 416), and
         * {@code theInjectedGateIsNotAnAuthoredPrecondition} returns at the earlier
         * {@code precondition == null} condition. Neutering the recogniser to {@code return false}
         * red nothing; it reds this.
         * </p>
         */
        @Test
        @DisplayName("⭐ a machine-shaped availability gate loads clean — the recogniser's true"
                + " branch")
        void anAvailabilityGateOnlyPreconditionIsNotAuthored() throws IOException
        {
            assertNull(
                    errorOf("\"Precondition\":{\"expression\":\"library_available() and"
                            + " available(domain_is_custom())\"}," + CHECK),
                    "this is the exact Precondition OperationInliner.addLibraryPreconditionGate"
                            + " emits offline; rejecting it would red every rule in the first"
                            + " family a regen inlines a library-dependent operation for");
        }


        /**
         * ⚠ The smuggling shape R8 exists for. {@code isAvailabilityGateOnly} requires
         * <em>every</em> AND-term to be a gate call; a relaxation to "any term is a gate" would
         * open a one-token bypass past the whole gate with a green suite.
         */
        @Test
        @DisplayName("⭐ a gate call AND-ed with a value term is still rejected — no one-token"
                + " bypass")
        void aValueTermSmuggledBehindAGateCallIsRejected() throws IOException
        {
            String error = errorOf("\"Precondition\":{\"expression\":\"library_available() and"
                    + " AESEV == \\\"MILD\\\"\"}," + CHECK);
            assertNotNull(error, "prefixing an authored value condition with an availability call"
                    + " must not launder it past R8");
            assertTrue(error.contains("'Precondition' is not an authorable field"), error);
        }


        /**
         * CB2 (CJ-2 B2, PLAN-bugfix-corej-test-strength-findings): the inline-surface validators no
         * longer walk the Precondition — R8 already refuses every Precondition that is not the
         * engine's availability gate, which holds none of the shapes they look for, so their only
         * effect was a second error on a rule R8 rejects. The sensitivity arm: an authored
         * Precondition carrying a typeless dictionary call (the shape
         * {@code collectInlineTypelessDictionaryOps} files) is still rejected — by R8, with exactly
         * one error.
         */
        @Test
        @DisplayName("CB2 — an authored Precondition is rejected by R8 alone, with one error")
        void anAuthoredPreconditionIsDiagnosedOnceByR8() throws IOException
        {
            Rule rule = load("\"Precondition\":{\"expression\":"
                    + "\"valid_external_dictionary_value(AEDECOD, dictionary_term_type="
                    + "\\\"PT\\\", external_dictionary_type=AETERM) == false\"}," + CHECK);
            List<String> errors = rule.getLoadErrors();
            assertEquals(1, errors.size(), "one diagnosis, R8's: " + errors);
            assertTrue(errors.get(0).contains("'Precondition' is not an authorable field"),
                    errors.get(0));
        }
    }

    // ------------------------------------------------------------------
    // R9 — the type suffix (PLAN-variable-type-requirements, rulings D1 / D7)
    // ------------------------------------------------------------------


    @Nested
    @DisplayName("R9 - the :N / :C type suffix")
    class TypeSuffixGate
    {

        @Test
        @DisplayName("a well-formed suffix loads clean in All and Any")
        void wellFormedSuffixesLoad() throws IOException
        {
            assertNull(errorOf("\"Requirements\":{\"Variables\":{\"All\":[\"AESEQ:N\","
                    + "\"AETERM:Char\"]}}," + CHECK));
            assertNull(errorOf("\"Requirements\":{\"Variables\":{\"Any\":[\"AESTDY:N\","
                    + "\"AEENDY:num\"]}}," + CHECK));
        }


        /**
         * ⛔ Ruling D1. {@code None: ["X:N"]} means "no NUMERIC X may be present", which a character
         * X also satisfies — the opposite of how it reads.
         *
         * <p>
         * ⚠ The ruling's first draft justified itself with "None has zero corpus carriers", which
         * is FALSE — 43 {@code rules-src} rules and 221 shipped instances carry the facet. What has
         * zero carriers is the SUFFIX, which is why rejecting it costs nothing.
         * </p>
         */
        @Test
        @DisplayName("a type suffix in None is a load error (D1)")
        void noneRejectsATypeSuffix() throws IOException
        {
            String error = errorOf(
                    "\"Requirements\":{\"Variables\":{\"None\":[\"POOLID:N\"]}}," + CHECK);
            assertNotNull(error);
            assertTrue(error.contains("Requirements.Variables.None"), error);
            assertTrue(error.contains("None does not accept"), error);
            assertNull(errorOf("\"Requirements\":{\"Variables\":{\"None\":[\"POOLID\"]}}," + CHECK),
                    "the untagged entry is untouched");
        }


        @Test
        @DisplayName("a malformed suffix is rejected in any facet, naming the four legal tags")
        void malformedSuffixesAreRejected() throws IOException
        {
            for (String entry : List.of("AESEQ:", "AESEQ:Z", "AESEQ:NN", "AESEQ:Numeric",
                    "AETERM:Character", "A:B:C"))
            {
                String error = errorOf(
                        "\"Requirements\":{\"Variables\":{\"All\":[\"" + entry + "\"]}}," + CHECK);
                assertNotNull(error, entry + " must be rejected");
                assertTrue(error.contains("N, C, Num, Char"),
                        entry + " message must name the legal tags: " + error);
            }
        }


        /**
         * ⚑ A regex entry whose own syntax contains a colon ({@code (?:…)}) is legal and must not
         * be caught by the malformed-suffix arm — without the regex carve-out in
         * {@code ScopeVariableEntry.malformedTypeSuffix} this shape would stop loading.
         */
        @Test
        @DisplayName("a regex containing a colon still loads")
        void aRegexWithAColonIsNotMalformed() throws IOException
        {
            assertNull(errorOf("\"Requirements\":{\"Variables\":{\"All\":"
                    + "[\"/^(?:AE|CM)TERM$/\"]}}," + CHECK));
        }


        /**
         * ⭐ M4, the fold that MUST happen: All × None is "present and absent", a contradiction
         * whatever type is demanded. Unfolded, the suffix makes the two entries different strings
         * and the overlap arm misses it entirely.
         */
        @Test
        @DisplayName("All:[X:N] + None:[X] is still the both-present-and-absent error")
        void theNoneOverlapArmFoldsTheSuffix() throws IOException
        {
            String error = errorOf("\"Requirements\":{\"Variables\":{\"All\":[\"AESEV:N\"],"
                    + "\"None\":[\"AESEV\"]}}," + CHECK);
            assertNotNull(error);
            assertTrue(error.contains("both present and absent"), error);
        }


        /**
         * ⛔⛔ M4, the fold that must NOT happen. The Any × All arm's message is "the Any leg is then
         * already satisfied by the All leg and says nothing" — false here, because {@code AESEV:N}
         * adds a type conjunct {@code AESEV} does not carry. Folding the suffix in this arm would
         * turn a legal rule into a load error under a reason that misdescribes it.
         */
        @Test
        @DisplayName("All:[X] + Any:[[X:N, Y]] is legal - the Any entry says MORE, not nothing")
        void theAnyOverAllArmDoesNotFoldTheSuffix() throws IOException
        {
            assertNull(errorOf("\"Requirements\":{\"Variables\":{\"All\":[\"AESEV\"],"
                    + "\"Any\":[\"AESEV:N\",\"AEOUT\"]}}," + CHECK));
            String error = errorOf("\"Requirements\":{\"Variables\":{\"All\":[\"AESEV\"],"
                    + "\"Any\":[\"AESEV\",\"AEOUT\"]}}," + CHECK);
            assertNotNull(error, "the UNtagged duplicate is still the pre-existing error");
            assertTrue(error.contains("says nothing"), error);
        }


        /**
         * ⛔⛔ Review round 1, finding 2 — the Any × All arm is DIRECTIONAL, and "never fold" only
         * covered one direction. Here the ALL entry is the tagged one: it guarantees AESEV is
         * present AND numeric, so the untagged Any entry is satisfied unconditionally and the arm's
         * own message ("already satisfied by the All leg and says nothing") is literally true.
         * Unfolded, the two strings differ and the package loaded clean — a hole the tag opened in
         * a gate that was closed.
         */
        @Test
        @DisplayName("All:[X:N] + Any:[[X, Y]] IS the says-nothing error - All demands more")
        void anAllTagMakesAnUntaggedAnyEntryRedundant() throws IOException
        {
            String error = errorOf("\"Requirements\":{\"Variables\":{\"All\":[\"AESEV:N\"],"
                    + "\"Any\":[\"AESEV\",\"AEOUT\"]}}," + CHECK);
            assertNotNull(error);
            assertTrue(error.contains("says nothing"), error);
        }


        /**
         * The third direction, which is neither: All demands Numeric and Any demands Character for
         * the same variable. Neither implies the other, so this arm — whose message is about
         * redundancy — must stay silent rather than borrow a reason that does not fit.
         */
        @Test
        @DisplayName("All:[X:N] + Any:[[X:C, Y]] is not THIS arm's error")
        void opposingTagsAreNotARedundancyError() throws IOException
        {
            assertNull(errorOf("\"Requirements\":{\"Variables\":{\"All\":[\"AESEV:N\"],"
                    + "\"Any\":[\"AESEV:C\",\"AEOUT\"]}}," + CHECK));
        }


        /**
         * ⛔ Review round 1, finding 5: the leading/trailing-dot gate tested the RAW entry, so a tag
         * hid a trailing dot from it — {@code AE.:N} ends in {@code N}. It then parsed UNqualified
         * with the variable {@code AE.}, which no dataset carries, so the rule loaded clean and
         * skipped on every dataset. The same mistake as H3, one gate over.
         */
        @Test
        @DisplayName("a trailing dot is still rejected when a type tag follows it")
        void aTrailingDotIsRejectedBehindATag() throws IOException
        {
            String error = errorOf(
                    "\"Requirements\":{\"Variables\":{\"All\":[\"AE.:N\"]}}," + CHECK);
            assertNotNull(error, "AE.:N must not load clean");
            assertTrue(error.contains("must not start or end with '.'"), error);
            assertNotNull(
                    errorOf("\"Requirements\":{\"Variables\":{\"All\":[\".AE:N\"]}}," + CHECK),
                    "and the leading-dot form too");
        }


        /**
         * ⛔⛔ Review round 3's one finding, and it is the shape round 2's OWN finding 4 was about: a
         * fix nothing can catch if it regresses.
         *
         * <p>
         * The D4 cross-group duplicate warning was corrected twice by this plan — round 1 folded
         * the type tag into its identity, round 2 stopped it naming an entry from the wrong group —
         * and <b>neither correction was asserted</b>. The pre-existing test uses an untagged,
         * case-differing pair, and both the old and the new wording satisfy every one of its
         * {@code contains} assertions, so the whole of both hunks could be reverted with the suite
         * still green.
         * </p>
         *
         * <p>
         * This is the discriminating input. It warns <b>only</b> because the fold makes the two
         * spellings one identity, and its message can name both spellings <b>only</b> because of
         * round 2's rewrite. ⚠ The variable is printed through {@code normalizeFacetEntry}, hence
         * upper case — true of the variable, since every consumer of a requirement matches
         * case-blind.
         * </p>
         */
        @Test
        @DisplayName("a cross-group duplicate differing only by TAG warns, and names both spellings")
        void theDuplicateWarningFoldsTheTagAndQuotesBothSpellings() throws IOException
        {
            Rule rule = load("\"Requirements\":{\"Variables\":{\"Any\":"
                    + "[[\"AESEV:N\",\"AEOUT\"],[\"AESEV:C\",\"AEDECOD\"]]}}," + CHECK);
            String warning = rule.getLoadWarning();
            assertNotNull(warning, "the fold is what makes these two entries ONE variable;"
                    + " unfolded they are different strings and nothing warns");
            assertTrue(warning.contains("AESEV"), warning);
            assertTrue(warning.contains("AESEV:N") && warning.contains("AESEV:C"),
                    "both spellings must appear — naming one of them alone is the round 2"
                            + " finding: it attributes an entry to a group that does not hold it: "
                            + warning);
            assertTrue(warning.contains("group 1") && warning.contains("group 2"), warning);
        }


        /**
         * ⭐ Why R9 needs no arm for this shape: the distinctness fold makes {@code ["X:N","X:C"]}
         * ONE entry, so R4's existing D3 arm already rejects it as a degenerate one-column group. A
         * second gate would have shipped with a test that could only pass while the fold was
         * absent.
         */
        @Test
        @DisplayName("Any:[[X:N, X:C]] is R4's one-entry-group error, not a new one")
        void aGroupDifferingOnlyByTypeIsTheDegenerateGroupError() throws IOException
        {
            String error = errorOf("\"Requirements\":{\"Variables\":{\"Any\":"
                    + "[\"AESEV:N\",\"AESEV:C\"]}}," + CHECK);
            assertNotNull(error);
            assertTrue(error.contains("distinct entries"), error);
        }
    }

}
