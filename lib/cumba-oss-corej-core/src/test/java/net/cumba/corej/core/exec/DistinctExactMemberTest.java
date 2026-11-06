package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.List;
import net.cumba.corej.core.RulePackageLoader;
import net.cumba.corej.core.expr.CheckExpressionParser;
import net.cumba.corej.core.expr.eval.ConstVector;
import net.cumba.corej.core.expr.eval.ExprCompiler;
import net.cumba.corej.core.expr.eval.Vector;
import net.cumba.corej.core.model.Rule;
import net.cumba.corej.core.model.RulePackage;
import net.cumba.datatable.IDataTable;
import org.junit.jupiter.api.Test;

/**
 * ⭐ {@code PLAN-in-cell-member-exact-value} P1b, CM-1 (b′) (owner 2026-11-03, re-ruled 2026-11-05:
 * <i>"CM-1: agreed to (b′) and str(AESEQ) in a rule."</i>): a numeric cell that becomes a
 * {@code distinct} member or a tuple-key component keeps its <b>exact</b> value, keyed as a
 * {@code GroupKey} keys it (register {@code D64h}: key identity always exact; {@code D84}: the real
 * value, never its rendering; {@code -0.0} and {@code 0.0} one key; a {@code LONG 2} and a
 * {@code DOUBLE 2.0} one key, {@code D99b}). Every text reader still sees the cell's text exactly
 * as before.
 *
 * <ul>
 * <li>site 4 — a tuple key: {@code 4.9999999999994} and {@code 5} both render {@code "5"} and were
 * one key; they are two. A numeric key never meets a character component (char ≠ num,
 * {@code D4-R1}): a rule reading a numeric {@code --SEQ} against the character {@code IDVARVAL}
 * states the conversion, {@code str(AESEQ)};</li>
 * <li>site 3 — the value set: a sub-floor member {@code 5e-14} rendered {@code "0"} and met the
 * probe {@code 0.0}, where {@code 0.0 == 5e-14} is false; a single-column {@code in} answers as
 * {@code ==} does (D81).</li>
 * </ul>
 */
class DistinctExactMemberTest
{

    private static String q(String s)
    {
        return "\\\"" + s + "\\\"";
    }


    private static Rule loaded(String binding, String check, String... outputs)
    {
        StringBuilder out = new StringBuilder("\"USUBJID\"");
        for (String o : outputs)
        {
            out.append(",\"").append(o).append('"');
        }
        try
        {
            RulePackage pkg = RulePackageLoader.loadFromString("{\"rules\":{\"X-1\":{"
                    + "\"Core\":{\"Id\":\"X-1\"},"
                    + "\"Bindings\":[{\"name\":\"$v\",\"expression\":\"" + binding + "\"}],"
                    + "\"Check\":{\"expression\":\"" + check + "\"},"
                    + "\"Outcome\":{\"Message\":\"m\",\"Output_Variables\":[" + out + "]}}}}");
            Rule rule = pkg.getRules().get("X-1");
            assertNull(rule.getLoadError(), "expected the rule to load: " + rule.getLoadError());
            return rule;
        }
        catch (Exception e)
        {
            throw new IllegalArgumentException("bad test fixture: " + binding, e);
        }
    }


    private static DatasetResolver resolver(IDataTable... tables)
    {
        return name ->
        {
            for (IDataTable t : tables)
            {
                if (t.getMetaData().getName().equalsIgnoreCase(name))
                {
                    return t;
                }
            }
            return null;
        };
    }


    private static RuleExecutionResult run(Rule rule, IDataTable primary, IDataTable other)
    {
        RuleExecutionResult result = RuleRunnerCalls.execute(rule, primary,
                resolver(primary, other));
        assertEquals(RuleExecutionStatus.EXECUTED, result.getStatus(), result.getStatusMessage());
        return result;
    }


    private static int fires(String binding, String check, IDataTable primary, IDataTable other)
    {
        return run(loaded(binding, check), primary, other).getViolations().size();
    }


