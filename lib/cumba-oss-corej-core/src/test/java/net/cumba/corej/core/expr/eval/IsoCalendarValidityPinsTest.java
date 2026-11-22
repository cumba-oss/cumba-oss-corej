package net.cumba.corej.core.expr.eval;

import static net.cumba.corej.core.testsupport.RejectPathCost.assertProbeRefusesWithoutThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.DateTimeException;
import java.time.LocalDate;
import java.time.Year;
import net.cumba.corej.core.exec.IsoDatePart;
import org.junit.jupiter.api.Test;

/**
 * The pins of {@link CalendarDates#isValidIsoDate} (PLAN-engine-exceptions-as-control-flow EX-A8,
 * section 4.7): every bound of every rule, each checked against {@code LocalDate.of} as well, so
 * the predicate's mutants die here rather than in the large differential the mutation tester leaves
 * out ({@code IsoCalendarValidityDifferentialTest}); and the reject-path pins of its three callers.
 *
 * <p>
 * &#9873; <b>The reject-path pins of an exact predicate.</b> The predicate replaced the
 * {@code LocalDate.of} call and its catch, so no text reaches a JDK call past it and there is no
 * "text only the JDK refuses" to serve as the positive control of
 * {@link net.cumba.corej.core.testsupport.RejectPathCost}. The control is instead a text that
 * leaves the site on the same route without reaching the calendar check, plus one direct
 * {@code LocalDate.of} throw of the kind the site caught: the refused text must cost a throw less.
 * Without the predicate (the stub that called {@code LocalDate.of}) both arms throw once and the
 * gap is about zero, so each pin is red-first.
 * </p>
 */
class IsoCalendarValidityPinsTest
{

    private static final int CALLS = 500;

    @Test
    void yearRangeIsLocalDateOfs()
    {
        assertValid(Year.MIN_VALUE, 1, 1);
        assertInvalid(Year.MIN_VALUE - 1, 1, 1);
        assertValid(Year.MAX_VALUE, 12, 31);
        assertInvalid(Year.MAX_VALUE + 1, 12, 31);
        assertInvalid(Integer.MIN_VALUE, 1, 1);
        assertInvalid(Integer.MAX_VALUE, 1, 1);
    }


    @Test
    void monthRange()
    {
        assertInvalid(2020, 0, 1);
        assertValid(2020, 1, 1);
        assertValid(2020, 12, 1);
        assertInvalid(2020, 13, 1);
        assertInvalid(2020, -1, 1);
    }


    @Test
    void dayRangePerMonth()
    {
        assertInvalid(2020, 1, 0);
        assertValid(2020, 1, 1);
        assertValid(2020, 1, 31);
        assertInvalid(2020, 1, 32);
        assertValid(2020, 4, 30);
        assertInvalid(2020, 4, 31);
        assertValid(2020, 6, 30);
        assertInvalid(2020, 9, 31);
        assertInvalid(2020, 11, 31);
        assertValid(2020, 12, 31);
        assertInvalid(2020, 1, -1);
    }


    @Test
    void leapRuleOfEveryKindOfYear()
    {
        assertValid(2024, 2, 29);
        assertInvalid(2023, 2, 29);
        assertValid(2023, 2, 28);
        assertInvalid(2024, 2, 30);
        assertInvalid(1900, 2, 29);
        assertValid(2000, 2, 29);
        assertValid(0, 2, 29);
        assertValid(-4, 2, 29);
        assertInvalid(-1, 2, 29);
        assertInvalid(-100, 2, 29);
        assertValid(-400, 2, 29);
    }


    /** The shared copy {@code IsoDatePart} widened for every {@code int} year (section 4.4). */
    @Test
    void sharedLeapRuleAndMonthLengths()
    {
        assertTrue(IsoDatePart.isLeapYear(-4));
        assertFalse(IsoDatePart.isLeapYear(-1));
        assertFalse(IsoDatePart.isLeapYear(-100));
        assertTrue(IsoDatePart.isLeapYear(-400));
        assertFalse(IsoDatePart.isLeapYear(1900));
        assertTrue(IsoDatePart.isLeapYear(2000));
        assertEquals(28, IsoDatePart.lengthOfMonth(2023, 2));
        assertEquals(29, IsoDatePart.lengthOfMonth(2024, 2));
        assertEquals(30, IsoDatePart.lengthOfMonth(2024, 4));
        assertEquals(31, IsoDatePart.lengthOfMonth(2024, 1));
    }


