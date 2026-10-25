package net.cumba.corej.core.expr.eval;

import static net.cumba.corej.core.expr.eval.VectorLayerTest.col;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.util.BitSet;
import java.util.List;
import net.cumba.corej.core.RulePackageLoader;
import net.cumba.corej.core.exec.RuleExecutionResult;
import net.cumba.corej.core.exec.RuleExecutionStatus;
import net.cumba.corej.core.exec.RuleRunnerCalls;
import net.cumba.corej.core.exec.ScalarSemantics;
import net.cumba.corej.core.exec.Violation;
import net.cumba.corej.core.model.Rule;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.testkit.MockTable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * {@code PLAN-corej-engine-gaps-send} G-206, owner ruling GS4 (b) (2026-10-23): {@code is_numeric}
 * and {@code is_integer} ({@code ScalarSemantics.isIntegerString}) reject the three texts
 * {@code Double.parseDouble} accepts only because they are Java's literal grammar — surrounding
 * whitespace, an {@code f} / {@code d} type suffix, a hexadecimal floating literal — while
 * everything the 2026-09-14 ruling names (a sign, an exponent, {@code 1.}, {@code .5}) stays
 * numeric. The two predicates are held to the SAME matrix, as the old javadoc demanded ("if those
 * are to be rejected, they must be rejected in both"). Then the SEND shape that found it:
 * {@code is_numeric(split_by("100; 150", ";"))} no longer accepts the blank-led token.
 *
 * <p>
 * {@code num()} is deliberately NOT moved (phase 0: it parses through the comparison family's text
 * coercion, a separate site; a conversion answers a value where a predicate answers a judgement) —
 * the last row measures that difference so it cannot drift unnoticed.
 * </p>
 */
class NumericTextStrictFormsTest
{

    /** Texts GS4 (b) rejects, each with the reason it was ever accepted. */
    private static final List<String> REJECTED = List.of(" 150", "150 ", " 1 ", "\t7", "5f", "5F",
            "5d", "1.5D", "0x1p3", "0X1P3", "0x10",
            // J-a fold R4 LOW: Double.parseDouble trims every char <= U+0020, not only whitespace
            "\u00017", "150\u001F");

    /** Texts the 2026-09-14 ruling names, or implies, as numeric. */
    private static final List<String> ACCEPTED = List.of("150", "1e5", "1E5", "+5", "-3", ".5",
            "+.5", "1.", "007", "1.2E-10", "3.0");

    /** Whole numbers among the accepted forms, and the ones that are not whole. */
    private static final List<String> WHOLE = List.of("150", "1e2", "+5", "-3", "1.", "007", "3.0");

    private static final List<String> NOT_WHOLE = List.of("3.5", ".5", "1.2E-10");

    private static BitSet bits(int... rows)
    {
        BitSet b = new BitSet();
        for (int r : rows)
        {
            b.set(r);
        }
        return b;
    }


    @Test
    @DisplayName("is_numeric: the three JDK-only forms are rejected, the ruled forms stay numeric")
    void isNumericRejectsTheJdkOnlyForms()
    {
        IDataTable rejected = MockTable.of().col("X", REJECTED.toArray(String[]::new)).build();
        assertEquals(new BitSet(), Primitives.isNumeric(col(rejected, "X"), REJECTED.size(), false),
                "none of " + REJECTED + " is numeric");
        BitSet all = new BitSet();
        all.set(0, REJECTED.size());
        assertEquals(all, Primitives.isNumeric(col(rejected, "X"), REJECTED.size(), true),
                "not is_numeric fires on every one");

        IDataTable accepted = MockTable.of().col("X", ACCEPTED.toArray(String[]::new)).build();
        BitSet everyRow = new BitSet();
        everyRow.set(0, ACCEPTED.size());
        assertEquals(everyRow, Primitives.isNumeric(col(accepted, "X"), ACCEPTED.size(), false),
                "all of " + ACCEPTED + " are numeric");
    }


    @Test
    @DisplayName("is_integer / isIntegerString: the same rejections, the same acceptances")
    void isIntegerRejectsTheSameForms()
    {
        for (String s : REJECTED)
        {
            assertFalse(ScalarSemantics.isIntegerString(s), s);
            assertTrue(ScalarSemantics.isJdkOnlyNumberForm(s), s);
        }
        for (String s : WHOLE)
        {
            assertTrue(ScalarSemantics.isIntegerString(s), s);
            assertFalse(ScalarSemantics.isJdkOnlyNumberForm(s), s);
        }
        for (String s : NOT_WHOLE)
        {
            assertFalse(ScalarSemantics.isIntegerString(s), s);
            assertFalse(ScalarSemantics.isJdkOnlyNumberForm(s), s + " is a number, not whole");
        }
        // Through the vector predicate: a Char column, the whole-number rows only.
        IDataTable t = MockTable.of().col("X", "150", " 150", "5f", "0x1p3", "1e2", "3.5").build();
        assertEquals(bits(0, 4), Primitives.isInteger(col(t, "X"), 6));
        assertEquals(bits(1, 2, 3, 5),
                TestBitSets.complement(Primitives.isInteger(col(t, "X"), 6), 6));
    }


    @Test
    @DisplayName("a numeric-typed cell is untouched: no text is involved")
    void aNumericCellNeverTakesTheTextPath()
    {
        IDataTable t = MockTable.of().colLong("N", 150L, -3L).build();
        assertEquals(bits(0, 1), Primitives.isNumeric(col(t, "N"), 2, false));
        assertEquals(bits(0, 1), Primitives.isInteger(col(t, "N"), 2));
    }

    // ------------------------------------------------------------------ the SEND shape

    private static final String SPLIT_RULE = """
            {"rules":{"S1":{"Core":{"Id":"T-G206-SPLIT"},"Sensitivity":"Record",
             "Scope":{"Domains":{"Include":["ALL"]}},
             "Check":{"expression":"not empty(QVAL) and all(is_numeric(split_by(QVAL, \\";\\")))"},
             "Outcome":{"Message":"m","Output_Variables":["QVAL"]}}}}""";

    /** {@code num()} keeps the plain parse: the row is reported where is_numeric now says no. */
    private static final String NUM_RULE = """
            {"rules":{"N1":{"Core":{"Id":"T-G206-NUM"},"Sensitivity":"Record",
             "Scope":{"Domains":{"Include":["ALL"]}},
             "Check":{"expression":"not is_numeric(QVAL) and num(QVAL) == 150"},
             "Outcome":{"Message":"m","Output_Variables":["QVAL"]}}}}""";

    private static Rule rule(String json, String key) throws IOException
    {
        Rule r = RulePackageLoader.loadFromString(json).getRules().get(key);
        assertNull(r.getLoadError(), r.getLoadError());
        return r;
    }


    @Test
    @DisplayName("is_numeric(split_by(\"100; 150\", \";\")) rejects the blank-led token (COREJ-SEND-0329 / 1062)")
    void splitTokensWithALeadingBlankAreNotNumeric() throws IOException
    {
        // Row 0: "100;150" — every token numeric -> fires. Row 1: "100; 150" — the second token
        // is " 150", not numeric since GS4 (b) -> silent (it fired until 2026-10-24). Row 2: a
        // single numeric cell. Row 3: " 150" alone — a cell with a leading blank is not numeric.
        IDataTable supp = MockTable.of().name("SUPPLB")
                .col("QVAL", "100;150", "100; 150", "9.5", " 150").build();
        RuleExecutionResult r = RuleRunnerCalls.execute(rule(SPLIT_RULE, "S1"), supp, _ -> null,
                "SUPPLB", null, null, null);
        assertEquals(RuleExecutionStatus.EXECUTED, r.getStatus(), r.getStatusMessage());
        assertEquals(List.of(1L, 3L),
                r.getViolations().stream().map(Violation::getRowNumber).toList(),
                "rows 1 and 3 (1-based) fire: every token numeric; rows 2 and 4 carry \" 150\"");
    }


    @Test
    @DisplayName("num() is not moved: a blank-led text still converts, where is_numeric says no")
    void numKeepsThePlainParse() throws IOException
    {
        IDataTable supp = MockTable.of().name("SUPPLB").col("QVAL", " 150", "150", "abc").build();
        RuleExecutionResult r = RuleRunnerCalls.execute(rule(NUM_RULE, "N1"), supp, _ -> null,
                "SUPPLB", null, null, null);
        assertEquals(RuleExecutionStatus.EXECUTED, r.getStatus(), r.getStatusMessage());
        assertEquals(List.of(1L), r.getViolations().stream().map(Violation::getRowNumber).toList(),
                "\" 150\": not is_numeric, yet num() reads 150 — the documented difference");
    }
}
