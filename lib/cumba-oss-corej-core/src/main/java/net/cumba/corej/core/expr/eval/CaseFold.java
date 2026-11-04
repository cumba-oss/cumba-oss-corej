package net.cumba.corej.core.expr.eval;

import java.util.Collection;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import net.cumba.datatable.values.MissingValue;
import org.jspecify.annotations.Nullable;

/**
 * The {@code upper()} / {@code lower()} fold <b>compared without a folded copy</b>
 * ({@code PLAN-corej-case-insensitive-compare}; owner 2026-10-24: <i>"This should avoid to generate
 * a new converted instance on compare."</i>). Every method answers exactly what its definition
 * answers — the fold is {@link String#toUpperCase(Locale)} / {@link String#toLowerCase(Locale)}
 * under {@link Locale#ROOT}, the fold {@code BuiltinFunctions.caseFold} applies — and allocates
 * nothing while every character it reads lies below the fold's <b>fast limit</b>; a string with a
 * character at or above the limit is compared through the definition itself (it allocates the
 * folded text, as {@code upper()} does).
 *
 * <p>
 * ⭐ <b>Why a limit and not "ASCII"</b>: below {@link #UPPER_FAST_LIMIT} (U+00B5 MICRO SIGN, the
 * first character whose upper fold is not the ASCII one — it upper-cases to U+039C) and
 * {@link #LOWER_FAST_LIMIT} (U+00C0, the first whose lower fold is not), every character folds to
 * exactly one character, {@code a-z} ↔ {@code A-Z} and every other one to itself, with no context
 * rule — {@code CaseFoldTest} sweeps every {@code char} below each limit and pins the limit
 * character itself. At {@code 0x80} the boundary would be an equivalent mutant (U+0080 has no
 * case); at the limit a boundary shift is a wrong answer on {@code µ} / {@code À}, which a test can
 * see. The 1:n mappings ({@code ß} → {@code SS}, {@code ﬁ} → {@code FI}, 102 in all for upper,
 * {@code İ} for lower) and the 18 pairs {@link String#equalsIgnoreCase} folds differently
 * ({@code İ/i}, {@code ẞ/ß}, Kelvin {@code K/k}, {@code Å/å}, {@code Ω/ω}, {@code ϴ/θ}) are all
 * above the limit and therefore answered by the definition.
 * </p>
 *
 * <p>
 * The prefix argument behind the early exits: when every character before position {@code i} is
 * below the limit on both sides, the folded strings agree with the raw ones position for position
 * up to {@code i} (one character each), so a mismatch there is a mismatch of the folded strings;
 * and since no fold shrinks a code point (measured over every code point, JDK 25), a string that
 * runs out first folds to the shorter text.
 * </p>
 */
public final class CaseFold
{

    /** The first character whose upper fold is not the ASCII fold (U+00B5 → U+039C). */
    static final char UPPER_FAST_LIMIT = 'µ';

    /** The first character whose lower fold is not the ASCII fold (U+00C0 → U+00E0). */
    static final char LOWER_FAST_LIMIT = 'À';

    /** The registered name of the case-insensitivity parameter (CI-Q5 (a)). */
    public static final String CASE_SENSITIVE_PARAMETER = "case_sensitive";

    /**
     * The absent-flag default of {@code case_sensitive=} (D-TA-3 / Fix #266): case-SENSITIVE unless
     * the rule authors {@code false}.
     */
    public static final boolean CASE_SENSITIVE_DEFAULT = true;

    /** The distance between an ASCII lower-case letter and its upper-case one. */
    private static final int CASE_OFFSET = 'a' - 'A';

    private CaseFold()
    {
    }


    /** The fold itself — the definition every fast path answers. */
    static String fold(String s, boolean upper)
    {
        return upper ? s.toUpperCase(Locale.ROOT) : s.toLowerCase(Locale.ROOT);
    }


    /** The fold of one character below the fast limit. */
    static char fold1(char c, boolean upper)
    {
        if (upper)
        {
            return c >= 'a' && c <= 'z' ? (char) (c - CASE_OFFSET) : c;
        }
        return c >= 'A' && c <= 'Z' ? (char) (c + CASE_OFFSET) : c;
    }


    private static char limit(boolean upper)
    {
        return upper ? UPPER_FAST_LIMIT : LOWER_FAST_LIMIT;
    }


