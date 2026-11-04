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
 * {@code PLAN-invalid-date-iso-forms} IV3 (a), as narrowed by {@code PLAN-iso-masked-date-bounds} —
 * the newly valid forms are routed by <b>dispatch</b>: {@link ScalarSemantics#isMaskedDate}
 * recognises every omitted-component shape so {@code IsoDateBounds.halfBound} routes it to
 * {@code maskedBound}, never letting a readable value fall through to {@code truncatedBound}, which
 * appends a suffix by length (review H1: {@code 2003-12-15T-:15:00:00}).
 *
 * <p>
 * {@code maskedBound} now bounds a masked form <b>with a known year</b> by the hull of its possible
 * instants ({@code PLAN-iso-masked-date-bounds} MB1; the semantics per operator is
 * {@code IsoMaskedDateBoundsTest}). What stays pinned here is the IV3 (a) answer for what that plan
 * leaves unplaceable: a form with no year (MB2, D26) — no hull, not positionable, not determined,
 * every comparison saturated. The duration interval (MB9) is placed since
 * {@code PLAN-iso-duration-interval-bounds} ({@code IsoDurationIntervalBoundsTest}); what stays
 * here for it is validity and the licensed set's placement.
 * </p>
 */
class IsoIgFormsBoundsTest
{

    /**
     * The licensed shapes of {@link IsoDateCorpus#DURATION_INTERVALS}, by name (not by position).
     */
    private static final List<String> LICENSED_DURATION_INTERVALS = List.of("2003-12-15T10:00/PT2H",
            "PT2H/2003-12-15T10:00", "2003-12-15/P1D", "P1D/2003-12-15", "2003/P1Y",
            "2003-12-15T10:00:00/P1DT2H30M", "2003-12-15T10:00/PT0.5H", "2003-12-15T10:00/P4.5W");

    @Nested
    @DisplayName("the omitted-component forms are masked shapes with the null hull")
    class OmittedComponents
    {

        @ParameterizedTest
        @ValueSource(strings =
        {
                "-----T07:15", "-----T07", "-----T-:15", "--12-15T07:15", "----15",
                "-----T07:15+05:30", "-----T07:15Z", "-----T07:15.000"
        })
        void validMaskedWithoutAYearUnplaceable(String s)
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
         * {@code PLAN-iso-masked-date-bounds} MB1 — a masked form with a known year has a hull (its
         * values: {@code IsoMaskedDateBoundsTest}); validity and partiality are unchanged.
         */
        @ParameterizedTest
        @ValueSource(strings =
        {
                "2003-12-15T-:15", "2003-12-15T13:-:17", "2003-12-15T-:15:17", "2003-12-15T-:-:17",
                "2003---15T07:15", "2003-12--T07:15", "2003----T07", "2003-12-15T-:15+05:30",
                "2003-12-15T-:15Z"
        })
        void validMaskedWithAYearPlaced(String s)
        {
            assertTrue(CalendarDates.isValidDate(s), "valid: " + s);
            assertTrue(CalendarDates.isPartialDate(s), "partial: " + s);
            assertFalse(CalendarDates.isCompleteDate(s), "never complete: " + s);
            assertTrue(ScalarSemantics.isMaskedDate(s), "routed by shape: " + s);
            assertTrue(IsoDateBounds.canPosition(s), "canPosition(" + s + ")");
            assertTrue(IsoDateBounds.hullOf(s) != null, "hullOf(" + s + ")");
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
            for (String s : List.of("-----T07", "-----T07:15", "-----T07:15/PT2H"))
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
    @DisplayName("the duration interval is valid and placed (PLAN-iso-duration-interval-bounds)")
    class DurationIntervals
    {

        @Test
        void licensedAndPlaced()
        {
            for (String s : LICENSED_DURATION_INTERVALS)
            {
                assertTrue(IsoDateCorpus.DURATION_INTERVALS.contains(s), "in the corpus: " + s);
                assertTrue(CalendarDates.isValidDate(s), "valid: " + s);
                assertTrue(IsoDateBounds.canPosition(s), "canPosition(" + s + ")");
                assertTrue(IsoDateBounds.hullOf(s) != null, "hullOf(" + s + ")");
                assertFalse(IsoDateBounds.isDetermined(s), "never determined (D5): " + s);
                assertTrue(IsoDateComparison.bound(s, false) != null,
                        "earliest_possible(" + s + ")");
                assertTrue(IsoDateComparison.bound(s, true) != null, "latest_possible(" + s + ")");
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
