package net.cumba.corej.core.expr;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.TreeSet;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/**
 * Edge pins for {@link OperandClassifier}: the built-in shape at the ends of the lower-case range
 * ({@code a}, {@code z}), on a dotted token's name half and around a dot at either end; and the
 * mistyped built-in suggestion against an independent Levenshtein oracle over the registry.
 */
class OperandClassifierEdgesTest
{

    /**
     * A token led by {@code a} or {@code z} — or whose last dotted name half is — is a mistyped
     * built-in (the load error), whatever its other characters (a lower-case lead with an
     * upper-case or digit name half included); a leading dot does not hide the name half.
     */
    @Test
    void theLowerCaseRangeEndsAreBuiltinLed()
    {
        for (String token : List.of("aXY", "zXY", "aB.X.1", "zB.X.1", "AE.X.aXY", "AE.X.zXY",
                ".aXY"))
        {
            ExpressionException e = assertThrows(ExpressionException.class,
                    () -> OperandClassifier.classify(token, -1), token);
            assertTrue(e.getMessage().startsWith("Unknown built-in reference: '" + token + "'"),
                    e::getMessage);
        }
    }


    /**
     * A token whose lead (or dotted name half) lies just outside {@code a-z} — a backquote, a
     * brace, a digit — or that ends in a dot with no name half is an ordinary column reference.
     */
    @Test
    void justOutsideTheLowerCaseRangeIsAColumn()
    {
        for (String token : List.of("AB.", "AB.1X", "AB.{X", "AB.`X", "`AB", "{AB"))
        {
            assertEquals(OperandKind.COLUMN, OperandClassifier.classify(token, -1), token);
        }
    }


    /** The Levenshtein distance, plainly. */
    private static int distance(String a, String b)
    {
        int[][] d = new int[a.length() + 1][b.length() + 1];
        for (int i = 0; i <= a.length(); i++)
        {
            d[i][0] = i;
        }
        for (int j = 0; j <= b.length(); j++)
        {
            d[0][j] = j;
        }
        for (int i = 1; i <= a.length(); i++)
        {
            for (int j = 1; j <= b.length(); j++)
            {
                int sub = d[i - 1][j - 1] + (a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1);
                d[i][j] = Math.min(sub, Math.min(d[i - 1][j], d[i][j - 1]) + 1);
            }
        }
        return d[a.length()][b.length()];
    }


    /** The oracle: the first registered name in name order at the least distance, at most 2. */
    private static @Nullable String expectedNearest(String aToken)
    {
        String best = null;
        int bestDistance = 3;
        for (String name : new TreeSet<>(BuiltinRegistry.names()))
        {
            int d = distance(aToken, name);
            if (d < bestDistance)
            {
                best = name;
                bestDistance = d;
            }
        }
        return best;
    }


    /**
     * The suggestion for a mistyped built-in is the nearest registered name within two edits — by
     * deletion, insertion, substitution, at either end — or none.
     */
    @Test
    void theSuggestionIsTheNearestBuiltinWithinTwoEdits()
    {
        List<String> tokens = new java.util.ArrayList<>(List.of("", "q", "qq", "zzzzzzzz", "varnam",
                "varnamee", "xvarname", "varnaem", "lenn", "ln", "uper", "upperr", "uppre", "dat",
                "dte", "datee", "tim", "num_", "abs_x", "concta", "coalesec"));
        for (String name : new TreeSet<>(BuiltinRegistry.names()))
        {
            tokens.add(name + "x");
            tokens.add("x" + name);
            // a rotation: every character present, none in place — far from every name
            tokens.add((name + name).substring(1, name.length() + 2));
            if (name.length() > 2)
            {
                tokens.add(name.substring(1));
                tokens.add(name.substring(0, name.length() - 1) + "q");
                tokens.add(name.substring(0, name.length() - 2));
            }
        }
        for (String token : tokens)
        {
            assertEquals(expectedNearest(token), OperandClassifier.nearestBuiltin(token),
                    "token `" + token + "`");
        }
    }

}