    /**
     * {@code fold(a).equals(fold(b))} — {@code upper(a) == upper(b)} on two present values, and
     * since CI-Q2 (a) {@code equalsIgnoreCase(a, b)}.
     *
     * @param a
     *            one raw text
     * @param b
     *            the other raw text
     * @param upper
     *            the upper fold ({@code false}: the lower fold)
     * @return whether the folded texts are equal
     */
    public static boolean equalsFolded(String a, String b, boolean upper)
    {
        char limit = limit(upper);
        int n = a.length();
        int m = b.length();
        int k = Math.min(n, m);
        for (int i = 0; i < k; i++)
        {
            char x = a.charAt(i);
            char y = b.charAt(i);
            if (x >= limit || y >= limit)
            {
                return fold(a, upper).equals(fold(b, upper));
            }
            if (fold1(x, upper) != fold1(y, upper))
            {
                return false;
            }
        }
        return n == m;
    }


    /**
     * {@code fold(raw).equals(written)} — a fold probe against a side taken as written: a literal,
     * or a value that is already folded.
     *
     * @param raw
     *            the probe's raw text
     * @param written
     *            the other side, compared as it is
     * @param upper
     *            the upper fold ({@code false}: the lower fold)
     * @return whether the folded probe equals the other side
     */
    public static boolean foldedEquals(String raw, String written, boolean upper)
    {
        char limit = limit(upper);
        int n = raw.length();
        int m = written.length();
        for (int i = 0; i < n; i++)
        {
            char c = raw.charAt(i);
            if (c >= limit)
            {
                return fold(raw, upper).equals(written);
            }
            if (i == m || fold1(c, upper) != written.charAt(i))
            {
                return false;
            }
        }
        return n == m;
    }


    /** Whether every character of {@code s} lies below the upper fold's fast limit. */
    private static boolean belowUpperLimit(String s)
    {
        for (int i = 0; i < s.length(); i++)
        {
            if (s.charAt(i) >= UPPER_FAST_LIMIT)
            {
                return false;
            }
        }
        return true;
    }


    /** Whether {@code t} matches {@code s} at {@code offset} under the upper fold (fast texts). */
    private static boolean regionUpperEquals(String s, int offset, String t)
    {
        for (int j = 0; j < t.length(); j++)
        {
            if (fold1(s.charAt(offset + j), true) != fold1(t.charAt(j), true))
            {
                return false;
            }
        }
        return true;
    }


    /**
     * {@code upper(s).contains(upper(needle))} — {@code contains(…, case_sensitive=false)} (CI-Q6
     * (a)). The fast path needs BOTH texts below the limit: a 1:n mapping anywhere shifts every
     * later position ({@code contains(upper("Fuße"), "SSE")} holds).
     *
     * @param s
     *            the subject's raw text
     * @param needle
     *            the needle's raw text
     * @return whether the folded subject contains the folded needle
     */
    public static boolean contains(String s, String needle)
    {
        if (!belowUpperLimit(s) || !belowUpperLimit(needle))
        {
            return fold(s, true).contains(fold(needle, true));
        }
        for (int i = 0; i <= s.length() - needle.length(); i++)
        {
            if (regionUpperEquals(s, i, needle))
            {
                return true;
            }
        }
        return false;
    }


    /**
     * {@code upper(s).startsWith(upper(prefix))} — {@code starts_with(…, case_sensitive=false)}.
     *
     * @param s
     *            the subject's raw text
     * @param prefix
     *            the prefix's raw text
     * @return whether the folded subject starts with the folded prefix
     */
    public static boolean startsWith(String s, String prefix)
    {
        if (!belowUpperLimit(s) || !belowUpperLimit(prefix))
        {
            return fold(s, true).startsWith(fold(prefix, true));
        }
        return prefix.length() <= s.length() && regionUpperEquals(s, 0, prefix);
    }


    /**
     * {@code upper(s).endsWith(upper(suffix))} — {@code ends_with(…, case_sensitive=false)}
     * ({@code ends_with(upper("Fuß"), "SS")} holds, so a 1:n mapping takes the definition).
     *
     * @param s
     *            the subject's raw text
     * @param suffix
     *            the suffix's raw text
     * @return whether the folded subject ends with the folded suffix
     */
    public static boolean endsWith(String s, String suffix)
    {
        if (!belowUpperLimit(s) || !belowUpperLimit(suffix))
        {
            return fold(s, true).endsWith(fold(suffix, true));
        }
        return suffix.length() <= s.length()
                && regionUpperEquals(s, s.length() - suffix.length(), suffix);
    }


