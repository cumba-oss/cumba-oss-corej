package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.BitSet;
import java.util.List;
import java.util.Set;
import net.cumba.corej.core.RulePackageLoader;
import net.cumba.corej.core.expr.CheckExpressionParser;
import net.cumba.corej.core.expr.eval.CollectedDate;
import net.cumba.corej.core.expr.eval.CollectedDateLayout;
import net.cumba.corej.core.expr.eval.CollectedDateTokens;
import net.cumba.corej.core.expr.eval.CollectedDates;
import net.cumba.corej.core.expr.eval.NativeExprEvaluator;
import net.cumba.corej.core.model.Rule;
import net.cumba.datatable.IDataTable;
import org.junit.jupiter.api.Test;

/**
 * ⭐ G-511 ({@code PLAN-corej-engine-pack-l-gaps} P6, EP-Q1 (a), owner 2026-11-07): a run declares
 * its study's collected-date convention beside the unknown-part tokens — month names in the local
 * language (twelve per table, January first) and further collected layouts — and the collected
 * reader ({@code date(…, format=…)}, the three date predicates, {@code date_from_parts}) reads them
 * <b>beside</b> the house convention. Undeclared, the reader is exactly the house reader. A value
 * two of the run's layouts read as two different dates is unreadable: the reader never guesses.
 */
class CollectedDateDeclaredConventionTest
{

    private static final String F = "format=\"DD-MON-YYYY\"";

    private static final CollectedDates.Format DATE = CollectedDates.Format.of("date",
            "DD-MON-YYYY");

    private static final CollectedDates.Format DATE_TIME = CollectedDates.Format.of("date",
            "DD-MON-YYYY HH:MM");

    private static final List<String> GERMAN = List.of("JAN", "FEB", "MÄR", "APR", "MAI", "JUN",
            "JUL", "AUG", "SEP", "OKT", "NOV", "DEZ");

    private static final List<String> SPANISH = List.of("ENE", "FEB", "MAR", "ABR", "MAY", "JUN",
            "JUL", "AGO", "SEP", "OCT", "NOV", "DIC");

    private static final List<String> FRENCH = List.of("JANV", "FÉVR", "MARS", "AVR", "MAI", "JUIN",
            "JUIL", "AOÛT", "SEPT", "OCT", "NOV", "DÉC");

    private static final CollectedDateTokens DE = CollectedDateTokens.DEFAULT
            .withMonthNames(GERMAN);

    private static Object read(String s, CollectedDateTokens tokens)
    {
        return CollectedDates.read(s, DATE, tokens);
    }


    private static CollectedDate unreadable(String s)
    {
        return new CollectedDate(s, CollectedDate.State.UNREADABLE);
    }


