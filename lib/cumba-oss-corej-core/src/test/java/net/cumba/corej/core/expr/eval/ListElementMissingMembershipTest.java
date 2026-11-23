package net.cumba.corej.core.expr.eval;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.BitSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.cumba.corej.core.exec.EvaluationContext;
import net.cumba.corej.core.expr.CheckExpressionParser;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.testkit.MockTable;
import net.cumba.datatable.values.MissingValue;
import org.junit.jupiter.api.Test;

/**
 * {@code PLAN-bugfix-datavalues-missing-contract} T2 (DM-D4, F7): a missing ELEMENT of a list probe
 * under the temporal membership arm ({@code date(…)} / {@code time(…)} over a list —
 * {@code ExprCompiler.temporalListMembership} → {@code Primitives.TemporalMembers.contains}) is a
 * missing by its identity, as {@code ==} answers it (D81: {@code in} is a disjunction of
 * {@code ==}; D34 #5-2 / TN-R1b: a missing equals only the same missing).
 *
 * <p>
 * The element adapter ({@code ElementwiseLift.element}) used to hand such an element over as
 * {@code DataValues.of(MIS_A)} — a cell whose {@code isMissingOrInvalid()} answered {@code false}
 * and whose type was {@code STRING} — so {@code TemporalMembers.contains} read it as the present
 * text {@code ".A"}: against a numeric member it took the malformed mixed pair (TN-R1a) and
 * {@code in} FIRED, against a set holding {@code MIS_A} it MISSED. A literal {@code ".A"} member
 * takes the unbounded-hull branch and fires neither before nor after — the row that shows the test
 * can tell the hull branch from the identity arm.
 * </p>
 *
 * <p>
 * Each case runs over two element spellings — the {@link Primitives.MissingMember} a value set
 * ({@code distinct(X)}) holds and a bare {@link MissingValue} — and the list holds the missing
 * element alone or beside a present element that is a member of nothing in the set.
 * </p>
 */
class ListElementMissingMembershipTest
{

    private static final IDataTable T = MockTable.of().col("X", "a", "b").build();

    /** Both rows. */
    private static final BitSet ALL = bits(0, 1);

    private static final BitSet NONE = new BitSet();

    /** The two spellings of a missing list element. */
    private static final List<Object> MISSING_A = List
            .of(new Primitives.MissingMember(MissingValue.MIS_A), MissingValue.MIS_A);

    private static BitSet bits(int... set)
    {
        BitSet out = new BitSet();
        for (int i : set)
        {
            out.set(i);
        }
        return out;
    }


    private static BitSet evaluate(String expression, Map<String, Object> variables)
    {
        return ExprCompiler.compile(CheckExpressionParser.parse(expression))
                .evaluate(EvalRun.fullRange(EvaluationContext.builder().table(T)
                        .variables(new LinkedHashMap<>(variables)).evaluationDomain(Domain.ROW)
                        .build()));
    }


    /** {@code probe in members} and {@code probe not in members} over the variables. */
    private static void assertMembership(String probe, String members, Map<String, Object> vars,
            BitSet in, String why)
    {
        assertEquals(in, evaluate(probe + " in " + members, vars), "in: " + why);
        BitSet notIn = (BitSet) ALL.clone();
        notIn.andNot(in);
        assertEquals(notIn, evaluate(probe + " not in " + members, vars), "not in: " + why);
    }


    /**
     * (i) A missing element is no member of a numeric set: a missing is not a number. Before the
     * fix the mixed pair made {@code in} fire.
     */
    @Test
    void aMissingElementIsNoMemberOfANumericSet()
    {
        for (Object missing : MISSING_A)
        {
            Map<String, Object> vars = Map.of("$p", List.of(missing), "$s", List.of("21915"));
            assertMembership("date($p)", "$s", vars, NONE, "date, " + missing);
            assertMembership("time($p)", "$s", vars, NONE, "time, " + missing);
        }
    }


    /**
     * (ii) A missing element is a member of a set holding the same missing, never of one holding
     * another missing. Before the fix it was a member of neither.
     */
    @Test
    void aMissingElementIsAMemberOfASetHoldingTheSameMissing()
    {
        for (Object missing : MISSING_A)
        {
            Map<String, Object> same = Map.of("$p", List.of("2021-05-05", missing), "$s",
                    List.of(MissingValue.MIS_A, "2020-01-01"));
            assertMembership("date($p)", "$s", same, ALL, "date, " + missing + " in {.A, …}");
            Map<String, Object> other = Map.of("$p", List.of("2021-05-05", missing), "$s",
                    List.of(MissingValue.MIS_B, "2020-01-01"));
            assertMembership("date($p)", "$s", other, NONE, "date, " + missing + " in {.B, …}");
            Map<String, Object> sameTime = Map.of("$p", List.of("09:15", missing), "$s",
                    List.of(MissingValue.MIS_A, "10:00"));
            assertMembership("time($p)", "$s", sameTime, ALL, "time, " + missing + " in {.A, …}");
        }
    }


    /**
     * (iii) Pinned, the same before and after: a literal {@code ".A"} is a present text, and a
     * missing element is no member of it (the hull branch before, the identity arm after).
     */
    @Test
    void aMissingElementIsNoMemberOfTheLiteralNotationText()
    {
        for (Object missing : MISSING_A)
        {
            Map<String, Object> vars = Map.of("$p", List.of("2021-05-05", missing));
            assertMembership("date($p)", "[\".A\"]", vars, NONE, "date, " + missing);
            Map<String, Object> time = Map.of("$p", List.of("09:15", missing));
            assertMembership("time($p)", "[\".A\"]", time, NONE, "time, " + missing);
        }
    }


    /**
     * Pinned, the same before and after: the plain (non-temporal) list probe reads the raw element
     * by identity ({@code Primitives.listMembership} → {@code anyInSet}).
     */
    @Test
    void thePlainListProbeReadsTheIdentityAsBefore()
    {
        for (Object missing : MISSING_A)
        {
            assertMembership("$p", "$s",
                    Map.of("$p", List.of(missing), "$s", List.of(MissingValue.MIS_A, "x")), ALL,
                    "plain, " + missing + " in {.A, x}");
            assertMembership("$p", "$s", Map.of("$p", List.of(missing), "$s", List.of(".A")), NONE,
                    "plain, " + missing + " in {\".A\"}");
        }
    }
}
