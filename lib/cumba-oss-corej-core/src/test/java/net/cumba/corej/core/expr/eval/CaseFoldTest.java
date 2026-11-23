package net.cumba.corej.core.expr.eval;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.management.ManagementFactory;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.util.concurrent.TimeUnit;
import net.cumba.corej.core.expr.RuleDefinitionException;
import net.cumba.datatable.values.MissingValue;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/**
 * {@link CaseFold} — the {@code upper()} / {@code lower()} fold compared without a folded copy
 * ({@code PLAN-corej-case-insensitive-compare} CI-Q1 / CI-Q2 / CI-Q6). Every method is held to its
 * DEFINITION ({@code toUpperCase(Locale.ROOT)} / {@code toLowerCase(Locale.ROOT)}) over the
 * characters where a fast path could go wrong — the 1:n mappings ({@code ß}, {@code ﬁ}, {@code ŉ},
 * {@code İ}), the pairs {@code equalsIgnoreCase} folds differently ({@code İ/i}, {@code ẞ/ß},
 * Kelvin {@code K}, {@code Å}, {@code Ω}, {@code ϴ}), the fast limits themselves ({@code µ},
 * {@code À}) and the ASCII letter boundaries — and the fast path is measured to allocate nothing.
 */
@Timeout(value = 3, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class CaseFoldTest
{

    /** The alphabet of the differentials: every boundary a fast path or its mutant could miss. */
    private static final char[] ALPHABET =
    {
            'a', 'z', 'A', 'Z', '`', '{', '@', '[', '0', ' ', 'ß', 'ẞ', 'İ', 'ı', 'K', 'k', 'K',
            'Å', 'å', 'Å', 'Ω', 'ω', 'Ω', 'ϴ', 'θ', 'ﬁ', 'ŉ', 'µ', 'Μ', 'μ', 'À', 'à', '´', '¿',
            'ſ', 's', 'S', 'Σ', 'σ', 'ς', '\u0080', 'i', 'I', 'f'
    };

    private static String upper(String s)
    {
        return s.toUpperCase(Locale.ROOT);
    }


    private static String lower(String s)
    {
        return s.toLowerCase(Locale.ROOT);
    }


    private static String fold(String s, boolean up)
    {
        return up ? upper(s) : lower(s);
    }


    private static String random(Random rnd, int maxLength)
    {
        int n = rnd.nextInt(maxLength + 1);
        StringBuilder sb = new StringBuilder(n);
        for (int i = 0; i < n; i++)
        {
            sb.append(ALPHABET[rnd.nextInt(ALPHABET.length)]);
        }
        return sb.toString();
    }


    @Test
    @DisplayName("below each fast limit every char folds to the ASCII fold; the limit char does not")
    void theFastLimitsAreExact()
    {
        for (char c = 0; c < CaseFold.UPPER_FAST_LIMIT; c++)
        {
            assertEquals(upper(String.valueOf(c)), String.valueOf(CaseFold.fold1(c, true)),
                    "upper U+" + Integer.toHexString(c));
        }
        for (char c = 0; c < CaseFold.LOWER_FAST_LIMIT; c++)
        {
            assertEquals(lower(String.valueOf(c)), String.valueOf(CaseFold.fold1(c, false)),
                    "lower U+" + Integer.toHexString(c));
        }
        // the limit is the FIRST char whose fold is not the ASCII one — a boundary mutant that
        // admits it to the fast path answers wrong on it
        assertNotEquals(upper("µ"), String.valueOf(CaseFold.fold1('µ', true)));
        assertNotEquals(lower("À"), String.valueOf(CaseFold.fold1('À', false)));
        assertTrue(CaseFold.equalsFolded("µ", "Μ", true), "µ upper-folds to Μ");
        assertTrue(CaseFold.foldedEquals("µ", "Μ", true));
        assertTrue(CaseFold.equalsFolded("À", "à", false), "À lower-folds to à");
        assertTrue(CaseFold.foldedEquals("À", "à", false));
    }


    @Test
    @DisplayName("upper is idempotent over every code point, so upper($x_upper) is $x_upper")
    void theUpperFoldIsIdempotent()
    {
        // the corpus respelling of FDA / PMDA-SD1076 folds an already folded binding again
        // (upper($ig_req), CI-Q7 — no raw binding exists there): verdict-identical only because
        // upper(upper(s)) is upper(s) for every s; ROOT upper-casing has no context rule, so the
        // per-code-point sweep covers every string. And no fold shrinks a code point, which the
        // fast paths' "a string that runs out first folds to the shorter text" rests on.
        int notIdempotent = 0;
        int shrinking = 0;
        for (int cp = 0; cp <= Character.MAX_CODE_POINT; cp++)
        {
            if (Character.isSurrogate((char) cp) && cp <= 0xFFFF)
            {
                continue;
            }
            String s = new String(Character.toChars(cp));
            String once = upper(s);
            if (!upper(once).equals(once))
            {
                notIdempotent++;
            }
            if (once.length() < s.length() || lower(s).length() < s.length())
            {
                shrinking++;
            }
        }
        assertEquals(0, notIdempotent, "code points whose upper fold is not a fixed point");
        assertEquals(0, shrinking, "code points whose fold is shorter than themselves");
    }


    @Test
    @DisplayName("equalsFolded / foldedEquals: the named pairs, both folds")
    void theNamedPairs()
    {
        // the 1:n upper mappings equalsIgnoreCase missed, and the pairs it matched
        assertTrue(CaseFold.equalsFolded("straße", "STRASSE", true));
        assertTrue(CaseFold.equalsFolded("STRASSE", "straße", true));
        assertTrue(CaseFold.equalsFolded("ﬁle", "FILE", true));
        assertFalse(CaseFold.equalsFolded("İ", "i", true), "İ / i");
        assertFalse(CaseFold.equalsFolded("ẞ", "ß", true), "ẞ / ß");
        assertFalse(CaseFold.equalsFolded("K", "k", true), "Kelvin K / k");
        assertFalse(CaseFold.equalsFolded("Å", "å", true), "Å / å");
        assertFalse(CaseFold.equalsFolded("Ω", "ω", true), "Ω / ω");
        assertFalse(CaseFold.equalsFolded("ϴ", "θ", true), "ϴ / θ");
        assertTrue(CaseFold.equalsFolded("ı", "i", true), "ı upper-folds to I");
        assertFalse(CaseFold.equalsFolded("ı", "i", false), "but not under lower");
        assertTrue(CaseFold.equalsFolded("ß", "ss", true));
        assertFalse(CaseFold.equalsFolded("ß", "ss", false), "lower keeps ß");
        // the ASCII letter boundaries
        assertTrue(CaseFold.equalsFolded("az", "AZ", true));
        assertTrue(CaseFold.equalsFolded("AZ", "az", false));
        assertFalse(CaseFold.equalsFolded("`{", "@[", true), "` and { are no letters");
        assertFalse(CaseFold.equalsFolded("@[", "`{", false));
        assertFalse(CaseFold.equalsFolded("A", "AB", true));
        assertFalse(CaseFold.equalsFolded("AB", "A", true));
        assertTrue(CaseFold.equalsFolded("", "", true));
        // the other side as written
        assertTrue(CaseFold.foldedEquals("straße", "STRASSE", true));
        assertFalse(CaseFold.foldedEquals("STRASSE", "straße", true),
                "the written side is not folded");
        assertTrue(CaseFold.foldedEquals("mild", "MILD", true));
        assertFalse(CaseFold.foldedEquals("mild", "Mild", true));
        assertFalse(CaseFold.foldedEquals("mil", "MILD", true));
        assertFalse(CaseFold.foldedEquals("milds", "MILD", true));
        assertFalse(CaseFold.foldedEquals("mildß", "MILD", true), "a longer probe");
        assertTrue(CaseFold.foldedEquals("", "", true));
    }


    @Test
    @DisplayName("equalsFolded / foldedEquals are their definitions over 200 000 random pairs")
    void theEqualitiesAreTheirDefinitions()
    {
        Random rnd = new Random(20261025L);
        for (int i = 0; i < 200_000; i++)
        {
            boolean up = rnd.nextBoolean();
            String a = random(rnd, 5);
            // half the pairs share a fold, so the true answers are exercised as much as the false
            String b = rnd.nextBoolean() ? random(rnd, 5) : flipCase(rnd, a);
            assertEquals(fold(a, up).equals(fold(b, up)), CaseFold.equalsFolded(a, b, up),
                    () -> (up ? "upper" : "lower") + " [" + a + "] [" + b + "]");
            String written = rnd.nextBoolean() ? fold(b, up) : b;
            assertEquals(fold(a, up).equals(written), CaseFold.foldedEquals(a, written, up),
                    () -> (up ? "upper" : "lower") + " [" + a + "] as [" + written + "]");
        }
    }


    private static String flipCase(Random rnd, String s)
    {
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++)
        {
            String c = String.valueOf(s.charAt(i));
            sb.append(rnd.nextBoolean() ? upper(c) : lower(c));
        }
        return sb.toString();
    }


    @Test
    @DisplayName("contains / startsWith / endsWith are upper(s).f(upper(t)) over random pairs")
    void theAffixesAreTheirDefinitions()
    {
        Random rnd = new Random(25102026L);
        for (int i = 0; i < 200_000; i++)
        {
            String s = random(rnd, 6);
            String t = rnd.nextInt(4) == 0 && !s.isEmpty()
                    ? flipCase(rnd, s.substring(rnd.nextInt(s.length())))
                    : random(rnd, 3);
            String us = upper(s);
            String ut = upper(t);
            assertEquals(us.contains(ut), CaseFold.contains(s, t), () -> "contains " + s + "/" + t);
            assertEquals(us.startsWith(ut), CaseFold.startsWith(s, t),
                    () -> "startsWith " + s + "/" + t);
            assertEquals(us.endsWith(ut), CaseFold.endsWith(s, t), () -> "endsWith " + s + "/" + t);
        }
        // the review's rows: a 1:n mapping shifts every later position
        assertTrue(CaseFold.endsWith("Fuß", "SS"));
        assertTrue(CaseFold.contains("ﬁle", "FI"));
        assertTrue(CaseFold.startsWith("straße", "STRAS"));
        // the edges of the fast search
        assertTrue(CaseFold.contains("unscheduled", "DULED"), "a needle at the very end");
        assertTrue(CaseFold.contains("visit", "VISIT"), "the needle is the subject");
        assertTrue(CaseFold.startsWith("visit", "VISIT"));
        assertTrue(CaseFold.endsWith("visit", "VISIT"));
        assertFalse(CaseFold.startsWith("vis", "VISIT"));
        assertFalse(CaseFold.endsWith("sit", "VISIT"));
        assertTrue(CaseFold.contains("abc", ""));
        assertFalse(CaseFold.contains("", "a"));
    }


    @Test
    @DisplayName("Members: as written, colliding hashes, missings, slow probes, duplicates")
    void theMemberSet()
    {
        // "AO" and "B0" share String.hashCode (31·65+79 = 31·66+48): one bucket, linear probing
        assertEquals("AO".hashCode(), "B0".hashCode());
        CaseFold.Members m = CaseFold.Members
                .ofStrings(List.of("AO", "B0", "STRASSE", "Μ", "", "AO"), true);
        assertTrue(m.containsRaw("ao"));
        assertTrue(m.containsRaw("b0"));
        assertTrue(m.containsRaw("B0"));
        assertFalse(m.containsRaw("C0"));
        assertTrue(m.containsRaw("straße"), "a slow probe takes its folded text");
        assertTrue(m.containsRaw("µ"), "µ upper-folds to the member Μ");
        assertTrue(m.containsRaw(""));
        assertFalse(m.containsRaw("a"));
        assertFalse(m.containsRaw("İ"));
        CaseFold.Members lowerSet = CaseFold.Members.ofStrings(List.of("mild", "à"), false);
        assertTrue(lowerSet.containsRaw("MILD"));
        assertTrue(lowerSet.containsRaw("À"), "À lower-folds to the member à");
        assertFalse(lowerSet.containsRaw("MILDER"));
        // as written: a member not in the fold's case matches nothing (stage A refuses the literal)
        assertFalse(CaseFold.Members.ofStrings(List.of("a"), true).containsRaw("a"));
        // the empty set
        assertFalse(CaseFold.Members.ofStrings(List.of(), true).containsRaw("A"));
        assertFalse(CaseFold.Members.of(null, true).containsRaw(""));
        // a value source: a missing keeps its identity, a scalar is a singleton
        CaseFold.Members source = CaseFold.Members.of(List.of("A", MissingValue.MIS_A, 7L), true);
        assertTrue(source.contains(
                TypedValue.resolved(net.cumba.datatable.values.DataValueType.STRING, "a")));
        assertTrue(source
                .contains(TypedValue.resolved(net.cumba.datatable.values.DataValueType.LONG, 7L)));
        assertTrue(source
                .contains(TypedValue.typedCell(net.cumba.datatable.values.DataValueType.STRING,
                        DataValues.missing(MissingValue.MIS_A))),
                ".A is a member");
        assertFalse(source
                .contains(TypedValue.typedCell(net.cumba.datatable.values.DataValueType.STRING,
                        DataValues.missing(MissingValue.MIS_B))),
                ".B is not");
        assertFalse(
                source.contains(
                        TypedValue.resolved(net.cumba.datatable.values.DataValueType.STRING, ".A")),
                "a present \".A\" is no missing");
        assertTrue(CaseFold.Members.of("X", true).containsRaw("x"));
        // many members: every one is found, no non-member is
        List<String> many = new ArrayList<>();
        for (int i = 0; i < 300; i++)
        {
            many.add("M" + i);
        }
        CaseFold.Members big = CaseFold.Members.ofStrings(many, true);
        for (int i = 0; i < 300; i++)
        {
            assertTrue(big.containsRaw("m" + i));
            assertFalse(big.containsRaw("n" + i));
        }
    }


    @Test
    @DisplayName("the case_sensitive flag: absent / missing the default, false folds, a number ERRORs")
    void theFlagReader()
    {
        assertTrue(CaseFold.caseSensitive(null, 1));
        assertTrue(CaseFold.caseSensitive(ConstVector.of(true), 1));
        assertFalse(CaseFold.caseSensitive(ConstVector.of(false), 1));
        assertTrue(CaseFold.caseSensitive(ConstVector.computedMissing(), 1));
        assertThrows(RuleDefinitionException.class,
                () -> CaseFold.caseSensitive(ConstVector.of(1.0), 1));
    }


    @Test
    @DisplayName("the fast path allocates nothing; the definition does (the plan's acceptance)")
    void theFastPathAllocatesNothing()
    {
        com.sun.management.ThreadMXBean threads = (com.sun.management.ThreadMXBean) ManagementFactory
                .getThreadMXBean();
        CaseFold.Members members = CaseFold.Members.ofStrings(List.of("UNSCHEDULED", "MILD"), true);
        // a fresh instance, never the interned literal
        String probe = new String("unscheduled".toCharArray());
        // warm up, so the measured loop runs compiled code
        int sink = 0;
        for (int i = 0; i < 50_000; i++)
        {
            sink += work(members, probe) ? 1 : 0;
        }
        long before = threads.getCurrentThreadAllocatedBytes();
        for (int i = 0; i < 10_000; i++)
        {
            sink += work(members, probe) ? 1 : 0;
        }
        long fast = threads.getCurrentThreadAllocatedBytes() - before;
        before = threads.getCurrentThreadAllocatedBytes();
        for (int i = 0; i < 10_000; i++)
        {
            sink += upper(probe).equals("UNSCHEDULED") ? 1 : 0;
        }
        long folded = threads.getCurrentThreadAllocatedBytes() - before;
        assertEquals(70_000, sink, "every probe matched");
        // a folded copy costs ≥ 40 bytes per call (a String and its array), so the definition
        // allocates ≥ 400 000 bytes here; the fast path a few TLAB refills at most
        assertTrue(folded > 200_000, "the control allocates: " + folded);
        assertTrue(fast < 20_000, "the fast path allocated " + fast + " bytes");
    }


    private static boolean work(CaseFold.Members members, String probe)
    {
        return CaseFold.equalsFolded(probe, "UNSCHEDULED", true)
                && CaseFold.foldedEquals(probe, "UNSCHEDULED", true)
                && CaseFold.contains(probe, "sched") && CaseFold.endsWith(probe, "LED")
                && members.containsRaw(probe);
    }
}
