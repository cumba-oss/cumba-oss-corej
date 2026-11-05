package net.cumba.corej.core.expr.eval;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.BitSet;
import net.cumba.corej.core.exec.EvaluationContext;
import net.cumba.corej.core.exec.RealTables;
import net.cumba.corej.core.expr.CheckExpressionParser;
import net.cumba.corej.core.expr.RuleDefinitionException;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.testkit.MockTable;
import net.cumba.datatable.values.DataValueType;
import net.cumba.datatable.values.MissingValue;
import org.junit.jupiter.api.Test;

/**
 * ⭐ The collected-date reader ({@code PLAN-corej-engine-cdash-dates-scenarios} P1, G-505): the
 * {@code format=} keyword of {@code date()} and of the three date predicates reads a CDASH
 * collected value ({@code DD-MON-YYYY}, the house convention of DS-Q1 (a)) into the ISO-8601
 * carrier, and every verdict is asserted <b>beside its ISO twin</b> — the same value written as ISO
 * text and read without the keyword — so the reader is proved to change what a collected value
 * means and nothing else.
 *
 * <p>
 * The rows are the plan's P1 rows: an ordering that fires; an unreadable end ({@code 15-JNA-2020})
 * answering as {@code 2020-13-45} does (the four orderings silent, {@code !=} firing — D96c, H1b);
 * a blank end as {@code ""}; a genuine {@code MissingValue} end as the ISO missing (D34 #5); an
 * off-format ISO value unreadable for the call (DS-Q4 (i-a)), in the direct and the converted
 * predicate form; a fully unknown value valid, partial and incomplete (DS-Q4 (ii-a)); an ISO
 * {@code -----} still invalid (IV2: no ISO path changes); the membership probe; the hull bounds;
 * and the load errors (a member list, a list operand, the vocabulary, a position outside the
 * roster).
 * </p>
 */
class CollectedDateConversionTest
{

    /** The recommended collected-date format (CDASHIG 2.3 p. 23 item 9). */
    private static final String F = "format=\"DD-MON-YYYY\"";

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


    private static RuleDefinitionException refused(String expr, IDataTable t)
    {
        return assertThrows(RuleDefinitionException.class, () -> eval(expr, t), expr);
    }


    @Test
    void anEndBeforeItsStartFiresAsItsIsoTwinDoes()
    {
        IDataTable t = MockTable.of().name("PC")
                .col("END", "15-JAN-2020", "02-FEB-2020", "15-jan-2020")
                .col("START", "02-FEB-2020", "15-JAN-2020", "15-JAN-2020")
                .col("ENDDTC", "2020-01-15", "2020-02-02", "2020-01-15")
                .col("STARTDTC", "2020-02-02", "2020-01-15", "2020-01-15").build();
        for (String op : OPERATORS)
        {
            BitSet iso = eval("date(ENDDTC) " + op + " date(STARTDTC)", t);
            assertEquals(iso, eval("date(END, " + F + ") " + op + " date(START, " + F + ")", t),
                    op + " answers as its ISO twin");
        }
        assertEquals(bits(0), eval("date(END, " + F + ") < date(START, " + F + ")", t),
                "the end before its start fires; the month is read case-insensitively");
        assertEquals(bits(2), eval("date(END, " + F + ") == date(START, " + F + ")", t));
    }


    @Test
    void anUnreadableEndAnswersAsAnInvalidIsoValue()
    {
        IDataTable t = MockTable.of().name("PC").col("END", "15-JNA-2020", "15-JAN-2020")
                .col("START", "15-JAN-2020", "15-JAN-2020")
                .col("ENDDTC", "2020-13-45", "2020-01-15")
                .col("STARTDTC", "2020-01-15", "2020-01-15").build();
        for (String op : OPERATORS)
        {
            BitSet iso = eval("date(ENDDTC) " + op + " date(STARTDTC)", t);
            assertEquals(iso, eval("date(END, " + F + ") " + op + " date(START, " + F + ")", t),
                    op + " answers as 2020-13-45 does");
            assertEquals(eval("date(STARTDTC) " + op + " date(ENDDTC)", t),
                    eval("date(START, " + F + ") " + op + " date(END, " + F + ")", t),
                    op + " with the unreadable value on the right");
        }
        assertEquals(bits(), eval("date(END, " + F + ") < date(START, " + F + ")", t),
                "an unreadable end is silent for an ordering (D96c)");
        assertEquals(bits(0), eval("date(END, " + F + ") != date(START, " + F + ")", t),
                "and != fires on it (H1b)");
    }


