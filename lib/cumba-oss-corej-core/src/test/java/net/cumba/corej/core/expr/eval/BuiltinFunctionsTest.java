package net.cumba.corej.core.expr.eval;

import static net.cumba.corej.core.expr.eval.VectorLayerTest.col;
import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.BitSet;
import java.util.List;
import net.cumba.corej.core.exec.EvaluationContext;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.testkit.MockTable;
import net.cumba.datatable.values.MissingValue;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.junit.jupiter.MockitoExtension;

/**
 * Phase 2 — verifies the built-in {@link net.cumba.corej.core.expr.eval.spi.BuiltinFunctions}
 * resolve through the {@link FunctionRegistry} and compute correctly, including the
 * calendar-validating date family that intentionally diverges from the legacy structural checks.
 */
@ExtendWith(MockitoExtension.class)
class BuiltinFunctionsTest
{

    private static Vector value(String name, int rowCount, Vector... args)
    {
        Object out = FunctionRegistryCalls.resolve(name).apply(EvalRun.ofRowCount(rowCount),
                padded(name, args));
        return (Vector) out;
    }


    private static BitSet bool(String name, int rowCount, Vector... args)
    {
        Object out = FunctionRegistryCalls.resolve(name).apply(EvalRun.ofRowCount(rowCount),
                padded(name, args));
        return (BitSet) out;
    }


    /**
     * {@code not <predicate>} over {@code rowCount} rows — the spelling of the retired negative
     * twins ({@code invalid_date}, {@code invalid_duration}, {@code PLAN-language-retirements} F12
     * / F13).
     */
    private static BitSet not(BitSet answer, int rowCount)
    {
        BitSet out = (BitSet) answer.clone();
        out.flip(0, rowCount);
        return out;
    }


    /**
     * Phase 6b: implementations receive one (possibly null = absent optional) vector per declared
     * parameter — what {@code ArgumentBinder} + the compiler hand them — so the test pads the
     * positional arguments the same way (a collector descriptor stays flat).
     */
    private static List<Vector> padded(String name, Vector... args)
    {
        java.util.ArrayList<Vector> list = new java.util.ArrayList<>(java.util.Arrays.asList(args));
        FunctionDescriptor d = FunctionRegistry.descriptor(name);
        if (d != null && d.maxArity() != Integer.MAX_VALUE)
        {
            while (list.size() < d.parameters().size())
            {
                list.add(null);
            }
        }
        return list;
    }


    private static BitSet bits(int... rows)
    {
        BitSet bs = new BitSet();
        for (int r : rows)
        {
            bs.set(r);
        }
        return bs;
    }


    /** Resolves a function with a context-bound run so the function can read the table. */
    private static Vector valueOn(String name, IDataTable t, int rowCount, Vector... args)
    {
        EvaluationContext ctx = EvaluationContext.builder().table(t).build();
        Object out = FunctionRegistryCalls.resolve(name).apply(new EvalRun(ctx, 0, rowCount),
                padded(name, args));
        return (Vector) out;
    }


    @Test
    void lowerUpper()
    {
        // upper("") = "" (D34 #1, a present empty string); upper(«missing») is that missing with
        // its identity kept (register D36, D85c): row 2 is "", row 3 MIS, row 4 MIS_A. The
        // fixture is real — MockTable cannot mint a .A (see MissingCellTables).
        IDataTable t = MissingCellTables.strings("X", "AbC", "xyz", "", MissingValue.MIS,
                MissingValue.MIS_A);
        Vector lo = value("lower", 5, col(t, "X"));
        assertEquals("abc", lo.asString(0));
        assertPresentEmpty(lo, 2); // lower("") -> "" (present, not missing)
        assertMissing(lo, 3, MissingValue.MIS); // lower(MIS) -> MIS
        assertMissing(lo, 4, MissingValue.MIS_A); // lower(.A) -> .A, not a fresh MIS
        Vector up = value("upper", 5, col(t, "X")); // alias
        assertEquals("XYZ", up.asString(1));
        assertPresentEmpty(up, 2); // upper("") -> ""
        assertMissing(up, 3, MissingValue.MIS);
        assertMissing(up, 4, MissingValue.MIS_A);
    }


    /**
     * The row is a present empty string: NOT missing on the typed carrier (D34 #1) and its text is
     * {@code ""}. Asserted through {@link TypedValue#isMissing()}, never {@code Vector.isMissing},
     * which is the F3 fold and is true for any {@code ""}.
     */
    private static void assertPresentEmpty(Vector v, int row)
    {
        TypedValue tv = v.value(row);
        assertFalse(tv.isMissing(), "row " + row + " is a present \"\", not a missing");
        assertEquals("", v.asString(row), "row " + row);
    }


    /** The row carries exactly {@code expected} — the identity, not merely "some missing". */
    private static void assertMissing(Vector v, int row, MissingValue expected)
    {
        assertSame(expected, v.value(row).missing(), "row " + row + " carries " + expected);
    }


    @Test
    void caseFoldOverACollectionFoldsElementWiseAndStaysACollection()
    {
        // EC-28(a) / D7 (Fix #131). The case-insensitive contains twins lower to
        // `contains(upper(ref), upper(lit))` (CheckToExpr:276-279), so if upper() flattened a
        // collection to its toString() the membership branch in Primitives could never see it and
        // `contains_case_insensitive` over a $-list would silently stay a substring probe on the
        // rendered list — the exact defect EC-28 fixes for the case-SENSITIVE pair.
        Vector sets = new ComputedVector(2, net.cumba.datatable.values.DataValueType.STRING,
                row -> row == 0 ? List.of("yes", "n") : List.of("Y"));

        Vector up = value("upper", 2, sets);

        assertEquals(List.of("YES", "N"), up.value(0).present());
        assertEquals(List.of("Y"), up.value(1).present());

        // And the whole point: the folded collection reaches exact membership, so "Y" does NOT
        // match the element "YES" the way a substring probe on "[YES, N]" would have.
        assertEquals(bits(1), Primitives.contains(up, ConstVector.of("Y"), 2));
        assertEquals(bits(0),
                TestBitSets.complement(Primitives.contains(up, ConstVector.of("Y"), 2), 2)); // does_not_contain
    }


    @Test
    void len()
    {
        // ⭐ D13 / SPEC §4(4)'s len limb: len("") is 0 — an empty string is a PRESENT value of
        // length zero (D34 #1) — while len(«missing») is MISSING, because a MissingValue has no
        // length. This assertion previously pinned len(«missing») == 0, the pre-D13 answer, and is
        // re-expected rather than deleted so the boundary between the two stays visible: the pair
        // of rows below IS the ruling.
        IDataTable t = MockTable.of().col("X", "abcd", "", "z", (String) null).build();
        Vector l = value("len", 4, col(t, "X")); // alias of len
        assertEquals(4.0, l.asDouble(0));
        assertFalse(l.isMissing(1));
        assertEquals(0.0, l.asDouble(1)); // "" -> length 0 (a present value)
        assertEquals(1.0, l.asDouble(2));
        assertMissing(l, 3, MissingValue.MIS); // len(«missing») is MISSING, not 0 (D13)
    }


    /**
     * The three identity rows of a non-string function (register D85c / D86a,
     * {@code PLAN-missing-identity-nonstring-functions}): the rows {@code first},
     * {@code first + 1}, {@code first + 2} hold {@code MIS}, {@code .A}, {@code .B} on input, and
     * the result carries exactly that missing — never a fresh {@code MIS} for a {@code .A}.
     * Asserted on {@link TypedValue#missing()}, never the F3 {@code Vector.isMissing} fold.
     */
    private static void assertIdentityRows(Vector v, int first)
    {
        assertMissing(v, first, MissingValue.MIS);
        assertMissing(v, first + 1, MissingValue.MIS_A);
        assertMissing(v, first + 2, MissingValue.MIS_B);
    }


    @Test
    void lenAndCharKeepTheInputsMissingIdentity()
    {
        // D85c: len(.A) is .A — a MissingValue has no length, and the missing it is carries on.
        // len("") stays 0 (a present value of length zero, D34 #1); char("") stays the computed
        // MIS (no first character) — "" is not a missing input, so it has no identity to keep.
        IDataTable t = MissingCellTables.strings("X", "ab", "", MissingValue.MIS,
                MissingValue.MIS_A, MissingValue.MIS_B);
        Vector l = value("len", 5, col(t, "X"));
        assertEquals(2.0, l.asDouble(0));
        assertFalse(l.value(1).isMissing(), "len(\"\") is a present 0");
        assertEquals(0.0, l.asDouble(1));
        assertIdentityRows(l, 2);

        Vector c = value("char", 5, col(t, "X"));
        assertEquals(97.0, c.asDouble(0));
        assertMissing(c, 1, MissingValue.MIS); // char("") -> the computed MIS
        assertIdentityRows(c, 2);
    }


