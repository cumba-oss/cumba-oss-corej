package net.cumba.corej.core.expr.eval;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.util.BitSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.cumba.corej.core.exec.EvaluationContext;
import net.cumba.corej.core.exec.ExpressionResultCache;
import net.cumba.corej.core.expr.CheckExpressionParser;
import net.cumba.corej.core.expr.ast.Expr;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.values.MissingValue;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * {@code PLAN-corej-case-insensitive-compare} CI-Q1 (a): {@code upper(X) ==|!= "LIT"},
 * {@code upper(X) ==|!= upper(Y)}, {@code upper(X) [not] in ["A", …]} and
 * {@code upper(X) [not] in upper(L)} ({@code lower} alike) are compiled on the folds' RAW
 * arguments. Two claims, each held here: (1) no folded vector is built — read off the cross-rule
 * cache, where the plain fold leaves its {@code upper(X)} entry (red on the engine before the
 * recognition, a control that keeps the entry proving the probe can see one); (2) the verdict is
 * the plain comparison's — every recognised shape against a REFERENCE computed from the folded
 * vectors themselves ({@link ExprCompiler#evaluateValueExpression} of {@code upper(X)}, then
 * {@link Primitives#equality} / {@link Primitives#membership} /
 * {@link ExprCompiler#boundMembership}, exactly the plain plans' calls) over a grid of the 1:n
 * mappings, the {@code equalsIgnoreCase} pairs, the fast limits, {@code ""}, {@code MIS} /
 * {@code .A} / {@code .B}, a numeric column, an absent column, and under {@code not (…)}.
 */
class FoldComparisonRecognitionTest
{

    private static final Object[] VALUES =
    {
            "a", "A", "mild", "MILD", "Mild", "straße", "STRASSE", "İ", "i", "I", "ı", "K", "k",
            "K", "µ", "Μ", "Å", "Å", "å", "ﬁle", "FILE", "", "a,b", "A,ß", MissingValue.MIS,
            MissingValue.MIS_A, MissingValue.MIS_B
    };

    private static final Map<String, Object> VARIABLES = Map.of("$l",
            List.of("mild", "Straße", "ı", MissingValue.MIS_A, "", "k"));

    /** Every (X, Y) pair of {@link #VALUES}, plus a numeric pair of columns N / D. */
    private static IDataTable grid()
    {
        int n = VALUES.length;
        Object[] x = new Object[n * n];
        Object[] y = new Object[n * n];
        Object[] num = new Object[n * n];
        Object[] dbl = new Object[n * n];
        for (int i = 0; i < n; i++)
        {
            for (int j = 0; j < n; j++)
            {
                x[i * n + j] = VALUES[i];
                y[i * n + j] = VALUES[j];
                num[i * n + j] = j % 3 == 0 ? MissingValue.MIS : (long) (j % 2 == 0 ? 10 : 25);
                dbl[i * n + j] = i % 4 == 0 ? MissingValue.MIS_A : 1.5;
            }
        }
        return MissingCellTables.of("AE").str("X", x).str("Y", y).lng("N", num).dbl("D", dbl)
                .build();
    }


    private static EvaluationContext context(IDataTable t)
    {
        return EvaluationContext.builder().table(t).domainPrefix("AE")
                .variables(new LinkedHashMap<>(VARIABLES)).evaluationDomain(Domain.ROW).build();
    }


    private static Object recognised(String expression, IDataTable t)
    {
        try
        {
            return NativeExprEvaluator.evaluate(CheckExpressionParser.parse(expression),
                    context(t));
        }
        catch (RuntimeException e)
        {
            return e.getClass().getName() + ": " + e.getMessage();
        }
    }


    private static Vector value(String expression, IDataTable t)
    {
        return ExprCompiler.evaluateValueExpression(CheckExpressionParser.parse(expression),
                context(t));
    }


    /** The plain comparison of the two folded vectors — compilePlain's call. */
    private static Object equalityReference(String left, String right, boolean negate, IDataTable t)
    {
        try
        {
            Vector lv = value(left, t);
            Vector rv = value(right, t);
            return lv == null || rv == null ? new BitSet()
                    : Primitives.equality(lv, rv, (int) t.getRowCount(), negate, false, false,
                            false);
        }
        catch (RuntimeException e)
        {
            return e.getClass().getName() + ": " + e.getMessage();
        }
    }


    private static BitSet complement(Object bits, int rows)
    {
        BitSet out = (BitSet) ((BitSet) bits).clone();
        out.flip(0, rows);
        return out;
    }


    @Test
    @DisplayName("the equality shapes answer as the folded vectors compared")
    void equalityIsThePlainComparisonOfTheFolds()
    {
        IDataTable t = grid();
        int rows = (int) t.getRowCount();
        String[][] pairs =
        {
                {
                        "upper(X)", "upper(Y)"
                },
                {
                        "lower(X)", "lower(Y)"
                },
                {
                        "upper(X)", "\"MILD\""
                },
                {
                        "\"MILD\"", "upper(X)"
                },
                {
                        "upper(X)", "\"STRASSE\""
                },
                {
                        "upper(X)", "\"\""
                },
                {
                        "lower(X)", "\"mild\""
                },
                {
                        "upper(X)", "\"Μ\""
                },
                {
                        "upper(X)", "\"I\""
                },
                {
                        "\"K\"", "upper(Y)"
                },
                {
                        "upper(X)", "upper(\"mild\")"
                },
                {
                        "upper(substring(X, 1, 2))", "\"MI\""
                },
                {
                        "upper(N)", "\"10\""
                },
                {
                        "upper(D)", "\"1.5\""
                },
                {
                        "upper(N)", "upper(X)"
                },
                {
                        "upper(NOPE)", "\"\""
                },
                {
                        "upper(NOPE)", "upper(X)"
                },
                {
                        "upper(X)", "upper(NOPE)"
                },
                {
                        "upper(X)", "upper($l)"
                },
                {
                        "upper(DM.ARMCD)", "\"A\""
                },
                {
                        "upper(X)", "upper(DM.ARMCD)"
                }
        };
        for (String[] pair : pairs)
        {
            for (boolean negate : new boolean[]
            {
                    false, true
            })
            {
                String expression = pair[0] + (negate ? " != " : " == ") + pair[1];
                Object expected = equalityReference(pair[0], pair[1], negate, t);
                assertEquals(expected, recognised(expression, t), expression);
                if (expected instanceof BitSet bits && !negate)
                {
                    assertEquals(complement(bits, rows), recognised("not (" + expression + ")", t),
                            "not (" + expression + ")");
                }
            }
        }
    }


    @Test
    @DisplayName("the membership shapes answer as the folded probe's membership")
    void membershipIsThePlainMembershipOfTheFold()
    {
        IDataTable t = grid();
        int rows = (int) t.getRowCount();
        List<String[]> literal = List.of(new String[]
        {
                "upper(X)", "MILD", "STRASSE", "I", "", "Μ", "K"
        }, new String[]
        {
                "lower(X)", "mild", "i", "straße", "å"
        }, new String[]
        {
                "upper(N)", "10"
        }, new String[]
        {
                "upper(NOPE)", ""
        }, new String[]
        {
                "upper(NOPE)", "A"
        }, new String[]
        {
                "upper(D)", "1.5", "X"
        });
        for (String[] row : literal)
        {
            List<String> members = List.of(row).subList(1, row.length);
            StringBuilder list = new StringBuilder("[");
            for (int i = 0; i < members.size(); i++)
            {
                list.append(i == 0 ? "" : ", ").append('"').append(members.get(i)).append('"');
            }
            list.append(']');
            for (boolean negate : new boolean[]
            {
                    false, true
            })
            {
                String expression = row[0] + (negate ? " not in " : " in ") + list;
                Vector lv = value(row[0], t);
                BitSet expected = lv == null ? new BitSet()
                        : Primitives.membership(lv, Primitives.MemberSet
                                .ofStrings(new java.util.LinkedHashSet<>(members)), rows, negate);
                assertEquals(expected, recognised(expression, t), expression);
                if (!negate)
                {
                    assertEquals(complement(expected, rows),
                            recognised("not (" + expression + ")", t), "not (" + expression + ")");
                }
            }
        }
        String[][] bound =
        {
                {
                        "upper(X)", "upper($l)"
                },
                {
                        "lower(X)", "lower($l)"
                },
                {
                        "upper(X)", "upper([\"a\", \"straße\"])"
                },
                {
                        "upper(X)", "upper(split_by(Y, \",\"))"
                },
                {
                        "upper(N)", "upper($l)"
                },
                {
                        "upper(NOPE)", "upper($l)"
                },
                {
                        "upper(X)", "upper($absent)"
                },
                {
                        "upper(X)", "upper(DM.ARMCD)"
                },
                {
                        "upper(DM.ARMCD)", "upper($l)"
                }
        };
        for (String[] pair : bound)
        {
            for (boolean negate : new boolean[]
            {
                    false, true
            })
            {
                String expression = pair[0] + (negate ? " not in " : " in ") + pair[1];
                Vector lv = value(pair[0], t);
                Object expected;
                try
                {
                    Vector rv = value(pair[1], t);
                    expected = lv == null || rv == null ? new BitSet()
                            : ExprCompiler.boundMembership(lv, rv, rows, negate, false);
                }
                catch (RuntimeException e)
                {
                    expected = e.getClass().getName() + ": " + e.getMessage();
                }
                assertEquals(expected, recognised(expression, t), expression);
            }
        }
    }


    @Test
    @DisplayName("a recognised shape builds no folded vector; an unrecognised one still does")
    void noFoldedVectorIsBuilt()
    {
        IDataTable t = MissingCellTables.of("AE").str("X", "mild", "MILD", "x")
                .str("Y", "Mild", "a", "X").build();
        Object marker = new Object();
        List<String> recognisedShapes = List.of("upper(X) == \"MILD\"", "upper(X) != upper(Y)",
                "upper(X) in [\"MILD\", \"X\"]", "upper(X) not in upper($l)",
                "lower(X) == lower(Y)", "\"MILD\" == upper(X)");
        for (String expression : recognisedShapes)
        {
            assertSame(marker, foldEntry(expression, t, marker),
                    expression + " left a folded upper(X) / lower(X) in the cache");
        }
        // the control: an unrecognised comparison (a column on the other side, stage A's CI-Q7
        // load error, evaluated directly here) still folds — so the probe above can see an entry
        assertNotSame(marker, foldEntry("upper(X) == Y", t, marker));
    }


    /** Evaluates {@code expression} with a cross-rule cache and reads the fold's entry. */
    private static Object foldEntry(String expression, IDataTable t, Object marker)
    {
        ExpressionResultCache cache = new ExpressionResultCache();
        EvaluationContext ctx = EvaluationContext.builder().table(t).domainPrefix("AE")
                .variables(new LinkedHashMap<>(VARIABLES)).evaluationDomain(Domain.ROW)
                .exprCache(cache).build();
        Expr parsed = CheckExpressionParser.parse(expression);
        NativeExprEvaluator.evaluate(parsed, ctx);
        String fold = expression.contains("lower") ? "lower(X)" : "upper(X)";
        return cache.computeIfAbsent(DatasetExpressionCache.keyAt(false, ctx, fold), () -> marker);
    }
}
