package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;

import java.util.BitSet;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import net.cumba.corej.core.expr.CheckExpressionParser;
import net.cumba.corej.core.expr.eval.Primitives;
import net.cumba.corej.core.model.CheckCondition;
import net.cumba.corej.core.model.CheckConditionExpression;
import net.cumba.corej.core.model.Outcome;
import net.cumba.corej.core.model.Rule;
import net.cumba.corej.core.model.RuleCore;
import net.cumba.corej.core.model.Sensitivity;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.IDataTableColumn;
import net.cumba.datatable.testkit.MockTable;
import net.cumba.datatable.values.DataValueDouble;
import net.cumba.datatable.values.DataValueMissing;
import net.cumba.datatable.values.DataValueString;
import net.cumba.datatable.values.IDataValue;
import net.cumba.datatable.values.MissingValue;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * EC-87 ({@code PLAN-next-record-value-comparison.md}) — the {@code relation=} kwarg on
 * {@code has_next_corresponding_record}: the §4.3 worked-example table, every row asserted on
 * <b>both</b> arms.
 *
 * <p>
 * ⚠⚠ The default arm is asserted explicitly on every row on purpose: D-2 promises that a rule
 * authoring no {@code relation=} (and one authoring {@code "=="}) behaves exactly as before, and
 * that promise is only tested if the old arm is exercised beside the new one — otherwise the new
 * arm silently becomes the only one. D-1 promises the relation <b>widens</b>: every pair the
 * identity arm accepts, the comparison arm accepts too, and {@code "<="} admits strictly more.
 * </p>
 *
 * <p>
 * The end-to-end tests go through {@code RulePackageLoader.installNativeExpr} and
 * {@code RuleRunner} over a {@link CheckConditionExpression} — the form every shipped rule
 * deserialises to — so the kwarg is proven from the authored text to the finding, not from a
 * hand-built lambda.
 * </p>
 */
class NextRecordRelationTest
{

    // ---------------------------------------------------------------- end-to-end plumbing

    private static Rule rule(String relationKwarg)
    {
        String text = "not has_next_corresponding_record(SJENDTC, SJSTDTC, keep_missings=false, "
                + "by=SJSEQ" + relationKwarg + ", within=USUBJID)";
        CheckCondition check = new CheckConditionExpression(CheckExpressionParser.parse(text),
                text);
        Rule rule = new Rule();
        RuleCore core = new RuleCore();
        core.setId("EC87-" + relationKwarg.replaceAll("[^A-Za-z=<>]", ""));
        rule.setCore(core);
        rule.setCheck(check);
        rule.setSensitivity(Sensitivity.RECORD);
        Outcome outcome = new Outcome();
        outcome.setMessage("m");
        outcome.setOutputVariables(List.of());
        rule.setOutcome(outcome);
        net.cumba.corej.core.RulePackageLoader.installNativeExpr(rule);
        return rule;
    }


    /** Two SJ rows of one subject: row 1 ends {@code end}, row 2 starts {@code nextStart}. */
    private static IDataTable pair(String end, String nextStart)
    {
        return MockTable.of().name("SJ").col("USUBJID", "R-001", "R-001").col("SJSEQ", "1", "2")
                .col("SJSTDTC", "2019-12-01", nextStart).col("SJENDTC", end, "2020-02-01").build();
    }


    private static Set<Long> firedRows(Rule rule, IDataTable table)
    {
        return RuleRunnerCalls.execute(rule, table).getViolations().stream()
                .map(Violation::getRowNumber).collect(Collectors.toSet());
    }

    // ---------------------------------------------------------------- §4.3, rows 1-4 and 8