    @Test
    void aBlankEndAnswersAsTheEmptyString()
    {
        IDataTable t = MockTable.of().name("PC").col("END", "", "15-JAN-2020")
                .col("START", "15-JAN-2020", "15-JAN-2020").col("ENDDTC", "", "2020-01-15")
                .col("STARTDTC", "2020-01-15", "2020-01-15").build();
        for (String op : OPERATORS)
        {
            assertEquals(eval("date(ENDDTC) " + op + " date(STARTDTC)", t),
                    eval("date(END, " + F + ") " + op + " date(START, " + F + ")", t),
                    op + " answers as \"\" does (D34 #1)");
            assertEquals(eval("date(STARTDTC) " + op + " date(ENDDTC)", t),
                    eval("date(START, " + F + ") " + op + " date(END, " + F + ")", t),
                    op + " with the blank on the right");
        }
        assertEquals(bits(), eval("date(END, " + F + ") < date(START, " + F + ")", t));
    }


    @Test
    void aMissingEndAnswersAsTheIsoMissingDoes()
    {
        IDataTable t = RealTables.of("PC")
                .typed("END", DataValueType.STRING, MissingValue.MIS_ERROR, "15-JAN-2020")
                .typed("START", DataValueType.STRING, "15-JAN-2020", "15-JAN-2020")
                .typed("ENDDTC", DataValueType.STRING, MissingValue.MIS_ERROR, "2020-01-15")
                .typed("STARTDTC", DataValueType.STRING, "2020-01-15", "2020-01-15").build();
        for (String op : OPERATORS)
        {
            assertEquals(eval("date(ENDDTC) " + op + " date(STARTDTC)", t),
                    eval("date(END, " + F + ") " + op + " date(START, " + F + ")", t),
                    op + " answers as the ISO missing does");
            assertEquals(eval("date(STARTDTC) " + op + " date(ENDDTC)", t),
                    eval("date(START, " + F + ") " + op + " date(END, " + F + ")", t),
                    op + " with the missing on the right");
        }
        assertEquals(bits(0), eval("date(END, " + F + ") < date(START, " + F + ")", t),
                "a genuine MissingValue sorts low, so the order operator fires (D34 #5)");
    }


    @Test
    void anOffFormatIsoValueIsUnreadableForTheCall()
    {
        IDataTable t = MockTable.of().name("LB").col("LBDAT", "2020-01-15", "15-JAN-2020").build();
        assertEquals(bits(0), eval("is_valid_date(LBDAT)", t), "the ISO reading");
        assertEquals(bits(1), eval("is_valid_date(LBDAT, " + F + ")", t),
                "with the keyword the ISO value is off-format: unreadable (DS-Q4 (i-a))");
        assertEquals(bits(1), eval("is_valid_date(date(LBDAT, " + F + "))", t),
                "and the converted form agrees with the direct one");
        assertEquals(bits(1), eval("is_complete_date(LBDAT, " + F + ")", t));
        assertEquals(bits(), eval("is_partial_date(LBDAT, " + F + ")", t));
        assertEquals(bits(1), eval("date(LBDAT, " + F + ") < date(\"2021-01-01\")", t),
                "an unreadable value cannot be positioned: the ordering is silent on it");
        assertEquals(bits(0), eval("date(LBDAT) < date(\"2021-01-01\")", t),
                "the ISO reading positions the ISO value and not the collected one");
    }


