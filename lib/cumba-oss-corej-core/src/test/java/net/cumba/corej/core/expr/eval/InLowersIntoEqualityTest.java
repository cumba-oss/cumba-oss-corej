package net.cumba.corej.core.expr.eval;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.testkit.MockTable;
import net.cumba.datatable.values.DataValueDouble;
import net.cumba.datatable.values.DataValueLong;
import net.cumba.datatable.values.DataValueString;
import net.cumba.datatable.values.DataValueSupport;
import net.cumba.datatable.values.IDataValue;
import org.junit.jupiter.api.Test;

/**
 * ⭐ Phase 6b — <b>D81: {@code in} IS a disjunction of {@code ==}</b>. The pin that keeps it true:
 * for every (cell, member) pair, {@link Primitives#isMember} over the singleton {@code {member}}
 * answers exactly what {@link Primitives#equality} answers for {@code cell == "member"} — so a
 * membership over any set is the member-wise OR of equalities <em>by construction</em>, and a
 * future change to the equality tree that is not mirrored here reds this test instead of silently
 * re-opening the second comparison path (D81a).
 */
class InLowersIntoEqualityTest
{

    /** One table, every cell shape the equality tree branches on. */
    private static final IDataTable T = MockTable.of().col("C", "A", "", null, "10", "abc") // character-declared
            .colLong("N", 10L, 17L, null, 3L, 10L) // numeric-declared
            .build();

    private static final List<String> MEMBERS = List.of("A", "", "10", "010", "17", "abc", "17.0");

    @Test
    void membershipOverASingletonIsExactlyEquality()
    {
        for (String colName : List.of("C", "N"))
        {
            Vector col = VectorLayerTest.col(T, colName);
            for (String member : MEMBERS)
            {
                BitSet eq = Primitives.equality(col, ConstVector.of(member), 5, false, false, false,
                        false);
                for (int row = 0; row < 5; row++)
                {
                    boolean in = Primitives.isMember(col.value(row).cell(), Set.of(member));
                    assertEquals(eq.get(row), in, colName + "[" + row + "] vs \"" + member + "\"");
                }
            }
        }
    }


    /**
     * The D81a defect this closes: a numeric-typed cell now matches a member its {@code ==} would
     * match — {@code N in ["010"]} agrees with {@code N == "010"} (numeric mode, 10 == 10) where
     * the old textual set probe answered false. And the Step C tolerance (D64) reaches membership's
     * numeric arm by construction (D81c's linear scan).
     */
    @Test
    void numericModeAndToleranceReachMembership()
    {
        Vector n = VectorLayerTest.col(T, "N");
        assertTrue(Primitives.isMember(n.value(0).cell(), Set.of("010")),
                "LONG 10 in [\"010\"] — the numeric arm");
        assertTrue(Primitives.isMember(n.value(1).cell(), Set.of("17.0")), "LONG 17 in [\"17.0\"]");
        assertFalse(Primitives.isMember(n.value(3).cell(), Set.of("10")), "3 not in [10]");
    }


    /**
     * ⭐ D13's membership limb, which is D12's equality limb reached through D81: a genuine
     * {@code MissingValue} is a member of NO list, {@code ""} included. This test previously
     * asserted the opposite ({@code missing in [""]} is true, "the literal fold, same as
     * {@code == ""} today") — and the invariant it exists to pin, that membership answers exactly
     * what {@code ==} answers per member, is what carries it: {@code == ""} moved to false for a
     * missing at the same time and for the same ruling, so the two still agree. A BLANK cell is
     * untouched: {@code ""} is a present value and is still a member of a list containing it.
     */
    @Test
    void missingIsAMemberOfNoListAndBlankStillIs()
    {
        Vector c = VectorLayerTest.col(T, "C");
        assertFalse(Primitives.isMember(c.value(2).cell(), Set.of("")),
                "missing in [\"\"] is FALSE (D13) — and == \"\" is false for it too (D12)");
        assertFalse(Primitives.isMember(c.value(2).cell(), Set.of("Y", "N")));
        assertTrue(Primitives.isMember(c.value(1).cell(), Set.of("")),
                "a BLANK cell is a present \"\" (D34 #1) and IS a member of [\"\"]");
    }


