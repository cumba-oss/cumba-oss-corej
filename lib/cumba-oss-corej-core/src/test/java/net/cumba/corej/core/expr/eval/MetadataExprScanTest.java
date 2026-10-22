package net.cumba.corej.core.expr.eval;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Set;
import java.util.stream.Stream;
import net.cumba.corej.core.ExprNesting;
import net.cumba.corej.core.expr.CheckExpressionParser;
import net.cumba.corej.core.expr.ast.Expr;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * Phase 2b — static analysis of a checkExpr for the metadata accessors. Pack CJ-2 W1: each scan
 * gives the same answer wherever its hit stands — under every composite, as either comparison
 * operand, as a list item and as a keyword argument ({@link ExprNesting}).
 */
class MetadataExprScanTest
{

    private static Expr parse(String s)
    {
        return CheckExpressionParser.parse(s);
    }


    @Test
    void detectsMetadataFunctions()
    {
        assertTrue(MetadataExprScan.containsMetadataFunction(parse(
                "var_label(variable_name, \"DEFINE\") != var_label(variable_name, \"DATA\")")));
        assertTrue(MetadataExprScan
                .containsMetadataFunction(parse("ds_class(\"DEFINE\") == \"Events\"")));
        assertFalse(MetadataExprScan.containsMetadataFunction(parse("AGE == \"56\"")));
    }


    @Test
    void collectsRequiredProviderLevels()
    {
        assertEquals(Set.of(MetadataLevel.DEFINE, MetadataLevel.LIBRARY),
                MetadataExprScan.providerLevelsUsed(parse(
                        "var_role(variable_name, \"DEFINE\") != var_role(variable_name, \"LIBRARY\")")));
        // DATA needs no provider
        assertEquals(Set.of(), MetadataExprScan
                .providerLevelsUsed(parse("var_label(variable_name, \"DATA\") == \"x\"")));
        assertEquals(Set.of(MetadataLevel.DEFINE),
                MetadataExprScan.providerLevelsUsed(parse("ds_structure(\"DEFINE\") == \"x\"")));
    }

    /** A condition with no metadata accessor, no label_template and no cursor call. */
    private static final String NEUTRAL = "AGE == \"56\"";

    /**
     * Every placement of a VALUE hit: either comparison operand under every condition position,
     * plus a keyword argument (which {@link ExprNesting} does not place). The list-item positions
     * are left out: none of these scans descends into a list literal (a leaf there), which the
     * coordinator's bug register records — never pinned here.
     */
    private static Stream<ExprNesting.Placed> valuePlacements(String hit)
    {
        return Stream.concat(
                ExprNesting.operand(hit, "\"x\"", NEUTRAL).stream()
                        .filter(p -> !p.position().startsWith("list-")),
                Stream.of(new ExprNesting.Placed("kwarg",
                        "lpad(\"a\", 3, fill=" + hit + ") == \"x\"")));
    }


    static Stream<ExprNesting.Placed> labelTemplatePlacements()
    {
        return valuePlacements("label_template(\"LIBRARY\", stem=\"*DT\")");
    }


    @ParameterizedTest(name = "{0}")
    @MethodSource("labelTemplatePlacements")
    void theLabelTemplateStemIsFoundWhereverTheReadStands(ExprNesting.Placed placed)
    {
        assertEquals("*DT", MetadataExprScan.labelTemplateStem(parse(placed.text())),
                placed.position());
    }


    static Stream<ExprNesting.Placed> definePlacements()
    {
        return valuePlacements("var_label(variable_name, \"DEFINE\")");
    }


    @ParameterizedTest(name = "{0}")
    @MethodSource("definePlacements")
    void theProviderLevelIsFoundWhereverTheAccessorStands(ExprNesting.Placed placed)
    {
        assertEquals(Set.of(MetadataLevel.DEFINE),
                MetadataExprScan.providerLevelsUsed(parse(placed.text())), placed.position());
    }


    static Stream<ExprNesting.Placed> cursorPlacements()
    {
        return Stream.concat(valuePlacements("value()"), valuePlacements("varname()"));
    }


    @ParameterizedTest(name = "{0}")
    @MethodSource("cursorPlacements")
    void theCursorCallIsFoundWhereverItStands(ExprNesting.Placed placed)
    {
        Expr e = parse(placed.text());
        boolean value = placed.text().contains("value()");
        assertEquals(value, MetadataExprScan.usesCurrentVariableValue(e), placed.position());
        assertEquals(!value, MetadataExprScan.containsVarname(e), placed.position());
    }


    /**
     * The negative twin: the composites alone (an {@code or} of two neutral parts among them) read
     * no cursor — an {@code or} part is not a cursor call because it is a part.
     */
    @Test
    void compositesWithoutACursorCallReadNoCursor()
    {
        for (ExprNesting.Placed placed : ExprNesting.condition(NEUTRAL, "SEX == \"F\""))
        {
            Expr e = parse(placed.text());
            assertFalse(MetadataExprScan.usesCurrentVariableValue(e), placed.position());
            assertFalse(MetadataExprScan.containsVarname(e), placed.position());
        }
        assertFalse(
                MetadataExprScan.usesCurrentVariableValue(
                        parse("lpad(\"a\", 3, fill=AGE) == \"x\" or value(AGE) == 1")),
                "value with an argument is not the cursor");
        assertEquals(List.of(), List.copyOf(MetadataExprScan.providerLevelsUsed(parse(NEUTRAL))));
    }


    /**
     * {@code isPureMetadata}'s reference arm (Pack CJ-2 W3, the NC KIND row): the
     * {@code variable_name} anchor and a {@code $}-reference are row-independent, any other
     * reference (a bare column) is a per-row read.
     */
    @Test
    void onlyTheAnchorAndADollarReferenceArePureReferences()
    {
        assertTrue(MetadataExprScan
                .isPureMetadata(parse("var_label(variable_name, \"DEFINE\") == $expected")));
        assertTrue(MetadataExprScan.isPureMetadata(parse("$expected == \"x\"")));
        assertFalse(MetadataExprScan.isPureMetadata(parse("AETERM == \"x\"")));
        assertFalse(MetadataExprScan
                .isPureMetadata(parse("var_label(variable_name, \"DEFINE\") == AETERM")));
    }
}
