package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import net.cumba.corej.core.expr.eval.ColumnTypeGate;
import net.cumba.corej.core.model.MatchDataset;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.testkit.MockTable;
import net.cumba.datatable.values.DataValueType;
import net.cumba.datatable.values.MissingValue;
import org.junit.jupiter.api.Test;

/**
 * ⭐⭐ {@code D4} — is a character {@code "5"} the same join key as a numeric {@code 5}?
 *
 * <p>
 * Owner, 2026-09-22: <i>"I take B 'typed identity everywhere' as default but with optional C
 * 'declared coercion' to overrule … {@code Join_As_String: true} is agreed."</i> and <i>"B as I
 * read it means a rule errors out if the types do not match. The author should add
 * {@code Requirements.Variables.All} and express the typed requirements to avoid the error. I do
 * not want a silent mismatch."</i>
 * </p>
 *
 * <p>
 * ⛔⛔ <b>Before this change the answer was neither yes nor no — it was ASYMMETRIC PARTIAL
 * MATCHING.</b> {@code tuple()} put the <em>rendered</em> {@code KeyPart} in the key, so a
 * character {@code "5"} joined a numeric {@code 5} while {@code "05"}, {@code "5.0"} and
 * {@code " 5"} did not: whether a subject's records joined depended on the <b>spelling</b> of a
 * value whose type was already wrong. The corpus scenario
 * {@code PMDA-AD0258-d4_key_type_divergence_char_vs_num-ADAE.cdt} is its end-to-end twin, and
 * {@link #joinAsStringOverridesTheTypeCheckAndComparesTheRenderedForm} is the unit pin on the
 * spelling behaviour the flag deliberately preserves.
 * </p>
 */
class JoinKeyTypeIdentityTest
{

    private static final String AE = "AE";

    private static final String USUBJID = "USUBJID";

    private static final String AESEQ = "AESEQ";

    private static MatchDataset md(String name, List<String> keys)
    {
        MatchDataset m = new MatchDataset();
        m.setName(name);
        m.setKeys(keys);
        m.setJoinType("left");
        return m;
    }


    private static MatchDataset bind(String json)
    {
        try
        {
            return new ObjectMapper().readValue(json, MatchDataset.class);
        }
        catch (Exception ex)
        {
            throw new IllegalStateException(ex);
        }
    }


    private static MergedEvaluation.Built expand(IDataTable primary, IDataTable ae,
            MatchDataset entry)
    {
        MergedEvaluation.Built exp = ExecCalls.expand(primary, List.of(entry),
                Map.of("ADAE", primary, AE, ae)::get, "R-TEST");
        assertNotNull(exp, "the entry under test must be expandable");
        return exp;
    }


    private static List<String> matched(MergedEvaluation.Built exp, String col)
    {
        IDataTable t = exp.table();
        JoinLookup lk = exp.lookups().get(AE);
        List<String> out = new ArrayList<>();
        for (long i = 0; i < t.getRowCount(); i++)
        {
            out.add(String.valueOf(lk.lookupValue(t, i, col, false).getValueAsString()));
        }
        return out;
    }


    /** A character key against a numeric one: {@code D4-R1}/{@code D4-R2} — the rule ERRORS. */
    @Test
    void aCharacterKeyAgainstANumericKeyErrorsTheRule()
    {
        IDataTable adae = MockTable.of().col(USUBJID, "P1").col(AESEQ, "1").name("ADAE").build();
        IDataTable ae = MockTable.of().col(USUBJID, "P1").colLong(AESEQ, 1L).name(AE).build();
        JoinKeyTypeMismatchException ex = assertThrows(JoinKeyTypeMismatchException.class,
                () -> expand(adae, ae, md(AE, List.of(USUBJID, AESEQ))),
                "D4-R2: Char AESEQ against Num AESEQ must ERROR, not silently match on the rendered"
                        + " form and not silently match nothing");
        String msg = String.valueOf(ex.getMessage());
        assertTrue(msg.contains(AESEQ), "the message must name the offending key: " + msg);
        assertTrue(msg.contains("Character") && msg.contains("Numeric"),
                "the message must name BOTH kinds so the author knows which side to fix: " + msg);
        assertFalse(msg.contains("its joined column"),
                "⚠ for a SAME-NAMED key the joined column must not be spelled out again — "
                        + "\"AESEQ is Character ... and AESEQ is Numeric\" reads as a typo. That "
                        + "clause is for the sided shape only; was: " + msg);
    }