    @Test
    void numericFunctionsKeepTheInputsMissingIdentityOverDoubleAndLong()
    {
        // abs / round / floor / ceil over a DOUBLE and a LONG column: the missing input's own cell
        // is handed through the LONG / DOUBLE result vector (the d36 carrier reads the identity
        // from the cell, not from the declared type).
        IDataTable t = MissingCellTables.of("T")
                .dbl("D", 2.5, MissingValue.MIS, MissingValue.MIS_A, MissingValue.MIS_B)
                .lng("L", 3L, MissingValue.MIS, MissingValue.MIS_A, MissingValue.MIS_B).build();
        double[] onDouble =
        {
                2.5, 3.0, 2.0, 3.0
        };
        String[] fns =
        {
                "abs", "round", "floor", "ceil"
        };
        for (int i = 0; i < fns.length; i++)
        {
            Vector d = value(fns[i], 4, col(t, "D"));
            assertEquals(onDouble[i], d.asDouble(0), fns[i] + "(2.5)");
            assertIdentityRows(d, 1);
            Vector l = value(fns[i], 4, col(t, "L"));
            assertEquals(3.0, l.asDouble(0), fns[i] + "(3)");
            assertIdentityRows(l, 1);
        }
    }


    @Test
    void numKeepsTheInputsMissingIdentityAndFeedsAbs()
    {
        // num(.A) is .A — without it abs(num(X)), the authored route into abs under the
        // column-type gate, would still answer MIS for X = .A. num("") and num("abc") stay the
        // computed MIS (present, but not a number).
        IDataTable s = MissingCellTables.strings("X", "-1.5", "", "abc", MissingValue.MIS,
                MissingValue.MIS_A, MissingValue.MIS_B);
        Vector n = Primitives.numConversion(col(s, "X"), 6);
        assertEquals(-1.5, n.asDouble(0));
        assertMissing(n, 1, MissingValue.MIS); // num("") -> computed MIS
        assertMissing(n, 2, MissingValue.MIS); // num("abc") -> computed MIS
        assertIdentityRows(n, 3);
        Vector a = value("abs", 6, n);
        assertEquals(1.5, a.asDouble(0));
        assertMissing(a, 2, MissingValue.MIS);
        assertIdentityRows(a, 3); // abs(num(.A)) -> .A

        IDataTable t = MissingCellTables.of("T")
                .dbl("D", 2.5, MissingValue.MIS, MissingValue.MIS_A, MissingValue.MIS_B)
                .lng("L", 3L, MissingValue.MIS, MissingValue.MIS_A, MissingValue.MIS_B).build();
        Vector nd = Primitives.numConversion(col(t, "D"), 4);
        assertEquals(2.5, nd.asDouble(0));
        assertIdentityRows(nd, 1);
        Vector nl = Primitives.numConversion(col(t, "L"), 4);
        assertEquals(3.0, nl.asDouble(0));
        assertIdentityRows(nl, 1);
    }


    @Test
    void dateComponentsAndHullBoundsKeepTheInputsMissingIdentity()
    {
        // A missing input is that missing; a present "" or junk cell has nothing to extract and
        // stays the computed MIS.
        IDataTable t = MissingCellTables.strings("X", "2024-03-15", "", "junk", MissingValue.MIS,
                MissingValue.MIS_A, MissingValue.MIS_B);
        for (String fn : List.of("year", "month", "day", "earliest_possible", "latest_possible"))
        {
            Vector v = value(fn, 6, col(t, "X"));
            assertFalse(v.value(0).isMissing(), fn + " of a complete date is present");
            assertMissing(v, 1, MissingValue.MIS); // fn("") -> computed MIS
            assertMissing(v, 2, MissingValue.MIS); // fn("junk") -> computed MIS
            assertIdentityRows(v, 3);
        }
    }


    @Test
    void splitByKeepsTheInputsMissingIdentityAsAScalar()
    {
        // FINDINGS I1's missing half: split_by(.A, ",") is .A — the input's own cell, a scalar
        // (so NF §1 / NNL §1 hold: no list, hence no element). split_by("", ",") is the one-token
        // list [""] (SVY OQ2, owner 2026-10-16: tokens = delimiters + 1 — was the computed MIS).
        IDataTable t = MissingCellTables.strings("X", "a,b", "", MissingValue.MIS,
                MissingValue.MIS_A, MissingValue.MIS_B);
        Vector v = value("split_by", 5, col(t, "X"), ConstVector.of(","));
        assertEquals(List.of("a", "b"), v.value(0).present());
        assertEquals(List.of(""), v.value(1).present(), "split_by(\"\", \",\") is [\"\"]");
        assertIdentityRows(v, 2);
    }


    @Test
    void numOfNonFiniteTextIsTheComputedMissing()
    {
        // SVY OQ3 (owner 2026-10-16, "agree to a: MIS"): text whose parse overflows or spells a
        // non-finite value is not a number the engine can hold — num() answers the computed MIS,
        // as is_numeric answers false for the same text. A finite parse is unchanged.
        IDataTable s = MissingCellTables.strings("X", "1e400", "Infinity", "-Infinity", "NaN",
                "1e300", "-2.5", MissingValue.MIS_A);
        Vector n = Primitives.numConversion(col(s, "X"), 7);
        assertMissing(n, 0, MissingValue.MIS); // num("1e400"): overflows to +Infinity
        assertMissing(n, 1, MissingValue.MIS);
        assertMissing(n, 2, MissingValue.MIS);
        assertMissing(n, 3, MissingValue.MIS);
        assertEquals(1e300, n.asDouble(4));
        assertEquals(-2.5, n.asDouble(5));
        assertMissing(n, 6, MissingValue.MIS_A); // num(.A) is .A
        // Control: a NUMERIC cell holding ±Infinity (a Parquet / RDS / Delta payload) is handed
        // through unchanged — the ruling exempts a numeric cell.
        IDataTable d = MissingCellTables.of("T")
                .dbl("D", Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY, 3.0).build();
        Vector nd = Primitives.numConversion(col(d, "D"), 3);
        assertEquals(Double.POSITIVE_INFINITY, nd.asDouble(0));
        assertEquals(Double.NEGATIVE_INFINITY, nd.asDouble(1));
        assertEquals(3.0, nd.asDouble(2));
    }


    @Test
    void colrefKeepsTheMissingIdentityOfTheFirstHop()
    {
        // Rows 0-2: the FIRST hop is missing -> that missing, its own cell (D85c). Row 3 is the
        // present happy path. One test per hop, so each hop's hand-through has its own red.
        IDataTable t = MissingCellTables.of("T")
                .str("IDVAR", MissingValue.MIS, MissingValue.MIS_A, MissingValue.MIS_B, "N")
                .dbl("N", 1.0, 1.0, 1.0, 2.0).build();
        Vector r = valueOn("colref", t, 4, col(t, "IDVAR"));
        assertIdentityRows(r, 0);
        assertFalse(r.value(3).isMissing(), "a present second hop is present");
    }


    @Test
    void colrefKeepsTheMissingIdentityOfTheSecondHop()
    {
        // Rows 1-3: the first hop names N and N's cell on that row is missing -> the named
        // column's own missing (a column read keeps its cell's identity, TR §E). Row 0 is the
        // present happy path.
        IDataTable t = MissingCellTables.of("T").str("IDVAR", "N", "N", "N", "N")
                .dbl("N", 2.0, MissingValue.MIS, MissingValue.MIS_A, MissingValue.MIS_B).build();
        Vector r = valueOn("colref", t, 4, col(t, "IDVAR"));
        assertFalse(r.value(0).isMissing(), "a present second hop is present");
        assertIdentityRows(r, 1);
    }


    @Test
    void presence()
    {
        IDataTable t = MockTable.of().col("X", "v", "", (String) null).build();
        assertEquals(bits(1, 2), bool("empty", 3, col(t, "X")));
        assertEquals(bits(0), TestBitSets.complement(bool("empty", 3, col(t, "X")), 3));
        assertEquals(bits(2), bool("is_missing", 3, col(t, "X")),
                "is_missing is strict (D50): \"\" is present, only the null cell is missing");
    }


    /**
     * D50 (owner 2026-10-05: <i>"is_missing() is for misisng and empty() is for missing or
     * \"\""</i>): {@code is_missing(x)} is true only for a {@code MissingValue} — every identity,
     * {@code MIS} and the special missings alike — and {@code ""} is a present value (D34 #1);
     * {@code empty(x)} keeps folding both.
     */
    @Test
    void isMissingIsTrueOnlyForAMissingValue()
    {
        IDataTable chars = MockTable.of().col("X", "v", "", "").build();
        assertEquals(bits(), bool("is_missing", 3, col(chars, "X")), "is_missing(\"\") is false");
        assertEquals(bits(1, 2), bool("empty", 3, col(chars, "X")), "empty(\"\") is true");
        IDataTable nums = MissingCellTables.of("T")
                .dbl("N", 2.0, MissingValue.MIS, MissingValue.MIS_A, MissingValue.MIS_B).build();
        assertEquals(bits(1, 2, 3), bool("is_missing", 4, col(nums, "N")),
                "is_missing(MIS) and every special missing are true");
        assertEquals(bits(1, 2, 3), bool("empty", 4, col(nums, "N")));
        assertEquals(bits(), bool("is_missing", 2, ConstVector.of("")), "a constant \"\" too");
        assertEquals(bits(0, 1), bool("is_missing", 2, ConstVector.computedMissing()),
                "the computed MIS");
    }


