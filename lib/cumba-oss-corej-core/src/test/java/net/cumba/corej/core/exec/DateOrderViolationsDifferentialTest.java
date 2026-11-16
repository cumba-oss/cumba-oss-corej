package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Random;
import net.cumba.corej.core.ShallowStackExtension;
import net.cumba.corej.core.expr.eval.ExprCompiler;
import net.cumba.corej.core.expr.eval.IsoDateBounds;
import net.cumba.corej.core.expr.eval.IsoDateComparison;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

/**
 * EL5 ({@code PLAN-engine-limits-unowned} §6b, R8) — the {@code O(n log n)} sweep of
 * {@link DateOrderViolations} equals the pairwise D71a oracle
 * ({@link IsoDateComparison#fires}{@code (date(s), date(r), -1, false, false)}): over the
 * {@code IsoDateCorpus} pair space (every ordered pair of its positionable values, and a seeded
 * sample of every unpositionable value against them), and over seeded random groups whose dates mix
 * every precision, offsets, masked forms and intervals of mixed precision — the shape on which a
 * single per-row bound disagrees with the oracle (the counter-example below), which is why the
 * sweep runs per precision tier.
 *
 * <p>
 * ⚠ The corpus pair space alone cannot tell the per-tier sweep from a single full-precision sweep:
 * the corpus' intervals carry the same precision on both halves, and on every corpus pair the two
 * readings agree (measured, 2026-10-31). The random groups and the named counter-example are the
 * sensitivity arm for that difference; the corpus pairs are the arm for the fast path's
 * complete-vs-complete core compare and every decorated form.
 * </p>
 */
@ExtendWith(ShallowStackExtension.class)
class DateOrderViolationsDifferentialTest
{

    private static boolean earlier(@Nullable String s, @Nullable String r)
    {
        return s != null && r != null && IsoDateComparison.fires(s, r, -1, false, false);
    }


    private static List<String> corpus()
    {
        return List.copyOf(new LinkedHashSet<>(IsoDateCorpus.all()));
    }


    private static boolean positionable(String s)
    {
        return IsoDateBounds.lower(s) != null && IsoDateBounds.upper(s) != null;
    }


    /**
     * The bounds the sweep reads are positionable exactly where the hull is — the hull's own
     * {@code null} is the only unpositionable verdict, for every corpus value.
     */
    @Test
    void theOrderBoundsArePositionableExactlyWhereTheHullIs()
    {
        long[] lo = new long[1];
        long[] hi = new long[1];
        byte[] tier = new byte[1];
        int positionable = 0;
        for (String s : corpus())
        {
            boolean read = IsoDateComparison.readOrderBounds(s, lo, hi, tier, 0);
            assertEquals(positionable(s), read, () -> "`" + s + "`");
            if (read)
            {
                positionable++;
                assertTrue(lo[0] <= hi[0] && tier[0] >= 0 && tier[0] < 4, s);
            }
        }
        assertTrue(positionable >= 200, "the positionable population shrank: " + positionable);
    }


    /**
     * Every ordered pair of positionable corpus values as a two-row group — {@code a} with the
     * larger key, {@code b} with the smaller: {@code b} fires iff the oracle calls {@code a}
     * certainly earlier, and {@code a} never fires (no larger key, no equal key).
     */
    @Test
    void theSweepEqualsTheOracleOverThePositionableCorpusPairSpace()
    {
        List<String> values = corpus().stream()
                .filter(DateOrderViolationsDifferentialTest::positionable).toList();
        List<String> disagreements = new ArrayList<>();
        long pairs = 0;
        long earlier = 0;
        for (String a : values)
        {
            for (String b : values)
            {
                boolean[] fires = DateOrderViolations.flagGroup(new Object[]
                {
                        2L, 1L
                }, new String[]
                {
                        a, b
                });
                boolean oracle = earlier(a, b);
                if (fires[0] || fires[1] != oracle)
                {
                    disagreements.add("`" + a + "` < `" + b + "`: oracle " + oracle + ", sweep "
                            + fires[1] + (fires[0] ? " (the larger key fired)" : ""));
                }
                pairs++;
                earlier += oracle ? 1 : 0;
            }
        }
        assertEquals(List.of(), disagreements.subList(0, Math.min(20, disagreements.size())),
                disagreements.size() + " disagreeing pairs");
        assertEquals((long) values.size() * values.size(), pairs);
        assertTrue(earlier > pairs / 10 && earlier < pairs - pairs / 10,
                "a non-vacuous pair space: " + earlier + " of " + pairs
                        + " pairs certainly ordered");
    }