    /**
     * ⭐⭐ The error names <b>both</b> remedies, and the {@code Requirements} one is
     * <b>two-sided</b>.
     *
     * <p>
     * ⛔ This is the plan's review finding H4 pinned as a test. A qualified
     * {@code Requirements.Variables} entry is decided against the <em>foreign</em> dataset only, so
     * {@code "AE.AESEQ:N"} alone is <b>satisfied</b> on this very shape — the rule would not skip
     * and would error anyway. An error message advertising a remedy that does not work is worse
     * than one that advertises none.
     * </p>
     */
    @Test
    void theErrorNamesBothRemediesAndTheTwoSidedRequirementsSpelling()
    {
        IDataTable adae = MockTable.of().col(USUBJID, "P1").col(AESEQ, "1").name("ADAE").build();
        IDataTable ae = MockTable.of().col(USUBJID, "P1").colLong(AESEQ, 1L).name(AE).build();
        String msg = String.valueOf(assertThrows(JoinKeyTypeMismatchException.class,
                () -> expand(adae, ae, md(AE, List.of(USUBJID, AESEQ)))).getMessage());
        assertTrue(msg.contains("\"AESEQ:N\""),
                "the PRIMARY side's tag must be named — a one-sided declaration does not skip: "
                        + msg);
        assertTrue(msg.contains("not the one this study has"),
                "⛔⛔ the message must NOT advise declaring the OBSERVED types. On this very shape"
                        + " the primary is Char, so an \"AESEQ:C\" tag would be SATISFIED, the"
                        + " rule would not skip, and it would error again — advice that sends the"
                        + " author in a circle. Caught by reading the message the engine actually"
                        + " produced, not the one the plan described; was: " + msg);
        assertTrue(msg.contains("\"AE.AESEQ:N\""),
                "the JOINED side's tag must be named too: " + msg);
        assertTrue(msg.contains("Join_As_String"), "the other remedy must be named: " + msg);
    }


    /**
     * {@code SVY OQ11} (owner 2026-10-16, (b)): a key column with no value in any row — every cell
     * missing or {@code ""} — is exempt from the D4 kind check on the keyed-join path too: its type
     * is the provider's guess (CSV Char, XLSX Num), not a property of the data. A populated
     * Char/Num pair still ERRORs ({@link #aCharacterKeyAgainstANumericKeyErrorsTheRule}).
     */
    @Test
    void anAllBlankKeyColumnIsExemptFromTheTypeCheck()
    {
        IDataTable blankCharAdae = MockTable.of().col(USUBJID, "P1", "P2").col(AESEQ, "", "")
                .name("ADAE").build();
        IDataTable ae = MockTable.of().col(USUBJID, "P1").colLong(AESEQ, 1L).col("AETERM", "HA")
                .name(AE).build();
        MergedEvaluation.Built exp = assertDoesNotThrow(
                () -> expand(blankCharAdae, ae, md(AE, List.of(USUBJID, AESEQ))),
                "an all-blank Char AESEQ beside a Num AESEQ has no kind to disagree with");
        assertEquals(2, exp.table().getRowCount(), "every primary row is kept (left join)");
        // the mirror: an all-blank NUMERIC partner key beside a populated Char primary key
        IDataTable adae = MockTable.of().col(USUBJID, "P1").col(AESEQ, "1").name("ADAE").build();
        IDataTable blankNumAe = MockTable.of().col(USUBJID, "P1").colLong(AESEQ, (Long) null)
                .col("AETERM", "HA").name(AE).build();
        assertDoesNotThrow(() -> expand(adae, blankNumAe, md(AE, List.of(USUBJID, AESEQ))));
    }


    /** Same kinds on both sides: untouched, and still joins. */
    @Test
    void twoNumericKeysStillJoin()
    {
        IDataTable adae = MockTable.of().col(USUBJID, "P1").colLong(AESEQ, 1L).name("ADAE").build();
        IDataTable ae = MockTable.of().col(USUBJID, "P1").colLong(AESEQ, 1L).col("AETERM", "HA")
                .name(AE).build();
        var exp = expand(adae, ae, md(AE, List.of(USUBJID, AESEQ)));
        assertNotNull(exp, "one keyed entry is expandable");
        assertEquals(List.of("HA"), matched(exp, "AETERM"),
                "same-typed keys must keep joining exactly as before D4");
    }