    /**
     * D81d(ii) after SVY OQ6: a case-insensitive membership is the author's fold on both sides
     * ({@code upper(X) in upper($v)}), so the primitive compares exactly — it carries no
     * case-insensitive flag any more (B5 review ② L3 retired the dead parameter).
     */
    @Test
    void membershipComparesExactlyAndTheAuthorFoldsBothSides()
    {
        IDataTable t = MockTable.of().col("X", "yes", "No", "", "YES").build();
        Vector x = VectorLayerTest.col(t, "X");
        assertFalse(Primitives.isMember(x.value(0).cell(), Set.of("YES")), "exact: yes is not YES");
        assertTrue(Primitives.isMember(x.value(0).cell(), Set.of("yes")));
        assertFalse(Primitives.isMember(x.value(2).cell(), Set.of("YES")));
        assertTrue(Primitives.isMember(x.value(3).cell(), Set.of("YES")),
                "the author's fold puts the upper-cased cell against the upper-cased member");
    }

    /**
     * Numeric probes, every cell shape the DOUBLE rendering cleans: below the {@code 1e-13} floor
     * ({@code DataValueSupport.EPSILON}: rendered {@code "0"}), at it, the 12-digit rounding, huge
     * and infinite values, and a missing cell. ⚠ No stored {@code -0.0}: the double buffer stores
     * it as {@code 0.0}.
     */
    private static final IDataTable NUM = MockTable.of()
            .colDouble("D", 5e-14, -5e-14, 9.9e-14, 1e-13, 0.0, 1e-12, 4.9999999999991, 5.0, 1e300,
                    Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY, null)
            .colLong("L", 0L, 5L, -5L, 1L, 10L, -1L, Long.MAX_VALUE, Long.MIN_VALUE, 13L, 100L, 7L,
                    null)
            .build();

    private static final int NUM_ROWS = 12;

    private static final List<String> NUM_MEMBERS = List.of("0", "-0", "0.0", "5", "1e-13",
            "5.0E-14", "ABC", "", "1e300", "Infinity", "-Infinity", "9223372036854775807");

    /**
     * ⭐ {@code PLAN-in-subfloor-double-membership} (D81): for a numeric probe the set's textual hit
     * went through the probe's <b>cleaned</b> rendering — a DOUBLE {@code 5e-14} renders
     * {@code "0"}, so it was a member of {@code {"0"}} while {@code 5e-14 == "0"} is false (JCT D8:
     * nothing is approximately zero except zero). Pinned for every member set over
     * {@link #NUM_MEMBERS} (all 4 095 non-empty subsets): {@link Primitives#isMember} and the
     * vector operator {@link Primitives#membership} answer exactly the member-wise OR of
     * {@link Primitives#equality}.
     */
    @Test
    void aNumericProbeIsAMemberExactlyWhenItEqualsAMember()
    {
        List<String> wrong = new ArrayList<>();
        Set<String> wrongRows = new TreeSet<>();
        for (String colName : List.of("D", "L"))
        {
            Vector col = VectorLayerTest.col(NUM, colName);
            BitSet[] eq = new BitSet[NUM_MEMBERS.size()];
            for (int m = 0; m < eq.length; m++)
            {
                eq[m] = Primitives.equality(col, ConstVector.of(NUM_MEMBERS.get(m)), NUM_ROWS,
                        false, false, false, false);
            }
            for (int mask = 1; mask < 1 << NUM_MEMBERS.size(); mask++)
            {
                Set<String> members = new LinkedHashSet<>();
                BitSet expected = new BitSet(NUM_ROWS);
                for (int m = 0; m < eq.length; m++)
                {
                    if ((mask & 1 << m) != 0)
                    {
                        members.add(NUM_MEMBERS.get(m));
                        expected.or(eq[m]);
                    }
                }
                BitSet vector = Primitives.membership(col, Primitives.MemberSet.ofStrings(members),
                        NUM_ROWS, false);
                for (int row = 0; row < NUM_ROWS; row++)
                {
                    boolean in = Primitives.isMember(col.value(row).cell(), members);
                    if (in != expected.get(row) || vector.get(row) != expected.get(row))
                    {
                        wrongRows.add(colName + "[" + row + "] = "
                                + col.value(row).cell().getValueAsDouble());
                        wrong.add(colName + "[" + row + "] in " + members + ": isMember " + in
                                + ", vector " + vector.get(row) + ", == " + expected.get(row));
                    }
                }
            }
        }
        assertTrue(wrong.isEmpty(), () -> wrong.size() + " (cell, set) disagreements on rows "
                + wrongRows + ", first " + wrong.subList(0, Math.min(5, wrong.size())));
    }