    @Test
    void substringFamily()
    {
        IDataTable t = MockTable.of().col("X", "HELLO", "WORLD", "").build();
        assertEquals(bits(0), bool("contains", 3, col(t, "X"), ConstVector.of("ELL")));
        // Empty-string literal fix (A.2): does_not_contain "ELL" now fires on the "" row (2) too.
        assertEquals(bits(1, 2),
                TestBitSets.complement(bool("contains", 3, col(t, "X"), ConstVector.of("ELL")), 3));
        assertEquals(bits(0), bool("starts_with", 3, col(t, "X"), ConstVector.of("HE")));
        assertEquals(bits(0), bool("ends_with", 3, col(t, "X"), ConstVector.of("LO")));
    }


    @Test
    void substringFamilyColumnNeedle()
    {
        // Phase 1 — the substring predicates accept a per-row column needle (arg1), firing per row
        // where the LHS contains/starts-with/ends-with the row's own NEEDLE value.
        IDataTable t = MockTable.of().col("X", "HELLO", "WORLD", "ABCDE")
                .col("NEEDLE", "ELL", "XYZ", "ABC").build();
        // contains: row 0 "HELLO".contains("ELL") = true; row 1 "WORLD".contains("XYZ") = false;
        // row 2 "ABCDE".contains("ABC") = true.
        assertEquals(bits(0, 2), bool("contains", 3, col(t, "X"), col(t, "NEEDLE")));
        // does_not_contain is the polarity inverse of contains (decision #1 / #5).
        assertEquals(bits(1),
                TestBitSets.complement(bool("contains", 3, col(t, "X"), col(t, "NEEDLE")), 3));
        // starts_with: row 2 "ABCDE".startsWith("ABC") = true; the others false.
        assertEquals(bits(2), bool("starts_with", 3, col(t, "X"), col(t, "NEEDLE")));
        // ends_with: none of the cells end with their row's needle.
        assertEquals(bits(), bool("ends_with", 3, col(t, "X"), col(t, "NEEDLE")));
    }


    @Test
    void substringFamilyMissingNeedleAnswersFalse()
    {
        // ⭐ R2-20 re-expectation (owner, 2026-09-17): a genuinely-missing needle makes all three
        // answer FALSE — D13's principle, "a MissingValue is not a string", reaching its fifth,
        // sixth and seventh site. This test used to pin the OPPOSITE ("decision #1": the needle
        // folded to "" and contains/starts_with/ends_with fired on EVERY row). ⚠ Note what that
        // means for the negated surface, which is the consequence the owner accepted:
        // does_not_contain now fires on every row where contains used to.
        // ⚑ MockTable.col(name, (String) null) yields a genuine MissingValue cell (DataValues.of
        // (null) → MIS) — NOT the "" a real character buffer would substitute. That is exactly
        // the identity this arm keys on; the blank control lives in SubstringMissingLimbTest.
        IDataTable t = MockTable.of().col("X", "HELLO", "WORLD")
                .col("NEEDLE", (String) null, (String) null).build();
        assertEquals(bits(), bool("contains", 2, col(t, "X"), col(t, "NEEDLE")));
        assertEquals(bits(), bool("starts_with", 2, col(t, "X"), col(t, "NEEDLE")));
        assertEquals(bits(), bool("ends_with", 2, col(t, "X"), col(t, "NEEDLE")));
        assertEquals(bits(0, 1),
                TestBitSets.complement(bool("contains", 2, col(t, "X"), col(t, "NEEDLE")), 2));
    }


    @Test
    void substringFamilyEmptyLiteralNeedleStillMatchesEveryRow()
    {
        // ⚠ The D96c boundary in one test: an explicit "" literal needle is a PRESENT empty string
        // and still matches every row — it is NOT a missing, and R2-20 did not touch it. Until
        // that ruling this test was named "…MatchesMissingNeedle" and the two were the same thing.
        IDataTable t = MockTable.of().col("X", "HELLO", "WORLD").build();
        assertEquals(bits(0, 1), bool("contains", 2, col(t, "X"), ConstVector.of("")));
        assertEquals(bits(0, 1), bool("starts_with", 2, col(t, "X"), ConstVector.of("")));
        assertEquals(bits(0, 1), bool("ends_with", 2, col(t, "X"), ConstVector.of("")));
        assertEquals(bits(),
                TestBitSets.complement(bool("contains", 2, col(t, "X"), ConstVector.of("")), 2));
    }


    @Test
    void equalsIgnoreCaseFn()
    {
        IDataTable t = MockTable.of().col("X", "abc", "ABC", "xyz").build();
        assertEquals(bits(0, 1), bool("equalsIgnoreCase", 3, col(t, "X"), ConstVector.of("ABC")));
    }


    @Test
    void affixValueFamily()
    {
        // prefix(x, n) / suffix(x, n): first/last n characters; shorter-than-n → WHOLE string
        // (legacy extractPrefix/extractSuffix). prefix("", n) = "" (D34 #1); prefix(«missing», n)
        // is that missing, identity kept (D36). Row 2 is "", row 3 MIS, row 4 MIS_A.
        IDataTable t = MissingCellTables.strings("X", "FAKE", "F", "", MissingValue.MIS,
                MissingValue.MIS_A);
        Vector p = value("prefix", 5, col(t, "X"), ConstVector.of(2.0));
        assertEquals("FA", p.asString(0)); // prefix("ABCD"-like,2) -> "FA"
        assertEquals("F", p.asString(1), "shorter than n → whole string");
        assertPresentEmpty(p, 2); // prefix("",2) -> ""
        assertMissing(p, 3, MissingValue.MIS); // prefix(MIS,2) -> MIS
        assertMissing(p, 4, MissingValue.MIS_A); // prefix(.A,2) -> .A
        Vector s = value("suffix", 5, col(t, "X"), ConstVector.of(2.0));
        assertEquals("KE", s.asString(0));
        assertEquals("F", s.asString(1));
        assertPresentEmpty(s, 2); // suffix("",2) -> ""
        assertMissing(s, 3, MissingValue.MIS);
        assertMissing(s, 4, MissingValue.MIS_A);
        // a non-integral / non-positive n yields the whole string (legacy null-length contract)
        Vector whole = value("prefix", 5, col(t, "X"), ConstVector.of(0.0));
        assertEquals("FAKE", whole.asString(0));
    }


    @Test
    void affixMissingNIsThatMissingCombinedPerD86a()
    {
        // A missing n (not a non-integral or non-positive one, which keep the whole-string rule)
        // makes the affix missing, the identities of x and n combined per D86a: one distinct
        // identity ⇒ that identity, two ⇒ MIS.
        IDataTable t = MissingCellTables.of("T")
                .str("X", "FAKE", "FAKE", MissingValue.MIS_A, MissingValue.MIS_A, "FAKE")
                .dbl("N", MissingValue.MIS_A, MissingValue.MIS, MissingValue.MIS,
                        MissingValue.MIS_A, 2.0)
                .build();
        for (String fn : List.of("prefix", "suffix"))
        {
            Vector v = value(fn, 5, col(t, "X"), col(t, "N"));
            assertMissing(v, 0, MissingValue.MIS_A); // fn("FAKE", .A) -> .A
            assertMissing(v, 1, MissingValue.MIS); // fn("FAKE", MIS) -> MIS
            assertMissing(v, 2, MissingValue.MIS); // fn(.A, MIS) -> MIS (two identities)
            assertMissing(v, 3, MissingValue.MIS_A); // fn(.A, .A) -> .A (one identity)
            assertFalse(v.value(4).isMissing(), fn + " over two present operands is present");
        }
        assertEquals("FA", value("prefix", 5, col(t, "X"), col(t, "N")).asString(4));
        assertEquals("KE", value("suffix", 5, col(t, "X"), col(t, "N")).asString(4));
    }


    @Test
    void integerFamily()
    {
        IDataTable t = MockTable.of().col("X", "5", "5.5", "abc").build();
        assertEquals(bits(0), bool("is_integer", 3, col(t, "X")));
        assertEquals(bits(1, 2), TestBitSets.complement(bool("is_integer", 3, col(t, "X")), 3));
    }