    /**
     * ⭐ {@code D4-R3} — {@code Join_As_String: true} is the author's override, and it restores the
     * pre-D4 rendered comparison for that entry: {@code "1"} joins {@code 1}, {@code "05"} does
     * not.
     */
    @Test
    void joinAsStringOverridesTheTypeCheckAndComparesTheRenderedForm()
    {
        IDataTable adae = MockTable.of().col(USUBJID, "P1", "P1").col(AESEQ, "1", "05").name("ADAE")
                .build();
        IDataTable ae = MockTable.of().col(USUBJID, "P1").colLong(AESEQ, 1L).col("AETERM", "HA")
                .name(AE).build();
        MatchDataset entry = bind("{\"Name\":\"AE\",\"Keys\":[\"USUBJID\",\"AESEQ\"],"
                + "\"Join_Type\":\"left\",\"Join_As_String\":true}");
        assertTrue(entry.joinKeysAsString(), "the flag must bind");
        var exp = expand(adae, ae, entry);
        assertNotNull(exp, "the flagged entry is still expandable");
        assertEquals(List.of("HA", ""), matched(exp, "AETERM"),
                "D4-R3: \"1\" renders \"1\" and joins the numeric 1; \"05\" renders \"05\" and does"
                        + " not. Two blanks would mean the flag did not reach tuple(); two HAs would"
                        + " mean it coerced numerically, which D4-R6 forbids");
    }


    /**
     * ⛔⛔ {@code D4-R5} — a {@code Child:true} entry is EXCLUDED, and this is the case that would
     * break eleven shipped rules in five files if the exclusion ever leaked.
     */
    @Test
    void aChildEntryIsExcludedFromTheTypeCheck()
    {
        IDataTable suppae = MockTable.of().col(USUBJID, "P1").col("IDVAR", AESEQ)
                .col("IDVARVAL", "1").name("SUPPAE").build();
        IDataTable ae = MockTable.of().col(USUBJID, "P1").colLong(AESEQ, 1L).name(AE).build();
        MatchDataset entry = md(AE, List.of(USUBJID, AESEQ));
        entry.setChild(Boolean.TRUE);
        assertTrue(JoinKeyTypes.excludedFromKeyTypeCheck(entry),
                "a Child:true entry must be excluded");
        assertNull(
                ExecCalls.expand(suppae, List.of(entry), Map.of("SUPPAE", suppae, AE, ae)::get,
                        "R-TEST"),
                "an excluded entry is not expandable at all, so keySpec -- where the D4 check lives"
                        + " -- never sees it. THIS is what keeps JKM R6 intact");
    }


    /** {@code D4-R5} — every clause of the exclusion, including the one a transcription dropped. */
    @Test
    void theExclusionPredicateCoversAllFiveClauses()
    {
        MatchDataset unnamed = new MatchDataset();
        unnamed.setKeys(List.of(USUBJID));
        assertTrue(JoinKeyTypes.excludedFromKeyTypeCheck(unnamed),
                "name == null -- the clause this plan's own hand transcription dropped");
        MatchDataset child = md(AE, List.of(USUBJID));
        child.setChild(Boolean.TRUE);
        assertTrue(JoinKeyTypes.excludedFromKeyTypeCheck(child), "Child:true");
        assertTrue(JoinKeyTypes.excludedFromKeyTypeCheck(md("RELREC", List.of(USUBJID))), "RELREC");
        assertTrue(JoinKeyTypes.excludedFromKeyTypeCheck(md("relrec", List.of(USUBJID))),
                "RELREC is matched case-insensitively");
        assertTrue(JoinKeyTypes.excludedFromKeyTypeCheck(md("SUPP--", List.of(USUBJID))), "SUPP--");
        assertTrue(JoinKeyTypes.excludedFromKeyTypeCheck(md("SUPPAE", List.of(USUBJID))), "SUPP*");
        assertTrue(JoinKeyTypes.excludedFromKeyTypeCheck(md("SQAPAE", List.of(USUBJID))), "SQ*");
        assertFalse(JoinKeyTypes.excludedFromKeyTypeCheck(md(AE, List.of(USUBJID))),
                "a plain named entry is NOT excluded -- without this the whole check is vacuous");
    }