    private static List<?> list(String call, IDataTable table)
    {
        Vector v = ExprCompiler.evaluateValueExpression(CheckExpressionParser.parse(call),
                EvaluationContext.builder().table(table).build());
        assertNotNull(v);
        assertInstanceOf(ConstVector.class, v, "an ungrouped distinct is one dataset-level list");
        return (List<?>) v.value(0).present();
    }


    private static List<String> texts(List<?> members)
    {
        return members.stream().map(String::valueOf).toList();
    }

    // -----------------------------------------------------------------------
    // site 4 — tuple keys
    // -----------------------------------------------------------------------


    @Test
    void twoTwelveDigitNeighboursAreTwoTupleKeys()
    {
        // 4.9999999999994 and 5 both render "5": as text they were one key, so the probe row
        // (S1, 4.9999999999994) was "in" a reference set holding only (S1, 5).
        IDataTable ref = RealTableFixture.of("RF").str("USUBJID", "S1").dbl("XSEQ", 5.0).build();
        IDataTable xx = RealTableFixture.of("XX").str("DOMAIN", "XX", "XX")
                .str("USUBJID", "S1", "S1").dbl("XSEQ", 4.9999999999994, 5.0).build();
        assertEquals(1,
                fires("distinct([USUBJID, XSEQ], domain=RF)", "tuple(USUBJID, XSEQ) in $v", xx,
                        ref),
                "only the exact (S1, 5) is in the set (D64h: key identity always exact)");
        assertEquals(1, fires("distinct([USUBJID, XSEQ], domain=RF)",
                "tuple(USUBJID, XSEQ) not in $v", xx, ref));
    }


    @Test
    void aLongMeetsItsDoubleAsATupleKey()
    {
        // D99b: a LONG 2 and a DOUBLE 2.0 are one key (the -0 / 0 half is pinned on the member
        // itself, NumberMemberIdentityTest: a stored double buffer never holds -0.0)
        IDataTable ref = RealTableFixture.of("RF").str("USUBJID", "S2").dbl("XSEQ", 2.0).build();
        IDataTable longs = RealTableFixture.of("XX").str("DOMAIN", "XX").str("USUBJID", "S2")
                .lng("XSEQ", 2L).build();
        assertEquals(1, fires("distinct([USUBJID, XSEQ], domain=RF)", "tuple(USUBJID, XSEQ) in $v",
                longs, ref), "a LONG 2 is the DOUBLE 2.0 (D99b)");
    }


    @Test
    void aNumericKeyNeverMeetsACharacterIdvarvalButItsStrDoes()
    {
        // CM-1 re-ruled 2026-11-05: a numeric --SEQ against the character IDVARVAL join token is a
        // char/num pair — no longer met through the number's rendering; the rule writes the
        // conversion itself, str(AESEQ), and then meets the padded / signed tokens as before.
        IDataTable suppae = RealTableFixture.of("SUPPAE").str("RDOMAIN", "AE", "AE")
                .str("USUBJID", "001", "002").str("IDVARVAL", " 1", "+1").build();
        IDataTable ae = RealTableFixture.of("AE").str("DOMAIN", "AE", "AE", "AE")
                .str("USUBJID", "001", "002", "003").dbl("AESEQ", 1.0, 1.0, 1.0).build();
        String keys = "distinct([USUBJID, IDVARVAL], domain=SUPPAE, filter=(RDOMAIN == " + q("AE")
                + "))";
        assertEquals(3, fires(keys, "tuple(USUBJID, AESEQ) not in $v", ae, suppae),
                "a number is never the text token: every row is unmatched");
        assertEquals(0, fires(keys, "tuple(USUBJID, AESEQ) in $v", ae, suppae));
        assertEquals(1, fires(keys, "tuple(USUBJID, str(AESEQ)) not in $v", ae, suppae),
                "str(AESEQ) renders \"1\": 001 / 002 meet their tokens, 003 has none");
        assertEquals(2, fires(keys, "tuple(USUBJID, str(AESEQ)) in $v", ae, suppae));
    }

