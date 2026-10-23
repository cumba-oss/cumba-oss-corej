package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import net.cumba.corej.core.expr.CheckExpressionParser;
import net.cumba.corej.core.expr.ast.Expr;
import net.cumba.corej.core.model.CompiledBinding;
import org.junit.jupiter.api.Test;

/**
 * CJ-2 W5 (BOOLRET / RETVAL): {@link GroupSplice}'s member predicates answered both ways, and the
 * splice lists of a call with more than one list slot.
 */
class GroupSpliceMemberTest
{

    @Test
    void onlyABoundComputedOrValueMemberSplices()
    {
        assertFalse(GroupSplice.splices(List.of()));
        assertFalse(GroupSplice.splices(
                List.of(new GroupSplice.Name("USUBJID"), new GroupSplice.Sided("AESEQ", "CMSEQ"))));
        assertTrue(GroupSplice
                .splices(List.of(new GroupSplice.Name("USUBJID"), new GroupSplice.Bound("$keys"))));
        assertTrue(GroupSplice.splices(List.of(
                GroupSplice.Computed.of(CheckExpressionParser.parse("concat(USUBJID, AESEQ)")))));
    }


    private static EvaluationContext ctx(Map<String, Object> variables)
    {
        return EvaluationContext.builder().table(RealTables.of("AE").str("AESTDTC", "2020").build())
                .variables(variables).build();
    }


    private static GroupSplice.Value value(String text)
    {
        return new GroupSplice.Value(CheckExpressionParser.parse(text), text, false);
    }


    /**
     * A member keys by the duration hull when it is the written marker, or a {@code $} reference
     * whose compiled binding holds the one-argument {@code duration(…)} marker — not a plain
     * column, not an unbound {@code $} name, not a binding holding anything else.
     */
    @Test
    void onlyTheDurationMarkerOrABindingHoldingItKeysByTheHull()
    {
        Expr marker = CheckExpressionParser.parse("duration(AESTDTC)");
        Map<String, Object> bindings = Map.of("$d",
                new BindingValue(new CompiledBinding("$d", marker, List.of(), null)), "$c",
                new BindingValue(new CompiledBinding("$c",
                        CheckExpressionParser.parse("concat(AESTDTC, \"x\")"), List.of(), null)),
                "$raw", "not a binding");
        EvaluationContext ctx = ctx(bindings);
        assertTrue(GroupSplice.hullKeyed(new GroupSplice.Value(marker, "duration(AESTDTC)", true),
                ctx));
        assertTrue(GroupSplice.hullKeyed(value("$d"), ctx));
        assertFalse(GroupSplice.hullKeyed(value("AESTDTC"), ctx), "a plain column");
        assertFalse(GroupSplice.hullKeyed(value("$c"), ctx), "a binding holding no marker");
        assertFalse(GroupSplice.hullKeyed(value("$raw"), ctx), "a value that is no binding");
        assertFalse(GroupSplice.hullKeyed(value("$unbound"), ctx), "no binding at all");
    }


    @Test
    void everyListSlotOfACallIsASpliceList()
    {
        Expr.Call call = (Expr.Call) CheckExpressionParser
                .parse("is_not_unique_member_set(members=[AETERM, AEDECOD], group=[USUBJID])");
        Expr members = call.kwargs().get("members");
        Expr group = call.kwargs().get("group");
        assertEquals(List.of(members, group), GroupSplice.spliceLists(call));
    }


    /**
     * CJ-2 W6 (NULL): the {@code --} and qualified-name refusals are {@code domain=} refusals only
     * — without {@code domain=} a spliced {@code DM.--SEQ} passes through, and under
     * {@code domain=} a sort key's advice refuses a QUALIFIED name, never a bare one.
     */
    @Test
    void theSpliceRefusalsApplyUnderDomainOnly()
    {
        List<GroupSplice.Member> keys = List.of(new GroupSplice.Bound("$k"));
        assertEquals(List.of("DM.--SEQ"), GroupSplice.splice("is_sorted_by", "by=", keys,
                ctx(Map.of("$k", List.of("DM.--SEQ"))), false, null));
        assertEquals(List.of("AESEQ"), GroupSplice.splice("is_sorted_by", "by=", keys,
                ctx(Map.of("$k", List.of("AESEQ"))), true, "name the column bare"));
        GroupSplice.GroupSpliceException refused = org.junit.jupiter.api.Assertions
                .assertThrows(GroupSplice.GroupSpliceException.class,
                        () -> GroupSplice.splice("is_sorted_by", "by=", keys,
                                ctx(Map.of("$k", List.of("DM.AESEQ"))), true,
                                "name the column bare"));
        assertTrue(refused.getMessage().contains("name the column bare"), refused.getMessage());
    }


    /**
     * CJ-2 W7 (MATH): under {@code domain=} a spliced qualified name whose column half is a
     * {@code --} name is refused by its own sentence — even where the slot passes a qualified name
     * through (no advice).
     */
    @Test
    void aSplicedQualifiedDoubleDashNameIsRefusedUnderDomain()
    {
        List<GroupSplice.Member> keys = List.of(new GroupSplice.Bound("$k"));
        GroupSplice.GroupSpliceException refused = org.junit.jupiter.api.Assertions.assertThrows(
                GroupSplice.GroupSpliceException.class, () -> GroupSplice.splice("record_count",
                        "group= member", keys, ctx(Map.of("$k", List.of("DM.--SEQ"))), true, null));
        assertTrue(
                refused.getMessage().contains("splices DM.--SEQ under domain= — a `--` inside a"
                        + " qualified name resolves against different datasets on the two sides"),
                refused.getMessage());
        assertEquals(List.of("DM.AESEQ"),
                GroupSplice.splice("record_count", "group= member", keys,
                        ctx(Map.of("$k", List.of("DM.AESEQ"))), true, null),
                "the control: a named column passes through");
    }
}