    /**
     * A seeded sample of the unpositionable corpus values against every positionable one, both
     * orders: the oracle never orders an unbounded hull, and the sweep never fires on one.
     */
    @Test
    void anUnpositionableValueIsNeverOrdered()
    {
        List<String> all = corpus();
        List<String> values = all.stream().filter(DateOrderViolationsDifferentialTest::positionable)
                .toList();
        List<String> unpositionable = new ArrayList<>(
                all.stream().filter(s -> !positionable(s)).toList());
        assertTrue(unpositionable.size() > 50_000, "population: " + unpositionable.size());
        java.util.Collections.shuffle(unpositionable, new Random(20_261_031L));
        long pairs = 0;
        for (String u : unpositionable.subList(0, 600))
        {
            for (String p : values)
            {
                assertFalse(earlier(u, p) || earlier(p, u), () -> u + " / " + p);
                boolean[] uLarger = DateOrderViolations.flagGroup(new Object[]
                {
                        2L, 1L
                }, new String[]
                {
                        u, p
                });
                boolean[] pLarger = DateOrderViolations.flagGroup(new Object[]
                {
                        2L, 1L
                }, new String[]
                {
                        p, u
                });
                assertFalse(uLarger[0] || uLarger[1] || pLarger[0] || pLarger[1],
                        () -> u + " / " + p);
                pairs += 2;
            }
        }
        assertEquals(600L * values.size() * 2, pairs);
    }


    /**
     * The counter-example a single per-row bound fails on (§6b ⚠, R8): two intervals of mixed
     * precision. D71a clips the pair to the day ({@code max} of the two day-tier precisions), where
     * {@code 2003-12-01 < 2003-12-01} is false; at full precision the upper bound
     * {@code …T05:59:59} is below the lower bound {@code …T10:00:00}. The per-tier sweep answers
     * the oracle.
     */
    @Test
    void theMixedPrecisionIntervalPairIsJudgedAtTheDayThePairClipsTo()
    {
        String s = "2003-11-30/2003-12-01T05";
        String r = "2003-12-01T10/2003-12-15";
        assertFalse(earlier(s, r), "the oracle, at the day");
        assertTrue(
                Objects.requireNonNull(IsoDateBounds.upper(s))
                        .compareTo(Objects.requireNonNull(IsoDateBounds.lower(r))) < 0,
                "a single full-precision bound would call it earlier");
        boolean[] fires = DateOrderViolations.flagGroup(new Object[]
        {
                2L, 1L
        }, new String[]
        {
                s, r
        });
        assertFalse(fires[1], "the sweep follows the oracle");
        // and the hour-tier sibling, where the pair clips to the hour, IS ordered
        assertTrue(earlier("2003-12-01T05", r));
        assertTrue(DateOrderViolations.flagGroup(new Object[]
        {
                2L, 1L
        }, new String[]
        {
                "2003-12-01T05", r
        })[1]);
    }


    /**
     * Seeded random groups: the sweep's verdict per row equals the brute-force pairwise oracle — R6
     * (i) through {@link IsoDateComparison#fires}, R6 (ii) on equal keys under the same key
     * classification.
     */
    @Test
    void theSweepEqualsTheBruteForceOracleOnSeededRandomGroups()
    {
        Random rnd = new Random(20_261_031L);
        long rows = 0;
        long byDate = 0;
        long byDuplicate = 0;
        for (int g = 0; g < 4_000; g++)
        {
            int n = 1 + rnd.nextInt(g % 10 == 0 ? 120 : 25);
            Object[] keys = new Object[n];
            String[] dates = new String[n];
            int keyMode = rnd.nextInt(4);
            int dateMode = rnd.nextInt(4);
            for (int i = 0; i < n; i++)
            {
                keys[i] = randomKey(rnd, keyMode, n);
                dates[i] = randomDate(rnd, dateMode);
            }
            boolean[] actual = DateOrderViolations.flagGroup(keys, dates);
            boolean[][] expected = bruteForce(keys, dates);
            for (int i = 0; i < n; i++)
            {
                boolean oracle = expected[0][i] || expected[1][i];
                if (actual[i] != oracle)
                {
                    throw new AssertionError("group " + g + " row " + i + ": oracle " + oracle
                            + ", sweep " + actual[i] + "\nkeys " + java.util.Arrays.toString(keys)
                            + "\ndates " + java.util.Arrays.toString(dates));
                }
                rows++;
                byDate += expected[0][i] && !expected[1][i] ? 1 : 0;
                byDuplicate += expected[1][i] ? 1 : 0;
            }
        }
        assertTrue(byDate > 5_000 && byDuplicate > 5_000 && rows - byDate - byDuplicate > 5_000,
                "a non-vacuous population: " + rows + " rows, " + byDate + " fired by a date, "
                        + byDuplicate + " by a duplicate key");
    }