    /** {@code CalendarDates.dayIsPossible}, behind {@code is_valid_date}. */
    @Test
    void isValidDateRefusesAnImpossibleDayWithoutAThrow()
    {
        assertFalse(CalendarDates.isValidDate("2023-02-29"));
        assertTrue(CalendarDates.isValidDate("2023-02-28"));
        boolean[] sink = new boolean[1];
        assertProbeRefusesWithoutThrow("CalendarDates.dayIsPossible", CALLS,
                () -> callsOf(() -> sink[0] ^= CalendarDates.isValidDate("2023-02-29")),
                () -> callsOf(() ->
                {
                    sink[0] ^= CalendarDates.isValidDate("2023-02-28");
                    sink[0] ^= jdkAccepts(2023, 2, 29);
                }));
    }


    /**
     * {@code IsoDateBounds.componentBound}, the bound of an omitted-component value; the control's
     * minute 60 leaves on the same route just before the calendar check.
     */
    @Test
    void componentBoundRefusesAnImpossibleDayWithoutAThrow()
    {
        assertNull(IsoDateBounds.maskedBound("2003-02-30T-:15", false));
        assertNull(IsoDateBounds.maskedBound("2003-02-28T-:60", false));
        assertEquals("2003-02-28T00:15:00", IsoDateBounds.maskedBound("2003-02-28T-:15", false));
        Object[] sink = new Object[1];
        assertProbeRefusesWithoutThrow("IsoDateBounds.componentBound", CALLS,
                () -> callsOf(() -> sink[0] = IsoDateBounds.maskedBound("2003-02-30T-:15", false)),
                () -> callsOf(() ->
                {
                    sink[0] = IsoDateBounds.maskedBound("2003-02-28T-:60", false);
                    sink[0] = jdkAccepts(2003, 2, 30);
                }));
    }


    /**
     * {@code IsoDateBounds.hull}, the bound of an SDTM masked date; the control's month 13 leaves
     * before the calendar check (one matcher fewer than the refused text's route, which only makes
     * the refused arm dearer).
     */
    @Test
    void hullRefusesAnImpossibleDayWithoutAThrow()
    {
        assertNull(IsoDateBounds.maskedBound("2012---32", true));
        assertNull(IsoDateBounds.maskedBound("2012-13--", true));
        assertEquals("2012-12-31T23:59:59", IsoDateBounds.maskedBound("2012---31", true));
        assertEquals("2012-02-29T23:59:59", IsoDateBounds.maskedBound("2012-02--", true));
        Object[] sink = new Object[1];
        assertProbeRefusesWithoutThrow("IsoDateBounds.hull", CALLS,
                () -> callsOf(() -> sink[0] = IsoDateBounds.maskedBound("2012---32", true)),
                () -> callsOf(() ->
                {
                    sink[0] = IsoDateBounds.maskedBound("2012-13--", true);
                    sink[0] = jdkAccepts(2012, 12, 32);
                }));
    }


    private static void assertValid(int aYear, int aMonth, int aDay)
    {
        assertTrue(jdkAccepts(aYear, aMonth, aDay), "the pin itself");
        assertTrue(CalendarDates.isValidIsoDate(aYear, aMonth, aDay),
                aYear + "-" + aMonth + "-" + aDay);
    }


    private static void assertInvalid(int aYear, int aMonth, int aDay)
    {
        assertFalse(jdkAccepts(aYear, aMonth, aDay), "the pin itself");
        assertFalse(CalendarDates.isValidIsoDate(aYear, aMonth, aDay),
                aYear + "-" + aMonth + "-" + aDay);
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


    private static void callsOf(Runnable aCall)
    {
        for (int i = 0; i < CALLS; i++)
        {
            aCall.run();
        }
    }
}