    /**
     * ⭐⭐ The permanent guard for the routing invariant proven in phase 1 of
     * {@code PLAN-join-key-type-identity}.
     *
     * <p>
     * ⛔ The merged view runs the D4 check ({@code KeyGates}) on exactly the entries
     * {@link JoinKeyTypes#governedByKeyTypeCheck} admits, and types every other keyed part as
     * unchecked ({@code MergedEvaluation.keyedSpecs}); the loader's guards ask
     * {@link JoinKeyTypes#excludedFromKeyTypeCheck}. If the two predicates ever diverge, the check
     * silently stops covering part of the corpus — so they are asserted to be the same predicate
     * here rather than trusted to stay in step. (Until W6 of {@code PLAN-merged-evaluation-table}
     * the first was the retired expander's {@code expandableEntries}.)
     * </p>
     */
    @Test
    void everyKeyedEntryIsEitherExpandableOrExcluded()
    {
        List<MatchDataset> shapes = new ArrayList<>();
        shapes.add(md(AE, List.of(USUBJID)));
        shapes.add(md("RELREC", List.of(USUBJID)));
        shapes.add(md("SUPP--", List.of(USUBJID)));
        shapes.add(md("SQAPAE", List.of(USUBJID)));
        MatchDataset child = md("CO", List.of(USUBJID));
        child.setChild(Boolean.TRUE);
        shapes.add(child);
        MatchDataset unnamed = new MatchDataset();
        unnamed.setKeys(List.of(USUBJID));
        shapes.add(unnamed);
        int expandable = 0;
        for (MatchDataset shape : shapes)
        {
            boolean excluded = JoinKeyTypes.excludedFromKeyTypeCheck(shape);
            boolean isExpandable = JoinKeyTypes.governedByKeyTypeCheck(shape);
            assertEquals(!excluded, isExpandable, "the two predicates must be the same predicate;"
                    + " they disagreed on " + shape.getName());
            if (isExpandable)
            {
                expandable++;
            }
        }
        assertEquals(1, expandable,
                "exactly the plain named entry is expandable -- a 0 here would mean the population"
                        + " is degenerate and the assertion above proves nothing");
    }


    /**
     * ⭐⭐ {@code D4-R6a} — an unclassified kind is NOT a mismatch, and that arm is load-bearing.
     *
     * <p>
     * ⚠⚠ D4-R6a covers the kindless types — {@code BOOLEAN}, and the {@code MISSING} the engine
     * publishes for an absent joined column ({@code JoinLookup.declaredTypeOf}). (The
     * all-{@code NA} {@code .rds} key column, which used to arrive as {@code BOOLEAN}, loads as
     * Char since ECT U3 and is exempted by {@code SVY OQ11}'s blank check —
     * {@link #anAllNaCharacterKeyColumnIsExempt}.) Were {@code null} treated as a mismatch, a
     * kindless key would ERROR on every keyed rule.
     * </p>
     */
    @Test
    void anUnclassifiedColumnKindIsNotAMismatch()
    {
        assertNull(ColumnTypeGate.kindOf(DataValueType.BOOLEAN),
                "BOOLEAN must stay unclassified -- D4-R6a covers the kindless types (the .rds"
                        + " all-NA shape is Char since ECT U3 and takes OQ11's blank check)");
        assertNull(ColumnTypeGate.kindOf(DataValueType.MISSING),
                "MISSING must stay unclassified -- the engine publishes it for an absent joined"
                        + " column");
        assertNotNull(ColumnTypeGate.kindOf(DataValueType.STRING), "STRING is classified");
        assertNotNull(ColumnTypeGate.kindOf(DataValueType.LONG), "LONG is classified");
        assertNotNull(ColumnTypeGate.kindOf(DataValueType.DOUBLE), "DOUBLE is classified");
    }