    /**
     * Groups that mix the ways a key is held — {@code Long} and {@code Double} keys (ranked from a
     * {@code double[]} without their box), numeric text, {@code -0.0}, longs on both sides of
     * {@code 2^53} and, in half of them, non-numeric text that turns the whole group to the text
     * ranking: the sweep equals the oracle, which spells a number by
     * {@link ExprCompiler#canonicalNumberText} — so a long beyond {@code 2^53} keeps its own digits
     * there ({@code 9007199254740993} is not {@code 9007199254740992}).
     */
    @Test
    void theSweepEqualsTheOracleOnGroupsMixingNumericAndTextKeys()
    {
        Random rnd = new Random(20_261_101L);
        int numericGroups = 0;
        int textGroups = 0;
        for (int g = 0; g < 3_000; g++)
        {
            int n = 2 + rnd.nextInt(30);
            boolean withText = g % 2 == 1;
            Object[] keys = new Object[n];
            String[] dates = new String[n];
            boolean numeric = true;
            for (int i = 0; i < n; i++)
            {
                keys[i] = mixedKey(rnd, n, withText);
                dates[i] = randomDate(rnd, rnd.nextInt(4));
                numeric &= CellOrder.isNumeric(keys[i]);
            }
            numericGroups += numeric ? 1 : 0;
            textGroups += numeric ? 0 : 1;
            boolean[] actual = DateOrderViolations.flagGroup(keys, dates);
            boolean[][] expected = bruteForce(keys, dates);
            for (int i = 0; i < n; i++)
            {
                assertEquals(expected[0][i] || expected[1][i], actual[i],
                        () -> "keys " + java.util.Arrays.toString(keys) + "\ndates "
                                + java.util.Arrays.toString(dates));
            }
        }
        assertTrue(numericGroups > 1_000 && textGroups > 1_000,
                "both rankings reached: " + numericGroups + " numeric, " + textGroups + " text");
    }


    private static Object mixedKey(Random rnd, int n, boolean withText)
    {
        int range = Math.max(2, n / 2);
        return switch (rnd.nextInt(withText ? 6 : 5))
        {
        case 0 -> (long) rnd.nextInt(range);
        case 1 -> rnd.nextInt(range) / 2.0; // 3.0 ranks with 3L
        case 2 -> "0".repeat(rnd.nextInt(2)) + rnd.nextInt(range);
        case 3 -> rnd.nextBoolean() ? -0.0 : 0L;
        case 4 -> (1L << 53) - 1 + rnd.nextInt(3); // 2^53 - 1, 2^53, 2^53 + 1
        default -> String.valueOf((char) ('A' + rnd.nextInt(3)));
        };
    }


    /** Per row: [0] fired by a larger key with a certainly earlier date, [1] by an equal key. */
    private static boolean[][] bruteForce(Object[] keys, @Nullable String[] dates)
    {
        int n = keys.length;
        boolean numeric = true;
        for (Object k : keys)
        {
            numeric &= CellOrder.isNumeric(k);
        }
        boolean[][] out = new boolean[2][n];
        for (int r = 0; r < n; r++)
        {
            for (int s = 0; s < n; s++)
            {
                if (s == r)
                {
                    continue;
                }
                int c = numeric ? Double.compare(number(keys[s]), number(keys[r]))
                        : text(keys[s]).compareTo(text(keys[r]));
                if (c == 0)
                {
                    out[1][r] = true;
                }
                else if (c > 0 && earlier(dates[s], dates[r]))
                {
                    out[0][r] = true;
                }
            }
        }
        return out;
    }


    private static double number(Object key)
    {
        double d = key instanceof Number n ? n.doubleValue() : Double.parseDouble((String) key);
        return d == 0.0 ? 0.0 : d;
    }


    private static String text(Object key)
    {
        return key instanceof Number n ? ExprCompiler.canonicalNumberText(n) : (String) key;
    }