    @Test
    void charFirstCodePoint()
    {
        // char(x): the Unicode code point of the first character; "" ⇒ the computed MIS; a
        // missing input ⇒ that missing (D85c).
        // Row 0 "A" → 65; row 1 " abc" → 32 (leading space, the <= 32 boundary); row 2 "\tX" → 9
        // (a leading control char, also <= 32); row 3 "éxy" → 233 (multi-byte first char, U+00E9).
        IDataTable t = MockTable.of().col("X", "A", " abc", "\tX", "éxy", "", (String) null)
                .build();
        Vector c = value("char", 6, col(t, "X"));
        assertEquals(65.0, c.asDouble(0));
        assertEquals(32.0, c.asDouble(1)); // leading space (boundary used by char(value()) <= 32)
        assertEquals(9.0, c.asDouble(2)); // leading tab — a control char <= 32
        assertEquals(233.0, c.asDouble(3)); // first char of a multi-byte string
        assertMissing(c, 4, MissingValue.MIS); // char("") -> the computed missing
        assertMissing(c, 5, MissingValue.MIS); // char(«missing») -> that missing
    }


    @Test
    void isNumericBattery()
    {
        // PLAN-column-type-conformance follow-up, owner ruling 2026-09-14: is_numeric is
        // "the cell is a number, or its text parses as one". A numeric cell answers true
        // without touching its text; a character cell is parsed with Double.parseDouble.
        // That WIDENS the old hand-rolled scan -- 1., 1e5, +1 and +.5 are numeric now -- and it
        // FIXES a defect: the old scan rejected exponents, but String.valueOf(double) PRODUCES
        // them outside [1e-3, 1e7), so is_numeric(NUMCOL) answered false for a genuinely numeric
        // 0.00000000012 rendered "1.2E-10". GS4 (b), 2026-10-23 (gaps-send G-206): " 1 " is not
        // numeric — surrounding blanks are rejected (NumericTextStrictFormsTest has the full set).
        IDataTable t = MockTable.of()
                .col("X", "0", "-3", "3.5", "007", ".5", "1.", "1e5", "+1", " 1 ", "", "abc")
                .build();
        assertEquals(bits(0, 1, 2, 3, 4, 5, 6, 7), bool("is_numeric", 11, col(t, "X")));
    }


    @Test
    void validTestcdAndName()
    {
        IDataTable t = MockTable.of()
                .col("X", "AB", "ab", "_X9", "3AB", "ABCDEFGH", "ABCDEFGHI", "A-B", "").build();
        // is_valid_testcd (mixed case): accept "AB", "ab", "_X9", 8-char; reject leading-digit
        // "3AB", 9-char, "A-B", "".
        assertEquals(bits(0, 1, 2, 4), bool("is_valid_testcd", 8, col(t, "X")));
        // is_valid_name (uppercase only): "ab" now rejected.
        assertEquals(bits(0, 2, 4), bool("is_valid_name", 8, col(t, "X")));
    }


    @Test
    void hasAlphaHasDigit()
    {
        IDataTable t = MockTable.of().col("X", "Grade2", "abc", "123", "!?", "").build();
        assertEquals(bits(0, 1), bool("has_alpha", 5, col(t, "X")));
        assertEquals(bits(0, 2), bool("has_digit", 5, col(t, "X")));
    }


    @Test
    void durationFamily()
    {
        IDataTable t = MockTable.of().col("X", "P1Y", "XYZ", "").build();
        // Empty-string literal fix (A.4): not is_valid_duration (the retired invalid_duration)
        // fires
        // on the "" row (2).
        assertEquals(bits(1, 2),
                not(bool("is_valid_duration", 3, col(t, "X"), ConstVector.of(true)), 3));
        // is_valid_duration("")=false (function-examples.md "Boolean functions without an operator
        // alias"): "" is structurally invalid, so the "" row (2) does not fire.
        assertEquals(bits(0), bool("is_valid_duration", 3, col(t, "X")));

        // EC-20/EC-22: the retired invalid_duration defaulted negative=true (accept the signed
        // grammar); its spelling not is_valid_duration(x, negative=true) keeps that: a bare signed
        // duration (-P1D) is valid, only a malformed one (--P1Y) fires. is_valid_duration's own
        // default is negative=false (PLAN-language-retirements Q10), so it rejects both signed
        // rows.
        IDataTable s = MockTable.of().col("X", "-P1D", "--P1Y", "P2M").build();
        assertEquals(bits(1),
                not(bool("is_valid_duration", 3, col(s, "X"), ConstVector.of(true)), 3));
        assertEquals(bits(2), bool("is_valid_duration", 3, col(s, "X")));
    }


    @Test
    void dateFamilyCalendarValidates()
    {
        IDataTable t = MockTable.of().col("X", "2024-01-01", "2024-01", "2024-13").build();
        // complete: only the full valid date
        assertEquals(bits(0), bool("is_complete_date", 3, col(t, "X")));
        // partial (calendar-valid but missing components): "2024-01"; "2024-13" is invalid month
        assertEquals(bits(1), bool("is_partial_date", 3, col(t, "X")));
        // umbrella valid: rows 0 and 1; "2024-13" rejected by calendar validation
        assertEquals(bits(0, 1), bool("is_valid_date", 3, col(t, "X")));
        // not valid: the calendar-impossible month
        assertEquals(bits(2), not(bool("is_valid_date", 3, col(t, "X")), 3));

        // is_valid_date("")=false and is_valid_date(«missing»)=false (function-examples.md "Boolean
        // functions without an operator alias"): "" is structurally invalid, neither row fires.
        IDataTable e = MockTable.of().col("X", "", (String) null).build();
        assertEquals(new BitSet(), bool("is_valid_date", 2, col(e, "X")));
    }


    /**
     * {@code PLAN-invalid-date-iso-forms} IV1–IV3 — the forms SDTMIG 3.4 &sect;4.4.3 (p. 40,
     * omitted components) and &sect;4.4.3.2 (p. 41, interval with a duration half) license are
     * <b>valid</b>, hence <b>partial</b> ({@code isPartialDate = valid ∧ ¬complete}, IV3 (a) names
     * the flip). Since {@code PLAN-iso-masked-date-bounds} (MB1, MB4) an omitted hour or minute
     * with a known date is placed by its hull, rendered at its finest present component; the
     * unknown date (MB2) and the duration intervals (MB9) stay unplaceable and the hull builtins
     * answer the computed {@code MIS} for them. The last three rows are the rejected neighbours
     * that keep {@code not is_valid_date} non-vacuous.
     */
    @Test
    void igLicensedFormsAreValidPartialAndPlacedWhereTheyHaveAYear()
    {
        IDataTable t = MockTable.of()
                .col("X", "2003-12-15T-:15", "2003-12-15T13:-:17", "-----T07:15",
                        "2003-12-15T10:00/PT2H", "PT2H/2003-12-15T10:00", "2003-12-15T--:15",
                        "PT2H/PT2H", "PT2H")
                .build();
        assertEquals(bits(0, 1, 2, 3, 4), bool("is_valid_date", 8, col(t, "X")));
        assertEquals(bits(5, 6, 7), not(bool("is_valid_date", 8, col(t, "X")), 8));
        assertEquals(bits(0, 1, 2, 3, 4), bool("is_partial_date", 8, col(t, "X")));
        assertEquals(bits(0, 1, 2, 3, 4), bool("is_partial_date", 8, col(t, "X")));
        assertEquals(new BitSet(), bool("is_complete_date", 8, col(t, "X")));
        Vector earliest = value("earliest_possible", 8, col(t, "X"));
        Vector latest = value("latest_possible", 8, col(t, "X"));
        assertEquals("2003-12-15T00:15", earliest.asString(0), "row 2 of the table: the minute");
        assertEquals("2003-12-15T23:15", latest.asString(0));
        assertEquals("2003-12-15T13:00:17", earliest.asString(1), "row 3: the second");
        assertEquals("2003-12-15T13:59:17", latest.asString(1));
        // PLAN-iso-duration-interval-bounds: the duration intervals with a year are placed
        assertEquals("2003-12-15T10:00", earliest.asString(3), "start/duration: the start");
        assertEquals("2003-12-15T12:00", latest.asString(3), "start + PT2H, at the minute");
        assertEquals("2003-12-15T08:00", earliest.asString(4), "end - PT2H");
        assertEquals("2003-12-15T10:00", latest.asString(4), "duration/end: the end");
        for (int row : new int[]
        {
                2, 5, 6, 7
        })
        {
            assertMissing(earliest, row, MissingValue.MIS);
            assertMissing(latest, row, MissingValue.MIS);
        }
    }


    @Test
    void dateFamilyRejectsImpossibleDay()
    {
        IDataTable t = MockTable.of().col("X", "2023-02-29", "2024-02-29").build();
        // 2023 not leap -> not valid; 2024 leap -> valid complete
        assertEquals(bits(0), not(bool("is_valid_date", 2, col(t, "X")), 2));
        assertEquals(bits(1), bool("is_complete_date", 2, col(t, "X")));
        assertFalse(bool("is_valid_date", 2, col(t, "X")).get(0));
    }