    /**
     * The §4.3 table on determinate and partial dates, both arms. Column 3 is the shipped behaviour
     * (no kwarg), column 4 is {@code relation="<="}.
     */
    @ParameterizedTest(name = "end {0} / next start {1}: default fires={2}, <= fires={3}")
    @CsvSource(
    {
            // 1: equal — silent on both
            "2020-01-15, 2020-01-15, false, false",
            // 2: the day IMMEDIATELY BEFORE — #129's whole point: fires today, silent under <=
            "2020-01-14, 2020-01-15, true, false",
            // 3: overlap — fires on both
            "2020-01-20, 2020-01-15, true, true",
            // 4: a six-week gap — the honest cost of the ruled <= reading (admitted)
            "2019-12-01, 2020-01-15, true, false",
            // 8: same month-precision value — identity keeps it silent; the hull rule alone would
            // have called 2020-01 <= 2020-01 FALSE, so this row is the D-1 disjunction detector
            "2020-01, 2020-01, false, false",
            // a partial end strictly inside the hull of the next start is not <= it (∀-hull)
            "2020-01, 2020-01-15, true, true",
            // but a partial end whose whole hull precedes the next start is admitted
            "2019-12, 2020-01-15, true, false",
    })
    void workedExampleTableOnBothArms(String end, String nextStart, boolean defaultFires,
            boolean atMostFires)
    {
        IDataTable t = pair(end, nextStart);
        assertEquals(defaultFires ? Set.of(1L) : Set.of(), firedRows(rule(""), t),
                "default arm (no kwarg) — D-2");
        assertEquals(defaultFires ? Set.of(1L) : Set.of(), firedRows(rule(", relation=\"==\""), t),
                "relation=\"==\" must be identical to omitting the kwarg");
        assertEquals(atMostFires ? Set.of(1L) : Set.of(), firedRows(rule(", relation=\"<=\""), t),
                "relation=\"<=\" arm");
        assertTrue(!atMostFires || defaultFires,
                "D-1: the relation may only WIDEN — a pair silent by identity must stay silent");
    }


    @Test
    @DisplayName(">= is the mirror: identity or a strictly LATER end corresponds")
    void atLeastIsTheMirrorRelation()
    {
        Rule atLeast = rule(", relation=\">=\"");
        assertEquals(Set.of(), firedRows(atLeast, pair("2020-01-15", "2020-01-15")), "equal");
        assertEquals(Set.of(), firedRows(atLeast, pair("2020-01-20", "2020-01-15")), "later");
        assertEquals(Set.of(1L), firedRows(atLeast, pair("2020-01-14", "2020-01-15")),
                "earlier fires under >=");
    }


    @Test
    @DisplayName("the current row's bit is set, never the next row's; the last row never fires")
    void findingLandsOnTheCurrentRow()
    {
        IDataTable t = MockTable.of().name("SJ").col("USUBJID", "R-001", "R-001", "R-001")
                .col("SJSEQ", "1", "2", "3")
                .col("SJSTDTC", "2020-01-01", "2020-01-15", "2020-01-25")
                .col("SJENDTC", "2020-01-20", "2020-01-25", "2020-02-01").build();
        assertEquals(Set.of(1L), firedRows(rule(", relation=\"<=\""), t));
        assertEquals(Set.of(1L), firedRows(rule(""), t));
    }

    // ---------------------------------------------------------------- §4.3, rows 5-7 (D-3)


    /**
     * D-3 — missing and blank cells keep today's disposition on both arms: the comparison arm
     * answers {@code false} on them (a missing left cell / a null right operand), so the
     * disjunction falls back to identity, i.e. {@code W38-A1} / Fix #249 exactly.
     */
    @Test
    void missingAndBlankNeighboursKeepTheIdentityDisposition()
    {
        // 5: missing / missing — corresponds (same missing marker)
        IDataTable bothMissing = pair(null, null);
        assertEquals(Set.of(), firedRows(rule(""), bothMissing));
        assertEquals(Set.of(), firedRows(rule(", relation=\"<=\""), bothMissing));
        // 6: missing / value — fires on both arms
        IDataTable missingVsValue = pair(null, "2020-01-15");
        assertEquals(Set.of(1L), firedRows(rule(""), missingVsValue));
        assertEquals(Set.of(1L), firedRows(rule(", relation=\"<=\""), missingVsValue));
        // value / missing — fires on both arms (a null right operand contributes nothing)
        IDataTable valueVsMissing = pair("2020-01-15", null);
        assertEquals(Set.of(1L), firedRows(rule(""), valueVsMissing));
        assertEquals(Set.of(1L), firedRows(rule(", relation=\"<=\""), valueVsMissing));
        // 7: "" / "" — corresponds; if the relation REPLACED identity, "" <= "" would be false
        IDataTable bothBlank = pair("", "");
        assertEquals(Set.of(), firedRows(rule(""), bothBlank));
        assertEquals(Set.of(), firedRows(rule(", relation=\"<=\""), bothBlank));
        // "" / value — fires on both arms
        IDataTable blankVsValue = pair("", "2020-01-15");
        assertEquals(Set.of(1L), firedRows(rule(""), blankVsValue));
        assertEquals(Set.of(1L), firedRows(rule(", relation=\"<=\""), blankVsValue));
    }

