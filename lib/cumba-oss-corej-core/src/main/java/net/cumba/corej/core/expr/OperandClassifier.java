package net.cumba.corej.core.expr;

import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * Classifies a bare (unquoted) expression operand token into its {@link OperandKind}. This is the
 * text-driven core of the 7-step classifier from {@code plans/done/PLAN-expression-rule-format.md}
 * (steps 1–4 plus the column fallback); steps 5–7 are operator-context / fixture rules used only by
 * the old→new converter, not by parsing fresh expression text where quoting already separates
 * literal from reference.
 *
 * <p>
 * Order is significant — <strong>wildcard precedes built-in</strong> so that an ADaM template name
 * such as {@code AyIND} (which contains a lowercase capture letter {@code y}) is recognised as a
 * wildcard column rather than misclassified as a built-in.
 * </p>
 *
 * <p>
 * ⭐ <b>The closed built-in list decides, not the token's shape</b> ({@code PLAN-corej-engine-cdash-
 * scenarios} pack review L5, owner 2026-11-05: <i>"Upper-case underscore names: yes should be
 * accepted as plain column names."</i>): a name {@link BuiltinRegistry} registers is a built-in,
 * whatever it looks like; any other name led by a lower-case letter (or an underscore) is a load
 * error — built-ins are lower_snake and no CDISC column name is lower-case led, so a mistyped
 * built-in stays loud, naming the nearest registered one; every other name is a column, underscores
 * included ({@code INTP_EGORRES}, a CDASHIG template field). Until the ruling an upper-case name
 * holding an underscore was refused as an unregistered built-in and had to be read through
 * {@code colref("…")}.
 * </p>
 */
public final class OperandClassifier
{

    /**
     * Plain dotted cross-dataset reference {@code DOMAIN.COL} (no wildcard markers). ⭐ BOTH halves
     * match in any letter case: the COLUMN half since QNU T2 r1 (engine 2; the datatable lookup and
     * {@code OperatorRegistry.DOTTED_DATASET_COLUMN} already did, N3), the QUALIFIER half since
     * {@code PLAN-merged-evaluation-table} W3d (P-19 / MET #6, register {@code CIT §1}: a dataset
     * name is case-insensitive, upper case expected) — {@code j.S} is the dotted reference the run
     * time resolves to the join declared as {@code J}, and the Stage A naming lint
     * ({@code StageAErrorKind.QUALIFIER_CASE}) reports the lower-case spelling.
     */
    private static final Pattern DOTTED = Pattern
            .compile("^[A-Za-z][A-Za-z0-9]*\\.[A-Za-z][A-Za-z0-9_]*$");

    /**
     * The join-match flag {@code <DATASET>._matched_} (spec §3.3, D88), its qualifier in any letter
     * case (P-19). Must be tested before the built-in test: its name half is led by {@code _}, so
     * the built-in step would otherwise demand a registry entry and throw.
     */
    private static final Pattern MATCHED_FLAG = Pattern
            .compile("^[A-Za-z][A-Za-z0-9]*\\._matched_$");

    /**
     * ADaM capture-letter wildcard embedded in an otherwise upper-case name, e.g. {@code AyIND}.
     */
    private static final Pattern ADAM_WILDCARD = Pattern.compile("[A-Z](xx|zz|y|w)[A-Z0-9]");

    private OperandClassifier()
    {
    }


