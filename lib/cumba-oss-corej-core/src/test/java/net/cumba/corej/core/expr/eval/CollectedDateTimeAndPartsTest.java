package net.cumba.corej.core.expr.eval;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.BitSet;
import net.cumba.corej.core.exec.EvaluationContext;
import net.cumba.corej.core.expr.CheckExpressionParser;
import net.cumba.corej.core.expr.RuleDefinitionException;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.testkit.MockTable;
import org.junit.jupiter.api.Test;

/**
 * ⭐ The collected-date reader's times, dates with a time and dates of three fields
 * ({@code PLAN-corej-engine-cdash-dates-scenarios} P2, C-2 / C-3): {@code COREJ-CDASH-1620}'s
 * {@code date(concat(PCENDAT, " ", PCENTIM), format="DD-MON-YYYY HH:MM")} pair ordered across
 * midnight, a blank time read as the date alone, a blank date with a time read as blank (DS-D18),
 * {@code time(x, format="HH")}, and {@code date_from_parts(year, month, day)} (DS-Q1 (a): Num or
 * Char parts, an English or numeric month, never imputing — a blank part is omitted), each beside
 * the verdict of its ISO twin.
 */
class CollectedDateTimeAndPartsTest
{

    private static final String DT = "format=\"DD-MON-YYYY HH:MM\"";

    private static final String[] OPERATORS =
    {
            "<", "<=", ">", ">=", "==", "!="
    };

    private static BitSet eval(String expr, IDataTable t)
    {
        return NativeExprEvaluator.evaluate(CheckExpressionParser.parse(expr),
                EvaluationContext.builder().table(t).build());
    }


    private static BitSet bits(int... set)
    {
        BitSet b = new BitSet();
        for (int i : set)
        {
            b.set(i);
        }
        return b;
    }


    private static String end()
    {
        return "date(concat(PCENDAT, \" \", PCENTIM), " + DT + ")";
    }


    private static String start()
    {
        return "date(concat(PCDAT, \" \", PCTIM), " + DT + ")";
    }


    @Test
    void anIntervalOrdersAcrossMidnightAsItsIsoTwinDoes()
    {
        IDataTable t = MockTable.of().name("PC")
                .col("PCDAT", "15-JAN-2020", "15-JAN-2020", "15-JAN-2020")
                .col("PCTIM", "23:30", "23:30", "10:30")
                .col("PCENDAT", "16-JAN-2020", "15-JAN-2020", "15-JAN-2020")
                .col("PCENTIM", "00:15", "00:15", "10:30")
                .col("PCSTDTC", "2020-01-15T23:30", "2020-01-15T23:30", "2020-01-15T10:30")
                .col("PCENDTC", "2020-01-16T00:15", "2020-01-15T00:15", "2020-01-15T10:30").build();
        for (String op : OPERATORS)
        {
            assertEquals(eval("date(PCENDTC) " + op + " date(PCSTDTC)", t),
                    eval(end() + " " + op + " " + start(), t), op);
        }
        assertEquals(bits(1), eval(end() + " < " + start(), t),
                "the end after midnight is no finding; the end before the start the same day is");
    }


    @Test
    void aBlankTimeReadsTheDateAloneAndABlankDateIsBlank()
    {
        IDataTable t = MockTable.of().name("PC").col("PCDAT", "14-JAN-2020", "14-JAN-2020")
                .col("PCTIM", "10:30", "10:30").col("PCENDAT", "15-JAN-2020", "")
                .col("PCENTIM", "", "10:30").col("PCSTDTC", "2020-01-14T10:30", "2020-01-14T10:30")
                .col("PCENDTC", "2020-01-15", "").build();
        for (String op : OPERATORS)
        {
            assertEquals(eval("date(PCENDTC) " + op + " date(PCSTDTC)", t),
                    eval(end() + " " + op + " " + start(), t),
                    op + ": a blank time reads the date alone; a blank date is \"\" (DS-D18)");
        }
        assertEquals(bits(0), eval(end() + " > " + start(), t));
        assertEquals(bits(0),
                eval("is_complete_date(concat(PCENDAT, \" \", PCENTIM), " + DT + ")", t),
                "the date alone is a complete date; the blank one is no date");
    }