    /**
     * Members taken from CELLS ({@code PLAN-in-cell-member-exact-value}): numeric cells that render
     * {@code "0"} / {@code "5"} without being {@code 0} / {@code 5}, their agreeing neighbours, a
     * LONG cell, a STRING cell {@code "0"} and the authored texts {@code "0"} / {@code "5"} /
     * {@code "ABC"}.
     */
    private static final List<Object> CELL_MEMBERS = List.of(new DataValueDouble(5e-14),
            new DataValueDouble(-5e-14), new DataValueDouble(9.9e-14), new DataValueDouble(0.0),
            new DataValueDouble(4.9999999999991), new DataValueLong(5L), new DataValueString("0"),
            "0", "5", "ABC");

    /**
     * D81 over a member set holding cells (sites 1c / 1 / 1b / 2 all reach {@code MemberSet.of}
     * with the cell): for every non-empty subset of {@link #CELL_MEMBERS} and every probe of the
     * numeric and the character fixture, {@link Primitives#isMember} and
     * {@link Primitives#membership} answer the member-wise OR of {@link Primitives#equality}
     * against each member — a cell as {@code ConstVector.ofCell}, the {@code ==} operand a cell
     * binding is. Red before the fix wherever a sub-floor cell's text {@code "0"} met a zero probe.
     */
    @Test
    void aCellMemberIsAMemberExactlyWhenItEqualsTheProbe()
    {
        List<String> wrong = new ArrayList<>();
        for (Object[] probeSet : new Object[][]
        {
                {
                        NUM, "D", NUM_ROWS
                },
                {
                        NUM, "L", NUM_ROWS
                },
                {
                        T, "C", 5
                }
        })
        {
            IDataTable table = (IDataTable) probeSet[0];
            String colName = (String) probeSet[1];
            int rows = (Integer) probeSet[2];
            Vector col = VectorLayerTest.col(table, colName);
            BitSet[] eq = new BitSet[CELL_MEMBERS.size()];
            for (int m = 0; m < eq.length; m++)
            {
                Object member = CELL_MEMBERS.get(m);
                Vector target = member instanceof IDataValue cell
                        ? ConstVector.ofCell(cell.getType(), cell)
                        : ConstVector.of(member);
                eq[m] = Primitives.equality(col, target, rows, false, false, false, false);
            }
            for (int mask = 1; mask < 1 << CELL_MEMBERS.size(); mask++)
            {
                List<Object> members = new ArrayList<>();
                BitSet expected = new BitSet(rows);
                for (int m = 0; m < eq.length; m++)
                {
                    if ((mask & 1 << m) != 0)
                    {
                        members.add(CELL_MEMBERS.get(m));
                        expected.or(eq[m]);
                    }
                }
                Primitives.MemberSet set = Primitives.MemberSet.of(members);
                BitSet vector = Primitives.membership(col, set, rows, false);
                for (int row = 0; row < rows; row++)
                {
                    boolean in = Primitives.isMember(col.value(row).cell(), set);
                    if (in != expected.get(row) || vector.get(row) != expected.get(row))
                    {
                        wrong.add(colName + "[" + row + "] in " + members + ": isMember " + in
                                + ", vector " + vector.get(row) + ", == " + expected.get(row));
                    }
                }
            }
        }
        assertTrue(wrong.isEmpty(), () -> wrong.size() + " (cell, set) disagreements, first "
                + wrong.subList(0, Math.min(5, wrong.size())));
    }


