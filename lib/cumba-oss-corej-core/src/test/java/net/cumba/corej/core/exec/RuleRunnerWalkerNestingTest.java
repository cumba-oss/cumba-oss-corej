package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import net.cumba.corej.core.ExprNesting;
import net.cumba.corej.core.NoCheckAssertions;
import net.cumba.corej.core.expr.CheckExpressionParser;
import net.cumba.corej.core.model.CheckCondition;
import net.cumba.corej.core.model.CheckConditionExpression;
import net.cumba.corej.core.model.Rule;
import net.cumba.datatable.DataTableMeta;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.testkit.MockTable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * {@link RuleRunner}'s static walkers at every composite position (Pack CJ-2 W1, lane C): the
 * operand-prefix gate ({@code referencesOperandPrefix}), the carry-over gate
 * ({@code referencesCarryOverOperand}), the static column census ({@code referencedNames}) and the
 * Fix #15 leaf inference ({@code collectCheckLeafColumns}). Each was tested with its hit at the top
 * level only, so a walker that skipped a {@code not}, an {@code or} part, a comparison's operand, a
 * list item or a call argument passed; here every placement must give the top-level answer.
 */
class RuleRunnerWalkerNestingTest
{

    private static final ObjectMapper MAPPER = new ObjectMapper();

    /** The neutral condition of the census walkers: it reads no column of its own. */
    private static final String NO_COLUMN = "1 == 1";

    private static CheckCondition checkOf(String json)
    {
        try
        {
            return MAPPER.readValue(json, CheckCondition.class);
        }
        catch (JsonProcessingException e)
        {
            throw new IllegalArgumentException("bad test fixture: " + json, e);
        }
    }


    private static Rule ruleOf(String expression)
    {
        Rule rule = new Rule();
        rule.setCheck(
                new CheckConditionExpression(CheckExpressionParser.parse(expression), expression));
        return rule;
    }


    /**
     * The hit at every expression position, as the one {@code expression} leaf, then the top-level
     * hit at every position of the Check tree.
     */
    private static Stream<ExprNesting.Placed> treeAndExpression(String hit, String partner)
    {
        return Stream.concat(
                ExprNesting
                        .operandAndCall(hit, partner, NoCheckAssertions.NEUTRAL_CHECK)
                        .map(p -> new ExprNesting.Placed("expression/" + p.position(),
                                ExprNesting.expression(p.text()))),
                ExprNesting.checkTree(hit + " == " + partner, NoCheckAssertions.NEUTRAL_CHECK)
                        .stream()
                        .map(p -> new ExprNesting.Placed("tree/" + p.position(), p.text())));
    }


    static Stream<ExprNesting.Placed> libraryOperandPlacements()
    {
        return treeAndExpression("library_variable_role", "\"x\"");
    }


    static Stream<ExprNesting.Placed> carryOverPlacements()
    {
        return ExprNesting.operandAndCall("library_variable_label_values", "\"x\"",
                NoCheckAssertions.NEUTRAL_CHECK);
    }


    static Stream<ExprNesting.Placed> columnPlacements()
    {
        return ExprNesting.operandAndCall("ZZHIT", "\"x\"", NO_COLUMN);
    }


    /**
     * The leaf target is a comparison's LEFT operand only (the Fix #15 transcription), so the hit
     * is a whole condition, placed at every condition position and every Check-tree position.
     */
    static Stream<ExprNesting.Placed> leafPlacements()
    {
        String hit = "ZZHIT == \"x\"";
        return Stream.concat(
                ExprNesting.condition(hit, NO_COLUMN).stream()
                        .map(p -> new ExprNesting.Placed("expression/" + p.position(),
                                ExprNesting.expression(p.text()))),
                ExprNesting.checkTree(hit, NO_COLUMN).stream()
                        .map(p -> new ExprNesting.Placed("tree/" + p.position(), p.text())));
    }


    /** A bare {@code library_} operand anywhere in the Check arms the operand gate. */
    @ParameterizedTest
    @MethodSource("libraryOperandPlacements")
    void theOperandPrefixIsFoundAtEveryPosition(ExprNesting.Placed placed)
    {
        CheckCondition check = checkOf(placed.text());
        assertTrue(RuleRunner.referencesOperandPrefix(check, "library_"), placed.text());
        assertFalse(RuleRunner.referencesOperandPrefix(check, "define_"), placed.text());
    }