    /**
     * The {@code case_sensitive=} flag of a function read once per call (CI-Q5 (a), D-TA-3 / Fix
     * #266 for the dictionary functions, shared since CI-Q6): case-<b>sensitive</b> unless the rule
     * authors {@code case_sensitive=false}. An absent optional parameter is a {@code null} slot;
     * the flag is any dataset-level boolean ({@code ListOperandLevel.PER_CALL_PARAMETERS}), a
     * missing value the default, and a computed value of another type — reachable only where stage
     * A does not type the call — the rule's ERROR (D35 "written wrong"), never a silent
     * "case-sensitive". The value is read through {@code Minus.operandValue}: a zero-row table
     * reads it as absent, never as row 0.
     *
     * @param flag
     *            the flag's vector, or {@code null} when the parameter is absent
     * @param rowCount
     *            the run's row count
     * @return whether the call compares case-sensitively
     */
    public static boolean caseSensitive(@Nullable Vector flag, int rowCount)
    {
        TypedValue carried = net.cumba.corej.core.exec.Minus.operandValue(flag, rowCount);
        if (carried == null || carried.missing() != null)
        {
            // absent, a zero-row table or a missing value: the default
            return CASE_SENSITIVE_DEFAULT;
        }
        Object value = carried.present();
        if (value instanceof Boolean flagValue)
        {
            return flagValue;
        }
        throw new net.cumba.corej.core.expr.RuleDefinitionException(
                "argument '" + CASE_SENSITIVE_PARAMETER
                        + "' takes a boolean (true or false), not the value " + value);
    }


    /**
     * A set-operation key component under the upper fold ({@code contains_all(…,
     * case_sensitive=false)}, CI-Q9 (a)): a present text folded, a tuple component by component, a
     * missing member ({@link Primitives.MissingMember}) its identity unchanged.
     *
     * @param component
     *            a key component ({@link Primitives#keyComponent})
     * @return the folded component
     */
    public static Object foldComponent(Object component)
    {
        if (component instanceof String text)
        {
            return fold(text, true);
        }
        if (component instanceof List<?> tuple)
        {
            List<Object> out = new java.util.ArrayList<>(tuple.size());
            for (Object part : tuple)
            {
                out.add(foldComponent(part));
            }
            return java.util.Collections.unmodifiableList(out);
        }
        return component;
    }


    /**
     * {@link #foldComponent} over a set of key components — {@code null} stays {@code null} (an
     * absent source, the verdict's own arm).
     *
     * @param components
     *            the components, or {@code null}
     * @return the folded set, or {@code null}
     */
    public static @Nullable Set<Object> foldComponents(@Nullable Set<?> components)
    {
        if (components == null)
        {
            return null;
        }
        Set<Object> out = new java.util.HashSet<>();
        for (Object component : components)
        {
            out.add(foldComponent(component));
        }
        return out;
    }


    /**
     * {@link #foldComponent} over a list of key components.
     *
     * @param components
     *            the components
     * @return the folded list
     */
    public static List<Object> foldComponents(List<?> components)
    {
        List<Object> out = new java.util.ArrayList<>(components.size());
        for (Object component : components)
        {
            out.add(foldComponent(component));
        }
        return out;
    }


    /**
     * The missing identity a fold of {@code tv} carries — {@code upper(«missing»)} hands the
     * input's own cell through (register D36, {@code BuiltinFunctions.foldValue}), so the folded
     * value's identity is that cell's — or {@code null} for a present value.
     *
     * @param tv
     *            the raw value
     * @return its fold's missing identity, or {@code null}
     */
    static @Nullable MissingValue foldedIdentity(TypedValue tv)
    {
        return tv.missing() == null ? null : TypedValue.missingIdentityOf(tv.cell());
    }

