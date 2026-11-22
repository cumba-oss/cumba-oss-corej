package net.cumba.corej.core.exec;

/**
 * The one reading of "the date part of an ISO-8601 text" — its first {@value #LENGTH} characters as
 * a complete, calendar-valid {@code yyyy-MM-dd} — decoded at fixed positions without a formatter, a
 * {@code substring}, a {@code LocalDate} or a box ({@code PLAN-engine-date-parse-hotspots}).
 * <p>
 * <b>The accepted language</b> is exactly one shape: positions 0–3, 5–6 and 8–9 are ASCII digits
 * {@code '0'..'9'} (never {@link Character#isDigit}, which admits other scripts' digits), positions
 * 4 and 7 are {@code '-'}, the month is 1–12 and the day 1 … the month's length in the proleptic
 * Gregorian calendar ({@code IsoChronology}'s leap rule; year {@code 0000} is a leap year).
 * Whatever follows position 9 is not read.
 * </p>
 * <p>
 * <b>The two readers it replaces agree with it on every string.</b> {@code dy()} ({@link StudyDay})
 * and {@code date_diff_days} ({@link DateDiffDays}) handed the ten-character prefix to
 * {@code LocalDate.parse}, i.e. {@code DateTimeFormatter.ISO_LOCAL_DATE} with
 * {@code ResolverStyle.STRICT}: over ten characters a signed or five-digit year cannot fit, so its
 * only accepted shape is the one above. {@code is_complete_date_part}
 * ({@code CalendarDates.isCompleteDatePart}) asked {@code CalendarDates.isCompleteDate} of the same
 * prefix: structurally {@code DDDD-DD-DD} (no timezone or fractional-second strip can fire on such
 * a prefix, and a strip that fires shortens it below the length gate), then month and
 * {@code LocalDate.of}. Both are pinned against this class by {@code IsoDatePartDifferentialTest}
 * (every date {@code 0000-01-01} … {@code 9999-12-31}, every calendar boundary of every year,
 * mutations with non-ASCII digits, decorated and random strings; the oracles are the JDK and the
 * pre-plan bodies), and its allocation by {@code IsoDatePartAllocationTest}.
 * </p>
 * <p>
 * <b>Never a formatter fallback.</b> There is no other shape a fallback could accept, so a fallback
 * could only re-reject what this decoder rejects — a branch that can never return a value, and a
 * thrown {@code DateTimeParseException} per malformed row. The JDK parser is the test oracle, not a
 * production path.
 * </p>
 * <p>
 * &#9873; <b>Not the whole date portion.</b> Its readers ask {@code IsoDatePortion}
 * ({@code expr.eval}), which hands every text not starting with {@code P} here unchanged and
 * computes the start of a duration before an end ({@code PT2H/2003-12-15T10:00}), whose ten
 * characters hold no date ({@code PLAN-corej-iso-forms-date-portion}). This class's contract — ten
 * characters, allocation-free — is unchanged.
 * </p>
 */
public final class IsoDatePart
{

    /** The length of the date part, {@code yyyy-MM-dd}. */
    public static final int LENGTH = 10;

    /**
     * The answer of {@link #epochDay(String)} for a text without a complete date part. No date of
     * the accepted language ({@code 0000-01-01} = −719 528 … {@code 9999-12-31} = 2 932 896) is
     * this value.
     */
    public static final long NOT_A_DATE = Long.MIN_VALUE;

    /** Days from {@code 0000-01-01} to {@code 1970-01-01} ({@code LocalDate.DAYS_0000_TO_1970}). */
    private static final long DAYS_0000_TO_1970 = 146_097L * 5L - (30L * 365L + 7L);

    private IsoDatePart()
    {
    }


    /**
     * The epoch day of the date part of {@code s}: equal to
     * {@code LocalDate.parse(s.substring(0, 10)).toEpochDay()} whenever that parses, else
     * {@link #NOT_A_DATE} (also for a text shorter than {@value #LENGTH}). Allocates nothing.
     *
     * @param s
     *            the text, never {@code null}
     * @return the epoch day, or {@link #NOT_A_DATE}
     */
    public static long epochDay(String s)
    {
        if (s.length() < LENGTH)
        {
            return NOT_A_DATE;
        }
        int y0 = digitAt(s, 0);
        int y1 = digitAt(s, 1);
        int y2 = digitAt(s, 2);
        int y3 = digitAt(s, 3);
        int m0 = digitAt(s, 5);
        int m1 = digitAt(s, 6);
        int d0 = digitAt(s, 8);
        int d1 = digitAt(s, 9);
        // a non-digit is -1; every digit is 0..9, so the OR is negative iff one position failed
        if ((y0 | y1 | y2 | y3 | m0 | m1 | d0 | d1) < 0 || s.charAt(4) != '-' || s.charAt(7) != '-')
        {
            return NOT_A_DATE;
        }
        int year = y0 * 1000 + y1 * 100 + y2 * 10 + y3;
        int month = m0 * 10 + m1;
        int day = d0 * 10 + d1;
        if (month < 1 || month > 12 || day < 1 || day > lengthOfMonth(year, month))
        {
            return NOT_A_DATE;
        }
        return toEpochDay(year, month, day);
    }


    /**
     * {@code true} iff the first {@value #LENGTH} characters of {@code s} are a complete,
     * calendar-valid {@code yyyy-MM-dd} date, whatever follows them. Allocates nothing.
     *
     * @param s
     *            the text, never {@code null}
     * @return whether the date part is complete
     */
    public static boolean isComplete(String s)
    {
        return epochDay(s) != NOT_A_DATE;
    }


    /** The ASCII digit at {@code i} as 0..9, else -1. */
    private static int digitAt(String s, int i)
    {
        int d = s.charAt(i) - '0';
        return d >= 0 && d <= 9 ? d : -1;
    }


    /**
     * Whether {@code year} is a leap year of the proleptic Gregorian calendar
     * ({@code IsoChronology}'s rule, every {@code int} year: year {@code 0} is a leap year, so are
     * {@code -4} and {@code -400}, not {@code -100}). The engine's one copy of the rule
     * ({@code CalendarDates.isValidIsoDate} and {@code IsoParts} read it here).
     *
     * @param year
     *            the proleptic year
     * @return whether February of that year has 29 days
     */
    public static boolean isLeapYear(int year)
    {
        return (year & 3) == 0 && (year % 100 != 0 || year % 400 == 0);
    }


    /**
     * The days of {@code month} in {@code year}, proleptic Gregorian, for every {@code int} year
     * (the engine's one copy, see {@link #isLeapYear}); allocates nothing.
     *
     * @param year
     *            the proleptic year
     * @param month
     *            the month, 1&ndash;12 (any other value answers 31: callers range-check first)
     * @return 28&ndash;31
     */
    public static int lengthOfMonth(int year, int month)
    {
        return switch (month)
        {
        case 2 -> isLeapYear(year) ? 29 : 28;
        case 4, 6, 9, 11 -> 30;
        default -> 31;
        };
    }


    /** {@code LocalDate.toEpochDay}'s arithmetic, for a year 0–9999. */
    private static long toEpochDay(int year, int month, int day)
    {
        long y = year;
        long total = 365L * y + (y + 3) / 4 - (y + 99) / 100 + (y + 399) / 400;
        total += (367L * month - 362) / 12;
        total += day - 1;
        if (month > 2)
        {
            total--;
            if (!isLeapYear(year))
            {
                total--;
            }
        }
        return total - DAYS_0000_TO_1970;
    }
}