    /**
     * Fix #157 — {@code is_complete_date_part} judges ONLY the leading {@code YYYY-MM-DD}. Rows are
     * the plan's confirmed truth table (PLAN-incomplete-date-rule-review.md §3b/§8.4): the value a
     * blank, malformed-structural, malformed-calendar, two truncations, a complete date, a complete
     * date with a TRUNCATED TIME, and a full datetime.
     */
    @Test
    void completeDatePartJudgesOnlyTheDatePortion()
    {
        IDataTable t = MockTable.of().col("X", "", "banana", "2020-13-45", "2020", "2020-01",
                "2020-01-15", "2020-01-15T10", "2020-01-15T10:30:00").build();
        // Rows 5/6/7 have a complete date portion. Row 6 ("2020-01-15T10", length 13) is the whole
        // point: is_complete_date REJECTS it and is_incomplete_date FIRES on it.
        assertEquals(bits(5, 6, 7), bool("is_complete_date_part", 8, col(t, "X")));
        assertEquals(bits(0, 1, 2, 3, 4),
                TestBitSets.complement(bool("is_complete_date_part", 8, col(t, "X")), 8));
        // The two established predicates, on the SAME column — this is the divergence being fixed.
        assertEquals(bits(5, 7), bool("is_complete_date", 8, col(t, "X")));
        assertEquals(bits(3, 4, 6), bool("is_partial_date", 8, col(t, "X")));
    }


    /**
     * Fix #157 — a genuine missing folds to {@code ""} exactly as {@code is_integer} does, so the
     * positive form stays false and the NEGATIVE form fires on a blank. That is what makes
     * {@code is_not_complete_date_part} a negative leaf needing an absent-column guard.
     */
    @Test
    void completeDatePartFoldsMissingToEmpty()
    {
        IDataTable t = MockTable.of().col("X", "2020-01-15", "", (String) null).build();
        assertEquals(bits(0), bool("is_complete_date_part", 3, col(t, "X")));
        assertEquals(bits(1, 2),
                TestBitSets.complement(bool("is_complete_date_part", 3, col(t, "X")), 3));
    }


    /**
     * Fix #157 — the pair is EXACTLY complementary (unlike {@code is_complete_date} /
     * {@code is_incomplete_date}, where a malformed value is neither), and the positive form is
     * bit-identical to the composed {@code is_complete_date(prefix(X, 10))} it replaces.
     */
    @Test
    void completeDatePartIsComplementaryAndEqualsComposedPrefixForm()
    {
        IDataTable t = MockTable.of()
                .col("X", "", "banana", "2020-13-45", "2020", "2020-01", "2020-01-15",
                        "2020-01-15T10", "2020-01-15T10:30:00", "2020-02-30", "2020-01-15Tbanana")
                .build();
        BitSet positive = bool("is_complete_date_part", 10, col(t, "X"));
        BitSet negative = TestBitSets.complement(bool("is_complete_date_part", 10, col(t, "X")),
                10);
        BitSet union = (BitSet) positive.clone();
        union.or(negative);
        BitSet intersection = (BitSet) positive.clone();
        intersection.and(negative);
        assertEquals(bits(0, 1, 2, 3, 4, 5, 6, 7, 8, 9), union, "the pair must cover every row");
        assertEquals(new BitSet(), intersection, "the pair must not overlap on any row");

        // The composed form the corpus would otherwise have to author.
        Vector ten = col(MockTable.of()
                .colLong("N", 10L, 10L, 10L, 10L, 10L, 10L, 10L, 10L, 10L, 10L).build(), "N");
        Vector prefixed = value("prefix", 10, col(t, "X"), ten);
        assertEquals(bool("is_complete_date", 10, prefixed), positive,
                "is_complete_date_part(X) must equal is_complete_date(prefix(X, 10))");
        // ... and it is NOT is_complete_date(X): row 6's truncated time is the whole difference.
        assertEquals(bits(5, 7), bool("is_complete_date", 10, col(t, "X")));
    }


    @Test
    void colrefTwoHopHappyPath()
    {
        // IDVAR names the column ("AESEQ"); colref reads AESEQ on the same row.
        IDataTable t = MockTable.of().col("IDVAR", "AESEQ").col("AESEQ", "1").build();
        Vector r = valueOn("colref", t, 1, col(t, "IDVAR"));
        assertEquals("1", r.asString(0));
    }


    @Test
    void colrefPerRowVaryingFirstHop()
    {
        // Each row's first hop names a different column; colref dereferences per row.
        IDataTable t = MockTable.of().col("IDVAR", "AESEQ", "CMSEQ").col("AESEQ", "1", "x")
                .col("CMSEQ", "y", "99").build();
        Vector r = valueOn("colref", t, 2, col(t, "IDVAR"));
        assertEquals("1", r.asString(0)); // IDVAR[0]=AESEQ -> AESEQ[0]=1
        assertEquals("99", r.asString(1)); // IDVAR[1]=CMSEQ -> CMSEQ[1]=99
    }


    /**
     * ⭐⭐ The second hop's column is ABSENT — and the assertion is on the VALUE channel, because the
     * F3 fold cannot see this at all (PLAN-null-free-value-channel, Class A site 2).
     *
     * <p>
     * ⚠⚠ <b>This test used to consist of its last line alone and was BLIND to the defect.</b>
     * {@code Vector.isMissing} is {@code ScalarSemantics.isMissing}, i.e.
     * {@code DataValueSupport.isEmptyOrMissing}, which folds {@code ""} and a {@code MissingValue}
     * together — so it answers {@code true} both for the computed {@code MissingValue.MIS} this arm
     * used to produce and for the {@code ""} an absent CHARACTER column actually owes (D76 / D34
     * #3). It is kept, unchanged, as the fold pin it always was; everything below it is the channel
     * that can tell the two apart.
     * </p>
     *
     * <p>
     * ⭐ Why {@code ""} and not {@code MIS}: an absent column is a CONSTANT-VALUE column whose value
     * is known up front for every row (owner, 2026-09-18). It has no declared type of its own, so
     * D76 reads the expectation off the RULE; a second hop resolved from DATA carries none, so
     * "otherwise char" applies — exactly as {@code DatasetLookup.lookupValue} rules the same case
     * for a joined dataset. The difference is observable: {@code MIS} sorts below every value under
     * phase 6c's D34 #5 order arm and {@code ""} does not.
     * </p>
     */
    @Test
    void colrefNamedColumnAbsentIsTheAbsentColumnDefault()
    {
        // First hop names a column that is not present (e.g. parent col not pre-merged).
        IDataTable t = MockTable.of().col("IDVAR", "NOPE").build();
        Vector r = valueOn("colref", t, 1, col(t, "IDVAR"));
        assertTrue(r.isMissing(0), "the F3 blank fold still folds it — and always did, either way");

        TypedValue tv = r.value(0);
        assertFalse(tv.isMissing(),
                "⛔ the VALUE is a present empty string, not a missing: an absent char column owes"
                        + " its type default (D76/D34 #3), and the computed MIS this produced"
                        + " before took the D34 #5 order arm below every value");
        assertEquals("", tv.present(), "and that default is \"\"");
    }


    /** The numeric arm of the same site: the RULE's own expectation makes MIS correct. */
    @Test
    void colrefNamedColumnAbsentIsMisWhenTheRuleNumericExpectsIt()
    {
        IDataTable t = MockTable.of().col("IDVAR", "NOPE").build();
        EvaluationContext ctx = EvaluationContext.builder().table(t)
                .numericExpectedColumns(java.util.Set.of("NOPE")).build();
        Vector r = (Vector) FunctionRegistryCalls.resolve("colref").apply(new EvalRun(ctx, 0, 1),
                padded("colref", col(t, "IDVAR")));

        TypedValue tv = r.value(0);
        assertTrue(tv.isMissing(), "a numeric-expected absent column is all-MIS (D34 #4)");
        assertSame(MissingValue.MIS, tv.missing(), "and the computed-missing identity is MIS");
    }


    @Test
    void colrefMissingFirstHopIsMissing()
    {
        // A missing/empty first hop yields a missing result (mirrors ValueResolver).
        IDataTable t = MockTable.of().col("IDVAR", (String) null).col("AESEQ", "1").build();
        Vector r = valueOn("colref", t, 1, col(t, "IDVAR"));
        assertMissing(r, 0, MissingValue.MIS); // that missing (D85c; .A: colrefKeeps…OfTheFirstHop)
    }


