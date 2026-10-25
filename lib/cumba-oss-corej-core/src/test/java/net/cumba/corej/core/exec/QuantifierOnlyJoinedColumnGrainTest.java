package net.cumba.corej.core.exec;

import static net.cumba.corej.core.exec.QualifiedNameFixture.check;
import static net.cumba.corej.core.exec.QualifiedNameFixture.exactInventory;
import static net.cumba.corej.core.exec.QualifiedNameFixture.executed;
import static net.cumba.corej.core.exec.QualifiedNameFixture.loadClean;
import static net.cumba.corej.core.exec.QualifiedNameFixture.outcome;
import static net.cumba.corej.core.exec.QualifiedNameFixture.ruleJson;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import net.cumba.corej.core.model.Rule;
import net.cumba.datatable.IDataTable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * {@code PLAN-corej-engine-gaps-send} G-202, owner ruling GS1 (b) (2026-10-23): the finding grain
 * of a Check that reads a joined column <b>only inside a quantifier</b> is the documented one and
 * stays — a pooled record whose copies differ in that column is reported once per distinct value
 * (register {@code MET #22}: the real row plus the value identity of every reported entry, and the
 * derivation appends every joined column the Check reads, D1). The engine does not carve the
 * quantifier out; the <b>author</b> collapses the record with the {@code !J.X} exclusion
 * ({@code rule-guide/authoring/joins.md}, "Some joined row"). This test pins both halves on the
 * SEND catalog's {@code COREJ-SEND-0953-mixed_matches_none-CL} tables, so a later derivation change
 * that moved either answer reds here and names the idiom it would break
 * ({@code feedback_never_pin_a_bug}: documented behaviour is pinned, never re-pinned to a wish).
 *
 * <p>
 * The shape: {@code CL} is a pooled record ({@code USUBJID} blank, {@code POOLID} set) joined to
 * {@code POOLDEF} on {@code [POOLID]} and through it to {@code DM} on {@code [POOLDEF.USUBJID]} —
 * one evaluation row per pool member. {@code all(joined(…))} asks whether {@code CLDY} agrees with
 * <em>no</em> member's study day ({@code JoinedRowFold}: folded per record, the answer mapped back
 * onto every copy).
 * </p>
 */
class QuantifierOnlyJoinedColumnGrainTest
{

    /**
     * The 0953 joins with the key declaration the authoring gate demands (joins.md, "Declare the
     * key"); hand-authored because {@code KeyedJoinFixtures.declared} does not derive a qualified
     * chained key.
     */
    private static final String MATCHES = "\"Requirements\":{\"Variables\":{"
            + "\"All\":[\"POOLID\",\"POOLDEF.USUBJID\"],"
            + "\"All_Or_None\":[[\"POOLID\",\"POOLDEF.POOLID\"],[\"POOLDEF.USUBJID\",\"DM.USUBJID\"]]}},"
            + "\"Match_Datasets\":["
            + "{\"Name\":\"POOLDEF\",\"Keys\":[\"POOLID\"],\"Join_Type\":\"inner\"},"
            + "{\"Name\":\"DM\",\"Keys\":[\"POOLDEF.USUBJID\"],\"Join_Type\":\"inner\"}]";

    /** The 0953 Check: the member column {@code DM.RFSTDTC} is read only inside the quantifier. */
    private static final String CHECK = "not empty(POOLID) and not empty(CLDY)"
            + " and is_complete_date_part(CLDTC)"
            + " and all(joined(is_complete_date_part(DM.RFSTDTC) and CLDY != dy(CLDTC, DM.RFSTDTC)))";

    /** The quantifier alone — the shape the fallback inference (Fix #15) derives from. */
    private static final String QUANTIFIER_ONLY_CHECK = "all(joined(is_complete_date_part(DM.RFSTDTC)"
            + " and CLDY != dy(CLDTC, DM.RFSTDTC)))";

    private static Rule rule(String expression, String... out)
    {
        return loadClean(ruleJson("Record", MATCHES + "," + check(expression) + "," + outcome(out))
                .replace("T-QNU", "T-G202"), false);
    }


    /** One pooled CL record: CLDY 9 on 2003-01-20 — agrees with no member below (7 / 6). */
    private static IDataTable cl()
    {
        return RealTables.of("CL").str("STUDYID", "ABC1").str("DOMAIN", "CL").str("USUBJID", "")
                .str("POOLID", "CAGE1").lng("CLSEQ", 1L).str("CLDTC", "2003-01-20T15:44:42")
                .lng("CLDY", 9L).build();
    }


