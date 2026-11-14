package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import net.cumba.corej.core.expr.eval.CalendarDates;
import net.cumba.corej.core.expr.eval.ConstVector;
import net.cumba.corej.core.expr.eval.IsoDateBounds;
import net.cumba.corej.core.expr.eval.IsoDatePortion;
import net.cumba.corej.core.expr.eval.Primitives;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * {@code PLAN-corej-iso-forms-date-portion} — the readers of the date portion agree with each other
 * on every value of {@link IsoDateCorpus#all()} and the plan's forms: {@code is_complete_date_part}
 * holds exactly where {@code dy} and {@code date_diff_days} answer (one reader, DP-C8); a
 * determined value has a date portion (DP-C1; the converse fails for an interval, D5); an interval
 * written from its start has the start half's {@code date_part} (DP-C3 / DP-C5); a duration before
 * an end has a {@code date_part} exactly when its computed start's UTC day is determined, and it is
 * never a partial text (DP-Q1 (b), owner 2026-11-14). A counterexample is a finding, never a
 * skipped row.
 */
class DatePortionReadersAgreeTest
{

    /** A complete reference date ({@code DM.RFSTDTC}). */
    private static final String REFERENCE = "2003-12-01";

    /** The plan's section-4 forms and section-7 rows beyond the corpus. */
    private static final List<String> FORMS = List.of("2003-12-15T-:15", "2003---15T07:15",
            "--12-15T07:15", "2003-12-15/2003-12-20", "2003-12-15/2003-12-15T12:00",
            "2003-12-15T10:00/PT2H", "2003-12-15/PT2H", "PT2H/2003-12-15T10:00",
            "PT2H/2003-12-15T01:00", "PT2H/2003-12-15T01:00+05:00", "P2D/2003-12-15",
            "P1M/2003-03-15", "P2D/2003-12-15T-:15", "PT2H/2003-12-15", "P1M/2003-02-28",
            "P0.5M/2003-12-15T10:00", "PT2H/2003-12-16T01:00-05:00", "2003-12-15T23:00-05:00/PT2H",
            "2003---15/2003-12-20", "2012/2012", "PT0.5S/2003-12-15T00:00:00+05:00",
            "P1MT2H/2003-12-31");

    private static List<String> inputs;

    @BeforeAll
    static void population()
    {
        Set<String> all = new LinkedHashSet<>(IsoDateCorpus.all());
        all.addAll(FORMS);
        inputs = List.copyOf(all);
    }


    @Test
    void isCompleteDatePartHoldsExactlyWhereDyAndDateDiffDaysAnswer()
    {
        List<String> found = new ArrayList<>();
        long complete = 0;
        for (String x : inputs)
        {
            boolean part = CalendarDates.isCompleteDatePart(x);
            boolean dy = StudyDay.studyDay(x, REFERENCE) != null;
            boolean diff = DateDiffDays.daysBetween(REFERENCE, x) != null;
            if (part != dy || part != diff)
            {
                found.add(x + " / " + part + " " + dy + " " + diff);
            }
            complete += part ? 1 : 0;
        }
        assertNone(found);
        long c = complete;
        assertTrue(c >= 500, () -> c + " values with a complete date portion");
    }


    @Test
    void aDeterminedValueHasADatePortion()
    {
        List<String> found = new ArrayList<>();
        long determined = 0;
        for (String x : inputs)
        {
            if (IsoDateBounds.isDetermined(x))
            {
                determined++;
                if (!CalendarDates.isCompleteDatePart(x))
                {
                    found.add(x);
                }
            }
        }
        assertNone(found);
        long d = determined;
        assertTrue(d >= 100, () -> d + " determined values");
    }


    /**
     * RV-O23 L1: an interval written from its start compares its start half's part — masked and
     * truncated starts included, whose text the comparator reads though neither has a complete date
     * portion ({@code 2003---15/2003-12-20}, {@code 2012/2012}).
     */
    @Test
    void anIntervalFromItsStartHasTheStartHalfsDatePart()
    {
        List<String> found = new ArrayList<>();
        long intervals = 0;
        for (String x : inputs)
        {
            String @Nullable [] halves = halves(x);
            if (halves == null || halves[0].startsWith("P"))
            {
                continue;
            }
            intervals++;
            boolean equal = fires(x, halves[0], false);
            boolean startDefined = fires(halves[0], halves[0], false);
            if (equal != startDefined)
            {
                found.add(x + " / date_part == start half's " + equal + ", start half's defined "
                        + startDefined);
            }
        }
        assertNone(found);
        long n = intervals;
        assertTrue(n >= 100, () -> n + " intervals written from their start");
        assertTrue(fires("2003---15/2003-12-20", "2003---15", false));
        assertTrue(fires("2012/2012", "2012", false));
    }


    /**
     * DP-Q1 (b) / DP-C5: a duration before an end has a {@code date_part} exactly when its computed
     * start's UTC day is determined, and then it is that complete day — never a partial text
     * (deliberate, RV-O23 L1).
     */
    @Test
    void aDurationBeforeAnEndHasADatePartExactlyWhenItsUtcStartDayIsDetermined()
    {
        List<String> found = new ArrayList<>();
        long defined = 0;
        long undefined = 0;
        for (String x : inputs)
        {
            String @Nullable [] halves = halves(x);
            if (halves == null || !halves[0].startsWith("P"))
            {
                continue;
            }
            String @Nullable [] bounds = IsoDatePortion.startBounds(x, true);
            String day = bounds != null && bounds[0].regionMatches(0, bounds[1], 0, 10)
                    ? bounds[0].substring(0, 10)
                    : null;
            boolean isDefined = fires(x, x, false);
            if (isDefined != (day != null) || (day != null && !fires(x, day, false)))
            {
                found.add(x + " / defined " + isDefined + ", UTC start day " + day);
            }
            defined += isDefined ? 1 : 0;
            undefined += isDefined ? 0 : 1;
            if (fires(x, x, true))
            {
                found.add(x + " / has a time part");
            }
        }
        assertNone(found);
        long d = defined;
        long u = undefined;
        assertTrue(d >= 10 && u >= 10, () -> d + " defined, " + u + " undefined");
        // the two clocks (section 11): local undetermined, UTC determined
        assertTrue(fires("PT0.5S/2003-12-15T00:00:00+05:00", "2003-12-14", false));
        assertNull(StudyDay.studyDay("PT0.5S/2003-12-15T00:00:00+05:00", REFERENCE));
    }


    /** {@code date_part(x) == y} (or {@code time_part}) reports, as a one-row comparison. */
    private static boolean fires(String x, String y, boolean timePart)
    {
        return Primitives
                .datePartComparison(ConstVector.of(x), ConstVector.of(y), 1, timePart, false)
                .get(0);
    }


    /** SDTMIG's two components ({@code IsoDateBounds.intervalHalves}' reading), else null. */
    private static String @Nullable [] halves(String s)
    {
        String t = s.trim();
        int cut = t.indexOf('/');
        if (cut < 0 || t.indexOf('/', cut + 1) >= 0 || cut == 0 || cut == t.length() - 1)
        {
            return null;
        }
        return new String[]
        {
                t.substring(0, cut), t.substring(cut + 1)
        };
    }


    private static void assertNone(List<String> found)
    {
        assertTrue(found.isEmpty(), () -> found.size() + " counterexamples:\n  "
                + String.join("\n  ", found.subList(0, Math.min(40, found.size()))));
    }
}