    // -----------------------------------------------------------------------
    // site 3 — the value set
    // -----------------------------------------------------------------------


    /** The USUBJID of each row the Check fires on, over {@code distinct(XVAL, domain=RF)}. */
    private static List<String> firingSubjects(String check, IDataTable primary, IDataTable other)
    {
        return run(loaded("distinct(XVAL, domain=RF)", check), primary, other).getViolations()
                .stream().map(v -> v.getValues().get("USUBJID")).toList();
    }


    @Test
    void aSubFloorMemberIsComparedByItsExactValue()
    {
        // 5e-14 renders "0"; `0.0 == 5e-14` is false (purely relative tolerance), so `in` is too.
        // As text the answer was the other row: the probe 0.0 met the member "0", and the probe
        // 5e-14 (its own text "0") was refused by the sub-floor confirmation against 0.
        IDataTable ref = RealTableFixture.of("RF").str("USUBJID", "R1").dbl("XVAL", 5e-14).build();
        IDataTable xx = RealTableFixture.of("XX").str("DOMAIN", "XX", "XX")
                .str("USUBJID", "S1", "S2").dbl("XVAL", 0.0, 5e-14).build();
        assertEquals(List.of("S2"), firingSubjects("XVAL in $v", xx, ref),
                "only the exact 5e-14 is in {5e-14}; 0.0 is not (D81: as ==)");
        assertEquals(List.of("S2"), firingSubjects("XVAL == 0.00000000000005", xx, ref),
                "the control: == answers the same row");
        assertEquals(List.of("S1"), firingSubjects("XVAL not in $v", xx, ref));
    }


    @Test
    void twoTwelveDigitNeighboursAreTwoMembersRenderedAsBefore()
    {
        IDataTable xx = RealTableFixture.of("XX").str("DOMAIN", "XX", "XX", "XX")
                .str("USUBJID", "S1", "S2", "S3").dbl("XVAL", 4.9999999999994, 5.0, 5.0).build();
        List<?> members = list("distinct(XVAL)", xx);
        assertEquals(2, members.size(), "exact identity: two values, two members (D64h)");
        assertEquals(List.of("5", "5"), texts(members),
                "each member renders its cell's text, exactly as the value set rendered it");
        assertEquals(1, fires("distinct(XVAL)", "count($v) == 2", xx, xx),
                "one dataset-level finding");
    }


    @Test
    void aNumericMemberRendersAndReadsAsItsTextEverywhereElse()
    {
        // every text reader is unchanged: the report rendering of the set, a textual probe, a
        // contains() over the list, a set operation against authored text
        IDataTable sv = RealTableFixture.of("SV").str("DOMAIN", "SV", "SV", "SV")
                .str("USUBJID", "S1", "S1", "S2").dbl("VISITNUM", 1.0, 2.5, 1.0)
                .str("XCHAR", "1", "x", "2.5").build();
        assertEquals(List.of("1", "2.5"), texts(list("distinct(VISITNUM)", sv)));
        Rule rule = loaded("distinct(VISITNUM)", "USUBJID == " + q("S2"), "$v");
        assertEquals("[1, 2.5]", run(rule, sv, sv).getViolations().get(0).getValues().get("$v"),
                "the finding renders the set as before");
        assertEquals(1, fires("distinct(VISITNUM)", "contains($v, " + q("2.5") + ")", sv, sv));
        assertEquals(1,
                fires("distinct(VISITNUM)", "count(minus($v, [" + q("1") + "])) == 1", sv, sv),
                "a set operation compares the member's text, as before");
        assertEquals(2, fires("distinct(VISITNUM)", "XCHAR in $v", sv, sv),
                "a character probe meets a numeric member's text, as == compares a STRING probe"
                        + " with a numeric cell");
    }