    /**
     * T2 fold L5 of {@code PLAN-in-cell-member-exact-value} (CM-7): a per-row bound membership
     * whose row is a scalar answers by {@code ==} itself, with no member set built per row
     * ({@code ExprCompiler.boundMembership}). Row by row and for every probe x member column pair,
     * the verdict is the one the per-row set route gave ({@code isMember} over the row's one-member
     * set; a missing row is the empty set), and on a present row the {@code ==} verdict (D81).
     */
    @Test
    void aPerRowScalarMemberAnswersAsItsOneMemberSetAndAsEquality()
    {
        IDataTable t = MockTable.of()
                .colDouble("D", 5e-14, 0.0, 5.0, 4.9999999999991, null, 1.0, 10.0)
                .col("S", "0", "0", "5", "5", null, "1.0", "010")
                .colLong("L", 0L, 0L, 5L, 5L, null, 1L, 10L).build();
        int rows = 7;
        List<String> wrong = new ArrayList<>();
        for (String probeName : List.of("D", "S", "L"))
        {
            for (String memberName : List.of("D", "S", "L"))
            {
                Vector probe = VectorLayerTest.col(t, probeName);
                Vector member = VectorLayerTest.col(t, memberName);
                BitSet route = ExprCompiler.boundMembership(probe, member, rows, false, false);
                BitSet eq = Primitives.equality(probe, member, rows, false, false, false, false);
                for (int r = 0; r < rows; r++)
                {
                    TypedValue row = member.value(r);
                    boolean oneMemberSet = row.missing() == null && Primitives.isMember(
                            probe.value(r).cell(), Primitives.MemberSet.of(List.of(row.cell())));
                    if (route.get(r) != oneMemberSet
                            || (row.missing() == null && route.get(r) != eq.get(r)))
                    {
                        wrong.add(probeName + " in " + memberName + "[" + r + "]: route "
                                + route.get(r) + ", one-member set " + oneMemberSet + ", == "
                                + eq.get(r));
                    }
                }
            }
        }
        assertTrue(wrong.isEmpty(), () -> String.join("; ", wrong));
    }

    /**
     * Number PAYLOAD members — the values a {@code $}-list or a computed set holds (a list literal
     * in a binding is {@code Double} per {@code CheckExpressionParser}) — beside a cell and a text.
     */
    private static final List<Object> PAYLOAD_MEMBERS = List.of(1.0, 1e-5, 5.0, 5L, 5e-14,
            0.1 + 0.2, 1e300, "5");

    /** Character probes spelling the payloads both ways ({@code "1"} and {@code "1.0"}). */
    private static final IDataTable TEXTS = MockTable.of().col("C", "1", "1.0", "0.00001", "1.0E-5",
            "5", "5.0", "0", "5.0E-14", "0.30000000000000004", "1E+300", "abc", "").build();