    @Test
    void aFullyUnknownValueIsValidPartialAndIncompleteInBothForms()
    {
        IDataTable t = MockTable.of().name("MH").col("MHDAT", "UN-UNK-UNKN", "un-unk-unkn",
                "UN-JAN-2020", "15-UNK-2020", "15-JAN-UNKN", "UNK-JAN-2020", "15-JAN-2020").build();
        assertEquals(bits(0, 1, 2, 3, 4, 5, 6), eval("is_valid_date(MHDAT, " + F + ")", t));
        assertEquals(bits(0, 1, 2, 3, 4, 5), eval("is_partial_date(MHDAT, " + F + ")", t));
        assertEquals(bits(6), eval("is_complete_date(MHDAT, " + F + ")", t));
        for (String fn : new String[]
        {
                "is_valid_date", "is_partial_date", "is_complete_date"
        })
        {
            assertEquals(eval(fn + "(MHDAT, " + F + ")", t),
                    eval(fn + "(date(MHDAT, " + F + "))", t), fn + ": direct == converted");
        }
        assertEquals(bits(), eval("is_valid_date(MHDAT)", t), "no collected value is ISO text");
    }


    @Test
    void anIsoValueWithNoComponentStaysInvalid()
    {
        IDataTable t = MockTable.of().name("AE").col("AESTDTC", "-----", "2020-01-15").build();
        assertEquals(bits(1), eval("is_valid_date(AESTDTC)", t), "IV2: ----- is no valid value");
        assertEquals(bits(), eval("is_partial_date(AESTDTC)", t));
        assertEquals(bits(),
                eval("date(AESTDTC) < date(\"2021-01-01\") and is_partial_date(AESTDTC)", t));
        assertEquals(bits(0), eval("date(AESTDTC) != date(\"2020-01-15\")", t));
    }


    @Test
    void aPartialCollectedValueOrdersByItsHull()
    {
        IDataTable t = MockTable.of().name("CM")
                .col("CMSTDAT", "UN-JAN-2020", "UN-FEB-2020", "15-UNK-2020", "15-JAN-UNKN").build();
        assertEquals(bits(0), eval("date(CMSTDAT, " + F + ") < date(\"2020-02-01\")", t),
                "January lies wholly before 1 February; February does not; a month-masked value"
                        + " may lie after it and a year-masked one cannot be placed");
        assertEquals(bits(0, 1, 2), eval("date(CMSTDAT, " + F + ") < date(\"2021-01-01\")", t));
    }


    @Test
    void theProbeOfATemporalMembershipMayCarryTheKeyword()
    {
        IDataTable t = MockTable.of().name("EG")
                .col("EGDAT", "15-JAN-2020", "15-JNA-2020", "02-FEB-2020", "").build();
        assertEquals(bits(0), eval("date(EGDAT, " + F + ") in [date(\"2020-01-15\")]", t));
        assertEquals(bits(1, 2, 3), eval("date(EGDAT, " + F + ") not in [date(\"2020-01-15\")]", t),
                "an unreadable probe is no member, so not in fires on it");
        IDataTable iso = MockTable.of().name("EG").col("EGDAT", "2020-01-15").build();
        assertEquals(bits(0), eval("date(EGDAT) in [date(\"2020-01-15\")]", iso),
                "the ISO reading");
        assertEquals(bits(), eval("date(EGDAT, " + F + ") in [date(\"2020-01-15\")]", iso),
                "off the declared format the ISO text is unreadable: no member (DS-Q4 (i-a))");
    }


    @Test
    void theHullBoundsComposeWithTheKeyword()
    {
        IDataTable t = MockTable.of().name("PR").col("PRSTDAT", "UN-JAN-2020", "15-JAN-2020",
                "15-JNA-2020", "UN-UNK-UNKN", "2020-01-15").build();
        assertEquals(bits(0), eval(
                "date(earliest_possible(date(PRSTDAT, " + F + "))) == date(\"2020-01-01\")", t));
        assertEquals(bits(0, 1),
                eval("date(latest_possible(date(PRSTDAT, " + F + "))) >= date(\"2020-01-15\")", t),
                "an unreadable or fully unknown value has no bound");
        assertEquals(bits(2, 3, 4), eval("empty(earliest_possible(date(PRSTDAT, " + F + ")))", t),
                "an unreadable value — the off-format ISO one included — and a fully unknown one"
                        + " have no bound");
        assertEquals(bits(4), eval("earliest_possible(PRSTDAT) == \"2020-01-15\"", t),
                "the ISO reading bounds the ISO value");
    }