    private static BitSet eval(String expr, IDataTable t, CollectedDateTokens tokens)
    {
        return NativeExprEvaluator.evaluate(CheckExpressionParser.parse(expr),
                EvaluationContext.builder().table(t).collectedDateTokens(tokens).build());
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


    @Test
    void undeclaredTheReaderIsTheHouseReader()
    {
        assertEquals(List.of(), CollectedDateTokens.DEFAULT.monthNames());
        assertEquals(List.of(), CollectedDateTokens.DEFAULT.layouts());
        assertEquals("2020-03-15", read("15-MAR-2020", CollectedDateTokens.DEFAULT));
        assertEquals(unreadable("15-MÄR-2020"), read("15-MÄR-2020", CollectedDateTokens.DEFAULT));
        assertEquals(unreadable("15.03.2020"), read("15.03.2020", CollectedDateTokens.DEFAULT));
        assertEquals("2020---05", read("05-UN-2020", CollectedDateTokens.DEFAULT));
    }


    @Test
    void aDeclaredMonthTableIsReadBesideTheEnglishAbbreviations()
    {
        assertEquals("2020-03-15", read("15-MÄR-2020", DE));
        assertEquals("2020-03-15", read("15-mär-2020", DE), "any letter case");
        assertEquals("2020-03-15", read("15-MAR-2020", DE), "English stays readable");
        assertEquals("2020-10-15", read("15-OKT-2020", DE));
        assertEquals("2020-12", read("UN-DEZ-2020", DE));
        assertEquals("2020-05-01T10:30", CollectedDates.read("01-MAI-2020 10:30", DATE_TIME, DE));
        assertEquals(unreadable("15-ENE-2020"), read("15-ENE-2020", DE),
                "a name of a table the run did not declare");
        CollectedDateTokens two = DE.withMonthNames(SPANISH);
        assertEquals("2020-01-15", read("15-ENE-2020", two));
        assertEquals("2020-12-15", read("15-DIC-2020", two));
        assertEquals("2020-12-15", read("15-DEZ-2020", two));
        CollectedDateTokens fr = CollectedDateTokens.DEFAULT.withMonthNames(FRENCH);
        assertEquals("2020-08-15", read("15-AOÛT-2020", fr), "a name is not three letters long");
        assertEquals("2020-02-15", read("15-févr-2020", fr));
        assertEquals(unreadable("15-JUI-2020"), read("15-JUI-2020", fr));
        assertEquals(DE, DE.withMonthNames(GERMAN), "declaring a table twice is one table");
    }


    @Test
    void dateFromPartsReadsTheDeclaredMonthNames()
    {
        IDataTable dm = RealTables.of("DM").str("BRTHYY", "1990", "1990", "1990", "1990")
                .str("BRTHMO", "MÄR", "Dez", "XYZ", "MAR").build();
        // COREJ-CDASH-0228's target check (catalog entry, Engine gap G-511)
        String check = "not empty(BRTHMO) and not is_valid_date(date_from_parts(BRTHYY, BRTHMO,"
                + " \"01\"))";
        assertEquals(bits(0, 1, 2), eval(check, dm, CollectedDateTokens.DEFAULT),
                "undeclared, a German month is no month");
        assertEquals(bits(2), eval(check, dm, DE), "declared, only the non-month is reported");
    }


    @Test
    void aMonthTableIsTwelveDistinctNamesThatNameNoOtherMonth()
    {
        for (List<String> bad : List.of(GERMAN.subList(0, 11),
                List.of("JAN", "FEB", "MÄR", "APR", "MAI", "JUN", "JUL", "AUG", "SEP", "OKT", "NOV",
                        "DEZ", "XXX"),
                List.of("JAN", "FEB", "MÄR", "APR", "MAI", "JUN", "JUL", "AUG", "SEP", "OKT", "NOV",
                        " "),
                List.of("JAN", "FEB", "MÄR", "APR", "MAI", "JUN", "JUL", "AUG", "SEP", "OKT", "NOV",
                        "D3Z"),
                List.of("JAN", "FEB", "MÄR", "APR", "MAI", "JUN", "JUL", "AUG", "SEP", "OKT", "NOV",
                        "DE-Z"),
                List.of("JAN", "FEB", "MÄR", "APR", "MAI", "JUN", "JUL", "AUG", "SEP", "OKT", "NOV",
                        "DE.Z"),
                List.of("JAN", "FEB", "MÄR", "APR", "MAI", "JUN", "JUL", "AUG", "SEP", "OKT", "NOV",
                        "DE/Z"),
                List.of("JAN", "FEB", "MÄR", "APR", "MAI", "JUN", "JUL", "AUG", "SEP", "OKT", "NOV",
                        "DE Z"),
                List.of("JAN", "FEB", "MÄR", "APR", "MAI", "JUN", "JUL", "AUG", "SEP", "OKT", "OKT",
                        "DEZ"),
                // MAR names March in English: a table naming April MAR would misread a token
                List.of("JAN", "FEB", "MRZ", "MAR", "MAI", "JUN", "JUL", "AUG", "SEP", "OKT", "NOV",
                        "DEZ"),
                // UNK is an unknown-month token of the run
                List.of("JAN", "FEB", "MÄR", "APR", "MAI", "JUN", "JUL", "AUG", "SEP", "OKT", "NOV",
                        "UNK")))
        {
            assertThrows(IllegalArgumentException.class,
                    () -> CollectedDateTokens.DEFAULT.withMonthNames(bad), bad.toString());
        }
        // two declared tables that name one word for two months
        List<String> other = List.of("JAN", "FEB", "MÄR", "APR", "MAI", "JUN", "JUL", "AUG", "SEP",
                "OKT", "DEZ", "NOV");
        assertThrows(IllegalArgumentException.class, () -> DE.withMonthNames(other));
        // a month token declared after a name that spells it
        assertThrows(IllegalArgumentException.class, () -> DE.with("month", Set.of("MAI")));
        assertEquals(List.of(GERMAN), DE.monthNames(), "the names are kept upper case");
        assertEquals(
                List.of(List.of("JAN", "FEB", "MÄR", "APR", "MAI", "JUN", "JUL", "AUG", "SEP",
                        "OKT", "NOV", "DEZ")),
                CollectedDateTokens.DEFAULT.withMonthNames(List.of("jan", " feb", "Mär", "apr",
                        "mai", "jun", "jul", "aug", "sep", "okt", "nov", "dez")).monthNames());
    }


    @Test
    void aDeclaredLayoutIsReadBesideTheHouseLayout()
    {
        CollectedDateTokens dotted = CollectedDateTokens.DEFAULT.withLayout("DD.MM.YYYY");
        assertEquals(List.of("DD.MM.YYYY"),
                dotted.layouts().stream().map(CollectedDateLayout::spelling).toList());
        assertEquals("2020-03-15", read("15.03.2020", dotted));
        assertEquals("2020-03", read("UN.03.2020", dotted));
        assertEquals("2020---15", read("15.UNK.2020", dotted));
        assertEquals("--03-15", read("15.03.UNKN", dotted));
        assertEquals(new CollectedDate("UN.UN.UNK", CollectedDate.State.FULLY_UNKNOWN),
                read("UN.UN.UNK", dotted));
        assertEquals("2020-02-30", read("30.02.2020", dotted), "the calendar is the ISO reader's");
        assertEquals("2020-03-15", read("15-MAR-2020", dotted), "the house layout stays readable");
        assertEquals("2020-03-15T10:30",
                CollectedDates.read("15.03.2020 10:30", DATE_TIME, dotted));
        for (String bad : new String[]
        {
                "15.13.2020", "15.00.2020", "5.03.2020", "15.3.2020", "15.03.20", "15/03/2020",
                "15.MAR.2020", "15.03.2020.1", "2020.03.15", "15.03-2020"
        })
        {
            assertEquals(unreadable(bad), read(bad, dotted), bad);
        }
        CollectedDateTokens iso = CollectedDateTokens.DEFAULT.withLayout("yyyy/mm/dd");
        assertEquals("YYYY/MM/DD", iso.layouts().get(0).spelling());
        assertEquals("2020-03-15", read("2020/03/15", iso));
        assertEquals("2020-03", read("2020/03/UN", iso));
        CollectedDateTokens named = DE.withLayout("MON/DD/YYYY");
        assertEquals("2020-03-15", read("MÄR/15/2020", named));
        assertEquals("2020-03-15", read("Mar/15/2020", named));
        assertEquals(unreadable("03/15/2020"), read("03/15/2020", named), "MON is a name");
        assertEquals(CollectedDateTokens.DEFAULT,
                CollectedDateTokens.DEFAULT.withLayout("DD-MON-YYYY"),
                "the house layout is always read; declaring it changes nothing");
        assertEquals(dotted, dotted.withLayout("dd.mm.yyyy"), "a layout declared twice is one");
    }


    @Test
    void aValueTwoLayoutsReadAsTwoDatesIsUnreadable()
    {
        CollectedDateTokens both = CollectedDateTokens.DEFAULT.withLayout("DD/MM/YYYY")
                .withLayout("MM/DD/YYYY");
        assertEquals(unreadable("06/08/2020"), read("06/08/2020", both),
                "June 8 or August 6: the reader does not guess");
        assertEquals("2020-08-13", read("13/08/2020", both), "only one layout reads a day of 13");
        assertEquals("2020-08-13", read("08/13/2020", both));
        assertEquals("2020-06-06", read("06/06/2020", both), "both readings are one date");
        // the house layout against a declared one through the unknown-part tokens
        CollectedDateTokens us = CollectedDateTokens.DEFAULT.withLayout("MM-DD-YYYY");
        assertEquals(unreadable("05-UN-2020"), read("05-UN-2020", us),
                "the 5th of an unknown month, or May of an unknown day");
        assertEquals("2020-05-15", read("05-15-2020", us));
        assertEquals("2020-01-15", read("15-JAN-2020", us));
    }


    @Test
    void aLayoutIsOneDayOneMonthAndOneYearBetweenTwoSeparators()
    {
        for (String bad : new String[]
        {
                "", "DD-MM", "DD-DD-YYYY", "MM-MON-YYYY", "DD MM YYYY", "DD:MM:YYYY", "DDMMYYYY",
                "D-M-Y", "DD-MM-YY", "DD-MON-YYYY HH:MM", "DD--MM-YYYY", "DD-MM-YYYY-",
                "-DD-MM-YYYY", "DD_MM_YYYY"
        })
        {
            assertThrows(IllegalArgumentException.class,
                    () -> CollectedDateTokens.DEFAULT.withLayout(bad), bad);
        }
        // a token that holds a declared layout's separator could not be delimited
        CollectedDateTokens nk = CollectedDateTokens.DEFAULT.with("day", Set.of("N/K"));
        assertThrows(IllegalArgumentException.class, () -> nk.withLayout("DD/MM/YYYY"));
        CollectedDateTokens slashed = CollectedDateTokens.DEFAULT.withLayout("DD/MM/YYYY");
        assertThrows(IllegalArgumentException.class, () -> slashed.with("year", Set.of("N/K")));
        assertEquals("2020-03", read("N/K-MAR-2020", nk),
                "undeclared, the token keeps its precedent reading");
    }


    @Test
    void theRuleRunnerReadsTheRunsDeclaration() throws Exception
    {
        String json = "{\"rules\":{\"X-1\":{\"Core\":{\"Id\":\"X-1\"},"
                + "\"Sensitivity\":\"Record\",\"Check\":{\"expression\":\"not empty(AESTDAT) and"
                + " not is_valid_date(AESTDAT, format=\\\"DD-MON-YYYY\\\")\"},"
                + "\"Outcome\":{\"Message\":\"m\"}}}}";
        Rule rule = RulePackageLoader.loadFromString(json).getRules().get("X-1");
        assertNull(rule.getLoadError(), rule.getLoadError());
        IDataTable ae = RealTables.of("AE")
                .str("AESTDAT", "15-JAN-2020", "15.03.2020", "15-MÄR-2020", "15/03/2020").build();
        CollectedDateTokens declared = DE.withLayout("DD.MM.YYYY");
        assertEquals(List.of(1L, 2L, 3L), rows(run(rule, ae, CollectedDateTokens.DEFAULT)));
        assertEquals(List.of(3L), rows(run(rule, ae, declared)),
                "only the layout the run did not declare is reported");
        assertEquals(bits(0, 1, 2), eval("is_valid_date(AESTDAT, " + F + ")", ae, declared));
    }


    @Test
    void theDeclarationNamesWhatIsWrong()
    {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> CollectedDateTokens.DEFAULT.withLayout("DD-MM-YY"));
        assertTrue(e.getMessage().contains("DD-MM-YY"), e.getMessage());
        e = assertThrows(IllegalArgumentException.class,
                () -> CollectedDateTokens.DEFAULT.withMonthNames(GERMAN.subList(0, 11)));
        assertTrue(e.getMessage().contains("12"), e.getMessage());
    }


    private static RuleExecutionResult run(Rule rule, IDataTable t, CollectedDateTokens tokens)
    {
        return RuleRunner.execute(rule, t, RealTables.inventoryOf(t), "AE", null, null, null,
                Integer.MAX_VALUE, null, null, null, DefinePresence.ABSENT, Set.of(), Set.of(),
                EngineLimits.DEFAULT_SEVERITY_THRESHOLD, null, tokens);
    }


    private static List<Long> rows(RuleExecutionResult result)
    {
        assertEquals(RuleExecutionStatus.EXECUTED, result.getStatus(), result.getStatusMessage());
        return result.getViolations().stream().map(Violation::getRow).toList();
    }

}