    /**
     * ⭐⭐ §4.5 — the SECOND behaviour change, and it is not about types at all.
     *
     * <p>
     * {@code tuple()} used to render every key part through {@code reportingForm()}, which cleans a
     * double to <b>12 significant digits</b>. Two {@code Num} keys differing only at the 13th
     * therefore used to join. Dropping the rendering makes {@code PresentNumber} compare exactly,
     * so they no longer do — with no type divergence anywhere in sight. The corpus twin is
     * {@code CDISC-CG0033-d4_numeric_key_13_significant_digits-LB.cdt}.
     * </p>
     */
    @Test
    void twoNumericKeysDifferingBeyondTwelveSignificantDigitsNoLongerJoin()
    {
        IDataTable adae = MockTable.of().col(USUBJID, "P1").colDouble(AESEQ, 99.0000000000001)
                .name("ADAE").build();
        IDataTable ae = MockTable.of().col(USUBJID, "P1").colDouble(AESEQ, 99.0000000000002)
                .col("AETERM", "HA").name(AE).build();
        var exp = expand(adae, ae, md(AE, List.of(USUBJID, AESEQ)));
        assertNotNull(exp, "same-typed keys stay expandable");
        assertEquals(List.of(""), matched(exp, "AETERM"),
                "after the reportingForm() drop the two doubles are distinct keys. 'HA' would mean"
                        + " the 12-significant-digit rendering is still deciding the join");
        MatchDataset flagged = bind("{\"Name\":\"AE\",\"Keys\":[\"USUBJID\",\"AESEQ\"],"
                + "\"Join_Type\":\"left\",\"Join_As_String\":true}");
        assertEquals(List.of("HA"), matched(expand(adae, ae, flagged), "AETERM"),
                "and Join_As_String RESTORES the 12-digit behaviour for an entry that asks for it");
    }


    /** {@code Join_As_String} binds strictly: the quoted strings are rejected, not coerced. */
    @Test
    void joinAsStringIsRejectedUnlessItIsAnActualBoolean()
    {
        assertTrue(bind("{\"Name\":\"AE\",\"Join_As_String\":true}").joinKeysAsString(),
                "an unquoted true enables it");
        assertFalse(bind("{\"Name\":\"AE\",\"Join_As_String\":false}").joinKeysAsString(),
                "an unquoted false disables it");
        assertFalse(bind("{\"Name\":\"AE\"}").joinKeysAsString(),
                "absent means false -- D4-R1, typed identity is the default");
        assertFalse(bind("{\"Name\":\"AE\"}").hasMalformedJoinAsString(),
                "absent is legal, not malformed");
        MatchDataset quoted = bind("{\"Name\":\"AE\",\"Join_As_String\":\"true\"}");
        assertTrue(quoted.hasMalformedJoinAsString(),
                "⛔ the STRING \"true\" must be REJECTED, not coerced: Jackson would otherwise"
                        + " accept it silently and the author would never learn the spelling is"
                        + " wrong");
        assertFalse(quoted.joinKeysAsString(),
                "and a malformed value must not take effect in the meantime");
        assertTrue(bind("{\"Name\":\"AE\",\"Join_As_String\":1}").hasMalformedJoinAsString(),
                "a number is malformed too");
    }


    /**
     * ⭐⭐ {@code D4-R6a} reaching {@code keySpec} — the arm that protects a kindless key column
     * ({@code BOOLEAN}, {@code MISSING}).
     *
     * <p>
     * ⛔ {@link #anUnclassifiedColumnKindIsNotAMismatch} asserts only what {@code kindOf} answers;
     * it never runs a join, so deleting the two {@code != null} guards in {@code keySpec} leaves it
     * green. <b>This</b> test kills that mutant: a {@code BOOLEAN} key column against a
     * {@code Char} one must NOT throw.
     * </p>
     */
    @Test
    void aKeyColumnWhoseKindIsUnclassifiedDoesNotError()
    {
        IDataTable adae = MockTable.of().col(USUBJID, "P1").col(AESEQ, "1").name("ADAE").build();
        // A BOOLEAN key column is kindless; MockTable cannot declare one (and its metadata is
        // real since T1, so it is no longer re-stubbed): a real table declares it.
        // kindOf(BOOLEAN) is null -> not gated (D4-R6a).
        IDataTable ae = RealTables.of(AE).str(USUBJID, "P1")
                .typed(AESEQ, DataValueType.BOOLEAN, (Object) null).str("AETERM", "HA").build();
        assertEquals(DataValueType.BOOLEAN,
                ae.getMetaData().getColumn(ae.getMetaData().getColumnIndex(AESEQ)).getType(),
                "the fixture really declares the unclassified kind");
        assertDoesNotThrow(() -> expand(adae, ae, md(AE, List.of(USUBJID, AESEQ))),
                "D4-R6a: an unclassified kind is NOT a mismatch — a kindless key column must"
                        + " never ERROR a keyed rule");
    }