    // ---------------------------------------------------------------- SVY OQ9: the arm by kind


    /**
     * Two SJ rows of one subject with a <b>numeric</b> {@code SJENDTC} (row 1 ends {@code end}) and
     * a character {@code SJSTDTC} (row 2 starts {@code nextStart}).
     */
    private static IDataTable numCharPair(@org.jspecify.annotations.Nullable Long end,
            String nextStart)
    {
        return MockTable.of().name("SJ").col("USUBJID", "R-001", "R-001").col("SJSEQ", "1", "2")
                .col("SJSTDTC", "2019-12-01", nextStart).colLong("SJENDTC", end, 99L).build();
    }


    private static RuleExecutionResult result(Rule rule, IDataTable table)
    {
        return RuleRunnerCalls.execute(rule, table);
    }


    /**
     * {@code SVY OQ9} (owner 2026-10-16, "agree to a"): the arm of {@code relation=} is taken from
     * the two operands' <b>declared</b> types, once per run — Num/Num numeric, Char/Char the ISO
     * hull, a mixed pair the rule's ERROR naming both columns. Until then the arm was chosen per
     * cell pair, and a Num current cell beside a parsing Char next cell compared numerically
     * ({@code 5 <= "10"} corresponded, no finding).
     */
    @Test
    @DisplayName("SVY OQ9: a Num/Char operand pair under a comparing relation is the rule's ERROR")
    void aNumericCharacterPairUnderAComparingRelationErrorsTheRule()
    {
        RuleExecutionResult res = result(rule(", relation=\"<=\""), numCharPair(5L, "10"));
        assertEquals(RuleExecutionStatus.ERROR, res.getStatus(),
                "a Num SJENDTC beside a Char SJSTDTC has no common order: " + res.getStatus());
        String msg = String.valueOf(res.getStatusMessage());
        assertTrue(msg.contains("SJENDTC") && msg.contains("SJSTDTC"), msg);
        assertTrue(msg.contains("Num") && msg.contains("Char"), msg);
        // each column with ITS kind (Pack CJ-2 W4: a swapped pair also "contains Num and Char")
        assertTrue(msg.contains("SJENDTC is declared Num and SJSTDTC is declared Char"), msg);
        assertTrue(msg.contains("relation="), "the message names the kwarg that compares: " + msg);
        // the mirror relation is judged the same way
        assertEquals(RuleExecutionStatus.ERROR,
                result(rule(", relation=\">=\""), numCharPair(5L, "10")).getStatus());
    }


    /**
     * B5 T4 / M1: the kind decision — and so the ERROR — exists only for a relation that compares.
     * Without {@code relation=} (or with {@code "=="}) nothing is compared, so a Num/Char pair
     * keeps the identity verdict: {@code 5} and {@code "10"} are not identical, the row fires, and
     * the rule EXECUTES (the three corpus rules without {@code relation=} — {@code CDISC-CG0207},
     * {@code CDISC-SEND-0126}, {@code CDISC-SEND-0353.1} — stay where they are).
     */
    @Test
    void theKindCheckRunsOnlyWhenTheRelationCompares()
    {
        for (String kwarg : List.of("", ", relation=\"==\""))
        {
            RuleExecutionResult res = result(rule(kwarg), numCharPair(5L, "10"));
            assertEquals(RuleExecutionStatus.EXECUTED, res.getStatus(),
                    "`" + kwarg + "`: identity only, no kind decision — " + res.getStatusMessage());
            assertEquals(Set.of(1L), firedRows(rule(kwarg), numCharPair(5L, "10")),
                    "`" + kwarg + "`: 5 and \"10\" are not identical");
        }
    }


