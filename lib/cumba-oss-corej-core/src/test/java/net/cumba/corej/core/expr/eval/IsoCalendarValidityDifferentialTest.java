package net.cumba.corej.core.expr.eval;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.DateTimeException;
import java.time.LocalDate;
import java.time.Year;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.cumba.corej.core.ShallowStackExtension;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

/**
 * {@link CalendarDates#isValidIsoDate} answers exactly as {@code LocalDate.of}
 * (PLAN-engine-exceptions-as-control-flow EX-A8, section 4.6 "dates"): it replaced the
 * {@code LocalDate.of} call and its catch at {@code CalendarDates.dayIsPossible},
 * {@code IsoDateBounds.componentBound} and {@code IsoDateBounds.hull}, so it must refuse every
 * triple the JDK refuses and accept every other &mdash; both directions, over every year of the
 * band &times; month &minus;1&hellip;14 &times; day &minus;1&hellip;33 (plus the {@code int}
 * extremes of month and day). The band is y &isin; [&minus;400, 2 400] (one full 400-year leap
 * cycle either side of the CDISC range) and, with {@code -Dex.exhaustiveDepth=4} (the deep run),
 * [&minus;10 000, 10 000]; both add the edges of {@code Year}'s range and of {@code int}.
 *
 * <p>
 * The sabotage arm breaks one rule of a mirror of the predicate at a time (no leap day, no century
 * rule, no 400-year rule, no year range) and requires the population to catch each; the unbroken
 * mirror answers as the real predicate on the same population. The oracle throws on every refused
 * triple, so the class runs on a shallow stack ({@link ShallowStackExtension}, EX-C4) and is in the
 * module's {@code pitest.excludedTestClasses} ({@code IsoCalendarValidityPinsTest} kills the
 * predicate's mutants).
 * </p>
 */
@ExtendWith(ShallowStackExtension.class)
class IsoCalendarValidityDifferentialTest
{

    private static final boolean DEEP = Integer.getInteger("ex.exhaustiveDepth", 3) >= 4;

    private static final int YEAR_FROM = DEEP ? -10_000 : -400;

    private static final int YEAR_TO = DEEP ? 10_000 : 2_400;

    private static final int[] EXTREME_YEARS =
    {
            Integer.MIN_VALUE, -1_000_000_000, Year.MIN_VALUE, Year.MAX_VALUE, 1_000_000_000,
            Integer.MAX_VALUE
    };

    private static final int[] MONTHS = range(-1, 14, Integer.MIN_VALUE, Integer.MAX_VALUE);

    private static final int[] DAYS = range(-1, 33, Integer.MIN_VALUE, Integer.MAX_VALUE);

    /** The triples of the band, measured from its definition and pinned. */
    private static final long POPULATION = (long) (YEAR_TO - YEAR_FROM + 1 + EXTREME_YEARS.length)
            * MONTHS.length * DAYS.length;

    @Test
    void everyTripleAnswersAsLocalDateOf_andEverySabotageIsCaught()
    {
        Mirror unbroken = new Mirror(EnumSet.noneOf(Break.class));
        Map<Break, Mirror> broken = new EnumMap<>(Break.class);
        Map<Break, Integer> caught = new EnumMap<>(Break.class);
        for (Break b : Break.values())
        {
            broken.put(b, new Mirror(EnumSet.of(b)));
            caught.put(b, 0);
        }
        List<String> mismatches = new ArrayList<>();
        long triples = 0;
        long refused = 0;
        for (int year = YEAR_FROM; year <= YEAR_TO + EXTREME_YEARS.length; year++)
        {
            int y = year <= YEAR_TO ? year : EXTREME_YEARS[year - YEAR_TO - 1];
            for (int m : MONTHS)
            {
                for (int d : DAYS)
                {
                    boolean jdk = jdkAccepts(y, m, d);
                    boolean real = CalendarDates.isValidIsoDate(y, m, d);
                    if (real != jdk && mismatches.size() < 10)
                    {
                        mismatches.add(
                                y + "-" + m + "-" + d + ": predicate " + real + ", JDK " + jdk);
                    }
                    if (unbroken.isValid(y, m, d) != real && mismatches.size() < 10)
                    {
                        mismatches.add(y + "-" + m + "-" + d + ": the unbroken mirror differs");
                    }
                    for (Map.Entry<Break, Mirror> e : broken.entrySet())
                    {
                        if (e.getValue().isValid(y, m, d) != jdk)
                        {
                            caught.merge(e.getKey(), 1, Integer::sum);
                        }
                    }
                    refused += jdk ? 0 : 1;
                    triples++;
                }
            }
        }
        assertEquals(List.of(), mismatches);
        assertEquals(POPULATION, triples, "the population");
        assertTrue(refused > POPULATION / 3, "the population must exercise the refusal: " + refused
                + " of " + triples + " refused");
        for (Map.Entry<Break, Integer> e : caught.entrySet())
        {
            assertTrue(e.getValue() > 0, "sabotage " + e.getKey() + " was not caught");
        }
    }


    private static boolean jdkAccepts(int aYear, int aMonth, int aDay)
    {
        try
        {
            LocalDate.of(aYear, aMonth, aDay);
            return true;
        }
        catch (DateTimeException _)
        {
            return false;
        }
    }


    private static int[] range(int aFrom, int aTo, int... aExtra)
    {
        int[] values = new int[aTo - aFrom + 1 + aExtra.length];
        for (int v = aFrom; v <= aTo; v++)
        {
            values[v - aFrom] = v;
        }
        System.arraycopy(aExtra, 0, values, aTo - aFrom + 1, aExtra.length);
        return values;
    }

    /** The rules a sabotage arm breaks, one at a time. */
    enum Break
    {
        /** February always has 28 days ({@code 2024-02-29}) */
        NO_LEAP_DAY,
        /** every fourth year is a leap year ({@code 1900-02-29}) */
        NO_CENTURY_RULE,
        /** no century year is a leap year ({@code 2000-02-29}) */
        NO_400_YEAR_RULE,
        /** every {@code int} is a year ({@code 1 000 000 000-01-01}) */
        NO_YEAR_RANGE
    }


    /** A mirror of {@link CalendarDates#isValidIsoDate} with switchable breaks. */
    private static final class Mirror
    {

        private final Set<Break> breaks;

        Mirror(Set<Break> aBreaks)
        {
            breaks = aBreaks;
        }


        boolean isValid(int aYear, int aMonth, int aDay)
        {
            boolean yearInRange = breaks.contains(Break.NO_YEAR_RANGE)
                    || (aYear >= Year.MIN_VALUE && aYear <= Year.MAX_VALUE);
            return yearInRange && aMonth >= 1 && aMonth <= 12 && aDay >= 1
                    && aDay <= lengthOfMonth(aYear, aMonth);
        }


        private int lengthOfMonth(int aYear, int aMonth)
        {
            return switch (aMonth)
            {
            case 2 -> isLeap(aYear) ? 29 : 28;
            case 4, 6, 9, 11 -> 30;
            default -> 31;
            };
        }


        private boolean isLeap(int aYear)
        {
            if (breaks.contains(Break.NO_LEAP_DAY))
            {
                return false;
            }
            if (breaks.contains(Break.NO_CENTURY_RULE))
            {
                return (aYear & 3) == 0;
            }
            if (breaks.contains(Break.NO_400_YEAR_RULE))
            {
                return (aYear & 3) == 0 && aYear % 100 != 0;
            }
            return (aYear & 3) == 0 && (aYear % 100 != 0 || aYear % 400 == 0);
        }
    }
}