    private static IDataTable pooldef()
    {
        return RealTables.of("POOLDEF").str("STUDYID", "ABC1", "ABC1")
                .str("POOLID", "CAGE1", "CAGE1").str("USUBJID", "ABC1-1001", "ABC1-1002").build();
    }


    /** Two members whose reference dates differ: study days 7 and 6 for 2003-01-20. */
    private static IDataTable dmMixed()
    {
        return RealTables.of("DM").str("STUDYID", "ABC1", "ABC1").str("DOMAIN", "DM", "DM")
                .str("USUBJID", "ABC1-1001", "ABC1-1002").str("RFSTDTC", "2003-01-14", "2003-01-15")
                .build();
    }


    /** Two members sharing one reference date: study day 7 for both. */
    private static IDataTable dmShared()
    {
        return RealTables.of("DM").str("STUDYID", "ABC1", "ABC1").str("DOMAIN", "DM", "DM")
                .str("USUBJID", "ABC1-1001", "ABC1-1002").str("RFSTDTC", "2003-01-14", "2003-01-14")
                .build();
    }


    private static RuleExecutionResult run(Rule rule, IDataTable dm)
    {
        IDataTable cl = cl();
        return executed(rule, cl, exactInventory(cl, pooldef(), dm));
    }


    private static Set<String> reported(RuleExecutionResult r, String key)
    {
        Set<String> out = new TreeSet<>();
        for (Map<String, String> v : QualifiedNameFixture.values(r))
        {
            out.add(String.valueOf(v.get(key)));
        }
        return out;
    }


    @Test
    @DisplayName("no exclusion: one finding per distinct member value (MET #22, the documented grain)")
    void withoutTheExclusionTheRecordIsReportedOncePerDistinctMemberValue()
    {
        // An authored include list does not collapse the copies: the derivation appends the joined
        // column the Check reads (D1), and the two copies differ in it.
        RuleExecutionResult r = run(rule(CHECK, "CLDY"), dmMixed());
        assertEquals(2, r.getViolationCount(), QualifiedNameFixture.values(r).toString());
        assertEquals(Set.of("2003-01-14", "2003-01-15"), reported(r, "DM.RFSTDTC"),
                "each copy reports its own member's RFSTDTC");
    }


    @Test
    @DisplayName("!DM.RFSTDTC authored: the record is one finding (the GS1 (b) idiom)")
    void withTheExclusionTheRecordIsOneFinding()
    {
        RuleExecutionResult r = run(rule(CHECK, "CLDY", "!DM.RFSTDTC"), dmMixed());
        assertEquals(1, r.getViolationCount(), QualifiedNameFixture.values(r).toString());
        assertEquals(Set.of("null"), reported(r, "DM.RFSTDTC"),
                "the excluded member column is not reported");
        assertEquals(List.of(1L), QualifiedNameFixture.rows(r), "the one pooled record");
    }


    @Test
    @DisplayName("members sharing one RFSTDTC: one finding without any exclusion")
    void aSharedMemberValueCollapsesByItself()
    {
        // The copies agree in every reported value, so FindingIdentity folds them (MET #22).
        RuleExecutionResult r = run(rule(CHECK, "CLDY"), dmShared());
        assertEquals(1, r.getViolationCount(), QualifiedNameFixture.values(r).toString());
        assertEquals(Set.of("2003-01-14"), reported(r, "DM.RFSTDTC"));
    }


    @Test
    @DisplayName("a quantifier-only Check with only !DM.RFSTDTC authored: the fallback inference honours the exclusion")
    void theFallbackInferenceHonoursAnAuthoredExclusion()
    {
        // With no include entry the output list is inferred at run time (Fix #15); the stored
        // exclusion set (Rule#excludedOutputVariables) must subtract the member column there too,
        // else the idiom would silently stop working for the simplest authoring of the shape.
        RuleExecutionResult r = run(rule(QUANTIFIER_ONLY_CHECK, "!DM.RFSTDTC"), dmMixed());
        assertEquals(1, r.getViolationCount(), QualifiedNameFixture.values(r).toString());
        assertEquals(Set.of("null"), reported(r, "DM.RFSTDTC"));
    }
}