    @Test
    void aCollectedTimeOrdersAndAnOffFormatOneIsUnreadable()
    {
        IDataTable t = MockTable.of().name("PC").col("PCTIM", "10:30", "10:30:00", "1O:30", "")
                .build();
        assertEquals(bits(0), eval("time(PCTIM, format=\"HH:MM\") < time(\"11:00\")", t),
                "10:30 orders; an off-format 10:30:00 and a misspelt value cannot be placed");
        assertEquals(bits(0, 1), eval("time(PCTIM) < time(\"11:00\")", t),
                "the ISO reading positions the off-format 10:30:00");
        assertEquals(bits(0, 1, 2, 3), eval("time(PCTIM, format=\"HH:MM\") != time(\"11:00\")", t),
                "!= fires on another time and on the unplaceable values, as on a blank");
        assertEquals(eval("time(PCTIM) != time(\"11:00\")", t).get(3),
                eval("time(PCTIM, format=\"HH:MM\") != time(\"11:00\")", t).get(3),
                "a blank answers as \"\" does");
    }


    @Test
    void aCollectedConversionInAMemberListIsALoadError()
    {
        IDataTable t = MockTable.of().name("EG").col("EGDAT", "15-JAN-2020").build();
        RuleDefinitionException e = refused(
                "date(EGDAT, " + F + ") in [date(\"15-JAN-2020\", " + F + ")]", t);
        assertTrue(e.getMessage().contains("format="), e.getMessage());
        assertTrue(e.getMessage().contains("member"), e.getMessage());
    }


    @Test
    void aCollectedConversionOfAListIsALoadError()
    {
        IDataTable t = MockTable.of().name("EG").col("EGDAT", "15-JAN-2020").build();
        RuleDefinitionException e = refused(
                "date([EGDAT, \"x\"], " + F + ") == date(\"2020-01-15\")", t);
        assertTrue(e.getMessage().contains("format="), e.getMessage());
        assertTrue(e.getMessage().contains("list"), e.getMessage());
    }


    @Test
    void theFormatIsALiteralOfTheFunctionsVocabulary()
    {
        IDataTable t = MockTable.of().name("EG").col("EGDAT", "15-JAN-2020")
                .col("FMT", "DD-MON-YYYY").build();
        for (String expr : new String[]
        {
                "date(EGDAT, format=\"YYYY-MM-DD\") < date(\"2021-01-01\")",
                "date(EGDAT, format=FMT) < date(\"2021-01-01\")",
                "date(EGDAT, format=\"HH:MM\") < date(\"2021-01-01\")",
                "time(EGDAT, format=\"DD-MON-YYYY\") < time(\"10:00\")"
        })
        {
            RuleDefinitionException e = refused(expr, t);
            assertTrue(e.getMessage().contains("format="), expr + ": " + e.getMessage());
        }
    }


    @Test
    void aCollectedConversionOutsideTheConsumersThatReadItIsALoadError()
    {
        IDataTable t = MockTable.of().name("EG").col("EGDAT", "15-JAN-2020").build();
        for (String expr : new String[]
        {
                "len(date(EGDAT, " + F + ")) > 0", "year(date(EGDAT, " + F + ")) == 2020",
                "date_overlaps(date(EGDAT, " + F + "), date(\"2020-01-15\"))",
                "num(EGDAT) == date(EGDAT, " + F + ")", "date(EGDAT, " + F + ") =~ /2020/"
        })
        {
            RuleDefinitionException e = refused(expr, t);
            assertTrue(e.getMessage().contains("format="), expr + ": " + e.getMessage());
        }
    }

}