    /** Num/Num compares numerically (unchanged); Char/Char numeric-looking text does not move. */
    @Test
    void numericPairsCompareNumericallyAndCharacterTextKeepsTheHull()
    {
        IDataTable numNum = MockTable.of().name("SJ").col("USUBJID", "R-001", "R-001")
                .col("SJSEQ", "1", "2").colLong("SJSTDTC", 1L, 7L).colLong("SJENDTC", 5L, 99L)
                .build();
        assertEquals(Set.of(), firedRows(rule(", relation=\"<=\""), numNum), "5 <= 7 corresponds");
        IDataTable numNumLater = MockTable.of().name("SJ").col("USUBJID", "R-001", "R-001")
                .col("SJSEQ", "1", "2").colLong("SJSTDTC", 1L, 4L).colLong("SJENDTC", 5L, 99L)
                .build();
        assertEquals(Set.of(1L), firedRows(rule(", relation=\"<=\""), numNumLater), "5 > 4 fires");
        assertEquals(RuleExecutionStatus.EXECUTED,
                result(rule(", relation=\"<=\""), numNum).getStatus());
        // ⚑ Labelled NO-MOVE control (B5 pre-go review H1): Char/Char "9" → "10" under "<=" fires
        // both before (the per-cell arm never coerced a Char current cell: mixed verdict) and
        // after (the ISO hull answers false on non-dates) — numeric-looking text in a Char pair
        // is NOT compared as numbers, and never was.
        assertEquals(Set.of(1L), firedRows(rule(", relation=\"<=\""), pair("9", "10")));
    }


    /**
     * B5 T5: an all-blank operand column takes no part in the kind decision — the same provider
     * artefact {@code SVY OQ11} exempts ({@code RowMax}'s precedent): CSV types an all-blank
     * {@code SJENDTC} Char, XLSX Num. The other column's arm is used and no ERROR is raised; every
     * comparison arm answers {@code false} on a blank anyway (D-3), so the verdict is identity's.
     */
    @Test
    void anAllBlankNumericOperandTakesNoPartInTheKindDecision()
    {
        IDataTable blankNum = MockTable.of().name("SJ").col("USUBJID", "R-001", "R-001")
                .col("SJSEQ", "1", "2").col("SJSTDTC", "2019-12-01", "2020-01-15")
                .colLong("SJENDTC", null, null).build();
        RuleExecutionResult res = result(rule(", relation=\"<=\""), blankNum);
        assertEquals(RuleExecutionStatus.EXECUTED, res.getStatus(), res.getStatusMessage());
        assertEquals(Set.of(1L), firedRows(rule(", relation=\"<=\""), blankNum),
                "missing vs value fires on every arm (D-3)");
    }


    /**
     * B5 review ① L1 (PACK H fold): a KINDLESS operand ({@code BOOLEAN}, the shape an all-NA R
     * logical used to arrive as; {@code MISSING}) takes the identity arm outright — T4 and the
     * javadoc say a comparing relation widens a numeric pair or a character pair, and a kindless
     * side is neither. Before the fold the other side's kind chose the arm. The verdict on this
     * data is the identity arm's on both paths (a missing end never corresponds, D-3), so this pins
     * the arm choice as a non-ERROR and the D-3 verdict, not a movement.
     */
    @Test
    void aKindlessOperandTakesTheIdentityArm()
    {
        IDataTable kindless = RealTables.of("SJ").str("USUBJID", "R-001", "R-001")
                .str("SJSEQ", "1", "2").str("SJSTDTC", "2019-12-01", "2020-01-15")
                .typed("SJENDTC", net.cumba.datatable.values.DataValueType.BOOLEAN, null, null)
                .build();
        RuleExecutionResult res = result(rule(", relation=\"<=\""), kindless);
        assertEquals(RuleExecutionStatus.EXECUTED, res.getStatus(), res.getStatusMessage());
        assertEquals(firedRows(rule(""), kindless), firedRows(rule(", relation=\"<=\""), kindless),
                "a kindless pair answers as the identity arm does");
        assertEquals(Set.of(1L), firedRows(rule(", relation=\"<=\""), kindless),
                "missing vs value fires (D-3)");
    }


    /**
     * Pack CJ-2 W5 ({@code numericCorresponds}): on a Num/Num pair a MISSING current or next cell
     * never corresponds under a comparing relation (D-3) — the row fires as on the identity arm.
     */
    @Test
    void aMissingNumericNeighbourNeverCorrespondsUnderAComparingRelation()
    {
        IDataTable missingEnd = MockTable.of().name("SJ").col("USUBJID", "R-001", "R-001")
                .col("SJSEQ", "1", "2").colLong("SJSTDTC", 1L, 7L).colLong("SJENDTC", null, 99L)
                .build();
        assertEquals(Set.of(1L), firedRows(rule(", relation=\"<=\""), missingEnd),
                "a missing end against 7 fires");
        IDataTable missingStart = MockTable.of().name("SJ").col("USUBJID", "R-001", "R-001")
                .col("SJSEQ", "1", "2").colLong("SJSTDTC", 1L, null).colLong("SJENDTC", 5L, 99L)
                .build();
        assertEquals(Set.of(1L), firedRows(rule(", relation=\"<=\""), missingStart),
                "5 against a missing next start fires");
    }


