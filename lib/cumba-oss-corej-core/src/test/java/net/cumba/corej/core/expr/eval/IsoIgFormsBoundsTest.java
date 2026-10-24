package net.cumba.corej.core.expr.eval;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import net.cumba.corej.core.exec.IsoDateCorpus;
import net.cumba.corej.core.exec.ScalarSemantics;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * {@code PLAN-invalid-date-iso-forms} IV3 (a) — every other operator's answer on the newly valid
 * forms is what it was while they were invalid: no hull ({@code null} bounds), not positionable,
 * not determined, and a comparison against them saturates (the five predicates false, {@code !=}
 * firing). Achieved by <b>dispatch</b> — {@link ScalarSemantics#isMaskedDate} recognises every
 * omitted-component shape so {@code IsoDateBounds.halfBound} routes it to {@code maskedBound},
 * which answers {@code null} — never by letting a readable value fall through to
 * {@code truncatedBound}, which appends a suffix by length (review H1:
 * {@code 2003-12-15T-:15:00:00}).
 *
 * <p>
 * Placing these values on the calendar (the hull of {@code 2003-12-15T-:15} is the day; of
 * {@code 2003-12-15T10:00/PT2H} the two hours) is a comparison-semantics design of its own and a
 * later plan's if wanted. What is pinned here is that nothing moved <em>by accident</em>.
 * </p>
 */
class IsoIgFormsBoundsTest
{

    private static final List<String> LICENSED_DURATION_INTERVALS = IsoDateCorpus.DURATION_INTERVALS
            .subList(0, 8);

    @Nested
    @DisplayName("the omitted-component forms are masked shapes with the null hull")
    class OmittedComponents
    {

        @ParameterizedTest
        @ValueSource(strings =
        {
                "2003-12-15T-:15", "2003-12-15T13:-:17", "-----T07:15", "2003-12-15T-:15:17",
                "2003-12-15T-:-:17", "-----T07", "2003---15T07:15", "2003-12--T07:15",
                "--12-15T07:15", "----15", "2003-12-15T-:15+05:30", "2003-12-15T-:15Z",
                "-----T07:15.000"
        })
        void validMaskedUnplaceable(String s)
        {
            assertTrue(CalendarDates.isValidDate(s), "valid: " + s);
            assertTrue(CalendarDates.isPartialDate(s), "partial: " + s);
            assertFalse(CalendarDates.isCompleteDate(s), "never complete: " + s);
            assertTrue(ScalarSemantics.isMaskedDate(s), "routed by shape: " + s);
            assertNull(IsoDateBounds.lower(s), "lower(" + s + ")");
            assertNull(IsoDateBounds.upper(s), "upper(" + s + ")");
            assertNull(IsoDateBounds.hullOf(s), "hullOf(" + s + ")");
            assertFalse(IsoDateBounds.canPosition(s), "canPosition(" + s + ")");
            assertFalse(IsoDateBounds.isDetermined(s), "isDetermined(" + s + ")");
            assertNull(IsoDateComparison.bound(s, false), "earliest_possible(" + s + ")");
            assertNull(IsoDateComparison.bound(s, true), "latest_possible(" + s + ")");
        }


        /**
         * The decoder admits a shape only if it is a right truncation or
         * {@link ScalarSemantics#isMaskedDate} — the containment the dispatch rests on, asserted
         * over the whole corpus (which now holds the new shapes, so the assertion is not vacuous on
         * them). Mirrors
         * {@code IsoDateLayoutDifferentialTest.maskedAcceptanceIsExactlyIsMaskedDate} from the
         * bounds side: a decodable, calendar-valid, solidus-free core either has a hull from the
         * truncated branch or is masked.
         */
        @Test
        void everyReadableValidCoreIsTruncatedOrMasked()
        {
            int masked = 0;
            int truncated = 0;
            List<String> fellThrough = new ArrayList<>();
            for (String s : IsoDateCorpus.all())
            {
                if (s.indexOf('/') >= 0)
                {
                    continue;
                }
                String core = IsoDateBounds.core(s);
                if (core == null || ScalarSemantics.isoComponents(core) == null
                        || !CalendarDates.isValidDate(core))
                {
                    continue;
                }
                if (ScalarSemantics.isMaskedDate(core))
                {
                    masked++;
                    continue;
                }
                truncated++;
                int len = core.length();
                boolean truncationLength = len == 4 || len == 7 || len == 10 || len == 13
                        || len == 16 || len == 19;
                if (!truncationLength || core.indexOf("--") >= 0 || core.indexOf(":-") >= 0
                        || core.indexOf("T-") >= 0 || core.charAt(0) == '-')
                {
                    fellThrough.add(core);
                }
            }
            assertEquals(List.of(), fellThrough,
                    "a readable valid core reached the truncated branch without being a truncation");
            assertTrue(masked > 0 && truncated > 0,
                    "both branches populated: " + masked + "/" + truncated);
        }


        @Test
        void comparisonsSaturate()
        {
            for (String s : List.of("2003-12-15T-:15", "-----T07:15", "2003-12-15T10:00/PT2H"))
            {
                // the five predicates false, the negated one fires (H1b)
                assertFalse(IsoDateComparison.fires("2003-12-15", s, 0, false, false), "== " + s);
                assertTrue(IsoDateComparison.fires("2003-12-15", s, 0, false, true), "!= " + s);
                assertFalse(IsoDateComparison.fires("2003-12-15", s, 1, false, false), "> " + s);
                assertFalse(IsoDateComparison.fires("2003-12-15", s, 1, true, false), ">= " + s);
                assertFalse(IsoDateComparison.fires("2003-12-15", s, -1, false, false), "< " + s);
                assertFalse(IsoDateComparison.fires("2003-12-15", s, -1, true, false), "<= " + s);
                assertFalse(IsoDateComparison.fires(s, "2003-12-15", 1, true, false), s + " >=");
            }
        }
    }


    @Nested
    @DisplayName("the duration interval keeps its null bounds (IsoDateBounds D7)")
    class DurationIntervals
    {

        @Test
        void licensedButUnplaceable()
        {
            for (String s : LICENSED_DURATION_INTERVALS)
            {
                assertTrue(CalendarDates.isValidDate(s), "valid: " + s);
                assertNull(IsoDateBounds.lower(s), "lower(" + s + ")");
                assertNull(IsoDateBounds.upper(s), "upper(" + s + ")");
                assertNull(IsoDateBounds.hullOf(s), "hullOf(" + s + ")");
                assertFalse(IsoDateBounds.canPosition(s), "canPosition(" + s + ")");
                assertFalse(IsoDateBounds.isDetermined(s), "isDetermined(" + s + ")");
                assertNull(IsoDateComparison.bound(s, false), "earliest_possible(" + s + ")");
                assertNull(IsoDateComparison.bound(s, true), "latest_possible(" + s + ")");
            }
        }


        @ParameterizedTest(name = "{0} valid={1}")
        @CsvSource(
        {
                "2003-12-15T10:00/PT2H, true", "PT2H/2003-12-15T10:00, true", "2003/P1Y, true",
                "PT2H/PT2H, false", "PT2H, false", "2003-12-15/-P1D, false",
                "-P1D/2003-12-15, false", "2003-12-15T10:00/P, false",
                "2003-12-15T10:00/PT2H/2003-12-16, false", "2003-12-15T10:00/P1W2D, false",
                // a backwards date/date interval is still rejected (Fix #212), a forward one valid
                "2003-12-15T10:30/2003-12-15T10:00, false",
                "2003-12-15T10:00/2003-12-15T10:30, true"
        })
        void validity(String s, boolean valid)
        {
            assertEquals(valid, CalendarDates.isValidDate(s), s);
        }
    }

}