    private static Object randomKey(Random rnd, int mode, int n)
    {
        int range = Math.max(2, n);
        return switch (mode)
        {
        case 0 -> (long) rnd.nextInt(range);
        case 1 -> "0".repeat(rnd.nextInt(3)) + rnd.nextInt(range); // "1" = "01" = "001"
        case 2 -> (rnd.nextInt(4) == 0 ? "" : String.valueOf((char) ('A' + rnd.nextInt(6))))
                + (rnd.nextBoolean() ? String.valueOf(rnd.nextInt(range)) : "");
        default -> rnd.nextInt(range) / 2.0 - (rnd.nextInt(10) == 0 ? 0.0 : 0.5);
        };
    }

    private static final String[] OFFSETS =
    {
            "", "", "", "Z", "+05:30", "-05:00", "+01:00", "-11:00"
    };

    /**
     * A date of a random shape. Mode 0 crowds a few days (precision collisions), mode 1 spreads
     * over years, mode 2 mixes in the unpositionable and masked forms, mode 3 crowds intervals of
     * MIXED precision into two days — the shape on which the pair's clip precision differs from
     * either operand's own ({@link #mixedPrecision}).
     */
    private static @Nullable String randomDate(Random rnd, int mode)
    {
        if (mode == 3)
        {
            return mixedPrecision(rnd);
        }
        if (mode == 2)
        {
            @Nullable
            String special = switch (rnd.nextInt(12))
            {
            case 0 -> null;
            case 1 -> "";
            case 2 -> "UNKNOWN";
            case 3 -> "----06-15";
            case 4 -> "2020-02-30";
            case 5 -> "2020-01--";
            case 6 -> "2020---15";
            default -> "-";
            };
            if (!"-".equals(special))
            {
                return special;
            }
        }
        if (rnd.nextInt(6) == 0)
        {
            String a = scalar(rnd, mode);
            String b = scalar(rnd, mode);
            return a + "/" + b;
        }
        return scalar(rnd, mode);
    }


    /**
     * Half the time an interval with one day-precision half and one hour- or minute-precision half
     * (either order), else an hour- or minute-precision scalar — all inside 2020-01-01 / -02.
     */
    private static String mixedPrecision(Random rnd)
    {
        String fine = "2020-01-0%d".formatted(1 + rnd.nextInt(2))
                + (rnd.nextBoolean() ? "T%02d".formatted(rnd.nextInt(24))
                        : "T%02d:%02d".formatted(rnd.nextInt(24), rnd.nextInt(4) * 15));
        if (rnd.nextBoolean())
        {
            return fine;
        }
        String coarse = "2020-01-0%d".formatted(1 + rnd.nextInt(2));
        return rnd.nextBoolean() ? coarse + "/" + fine : fine + "/" + coarse;
    }


    private static String scalar(Random rnd, int mode)
    {
        int year = mode == 1 ? 2018 + rnd.nextInt(4) : 2020;
        int month = mode == 1 ? 1 + rnd.nextInt(12) : 1 + rnd.nextInt(2);
        int day = mode == 1 ? 1 + rnd.nextInt(28) : (rnd.nextBoolean() ? 30 + rnd.nextInt(2) : 1);
        if (month == 2 && day > 28)
        {
            day = 28;
        }
        int hour = mode == 1 ? rnd.nextInt(24) : 22 + rnd.nextInt(2) - rnd.nextInt(2) * 22;
        int minute = rnd.nextInt(4) * 15;
        int second = rnd.nextInt(3) * 30;
        String date = "%04d-%02d-%02d".formatted(year, month, day);
        return switch (rnd.nextInt(9))
        {
        case 0 -> "%04d".formatted(year);
        case 1 -> "%04d-%02d".formatted(year, month);
        case 2, 3 -> date;
        case 4 -> date + "T%02d".formatted(hour) + OFFSETS[rnd.nextInt(OFFSETS.length)];
        case 5 -> date + "T%02d:%02d".formatted(hour, minute)
                + OFFSETS[rnd.nextInt(OFFSETS.length)];
        case 6 -> date + "T%02d:%02d:%02d".formatted(hour, minute, second)
                + OFFSETS[rnd.nextInt(OFFSETS.length)];
        case 7 -> date + "T%02d:%02d:%02d.5".formatted(hour, minute, second);
        default -> date + "T%02d:%02d".formatted(hour, minute);
        };
    }
}