    /**
     * Pack CJ-2 W5 ({@code neighbourRelation}): when BOTH operand columns are all-blank and
     * declared of different kinds, neither takes part in the kind decision (T5), so the relation is
     * the identity arm — the rule executes and answers as without {@code relation=}.
     */
    @Test
    void twoAllBlankOperandsOfDifferentKindsTakeTheIdentityArm()
    {
        IDataTable blank = MockTable.of().name("SJ").col("USUBJID", "R-001", "R-001")
                .col("SJSEQ", "1", "2").col("SJSTDTC", "", "").colLong("SJENDTC", null, null)
                .build();
        RuleExecutionResult res = result(rule(", relation=\"<=\""), blank);
        assertEquals(RuleExecutionStatus.EXECUTED, res.getStatus(), res.getStatusMessage());
        assertEquals(firedRows(rule(""), blank), firedRows(rule(", relation=\"<=\""), blank));
    }

    // ---------------------------------------------------------------- GroupSemantics level


    private static IDataTableColumn cells(IDataValue... cells)
    {
        IDataTableColumn col = mock(IDataTableColumn.class);
        lenient().when(col.getDataValue(anyLong()))
                .thenAnswer(inv -> cells[((Long) inv.getArgument(0)).intValue()]);
        return col;
    }


    private static IDataValue str(String v)
    {
        return new DataValueString(v);
    }


    private static Set<Integer> bits(BitSet bs)
    {
        Set<Integer> out = new HashSet<>();
        bs.stream().forEach(out::add);
        return out;
    }


    /**
     * The per-cell-pair {@code "<="} relation over {@link Primitives#compareCells} — the shape
     * {@code ExprCompiler} built until {@code SVY OQ9} (B5 S9, 2026-10-16), kept here as the pin of
     * the primitive's own D-1 disjunction. The compiler now chooses the arm once per run from the
     * operands' declared kinds ({@code ExprCompiler.neighbourRelation}); the end-to-end tests above
     * pin that.
     */
    private static GroupSemantics.NeighbourRelation atMost()
    {
        return (cur,
                next) -> GroupSemantics.identityCorresponds(cur, next) || Primitives.compareCells(
                        cur, next.isMissingOrInvalid() ? null : next.getValueAsString(), -1, true,
                        false, false);
    }


    /**
     * A neighbour-pair corpus carrying every identity: complete and partial dates, both blank
     * kinds, a numeric pair, a mixed pair.
     */
    private static IDataValue[] corpusCurrent()
    {
        return new IDataValue[]
        {
                str("2020-01-15"), str("2020-01-14"), str("2020-01-20"), str("2020-01"),
                str("2019-12"), str(""), new DataValueMissing(MissingValue.MIS),
                new DataValueMissing(MissingValue.MIS), new DataValueDouble(5.0),
                new DataValueDouble(5.0), str("x")
        };
    }


    private static IDataValue[] corpusNext()
    {
        return new IDataValue[]
        {
                str("2020-01-15"), str("2020-01-15"), str("2020-01-15"), str("2020-01"),
                str("2020-01-15"), str(""), new DataValueMissing(MissingValue.MIS), str(""),
                new DataValueDouble(7.0), new DataValueDouble(4.0), str("x")
        };
    }


    @Test
    @DisplayName("the five-argument overload and the identity relation produce the same bits")
    void identityOverloadReproducesTheShippedResultExactly()
    {
        IDataValue[] cur = corpusCurrent();
        IDataValue[] nxt = corpusNext();
        // Interleave so each corpus pair is a (row i, row i+1) neighbour under its own ordering.
        for (int i = 0; i < cur.length; i++)
        {
            IDataTableColumn name = cells(cur[i], str("unused"));
            IDataTableColumn value = cells(str("unused"), nxt[i]);
            IDataTableColumn order = cells(str("1"), str("2"));
            BitSet five = new BitSet();
            GroupSemanticsCalls.flagNoNextCorrespondingRecord(name, value, order, new int[]
            {
                    0, 1
            }, five);
            BitSet six = new BitSet();
            GroupSemanticsCalls.flagNoNextCorrespondingRecord(name, value, order, new int[]
            {
                    0, 1
            }, six, GroupSemantics::identityCorresponds);
            assertEquals(bits(five), bits(six), "pair " + i + ": D-2 — byte-identical behaviour");
        }
    }