    /**
     * ⭐ T2 fold of {@code PLAN-in-subfloor-double-membership} L4 (and the member-side twin of
     * {@code PLAN-in-cell-member-exact-value}): D81 over a set of number PAYLOADS. {@code ==}
     * renders a payload through {@code canonicalNumberText} ({@code 1.0} reads {@code "1"},
     * {@code 1e-5} reads {@code "0.00001"}); {@code MemberSet.of} rendered it with
     * {@code toString()} ({@code "1.0"}, {@code "1.0E-5"}), so the character cell {@code "1"} was
     * {@code == 1} but not {@code in [1]} — and {@code "1.0"} the other way round. For every
     * non-empty subset of {@link #PAYLOAD_MEMBERS} and every probe of the character and the numeric
     * fixture, {@link Primitives#isMember} and {@link Primitives#membership} answer the member-wise
     * OR of {@link Primitives#equality} against each member as a {@code ConstVector} payload.
     */
    @Test
    void aNumberPayloadMemberIsAMemberExactlyWhenItEqualsTheProbe()
    {
        List<String> wrong = new ArrayList<>();
        for (Object[] probeSet : new Object[][]
        {
                {
                        TEXTS, "C", 12
                },
                {
                        NUM, "D", NUM_ROWS
                },
                {
                        NUM, "L", NUM_ROWS
                }
        })
        {
            IDataTable table = (IDataTable) probeSet[0];
            String colName = (String) probeSet[1];
            int rows = (Integer) probeSet[2];
            Vector col = VectorLayerTest.col(table, colName);
            BitSet[] eq = new BitSet[PAYLOAD_MEMBERS.size()];
            for (int m = 0; m < eq.length; m++)
            {
                eq[m] = Primitives.equality(col, ConstVector.of(PAYLOAD_MEMBERS.get(m)), rows,
                        false, false, false, false);
            }
            for (int mask = 1; mask < 1 << PAYLOAD_MEMBERS.size(); mask++)
            {
                List<Object> members = new ArrayList<>();
                BitSet expected = new BitSet(rows);
                for (int m = 0; m < eq.length; m++)
                {
                    if ((mask & 1 << m) != 0)
                    {
                        members.add(PAYLOAD_MEMBERS.get(m));
                        expected.or(eq[m]);
                    }
                }
                Primitives.MemberSet set = Primitives.MemberSet.of(members);
                BitSet vector = Primitives.membership(col, set, rows, false);
                for (int row = 0; row < rows; row++)
                {
                    boolean in = Primitives.isMember(col.value(row).cell(), set);
                    if (in != expected.get(row) || vector.get(row) != expected.get(row))
                    {
                        wrong.add(colName + "[" + row + "] in " + members + ": isMember " + in
                                + ", vector " + vector.get(row) + ", == " + expected.get(row));
                    }
                }
            }
        }
        assertTrue(wrong.isEmpty(),
                () -> wrong.size() + " (probe, payload set) disagreements, first "
                        + wrong.subList(0, Math.min(5, wrong.size())));
    }

    /**
     * The members of the reader-route case: string members, members a number payload renders
     * ({@code "0"}, {@code "5"}, {@code "17"}), the sub-floor and boundary texts, and texts that do
     * not parse.
     */
    private static final List<String> ROUTE_MEMBERS = List.of("0", "5", "17", "5.0", "-0", "1e-13",
            "5.0E-14", "9007199254740993", "A", "", "abc", "Infinity");