    /**
     * Classifies a bareword operand token into its {@link OperandKind}.
     *
     * @param token
     *            the raw bareword operand (never quoted)
     * @param position
     *            0-based source offset for error reporting, or {@code -1}
     * @return the operand kind
     * @throws ExpressionException
     *             if the token is led by a lower-case letter or an underscore and is not in the
     *             closed {@link BuiltinRegistry}
     */
    public static OperandKind classify(String token, int position)
    {
        if (token == null || token.isEmpty())
        {
            throw new ExpressionException("Empty operand", position);
        }
        // 1. Wildcard column (must precede the built-in test).
        if (isWildcard(token))
        {
            return OperandKind.WILDCARD_COLUMN;
        }
        // 2. Operation result reference.
        if (token.charAt(0) == '$')
        {
            return OperandKind.OPERATION_REF;
        }
        // 3. The join-match flag (spec §3.3, D88): DATASET._matched_. Before the dotted test for
        // reading order (the DOTTED pattern requires an upper-case column start and cannot match),
        // and necessarily before the column fallback, which would take it for a column.
        if (MATCHED_FLAG.matcher(token).matches())
        {
            return OperandKind.MATCHED_FLAG;
        }
        // 3b. Plain dotted cross-dataset reference.
        if (DOTTED.matcher(token).matches())
        {
            return OperandKind.DOTTED_REF;
        }
        // 4. Built-in: the closed registry decides first, whatever the token looks like (L5).
        if (BuiltinRegistry.isBuiltin(token))
        {
            return OperandKind.BUILTIN;
        }
        // 5. Not registered and led like a built-in (lower case, or an underscore): a mistyped
        // built-in, never a column — no CDISC column name is lower-case led.
        if (ledLikeABuiltin(token))
        {
            String nearest = nearestBuiltin(token);
            throw new ExpressionException("Unknown built-in reference: '" + token + "'"
                    + (nearest == null ? "" : " (did you mean '" + nearest + "'?)")
                    + " — an operand led by a lower-case letter or an underscore must be a"
                    + " registered built-in; column names are upper-case led", position);
        }
        // 6. Otherwise an ordinary column reference — underscores included (INTP_EGORRES).
        return OperandKind.COLUMN;
    }


    private static boolean isWildcard(String token)
    {
        // '**' contains '*', so the '*' check covers both. '--' is the SDTM prefix wildcard. A
        // '${...}' operand-substitution template makes the name a non-plain-column reference too:
        // it is preserved verbatim for the converter round-trip but the native evaluator declines
        // it (like the other wildcard kinds), so it must not be classified as a plain COLUMN.
        return token.indexOf('*') >= 0 || token.contains("--") || token.contains("${")
                || ADAM_WILDCARD.matcher(token).find();
    }


    /**
     * Whether {@code token} — or, for a dotted token no earlier step took, its name half
     * ({@code AE._matched}, a misspelt join-match flag) — is led by a lower-case letter or an
     * underscore: the built-in shape, never a column's.
     */
    private static boolean ledLikeABuiltin(String token)
    {
        int dot = token.lastIndexOf('.');
        char c = dot >= 0 && dot + 1 < token.length() ? token.charAt(dot + 1) : token.charAt(0);
        char first = token.charAt(0);
        return (first >= 'a' && first <= 'z') || first == '_' || (c >= 'a' && c <= 'z') || c == '_';
    }


    /**
     * The registered built-in nearest to {@code token} — at most two single-character edits away,
     * the first in name order on a tie — or {@code null}; read only on the error path.
     */
    static @Nullable String nearestBuiltin(String token)
    {
        String best = null;
        int bestDistance = MAX_SUGGESTION_DISTANCE + 1;
        for (String name : new java.util.TreeSet<>(BuiltinRegistry.names()))
        {
            int d = editDistance(token, name, bestDistance);
            if (d < bestDistance)
            {
                best = name;
                bestDistance = d;
            }
        }
        return best;
    }

    /** The farthest a suggested built-in may be from the mistyped token (edits). */
    private static final int MAX_SUGGESTION_DISTANCE = 2;

    /**
     * The Levenshtein distance of {@code a} and {@code b}, or {@code aBound} when it is at least
     * that (the lengths alone, or a row whose minimum reaches it, end the walk).
     */
    private static int editDistance(String a, String b, int aBound)
    {
        if (Math.abs(a.length() - b.length()) >= aBound)
        {
            return aBound;
        }
        int[] previous = new int[b.length() + 1];
        int[] current = new int[b.length() + 1];
        for (int j = 0; j <= b.length(); j++)
        {
            previous[j] = j;
        }
        for (int i = 1; i <= a.length(); i++)
        {
            current[0] = i;
            int rowMin = current[0];
            for (int j = 1; j <= b.length(); j++)
            {
                int substitution = previous[j - 1] + (a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1);
                current[j] = Math.min(substitution, Math.min(previous[j], current[j - 1]) + 1);
                rowMin = Math.min(rowMin, current[j]);
            }
            if (rowMin >= aBound)
            {
                return aBound;
            }
            int[] swap = previous;
            previous = current;
            current = swap;
        }
        return Math.min(previous[b.length()], aBound);
    }

}