    @Test
    void absRoundFloorCeil()
    {
        // R2/R3 (PLAN-column-type-conformance): a raw Char column in a numeric function is a rule
        // defect and errors (see ColumnTypeGateTest); the authored numeric read is num(X), whose
        // conversion vector this test feeds directly. The Char fixture is kept ON PURPOSE — the
        // "abc" cell pins "non-numeric → missing" as distinct from the parsing cells, which a
        // colDouble fixture could not express.
        IDataTable t = MockTable.of().col("X", "-3.5", "2.5", "", "abc").build();
        Vector x = Primitives.numConversion(col(t, "X"), 4);
        Vector a = value("abs", 4, x);
        assertEquals(3.5, a.asDouble(0));
        assertMissing(a, 2, MissingValue.MIS); // num("") -> computed MIS -> abs keeps it
        assertMissing(a, 3, MissingValue.MIS); // non-numeric -> computed MIS

        // round is half-up toward +inf (Math.round): 2.5 -> 3, -3.5 -> -3.
        assertEquals(3.0, value("round", 4, x).asDouble(1));
        assertEquals(-3.0, value("round", 4, x).asDouble(0));
        // floor / ceil
        assertEquals(-4.0, value("floor", 4, x).asDouble(0));
        assertEquals(3.0, value("ceil", 4, x).asDouble(1));
    }


    @Test
    void trimConcatCoalesce()
    {
        // trim(" x ") = "x"; trim("") = "" (D34 #1); trim(«missing») is that missing, identity
        // kept (D36). Row 1 of A is "", row 3 MIS, row 4 MIS_A.
        IDataTable t = MissingCellTables.of("T")
                .str("A", " x ", "", "x", MissingValue.MIS, MissingValue.MIS_A)
                .str("B", "bar", "baz", "q", "w", "v").build();
        Vector tr = value("trim", 5, col(t, "A"));
        assertEquals("x", tr.asString(0)); // " x " -> "x"
        assertPresentEmpty(tr, 1); // trim("") -> ""
        assertMissing(tr, 3, MissingValue.MIS); // trim(MIS) -> MIS
        assertMissing(tr, 4, MissingValue.MIS_A); // trim(.A) -> .A

        // concat: a present "" contributes nothing; a missing operand makes the result that
        // missing (D36 names concat), identity kept.
        Vector cc = value("concat", 5, col(t, "A"), col(t, "B"));
        assertEquals(" x bar", cc.asString(0));
        assertEquals("baz", cc.asString(1)); // A "" contributes nothing
        assertMissing(cc, 3, MissingValue.MIS); // concat(MIS, "w") -> MIS
        assertMissing(cc, 4, MissingValue.MIS_A); // concat(.A, "v") -> .A

        // coalesce: first non-missing; A present at 0/2, "" (not-present) at 1 -> B.
        Vector co = value("coalesce", 5, col(t, "A"), col(t, "B"));
        assertEquals(" x ", co.asString(0));
        assertEquals("baz", co.asString(1));
    }


    @Test
    void concatIdentityCombinesPerD86a()
    {
        // One distinct missing identity among the operands ⇒ that identity; two ⇒ MIS; none ⇒ the
        // ordinary concatenation ("" is present and contributes nothing).
        IDataTable t = MissingCellTables.of("T")
                .str("A", MissingValue.MIS_A, "a", MissingValue.MIS_A, MissingValue.MIS_A, "", "a")
                .str("B", "b", MissingValue.MIS_A, MissingValue.MIS_A, MissingValue.MIS, "", "b")
                .str("C", "c", "c", "c", "c", "", MissingValue.MIS_A).build();
        Vector two = value("concat", 6, col(t, "A"), col(t, "B"));
        assertMissing(two, 0, MissingValue.MIS_A); // concat(.A, "b")
        assertMissing(two, 1, MissingValue.MIS_A); // concat("a", .A)
        assertMissing(two, 2, MissingValue.MIS_A); // concat(.A, .A)
        assertMissing(two, 3, MissingValue.MIS); // concat(.A, MIS)
        assertPresentEmpty(two, 4); // concat("", "") -> "" (present)
        assertEquals("ab", two.asString(5));
        Vector three = value("concat", 6, col(t, "A"), col(t, "B"), col(t, "C"));
        assertMissing(three, 0, MissingValue.MIS_A); // concat(.A, "b", "c")
        assertMissing(three, 3, MissingValue.MIS); // concat(.A, MIS, "c")
        assertPresentEmpty(three, 4); // concat("", "", "")
        assertMissing(three, 5, MissingValue.MIS_A); // concat("a", "b", .A) — the third operand
    }


    @Test
    void normalizeSpaceMissingAndEmpty()
    {
        // normalize_space(«missing») is that missing (D36, identity kept); normalize_space("") is
        // "" and PRESENT (D34 #1 — it used to answer MIS through the F3 Vector.isMissing fold).
        IDataTable t = MissingCellTables.strings("X", " a   b ", "", MissingValue.MIS,
                MissingValue.MIS_A);
        Vector v = value("normalize_space", 4, col(t, "X"));
        assertEquals("a b", v.asString(0));
        assertPresentEmpty(v, 1);
        assertMissing(v, 2, MissingValue.MIS);
        assertMissing(v, 3, MissingValue.MIS_A);
    }


    @Test
    void substringIdentityCombinesPerD86a()
    {
        // A missing x, start or length makes substring that missing, identities combined per
        // D86a; a present "" x is judged by the bounds rule: start 1 is past the end of a
        // length-0 string, so the slice is the present "" (SVY OQ1, 2026-10-16 — was the computed
        // MIS).
        IDataTable t = MissingCellTables.of("T")
                .str("X", MissingValue.MIS_A, "ABC", MissingValue.MIS_A, "ABC", MissingValue.MIS_A,
                        "", "ABC")
                .dbl("S", 1.0, MissingValue.MIS_A, MissingValue.MIS, 1.0, 1.0, 1.0, 1.0)
                .dbl("L", 2.0, 2.0, 2.0, MissingValue.MIS_A, MissingValue.MIS, 2.0, 2.0).build();
        Vector two = value("substring", 7, col(t, "X"), col(t, "S"));
        assertMissing(two, 0, MissingValue.MIS_A); // substring(.A, 1)
        assertMissing(two, 1, MissingValue.MIS_A); // substring("ABC", .A)
        assertMissing(two, 2, MissingValue.MIS); // substring(.A, MIS)
        assertEquals("ABC", two.asString(3));
        assertPresentEmpty(two, 5); // substring("", 1): past the end ⇒ "" (SVY OQ1)
        Vector three = value("substring", 7, col(t, "X"), col(t, "S"), col(t, "L"));
        assertMissing(three, 3, MissingValue.MIS_A); // substring("ABC", 1, .A)
        assertMissing(three, 4, MissingValue.MIS); // substring(.A, 1, MIS)
        assertPresentEmpty(three, 5); // substring("", 1, 2): past the end ⇒ "" (SVY OQ1)
        assertEquals("AB", three.asString(6)); // every operand present
    }


    @Test
    void concatCoalesceArity3()
    {
        IDataTable t = MissingCellTables.of("T").str("A", "x", "", "").str("B", "y", "q", "")
                .str("C", "z", "r", "").build();
        // concat/3: every "" here is a PRESENT empty string (D34 #1) and contributes nothing; a
        // genuinely missing operand is concatIdentityCombinesPerD86a's subject.
        Vector cc = value("concat", 3, col(t, "A"), col(t, "B"), col(t, "C"));
        assertEquals("xyz", cc.asString(0));
        assertEquals("qr", cc.asString(1)); // A "" -> contributes nothing
        assertPresentEmpty(cc, 2); // all "" -> "" (present)

        // coalesce/3: the first operand that is neither missing nor "" (empty()'s predicate,
        // PLAN-coalesce-empty-semantics); none qualifies on row 2, so the answer is the COMPUTED
        // missing, MIS — asserted on the typed carrier, not through the F3 Vector.isMissing fold
        // (which would be true for a "" answer as well).
        Vector co = value("coalesce", 3, col(t, "A"), col(t, "B"), col(t, "C"));
        assertEquals("x", co.asString(0));
        assertEquals("q", co.asString(1)); // A "" -> B
        assertMissing(co, 2, MissingValue.MIS); // all "" -> computed MIS
    }


    @Test
    void substringTwoArg()
    {
        IDataTable t = MissingCellTables.strings("X", "ABCDE", "", "AB");
        // 1-based start: start=2 -> "BCDE".
        Vector s2 = value("substring", 3, col(t, "X"), ConstVector.of(2.0));
        assertEquals("BCDE", s2.asString(0));
        // substring("", 2): the "" input is judged literally (no longer pre-treated as missing);
        // start=2 is past the end of a length-0 string, and a present start past the end is the
        // EMPTY SLICE, the present "" (SVY OQ1, owner 2026-10-16: "" as proposed — was the
        // computed MIS). Every "no result" row below is asserted on the typed carrier
        // (TypedValue.missing() == MIS), never through the F3 Vector.isMissing fold, which a
        // present "" answer would satisfy too.
        assertPresentEmpty(s2, 1);
        // start beyond length -> "" (SVY OQ1).
        assertPresentEmpty(value("substring", 3, col(t, "X"), ConstVector.of(5.0)), 2);
        // start == length (1-based) -> last char.
        assertEquals("B", value("substring", 3, col(t, "X"), ConstVector.of(2.0)).asString(2));
        // start < 1 -> computed MIS.
        assertMissing(value("substring", 3, col(t, "X"), ConstVector.of(0.0)), 0, MissingValue.MIS);
        // non-integral start -> computed MIS.
        assertMissing(value("substring", 3, col(t, "X"), ConstVector.of(2.5)), 0, MissingValue.MIS);
    }