    /**
     * {@code PLAN-merged-table-scan-operators} T11 — D81 on the reader routes: over real buffer
     * columns ({@code RealTables}, whose STRING / DOUBLE / LONG readers are {@code DIRECT}), the
     * vector operator {@link Primitives#membership} answers the member-wise OR of
     * {@link Primitives#equality} for every non-empty subset of {@link #ROUTE_MEMBERS}, the
     * sub-floor doubles of section 8 included — so {@code in} and {@code ==} agree on the routes
     * that read no value box.
     */
    @Test
    void membershipOverDirectBufferColumnsIsTheMemberwiseOrOfEquality()
    {
        // a missing cell as its MissingValue, not null: the OSS datatable refuses a raw null in a
        // DOUBLE column
        IDataTable table = net.cumba.corej.core.exec.RealTables.of("R")
                .typed("D", net.cumba.datatable.values.DataValueType.DOUBLE, 5e-14, -5e-14, 9.9e-14,
                        1e-13, 0.0, 5.0, 17.0, 4.9999999999991, Double.POSITIVE_INFINITY,
                        net.cumba.datatable.values.MissingValue.MIS, 0x1p53, 0.1 + 0.2)
                .typed("L", net.cumba.datatable.values.DataValueType.LONG, 0L, 5L, 17L, -5L,
                        9_007_199_254_740_993L, Long.MIN_VALUE, 1L, 10L,
                        net.cumba.datatable.values.MissingValue.MIS_A, 0L, 3L, 17L)
                .typed("S", net.cumba.datatable.values.DataValueType.STRING, "0", "5", "17", "",
                        "A", "5.0", "0.0", "abc", " ", net.cumba.datatable.values.MissingValue.MIS,
                        "17", "Infinity")
                .build();
        int rows = 12;
        List<String> wrong = new ArrayList<>();
        for (int c = 0; c < 3; c++)
        {
            net.cumba.datatable.IDataTableColumn column = table.getColumn(c);
            assertEquals(net.cumba.datatable.IColumnReader.Kind.DIRECT, column.reader().kind(),
                    "column " + c + " reads through a DIRECT reader");
            Vector col = new ColumnVector("C" + c, column, column.reader().type());
            BitSet[] eq = new BitSet[ROUTE_MEMBERS.size()];
            for (int m = 0; m < eq.length; m++)
            {
                eq[m] = Primitives.equality(col, ConstVector.of(ROUTE_MEMBERS.get(m)), rows, false,
                        false, false, false);
            }
            for (int mask = 1; mask < 1 << ROUTE_MEMBERS.size(); mask++)
            {
                Set<String> members = new LinkedHashSet<>();
                BitSet expected = new BitSet(rows);
                for (int m = 0; m < eq.length; m++)
                {
                    if ((mask & 1 << m) != 0)
                    {
                        members.add(ROUTE_MEMBERS.get(m));
                        expected.or(eq[m]);
                    }
                }
                BitSet vector = Primitives.membership(col, Primitives.MemberSet.ofStrings(members),
                        rows, false);
                if (!vector.equals(expected))
                {
                    wrong.add(column.reader().type() + " in " + members + ": membership " + vector
                            + ", == " + expected);
                }
            }
        }
        assertTrue(wrong.isEmpty(), () -> wrong.size() + " (column, set) disagreements, first "
                + wrong.subList(0, Math.min(5, wrong.size())));
    }


    /** The named defect rows, red before the fix: the sub-floor DOUBLE renders "0" but is not 0. */
    @Test
    void aSubFloorDoubleIsNotAMemberOfZero()
    {
        Vector d = VectorLayerTest.col(NUM, "D");
        for (int row = 0; row < 3; row++)
        {
            assertEquals("0", d.value(row).cell().getValueAsString(), "the cleaned rendering");
            assertFalse(Primitives.isMember(d.value(row).cell(), Set.of("0")),
                    d.value(row).cell().getValueAsDouble() + " in [\"0\"]");
            assertFalse(Primitives.isMember(d.value(row).cell(), Set.of("0", "ABC")));
        }
        assertTrue(Primitives.isMember(d.value(4).cell(), Set.of("0")), "0.0 in [\"0\"]");
        assertTrue(Primitives.isMember(d.value(0).cell(), Set.of("0", "5.0E-14")),
                "the hit is unconfirmed, the scan still finds the equal member");
    }


