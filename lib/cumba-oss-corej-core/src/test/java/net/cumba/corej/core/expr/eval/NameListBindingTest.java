package net.cumba.corej.core.expr.eval;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.Map;
import java.util.stream.Stream;
import net.cumba.corej.core.ExprNesting;
import net.cumba.corej.core.expr.CheckExpressionParser;
import net.cumba.corej.core.expr.ast.Expr;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * {@link NameListBinding#firstValueRead} — the loader's twin of stage A's name-list judgement for a
 * tree stage A never walks — finds a name-list binding read as a value wherever it stands, and
 * admits it at a splice slot, a splice slot's list literal included (Pack CJ-2 W1, the WALK
 * survivors of {@code firstRead} and {@code argumentRead}).
 */
class NameListBindingTest
{

    private static final String WHERE = "the binding $v";

    /** {@code $m} holds two column names. */
    private static final Map<String, Expr> NAME_LISTS = Map.of("$m",
            CheckExpressionParser.parse("[AETERM, AEDECOD]"));

    private static String firstValueRead(String text)
    {
        return NameListBinding.firstValueRead(CheckExpressionParser.parse(text), NAME_LISTS, WHERE);
    }


    static Stream<ExprNesting.Placed> valueReadPlacements()
    {
        return ExprNesting.operand("$m", "AETERM", "USUBJID == \"x\"").stream();
    }


    /** A value read of {@code $m} is the same refusal wherever it stands, a list item included. */
    @ParameterizedTest(name = "{0}")
    @MethodSource("valueReadPlacements")
    void aValueReadIsRefusedWhereverItStands(ExprNesting.Placed placed)
    {
        assertEquals(WHERE + ": " + NameListBinding.hint("$m", NAME_LISTS.get("$m")),
                firstValueRead(placed.text()), placed.position());
    }


    /**
     * Under {@code domain=} a qualified name-list member is refused only as a {@code by=} sort key
     * (Pack CJ-2 W5, the NC BOOLRET row of {@code splicedAsSortKey}): a call without {@code by=},
     * or whose {@code by=} does not hold the binding, splices it through.
     */
    @Test
    void aQualifiedMemberIsRefusedUnderDomainOnlyAsASortKey()
    {
        Expr held = CheckExpressionParser.parse("[USUBJID, DM.USUBJID]");
        Expr.Call grouped = (Expr.Call) ((Expr.Binary) CheckExpressionParser
                .parse("record_count(domain=DM, group=$keys) > 0")).left();
        assertNull(NameListBinding.domainPrefixRefusal(grouped, "$keys", held, null));
        Expr.Call otherKeys = (Expr.Call) CheckExpressionParser
                .parse("sequence(AESEQ, domain=DM, group=$keys, by=[AESEQ])");
        assertNull(NameListBinding.domainPrefixRefusal(otherKeys, "$keys", held, null),
                "by= sorts on other keys: the binding is spliced at group= only");
        Expr.Call sorted = (Expr.Call) CheckExpressionParser
                .parse("sequence(AESEQ, domain=DM, by=$keys)");
        assertEquals("the Check: sequence splices the qualified name DM.USUBJID (from $keys) into"
                + " its by= sort keys under domain= — a sort key is a column of the ordered table,"
                + " written bare",
                NameListBinding.domainPrefixRefusal(sorted, "$keys", held, "the Check"));
    }


    /**
     * At a splice slot the reference is the admitted read — written alone and as a member of the
     * slot's list literal — while a computed member of that list is still walked.
     */
    @Test
    void aSpliceSlotsListAdmitsTheReferenceAndWalksTheRest()
    {
        assertNull(firstValueRead("max(AESEQ, group=$m) > 0"));
        assertNull(firstValueRead("max(AESEQ, group=[$m, USUBJID]) > 0"));
        assertEquals(WHERE + ": " + NameListBinding.hint("$m", NAME_LISTS.get("$m")),
                firstValueRead("max(AESEQ, group=[upper($m), USUBJID]) > 0"));
    }


    /**
     * A tree that reads no name-list binding is no refusal, its composites included (Pack CJ-2 W6,
     * the NULLEMPTY row of {@code firstReadOf}): an {@code and} / {@code or} none of whose parts
     * reads {@code $m} answers nothing.
     */
    @Test
    void aCompositeThatReadsNoNameListIsNoRefusal()
    {
        assertNull(firstValueRead("USUBJID == \"x\" and AETERM == \"y\""));
        assertNull(firstValueRead("USUBJID == \"x\" or AETERM == \"y\""));
    }


    /**
     * The qualified {@code --} member's refusal names the place only when given one (Pack CJ-2 W6,
     * the NULL row of {@code domainPrefixRefusal}'s second sentence).
     */
    @Test
    void theQualifiedDoubleDashRefusalNamesThePlaceOnlyWhenGivenOne()
    {
        Expr held = CheckExpressionParser.parse("[USUBJID, DM.--SEQ]");
        Expr.Call grouped = (Expr.Call) ((Expr.Binary) CheckExpressionParser
                .parse("record_count(domain=DM, group=$keys) > 0")).left();
        String sentence = "record_count splices DM.--SEQ (from $keys) under domain= — a `--` inside"
                + " a qualified name resolves against different datasets on the two sides; name the"
                + " column explicitly";
        assertEquals(sentence, NameListBinding.domainPrefixRefusal(grouped, "$keys", held, null));
        assertEquals("the Check: " + sentence,
                NameListBinding.domainPrefixRefusal(grouped, "$keys", held, "the Check"));
    }
}