    @Test
    void substringThreeArg()
    {
        IDataTable t = MissingCellTables.strings("X", "ABCDE");
        // start=2, length=3 -> "BCD".
        assertEquals("BCD",
                value("substring", 1, col(t, "X"), ConstVector.of(2.0), ConstVector.of(3.0))
                        .asString(0));
        // length past end is clamped.
        assertEquals("CDE",
                value("substring", 1, col(t, "X"), ConstVector.of(3.0), ConstVector.of(99.0))
                        .asString(0));
        // length <= 0 -> a PRESENT empty string.
        assertPresentEmpty(
                value("substring", 1, col(t, "X"), ConstVector.of(2.0), ConstVector.of(0.0)), 0);
        // non-integral length -> the computed MIS (typed carrier, not the F3 fold).
        assertMissing(value("substring", 1, col(t, "X"), ConstVector.of(2.0), ConstVector.of(1.5)),
                0, MissingValue.MIS);
        // SVY OQ1 (T1): a start past the end is the empty slice whatever the length — but a
        // non-integral length is an authoring error wherever the start is, so it keeps MIS.
        assertPresentEmpty(
                value("substring", 1, col(t, "X"), ConstVector.of(9.0), ConstVector.of(0.0)), 0);
        assertPresentEmpty(
                value("substring", 1, col(t, "X"), ConstVector.of(9.0), ConstVector.of(3.0)), 0);
        assertMissing(value("substring", 1, col(t, "X"), ConstVector.of(9.0), ConstVector.of(1.5)),
                0, MissingValue.MIS);
        // start < 1 keeps MIS, past the end or not
        assertMissing(value("substring", 1, col(t, "X"), ConstVector.of(0.0), ConstVector.of(2.0)),
                0, MissingValue.MIS);

        // substring("", 1, 1): "" is present (D34 #1) and start=1 is already past the end of a
        // length-0 string (from index 0 >= length 0), so the slice is the present "" (SVY OQ1).
        // substring(«missing», 1, 1) is that missing, identity kept (D36): MIS stays MIS and .A
        // stays .A — carried, not computed.
        IDataTable e = MissingCellTables.strings("X", "", MissingValue.MIS, MissingValue.MIS_A);
        Vector v = value("substring", 3, col(e, "X"), ConstVector.of(1.0), ConstVector.of(1.0));
        assertPresentEmpty(v, 0); // substring("",1,1) -> "" (SVY OQ1)
        assertMissing(v, 1, MissingValue.MIS); // substring(MIS,1,1) -> MIS
        assertMissing(v, 2, MissingValue.MIS_A); // substring(.A,1,1) -> .A
    }


    /**
     * D86a's second clause — <b>two or more distinct identities ⇒ {@code MIS}</b> — for every n-ary
     * string producer, over {@code .A} and {@code .B}. Every other identity row pairs {@code .A}
     * with {@code MIS}, where "the combined identity" and "the first operand's identity" can
     * coincide ({@code carrierCell} hands {@code MIS}'s own cell through); only a pair of two
     * <em>named</em> identities reaches {@code ScalarSemantics.computedMissing()}, so only these
     * rows tell the rule apart from a "first identity wins" slip. {@code assertAll}: each row is
     * judged and reported on its own, so a red names every row it reaches.
     */
    @Test
    void twoDistinctNamedIdentitiesCollapseToMisPerD86a()
    {
        IDataTable t = MissingCellTables.of("T").str("A", MissingValue.MIS_A)
                .str("B", MissingValue.MIS_B).str("S", "ABC").str("L", "b")
                .dbl("NA", MissingValue.MIS_A).dbl("NB", MissingValue.MIS_B).build();
        assertAll(
                () -> assertMissing(value("concat", 1, col(t, "A"), col(t, "B")), 0,
                        MissingValue.MIS), // concat(.A, .B)
                () -> assertMissing(value("concat", 1, col(t, "A"), col(t, "L"), col(t, "B")), 0,
                        MissingValue.MIS), // concat(.A, "b", .B)
                () -> assertMissing(value("prefix", 1, col(t, "A"), col(t, "NB")), 0,
                        MissingValue.MIS), // prefix(.A, n=.B)
                () -> assertMissing(value("suffix", 1, col(t, "A"), col(t, "NB")), 0,
                        MissingValue.MIS), // suffix(.A, n=.B)
                () -> assertMissing(value("substring", 1, col(t, "S"), col(t, "NA"), col(t, "NB")),
                        0, MissingValue.MIS)); // substring("ABC", .A, .B)
    }


    /**
     * Identity rows each judged on its own ({@code assertAll}), so a pre-D36 engine is shown red on
     * EVERY one of them rather than on the first failing row of a longer test with the rest red
     * only by argument: {@code suffix(.A, 2)} (the old fold answered {@code ""}), and a missing
     * {@code start} / {@code length} of {@code substring} (the old code minted a fresh
     * {@code MIS}).
     */
    @Test
    void suffixAndSubstringOperandsCarryTheirOwnIdentity()
    {
        IDataTable t = MissingCellTables.of("T").str("X", MissingValue.MIS_A).str("S", "ABC")
                .dbl("NA", MissingValue.MIS_A).build();
        assertAll(
                () -> assertMissing(value("suffix", 1, col(t, "X"), ConstVector.of(2.0)), 0,
                        MissingValue.MIS_A), // suffix(.A, 2) -> .A
                () -> assertMissing(value("substring", 1, col(t, "S"), col(t, "NA")), 0,
                        MissingValue.MIS_A), // substring("ABC", .A) -> .A
                () -> assertMissing(
                        value("substring", 1, col(t, "S"), ConstVector.of(1.0), col(t, "NA")), 0,
                        MissingValue.MIS_A)); // substring("ABC", 1, .A) -> .A
    }


    @Test
    void dateComponents()
    {
        IDataTable t = MockTable.of()
                .col("X", "2024", "2024-03", "2024-03-15", "2024-03-15T08:30", "", "junk").build();
        Vector y = value("year", 6, col(t, "X"));
        assertEquals(2024.0, y.asDouble(0));
        assertEquals(2024.0, y.asDouble(3), "T time part ignored");
        assertMissing(y, 4, MissingValue.MIS); // "" -> the computed missing
        assertMissing(y, 5, MissingValue.MIS); // unparseable -> the computed missing

        Vector m = value("month", 6, col(t, "X"));
        assertMissing(m, 0, MissingValue.MIS); // year-only has no month
        assertEquals(3.0, m.asDouble(1));
        assertEquals(3.0, m.asDouble(2));

        Vector d = value("day", 6, col(t, "X"));
        assertMissing(d, 1, MissingValue.MIS); // month-precision has no day
        assertEquals(15.0, d.asDouble(2));
        assertEquals(15.0, d.asDouble(3));
    }


    /**
     * {@code PLAN-corej-iso-forms-date-portion} DP-C4: a component written after an omitted one is
     * read ({@code 2003---15T07:15}, IV2 (c)); the positional read stays primary, so every value it
     * answered keeps its answer (RV-O23 M4); an omitted or truncated component stays missing.
     */
    @Test
    void dateComponentsReadEveryWrittenComponent()
    {
        IDataTable t = MockTable.of()
                .col("X", "2003---15T07:15", "--12-15T07:15", "2003---15/2003-12-20",
                        "2003-12--T07:15", "2003-12", "2003-02-30", "2003-12-15/PT2H",
                        "2003-12-15T10:00/2003-12-17", "-----T07:15", "2024-03-15+05:00",
                        "1950-03-15 10:00", "2003-1")
                .build();
        int n = 12;
        Vector y = value("year", n, col(t, "X"));
        Vector m = value("month", n, col(t, "X"));
        Vector d = value("day", n, col(t, "X"));
        assertAll(() -> assertEquals(15.0, d.asDouble(0), "day(2003---15T07:15)"),
                () -> assertMissing(m, 0, MissingValue.MIS),
                () -> assertEquals(2003.0, y.asDouble(0)),
                () -> assertEquals(12.0, m.asDouble(1), "month(--12-15T07:15)"),
                () -> assertEquals(15.0, d.asDouble(1), "day(--12-15T07:15)"),
                () -> assertMissing(y, 1, MissingValue.MIS),
                () -> assertEquals(15.0, d.asDouble(2), "day(2003---15/2003-12-20): the start"),
                () -> assertMissing(d, 3, MissingValue.MIS), // the day omitted
                () -> assertEquals(12.0, m.asDouble(3)),
                () -> assertMissing(d, 4, MissingValue.MIS), // right-truncated
                () -> assertEquals(30.0, d.asDouble(5), "validity is not re-judged"),
                () -> assertEquals(2003.0, y.asDouble(6)), () -> assertEquals(15.0, d.asDouble(7)),
                () -> assertMissing(y, 8, MissingValue.MIS), // no year
                () -> assertEquals(2024.0, y.asDouble(9), "the positional read: an offset"),
                () -> assertEquals(1950.0, y.asDouble(10), "the positional read: a space"),
                () -> assertEquals(2003.0, y.asDouble(11), "the positional read: one-digit month"),
                () -> assertMissing(m, 11, MissingValue.MIS));
    }