    /**
     * BS-2: the textual arm a numeric probe keeps (a non-parseable member compared to the
     * rendering, as {@code ==} does) can match only a rendering that does not parse — and every
     * present numeric rendering parses, so for a numeric probe that arm is in effect dead. Pinned
     * so a rendering change that makes it live is seen.
     *
     * <p>
     * ⭐ Two reader routes rest on it ({@code PLAN-merged-table-scan-operators}): membership's
     * DOUBLE / LONG route never reads the rendering (ST-12), and equality's route answers a DOUBLE
     * / LONG column against a target without a double as unequal on every present row (review L2).
     * So it is pinned as a <b>property of the renderings themselves</b> (review L3) — the DOUBLE
     * box's text {@link DataValueSupport#toCleanText} and the LONG box's
     * {@link Long#toString(long)}, each also read through its value class — over the edges
     * (±Infinity, {@code Long.MIN_VALUE}, {@code 1e20}, {@code Double.MIN_VALUE}, {@code -0.0}, the
     * sub-floor values, {@code 2^53 + 1}), every power of ten with its neighbours, and a seeded
     * sweep of raw bit patterns and of everyday magnitudes; and over the fixture columns' cells.
     * </p>
     */
    @Test
    void everyNumericRenderingParses()
    {
        for (String colName : List.of("D", "L"))
        {
            Vector col = VectorLayerTest.col(NUM, colName);
            for (int row = 0; row < NUM_ROWS - 1; row++)
            {
                String text = col.value(row).cell().getValueAsString();
                Double parsed = parseOrNull(text);
                assertNotNull(parsed, colName + "[" + row + "] renders \"" + text + "\"");
                assertFalse(parsed.isNaN(), colName + "[" + row + "] parses to a number");
            }
        }
        List<Double> doubles = new ArrayList<>(List.of(Double.POSITIVE_INFINITY,
                Double.NEGATIVE_INFINITY, (double) Long.MIN_VALUE, (double) Long.MAX_VALUE, 1e20,
                -1e20, Double.MIN_VALUE, -Double.MIN_VALUE, Double.MIN_NORMAL, Double.MAX_VALUE,
                -Double.MAX_VALUE, -0.0, 0.0, 5e-14, -5e-14, 9.9e-14, 1e-13, -1e-13,
                Math.nextDown(1e-13), Math.nextUp(1e-13), 0x1p53, Math.nextUp(0x1p53),
                (double) 9_007_199_254_740_993L, 0.1 + 0.2, 4.9999999999991, 1e12 + 0.5,
                10_000_000_000_005.5, 0x1p63, -0x1p63, Math.nextDown(0x1p63)));
        for (int e = -324; e <= 308; e++)
        {
            double p = Double.parseDouble("1e" + e);
            for (double d : new double[]
            {
                    p, Math.nextUp(p), Math.nextDown(p), 5 * p, 9.99 * p
            })
            {
                doubles.add(d);
                doubles.add(-d);
            }
        }
        java.util.SplittableRandom random = new java.util.SplittableRandom(20_261_105L);
        for (int i = 0; i < 20_000; i++)
        {
            double bits = Double.longBitsToDouble(random.nextLong());
            if (!Double.isNaN(bits))
            {
                doubles.add(bits);
            }
            doubles.add((random.nextBoolean() ? 1 : -1) * random.nextDouble()
                    * Math.pow(10, random.nextInt(-16, 17)));
        }
        List<String> wrong = new ArrayList<>();
        for (double d : doubles)
        {
            for (String text : List.of(DataValueSupport.toCleanText(d),
                    new DataValueDouble(d).getValueAsString()))
            {
                Double parsed = parseOrNull(text);
                if (parsed == null || parsed.isNaN())
                {
                    wrong.add(d + " renders \"" + text + "\"");
                }
            }
        }
        List<Long> longs = new ArrayList<>(List.of(Long.MIN_VALUE, Long.MAX_VALUE,
                9_007_199_254_740_993L, -9_007_199_254_740_993L, 0L, -1L, 1L));
        for (int i = 0; i < 2_000; i++)
        {
            longs.add(random.nextLong());
        }
        for (long l : longs)
        {
            for (String text : List.of(Long.toString(l), new DataValueLong(l).getValueAsString()))
            {
                Double parsed = parseOrNull(text);
                if (parsed == null || parsed.isNaN())
                {
                    wrong.add(l + "L renders \"" + text + "\"");
                }
            }
        }
        assertTrue(doubles.size() > 40_000 && longs.size() > 2_000,
                doubles.size() + " doubles, " + longs.size() + " longs probed");
        assertTrue(wrong.isEmpty(), () -> wrong.size() + " renderings that do not parse, first "
                + wrong.subList(0, Math.min(5, wrong.size())));
    }


    private static Double parseOrNull(String text)
    {
        try
        {
            return Double.parseDouble(text);
        }
        catch (NumberFormatException _)
        {
            return null;
        }
    }

}