    /**
     * A membership set probed by a <b>raw</b> value under a fold — {@code upper(X) in […]} without
     * {@code upper(X)}: the members as written (a literal list in the fold's case, or the already
     * folded members of {@code upper(L)}), each present one hashed once; a probe below the fast
     * limit is hashed and compared on the fly ({@code String.hashCode} of its fold, computed per
     * character), any other probe through its folded text. A missing probe is a member exactly when
     * the set holds the same missing ({@code D34 #5-2}, {@code D81}) — the
     * {@link Primitives#isMember(net.cumba.datatable.values.IDataValue, Primitives.MemberSet)}
     * decision, member for member. Immutable once built.
     */
    public static final class Members
    {

        private final boolean upper;

        private final String[] table;

        private final int[] hashes;

        private final int mask;

        private final Set<MissingValue> missing;

        private Members(boolean aUpper, Collection<String> present, Set<MissingValue> aMissing)
        {
            upper = aUpper;
            int capacity = Integer.highestOneBit(Math.max(present.size(), 1)) << 2;
            table = new String[capacity];
            hashes = new int[capacity];
            mask = capacity - 1;
            missing = aMissing;
            for (String member : present)
            {
                int h = member.hashCode();
                int slot = h & mask;
                while (table[slot] != null && !table[slot].equals(member))
                {
                    slot = (slot + 1) & mask;
                }
                table[slot] = member;
                hashes[slot] = h;
            }
        }


        /**
         * The members of an authored list literal, as written.
         *
         * @param present
         *            the members' texts
         * @param upper
         *            the probe's fold
         * @return the set, with no missing member
         */
        public static Members ofStrings(Collection<String> present, boolean upper)
        {
            return new Members(upper, present, Set.of());
        }


        /**
         * The members of a value read as a member source, with {@code ExprCompiler.toSet}'s
         * contract: a {@link Collection} contributes its elements, a scalar a singleton, a
         * {@code null} result nothing; a missing element keeps its identity
         * ({@link Primitives.MemberSet#missingIdentityOfMember}), a present one is its text.
         *
         * @param result
         *            the member source's value
         * @param upper
         *            the probe's fold
         * @return the set
         */
        public static Members of(@Nullable Object result, boolean upper)
        {
            Iterable<?> items = result instanceof Collection<?> col ? col
                    : result == null ? List.of() : List.of(result);
            List<String> present = new java.util.ArrayList<>();
            Set<MissingValue> missing = EnumSet.noneOf(MissingValue.class);
            for (Object item : net.cumba.corej.core.exec.ListValueGuard.elements(items))
            {
                MissingValue identity = Primitives.MemberSet.missingIdentityOfMember(item);
                if (identity != null)
                {
                    missing.add(identity);
                }
                else
                {
                    present.add(item.toString());
                }
            }
            return new Members(upper, present, missing);
        }


        /**
         * Whether the fold of {@code probe} is a member.
         *
         * @param probe
         *            the raw probe value
         * @return whether its fold is a member
         */
        public boolean contains(TypedValue probe)
        {
            MissingValue identity = foldedIdentity(probe);
            if (identity != null)
            {
                return missing.contains(identity);
            }
            return containsRaw(probe.cell().getValueAsString());
        }


        /**
         * Whether {@code fold(probe)} is a present member.
         *
         * @param probe
         *            a present probe's raw text
         * @return whether its fold is a member
         */
        boolean containsRaw(String probe)
        {
            char limit = limit(upper);
            int h = 0;
            for (int i = 0; i < probe.length(); i++)
            {
                char c = probe.charAt(i);
                if (c >= limit)
                {
                    String folded = fold(probe, upper);
                    return find(folded, folded.hashCode(), false);
                }
                h = 31 * h + fold1(c, upper);
            }
            return find(probe, h, true);
        }


        private boolean find(String probe, int h, boolean foldProbe)
        {
            for (int slot = h & mask; table[slot] != null; slot = (slot + 1) & mask)
            {
                if (hashes[slot] == h
                        && (foldProbe ? sameFolded(probe, table[slot]) : probe.equals(table[slot])))
                {
                    return true;
                }
            }
            return false;
        }


        /** Whether the fold of {@code probe} (below the limit) is {@code member}. */
        private boolean sameFolded(String probe, String member)
        {
            if (probe.length() != member.length())
            {
                return false;
            }
            for (int j = 0; j < probe.length(); j++)
            {
                if (fold1(probe.charAt(j), upper) != member.charAt(j))
                {
                    return false;
                }
            }
            return true;
        }
    }

}