    /**
     * DP-C4 under DP-Q1 (b): a duration before an end answers a component of its computed start iff
     * both local bounds share its prefix (RV-O23 M1) — comparing the component alone would answer
     * day 30 for {@code P1D/2003-12} (bounds 2003-11-30 … 2003-12-30) and month 12 for
     * {@code P15D/2004} (2003-12-17 … 2004-12-16); conservative on a masked end. A value no start
     * reaches has no component at all (RV-O23-M M-1: its inverted bounds shared the year — 2003,
     * 2002 — while {@code dy} answered none).
     */
    @Test
    void dateComponentsOfADurationBeforeAnEndReadTheComputedStartsSharedPrefix()
    {
        IDataTable t = MockTable.of()
                .col("X", "PT2H/2003-12-15T10:00", "P2D/2003-12", "P1D/2003-12", "P15D/2004",
                        "P1D/2003---15", "PT2H/2003-12-15", "P0.5M/2003-12-15T10:00",
                        "P1M/2003-03-30", "P2M/2003-01-31T10:00")
                .build();
        int n = 9;
        Vector y = value("year", n, col(t, "X"));
        Vector m = value("month", n, col(t, "X"));
        Vector d = value("day", n, col(t, "X"));
        assertAll(() -> assertEquals(2003.0, y.asDouble(0)),
                () -> assertEquals(12.0, m.asDouble(0)), () -> assertEquals(15.0, d.asDouble(0)),
                () -> assertEquals(2003.0, y.asDouble(1), "year(P2D/2003-12)"),
                () -> assertMissing(m, 1, MissingValue.MIS),
                () -> assertMissing(d, 2, MissingValue.MIS), // day(P1D/2003-12): not 30
                () -> assertMissing(m, 3, MissingValue.MIS), // month(P15D/2004): not 12
                () -> assertMissing(y, 3, MissingValue.MIS),
                () -> assertMissing(d, 4, MissingValue.MIS), // a masked end: conservative
                () -> assertEquals(2003.0, y.asDouble(4)),
                () -> assertEquals(12.0, m.asDouble(5), "14 or 15 December"),
                () -> assertMissing(d, 5, MissingValue.MIS),
                () -> assertMissing(y, 6, MissingValue.MIS), // a fractional month (DP-C11)
                () -> assertMissing(y, 7, MissingValue.MIS), // no start reaches 30 March
                () -> assertMissing(m, 7, MissingValue.MIS),
                () -> assertMissing(y, 8, MissingValue.MIS)); // nor 31 January from P2M
    }


    @Test
    void betweenInclusiveNumeric()
    {
        // R2/R3: between over a raw Char column errors (column-type gate); the authored form is
        // between(num(X), lo, hi). The Char fixture stays so the "abc" cell pins the per-cell
        // soft-failure convention (non-numeric probe → skip, never an error — §4b F1).
        IDataTable t = MockTable.of().col("X", "5", "20", "30", "", "abc").build();
        // 10 <= X <= 30 : row1 (20) and row2 (30, inclusive) fire; 5 below, missing/non-numeric
        // skip.
        assertEquals(bits(1, 2), bool("between", 5, Primitives.numConversion(col(t, "X"), 5),
                ConstVector.of(10.0), ConstVector.of(30.0)));
    }


    /** varname() reads the per-column "current variable" cursor (variables["variable_name"]). */
    @Test
    void varnameReadsCursor()
    {
        IDataTable t = MockTable.of().col("AESEQ", "1", "2").build();
        EvaluationContext ctx = EvaluationContext.builder().table(t)
                .variables(java.util.Map.of("variable_name", "AESEQ")).build();
        Vector v = (Vector) FunctionRegistryCalls.resolve("varname").apply(new EvalRun(ctx, 0, 2),
                List.of());
        assertEquals("AESEQ", v.asString(0));
        assertEquals("AESEQ", v.asString(1), "broadcast constant across rows");
    }


    /** varname() with no cursor bound broadcasts missing. */
    @Test
    void varnameMissingCursorIsMissing()
    {
        IDataTable t = MockTable.of().col("AESEQ", "1").build();
        EvaluationContext ctx = EvaluationContext.builder().table(t).build();
        Vector v = (Vector) FunctionRegistryCalls.resolve("varname").apply(new EvalRun(ctx, 0, 1),
                List.of());
        assertTrue(v.isMissing(0), "no cursor ⇒ missing varname");
    }


    /** value() reads the per-row cells of the column named by the cursor. */
    @Test
    void valueReadsCurrentVariableColumn()
    {
        IDataTable t = MockTable.of().col("TRTPFL", "Y", "X").col("OTHER", "a", "b").build();
        EvaluationContext ctx = EvaluationContext.builder().table(t)
                .variables(java.util.Map.of("variable_name", "TRTPFL")).build();
        Vector v = (Vector) FunctionRegistryCalls.resolve("value").apply(new EvalRun(ctx, 0, 2),
                List.of());
        assertEquals("Y", v.asString(0));
        assertEquals("X", v.asString(1));
    }


    /** value() with a missing cursor or an absent column broadcasts missing (no row fires). */
    @Test
    void valueMissingCursorOrAbsentColumnIsMissing()
    {
        IDataTable t = MockTable.of().col("TRTPFL", "Y").build();
        EvaluationContext noCursor = EvaluationContext.builder().table(t).build();
        Vector v1 = (Vector) FunctionRegistryCalls.resolve("value")
                .apply(new EvalRun(noCursor, 0, 1), List.of());
        assertTrue(v1.isMissing(0), "no cursor ⇒ missing value");

        EvaluationContext badCol = EvaluationContext.builder().table(t)
                .variables(java.util.Map.of("variable_name", "NOSUCH")).build();
        Vector v2 = (Vector) FunctionRegistryCalls.resolve("value").apply(new EvalRun(badCol, 0, 1),
                List.of());
        assertTrue(v2.isMissing(0), "absent column ⇒ missing value");
    }


    /**
     * The site-less registry body of {@code values(names)} (CJ-2 W6): each row reads the column the
     * row's name names, through the one dynamic column read.
     */
    @Test
    void valuesReadsTheColumnEachRowNames()
    {
        IDataTable t = MockTable.of().col("IDVAR", "AETERM", "AESEV").col("AETERM", "HEADACHE", "x")
                .col("AESEV", "y", "MILD").build();
        Vector r = valueOn("values", t, 2, col(t, "IDVAR"));
        assertEquals("HEADACHE", r.asString(0));
        assertEquals("MILD", r.asString(1));
    }


    /** The registry body of the {@code duration(x)} marker is the identity on its operand. */
    @Test
    void theDurationMarkerBodyIsTheIdentity()
    {
        Vector x = ConstVector.of("P1D");
        Vector r = value("duration", 1, x);
        assertSame(x, r);
        assertEquals("P1D", r.asString(0));
    }


    /**
     * {@code is_valid_duration}'s bound {@code negative=} flag: {@code false} refuses the signed
     * grammar, {@code true} accepts it, and a non-boolean value keeps the default (refuse) — stage
     * A refuses a non-boolean flag at load, so the last row is the kernel's own fallback.
     */
    @Test
    void isValidDurationReadsABoundNegativeFlag()
    {
        IDataTable s = MockTable.of().col("X", "-P1D", "--P1Y", "P2M").build();
        assertEquals(bits(2), bool("is_valid_duration", 3, col(s, "X"), ConstVector.of(false)));
        assertEquals(bits(0, 2), bool("is_valid_duration", 3, col(s, "X"), ConstVector.of(true)));
        // review RB6 L5: a flag of another type is the rule's ERROR (D35), never a silent
        // negative=false — this line pinned the silent reading until the fold
        assertThrows(net.cumba.corej.core.expr.RuleDefinitionException.class,
                () -> bool("is_valid_duration", 3, col(s, "X"), ConstVector.of("yes")));
    }


    /**
     * A dataset-level list function carries its provider need exactly when it declares one: the
     * LIBRARY and DEFINE walks need theirs, the inventory and set functions none.
     */
    @Test
    void aListFunctionCarriesExactlyTheProviderItDeclares()
    {
        assertEquals(ProviderNeed.LIBRARY,
                FunctionRegistry.descriptor("required_variables").provider());
        assertEquals(ProviderNeed.DEFINE,
                FunctionRegistry.descriptor("define_variable_names").provider());
        assertNull(FunctionRegistry.descriptor("dataset_names").provider());
        assertNull(FunctionRegistry.descriptor("minus").provider());
    }
}