    /**
     * T2 fold M1: a tuple that went through a set operation keeps its numeric component as the
     * tuple key's member ({@code Minus.setElement}), so {@code tuple(…) [not] in} meets it — the
     * probe tuple builds a {@code NumberMember}, the set's text component never met it ({@code not
     * in} fired on every row). {@code minus} and {@code union} (the unplanned-visit shape), and
     * {@code is_prefix_of} ({@code OrderedLists}): two 12-digit neighbours are two tuples there
     * too, as tuple keys are (D64h). A scalar set element stays its text (the pin in
     * {@link #aNumericMemberRendersAndReadsAsItsTextEverywhereElse}).
     */
    @Test
    void aTupleThroughASetOperationKeepsItsNumericComponent()
    {
        IDataTable sv = RealTableFixture.of("SV").str("DOMAIN", "SV", "SV")
                .str("USUBJID", "S1", "S1").dbl("VISITNUM", 1.0, 2.0).build();
        IDataTable tv = RealTableFixture.of("TV").str("USUBJID", "S1").dbl("VISITNUM", 1.0).build();
        assertEquals(1,
                fires("minus(distinct([USUBJID, VISITNUM]), distinct([USUBJID, VISITNUM],"
                        + " domain=TV))", "tuple(USUBJID, VISITNUM) in $v", sv, tv),
                "(S1, 2) is the one visit TV does not plan");
        assertEquals(1,
                fires("minus(distinct([USUBJID, VISITNUM]), distinct([USUBJID, VISITNUM],"
                        + " domain=TV))", "tuple(USUBJID, VISITNUM) not in $v", sv, tv),
                "(S1, 1) is planned: not in fires once, not on every row");
        assertEquals(1,
                fires("union(distinct([USUBJID, VISITNUM], domain=TV), distinct([USUBJID,"
                        + " VISITNUM], domain=TV))", "tuple(USUBJID, VISITNUM) in $v", sv, tv),
                "(S1, 1) is in the union");
        IDataTable ref = RealTableFixture.of("RF").str("USUBJID", "S1").dbl("XSEQ", 5.0).build();
        IDataTable xx = RealTableFixture.of("XX").str("DOMAIN", "XX").str("USUBJID", "S1")
                .dbl("XSEQ", 4.9999999999994).build();
        assertEquals(0,
                fires("distinct([USUBJID, XSEQ], domain=RF)",
                        "is_prefix_of(distinct([USUBJID, XSEQ]), $v)", xx, ref),
                "(S1, 4.9999999999994) is no prefix of [(S1, 5)]");
        assertEquals(1,
                fires("distinct([USUBJID, XSEQ], domain=RF)",
                        "is_prefix_of(distinct([USUBJID, XSEQ], domain=RF), $v)", xx, ref),
                "the control: [(S1, 5)] is a prefix of itself");
    }


    /**
     * T2 fold L4: a lifted numeric kernel reads a numeric member's EXACT value
     * ({@code ElementwiseLift.element}), not its cleaned text — {@code abs(distinct(D))} over the
     * sub-floor {@code 5e-14} answered {@code 0}.
     */
    @Test
    void aLiftedKernelReadsANumericMembersExactValue()
    {
        IDataTable dd = RealTableFixture.of("DD").str("DOMAIN", "DD", "DD")
                .str("USUBJID", "S1", "S2").dbl("D", 5e-14, -2.5).build();
        List<?> lifted = list("abs(distinct(D))", dd);
        assertEquals(2, lifted.size(), String.valueOf(lifted));
        assertEquals(5e-14,
                ((net.cumba.datatable.values.IDataValue) lifted.get(0)).getValueAsDouble(),
                "abs of the exact value, not of its rendering \"0\"");
        assertEquals(2.5,
                ((net.cumba.datatable.values.IDataValue) lifted.get(1)).getValueAsDouble());
    }
}