    @Test
    void anHourOnlyTimeIsTheHoursRange()
    {
        IDataTable t = MockTable.of().name("PC").col("PCTIM", "10", "11", "10:30", "")
                .col("PCTIMISO", "10", "11", "x", "").build();
        assertEquals(bits(0), eval("time(PCTIM, format=\"HH\") < time(\"11:00\")", t),
                "10 spans 10:00-10:59; 10:30 is off the HH format");
        assertEquals(bits(), eval("time(PCTIM, format=\"HH\") < time(\"10:30\")", t),
                "10 is not certainly before 10:30");
        for (String op : OPERATORS)
        {
            assertEquals(eval("time(PCTIMISO) " + op + " time(\"10:30\")", t),
                    eval("time(PCTIM, format=\"HH\") " + op + " time(\"10:30\")", t),
                    op + ": an hour answers as its ISO twin does; off the format as junk does");
        }
    }


    @Test
    void theDateOfThreeFieldsNeverImputes()
    {
        IDataTable t = MockTable.of().name("DM")
                .col("BRTHYY", "1990", "1990", "", "1990", "1990", "UNK", "", "1990", "1990")
                .col("BRTHMO", "jan", "1", "JAN", "", "FEB", "UNK", "", "JNA", "JAN")
                .col("BRTHDD", "", "15", "15", "15", "30", "UN", "", "15", "32").build();
        // 0 1990-01 · 1 1990-01-15 · 2 --01-15 · 3 1990---15 · 4 1990-02-30 · 5 fully unknown ·
        // 6 blank · 7 unreadable month · 8 a day no month holds
        assertEquals(bits(0, 1, 2, 3, 5),
                eval("is_valid_date(date_from_parts(BRTHYY, BRTHMO, BRTHDD))", t));
        assertEquals(bits(0, 2, 3, 5),
                eval("is_partial_date(date_from_parts(BRTHYY, BRTHMO, BRTHDD))", t),
                "a blank day stays year-month, a blank year year-masked, a blank month month-masked");
        assertEquals(bits(1), eval("is_complete_date(date_from_parts(BRTHYY, BRTHMO, BRTHDD))", t),
                "a numeric month is accepted");
        assertEquals(bits(0, 1, 3),
                eval("date_from_parts(BRTHYY, BRTHMO, BRTHDD) < date(\"1991-01-01\")", t),
                "positioned values order; a year-masked or unreadable one cannot be placed");
    }


    @Test
    void numericPartsAndAMissingPartRead()
    {
        IDataTable t = MockTable.of().name("DM").colLong("BRTHYY", 1990L, null, 1990L, null)
                .colLong("BRTHMO", 1L, 1L, 13L, null).colLong("BRTHDD", 15L, 15L, 15L, null)
                .build();
        assertEquals(bits(0), eval("is_complete_date(date_from_parts(BRTHYY, BRTHMO, BRTHDD))", t));
        assertEquals(bits(1), eval("is_partial_date(date_from_parts(BRTHYY, BRTHMO, BRTHDD))", t),
                "a Num year not collected (a missing) is omitted, never imputed: --01-15");
        assertEquals(bits(0, 1), eval("is_valid_date(date_from_parts(BRTHYY, BRTHMO, BRTHDD))", t),
                "month 13 is no month; three missing parts are no date");
        assertEquals(bits(0, 3),
                eval("date_from_parts(BRTHYY, BRTHMO, BRTHDD) < date(\"1991-01-01\")", t),
                "three missing parts carry the missing through, and a missing sorts low (D34 #5);"
                        + " the year-masked and the unreadable value cannot be placed");
    }


    @Test
    void theDateOfThreeFieldsIsReadOnlyWhereItsReaderReadsIt()
    {
        IDataTable t = MockTable.of().name("DM").col("BRTHYY", "1990").col("BRTHMO", "JAN")
                .col("BRTHDD", "15").build();
        for (String expr : new String[]
        {
                "len(date_from_parts(BRTHYY, BRTHMO, BRTHDD)) > 0",
                "date(date_from_parts(BRTHYY, BRTHMO, BRTHDD)) < date(\"2000-01-01\")",
                "date_from_parts(BRTHYY, BRTHMO, BRTHDD) == \"1990-01-15\""
        })
        {
            RuleDefinitionException e = assertThrows(RuleDefinitionException.class,
                    () -> eval(expr, t), expr);
            assertTrue(e.getMessage().contains("date_from_parts(…) is read only"), e.getMessage());
        }
    }

}