    @Test
    @DisplayName("D-1: the <= relation's accepted set is a STRICT superset of identity's")
    void atMostIsAStrictSupersetOfIdentity()
    {
        IDataValue[] cur = corpusCurrent();
        IDataValue[] nxt = corpusNext();
        Set<Integer> acceptedByIdentity = new HashSet<>();
        Set<Integer> acceptedByAtMost = new HashSet<>();
        for (int i = 0; i < cur.length; i++)
        {
            if (GroupSemantics.identityCorresponds(cur[i], nxt[i]))
            {
                acceptedByIdentity.add(i);
            }
            if (atMost().corresponds(cur[i], nxt[i]))
            {
                acceptedByAtMost.add(i);
            }
        }
        assertTrue(acceptedByAtMost.containsAll(acceptedByIdentity),
                "every pair identity accepts, <= accepts: " + acceptedByIdentity + " vs "
                        + acceptedByAtMost);
        assertTrue(acceptedByAtMost.size() > acceptedByIdentity.size(), "strictly wider");
        // The exact sets, so a drift in either arm is named by pair index.
        assertEquals(Set.of(0, 3, 5, 6, 10), acceptedByIdentity);
        // + 1 (day before), 4 (partial hull wholly before), 8 (numeric 5 <= 7); NOT 2 (overlap),
        // NOT 7 (Missing vs ""), NOT 9 (numeric 5 > 4).
        assertEquals(Set.of(0, 1, 3, 4, 5, 6, 8, 10), acceptedByAtMost);
    }


    @Test
    @DisplayName("D-5: the numeric branch is inherited — a numeric neighbour pair compares numerically")
    void numericPairsTakeTheNumericBranch()
    {
        assertTrue(atMost().corresponds(new DataValueDouble(5.0), new DataValueDouble(7.0)));
        assertTrue(atMost().corresponds(new DataValueDouble(5.0), new DataValueDouble(5.0)));
        assertFalse(atMost().corresponds(new DataValueDouble(5.0), new DataValueDouble(4.0)));
        // D-5: a mixed numeric/ISO pair is malformed data and must stay REPORTED under a relation,
        // exactly as it is under identity (review finding 1: compareCells's "true regardless of
        // direction" is the date_* operators' fire verdict; read as "corresponds" it would have
        // silenced every row of a numeric-typed SJENDTC against a character SJSTDTC). Since SVY
        // OQ9 the compiler never reaches this primitive for a Num/Char COLUMN pair (the rule
        // ERRORs first); the pin stays for the primitive itself.
        assertFalse(atMost().corresponds(new DataValueDouble(5.0), str("2020-01-15")));
        assertFalse(atMost().corresponds(str("2020-01-15"), new DataValueDouble(5.0)));
    }


    /**
     * The compared columns are found at ANY index, the first included (Pack CJ-2 W7, the BOUND rows
     * of {@code compileNextCorrespondingRecord}'s column lookup): the three-row table of
     * {@link #findingLandsOnTheCurrentRow} fires the same row whether the value, the order or the
     * name column stands first.
     */
    @Test
    void theComparedColumnsMayStandFirstInTheTable()
    {
        String[] subject =
        {
                "USUBJID", "R-001", "R-001", "R-001"
        };
        String[] seq =
        {
                "SJSEQ", "1", "2", "3"
        };
        String[] start =
        {
                "SJSTDTC", "2020-01-01", "2020-01-15", "2020-01-25"
        };
        String[] end =
        {
                "SJENDTC", "2020-01-20", "2020-01-25", "2020-02-01"
        };
        Set<Long> expected = firedRows(rule(""), table(subject, seq, start, end));
        assertEquals(Set.of(1L), expected);
        assertEquals(expected, firedRows(rule(""), table(start, subject, seq, end)), "value first");
        assertEquals(expected, firedRows(rule(""), table(seq, subject, start, end)), "order first");
        assertEquals(expected, firedRows(rule(""), table(end, subject, seq, start)), "name first");
    }


    /** An SJ table of the given columns, each given as its name followed by its cells. */
    private static IDataTable table(String[]... columns)
    {
        MockTable t = MockTable.of().name("SJ");
        for (String[] column : columns)
        {
            t.col(column[0], java.util.Arrays.copyOfRange(column, 1, column.length));
        }
        return t.build();
    }
}