    /**
     * The carry-over operand is found at every position, and the same expression with a plain
     * column in its place is not gated — the half an "every member reads it" walk would get wrong.
     */
    @ParameterizedTest
    @MethodSource("carryOverPlacements")
    void theCarryOverOperandIsFoundAtEveryPositionAndOnlyThere(ExprNesting.Placed placed)
    {
        assertTrue(
                RuleRunner.referencesCarryOverOperand(CheckExpressionParser.parse(placed.text())),
                placed.text());
        String without = placed.text().replace("library_variable_label_values", "AETERM");
        assertFalse(RuleRunner.referencesCarryOverOperand(CheckExpressionParser.parse(without)),
                without);
    }


    /** The static column census reads a column wherever it stands in the Check. */
    @ParameterizedTest
    @MethodSource("columnPlacements")
    void aColumnIsReferencedAtEveryPosition(ExprNesting.Placed placed)
    {
        assertEquals(Set.of("ZZHIT"), RuleRunner.referencedNames(ruleOf(placed.text())),
                placed.text());
    }


    /** The Fix #15 inference projects a leaf's target wherever the leaf stands. */
    @ParameterizedTest
    @MethodSource("leafPlacements")
    void aLeafTargetIsInferredAtEveryPosition(ExprNesting.Placed placed)
    {
        DataTableMeta meta = MockTable.of().name("AE").col("ZZHIT", "a").build().getMetaData();
        assertEquals(List.of("ZZHIT"),
                List.copyOf(RuleRunner.collectCheckLeafColumns(checkOf(placed.text()), meta)),
                placed.text());
    }


    /**
     * {@code readsVariableCursor}'s per-variable-map probe ({@code containsPerVariableMapCall}) at
     * a binding root that is a call or a comparison (review MED-2 of CJ-2 W1): a VAR-cursor binding
     * with no per-variable map call anywhere is handed over against the COLUMN, whatever its root.
     * The probe's FALSE path through the binary arm is reached by the comparison roots; its list
     * arm is reached through the membership operand of {@code varname() in [...]} — a list literal
     * cannot itself be a VAR-cursor binding's root (a list binding holds plain literals only). A
     * probe that answered "map builder" there would hand the binding over against the row context,
     * where {@code varname()} names no column. The AETERM cells name the variables AESEQ (row 1)
     * and AETERM (row 3).
     */
    @ParameterizedTest
    @CsvSource(delimiter = '|', value =
    {
            "call | upper(varname()) | $v == AETERM | 1,3",
            "binary-subst | varname() ~ /^(.*)$/$1/ | $v == AETERM | 1,3",
            "binary-membership | varname() in [\"AESEQ\", \"AETERM\"] | $v and AETERM == \"x\" | 2,2"
    })
    void aVariableCursorBindingIsHandedOverAgainstTheColumnWhateverItsRoot(String position,
            String binding, String check, String expectedRows)
    {
        IDataTable t = MockTable.of().name("AE").col("USUBJID", "S1", "S2", "S3")
                .col("AETERM", "AESEQ", "x", "AETERM").colLong("AESEQ", 1L, 2L, 3L).build();
        Rule rule = NoCheckIsALoadErrorTest.load(check, List.of("USUBJID"), List.of("$v", binding));
        assertNull(rule.getLoadError(), position + ": " + rule.getLoadError());
        RuleExecutionResult result = RuleRunnerCalls.execute(rule, t);
        assertEquals(RuleExecutionStatus.EXECUTED, result.getStatus(), result.getMessage());
        // one finding per (row, variable): the membership binding is true for AESEQ and AETERM,
        // so row 2 (AETERM "x") fires once for each
        assertEquals(expectedRows, result.getViolations().stream()
                .sorted(Comparator.comparingLong(Violation::getRowNumber))
                .map(v -> String.valueOf(v.getRowNumber())).collect(Collectors.joining(",")),
                position);
    }


    /**
     * CJ-2 W5 (SIDEFX): the static column census reads every compiled binding's expression too — a
     * column only a binding reads is referenced.
     */
    @Test
    void aColumnOnlyABindingReadsIsReferenced()
    {
        Rule rule = ruleOf("$b == \"x\"");
        rule.setCompiledBindings(List.of(new net.cumba.corej.core.model.CompiledBinding("$b",
                CheckExpressionParser.parse("upper(ZZBOUND)"), List.of(), null)));
        assertEquals(Set.of("ZZBOUND"), RuleRunner.referencedNames(rule));
    }

}