    /**
     * The real {@code .rds} shape after ECT U3: an all-{@code NA} R column loads as <b>Char</b>
     * whose every cell is {@link MissingValue#NA} — no longer {@code BOOLEAN}, so {@code D4-R6a}
     * does not reach it; {@code SVY OQ11}'s blank check does (B5 S11). Beside a Num partner key it
     * must not ERROR.
     */
    @Test
    void anAllNaCharacterKeyColumnIsExempt()
    {
        IDataTable adae = RealTables.of("ADAE").str(USUBJID, "P1", "P2")
                .typed(AESEQ, DataValueType.STRING, MissingValue.NA, MissingValue.NA).build();
        assertEquals(DataValueType.STRING,
                adae.getMetaData().getColumn(adae.getMetaData().getColumnIndex(AESEQ)).getType(),
                "the fixture declares the post-ECT Char shape");
        IDataTable ae = MockTable.of().col(USUBJID, "P1").colLong(AESEQ, 1L).col("AETERM", "HA")
                .name(AE).build();
        assertDoesNotThrow(() -> expand(adae, ae, md(AE, List.of(USUBJID, AESEQ))),
                "an all-NA Char key column has no type of its own (SVY OQ11)");
    }


    /**
     * ⭐ The absent-on-one-side arm reaching {@code keySpec}: there is only ONE type, so a mismatch
     * is not expressible and {@code JKM R7}'s default stands.
     */
    @Test
    void aKeyColumnAbsentOnOneSideDoesNotError()
    {
        IDataTable adae = MockTable.of().col(USUBJID, "P1").col(AESEQ, "1").name("ADAE").build();
        IDataTable ae = MockTable.of().col(USUBJID, "P1").col("AETERM", "HA").name(AE).build();
        assertDoesNotThrow(() -> expand(adae, ae, md(AE, List.of(USUBJID, AESEQ))),
                "AESEQ is absent on the joined side, so only the primary declares a type and there"
                        + " is nothing to disagree with. A throw here would break JKM R7");
    }


    /**
     * ⭐⭐ Sided keys — the review's H1, and it cut both ways.
     *
     * <p>
     * ⛔ Before 2026-09-22 {@code keySpec} resolved <b>both</b> sides from {@code md.getKeys()},
     * which is the <b>left</b> list. For a sided entry that meant the child was joined on a column
     * the entry never named — and D4's check then compared that wrong column's type. Here
     * {@code SV} carries a decoy {@code VISITNUM} of the opposite kind: the old code would throw a
     * mismatch naming a column that is not a key of this entry, on data that joins correctly.
     * </p>
     */
    @Test
    void aSidedEntryResolvesTheJoinedSideFromItsRightHandName()
    {
        IDataTable lb = MockTable.of().col(USUBJID, "P1").colLong("VISITNUM", 1L).name("ADAE")
                .build();
        IDataTable sv = MockTable.of().col(USUBJID, "P1").colLong("VISIT_N", 1L)
                .col("VISITNUM", "decoy").col("AETERM", "HA").name(AE).build();
        MatchDataset sided = bind("{\"Name\":\"AE\",\"Keys\":[\"USUBJID\","
                + "{\"left\":\"VISITNUM\",\"right\":\"VISIT_N\"}],\"Join_Type\":\"left\"}");
        assertTrue(sided.hasSidedKeys(), "the fixture must actually be sided");
        var exp = expand(lb, sv, sided);
        assertEquals(List.of("HA"), matched(exp, "AETERM"),
                "the joined side must be keyed on VISIT_N (Num, matches) — not on the decoy"
                        + " VISITNUM (Char). A JoinKeyTypeMismatchException here is the pre-fix"
                        + " behaviour: a false ERROR naming a column this entry never joined on");
    }

}
