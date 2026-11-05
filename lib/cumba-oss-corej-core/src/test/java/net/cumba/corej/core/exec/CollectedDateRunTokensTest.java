package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.BitSet;
import java.util.List;
import java.util.Set;
import net.cumba.corej.core.KeyedJoinFixtures;
import net.cumba.corej.core.RulePackageLoader;
import net.cumba.corej.core.expr.CheckExpressionParser;
import net.cumba.corej.core.expr.ast.Expr;
import net.cumba.corej.core.expr.eval.CollectedDate;
import net.cumba.corej.core.expr.eval.CollectedDateTokens;
import net.cumba.corej.core.expr.eval.CollectedDates;
import net.cumba.corej.core.expr.eval.NativeExprEvaluator;
import net.cumba.corej.core.model.Rule;
import net.cumba.datatable.IDataTable;
import org.junit.jupiter.api.Test;

/**
 * ⭐ The collected-date reader's per-run facts ({@code PLAN-corej-engine-cdash-dates-scenarios}
 * DS-D1, DS-D7, DS-D13): the scanner's renderings, the token sets, the value object — and that the
 * run's unknown-part tokens reach every evaluation the rule makes, although the compiled plan is
 * shared JVM-wide by its expression: the row level, a {@code filter=} over the evaluated table and
 * over another one, a grouped count, and a {@code Match_Datasets} Filter (each a fresh context).
 */
class CollectedDateRunTokensTest
{

    private static final String F = "format=\"DD-MON-YYYY\"";

    private static final CollectedDates.Format DATE = CollectedDates.Format.of("date",
            "DD-MON-YYYY");

    /** A sponsor convention that writes an unknown day as {@code UN} only. */
    private static final CollectedDateTokens STRICT_DAY = CollectedDateTokens.DEFAULT.with("day",
            Set.of("UN"));

    private static Object read(String s, String format)
    {
        return CollectedDates.read(s,
                CollectedDates.Format.of(format.startsWith("HH") ? "time" : "date", format),
                CollectedDateTokens.DEFAULT);
    }


    private static IDataTable mb()
    {
        return RealTables.of("MB").str("STUDYID", "S1", "S1").str("USUBJID", "01", "02")
                .str("MBDAT", "UNK-JAN-2020", "15-JAN-2020").build();
    }


    private static BitSet eval(Expr e, IDataTable t, CollectedDateTokens tokens,
            IDataTable... others)
    {
        return NativeExprEvaluator.evaluate(e,
                EvaluationContext.builder().table(t).datasetResolver(RealTables.inventoryOf(others))
                        .collectedDateTokens(tokens).build());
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
    void theScannerRendersEveryShapeAsIsoText()
    {
        assertEquals("2020-01-15", read("15-JAN-2020", "DD-MON-YYYY"));
        assertEquals("2020-01-15", read("15-jan-2020", "DD-MON-YYYY"));
        assertEquals("2020-01", read("UN-JAN-2020", "DD-MON-YYYY"));
        assertEquals("2020-01", read("unk-Jan-2020", "DD-MON-YYYY"));
        assertEquals("2020---15", read("15-UNK-2020", "DD-MON-YYYY"));
        assertEquals("2020", read("UN-UNK-2020", "DD-MON-YYYY"));
        assertEquals("--01-15", read("15-JAN-UNKN", "DD-MON-YYYY"));
        assertEquals("--01", read("UN-JAN-UNKN", "DD-MON-YYYY"));
        assertEquals("----15", read("15-UN-UNK", "DD-MON-YYYY"));
        assertEquals("2020-02-30", read("30-FEB-2020", "DD-MON-YYYY"),
                "shapes only: the calendar is the ISO reader's");
        assertEquals("2020-01-15T10:30", read("15-JAN-2020 10:30", "DD-MON-YYYY HH:MM"));
        assertEquals("2020-01-15T10", read("15-JAN-2020 10", "DD-MON-YYYY HH"));
        assertEquals("2020-01-15T10:30:45", read("15-JAN-2020 10:30:45", "DD-MON-YYYY HH:MM:SS"));
        assertEquals("2020-01--T10:30", read("UN-JAN-2020 10:30", "DD-MON-YYYY HH:MM"));
        assertEquals("2020---15T10:30", read("15-UNK-2020 10:30", "DD-MON-YYYY HH:MM"));
        assertEquals("2020----T10:30", read("UN-UNK-2020 10:30", "DD-MON-YYYY HH:MM"));
        assertEquals("--01-15T10:30", read("15-JAN-UNKN 10:30", "DD-MON-YYYY HH:MM"));
        assertEquals("--01--T10:30", read("UN-JAN-UNKN 10:30", "DD-MON-YYYY HH:MM"));
        assertEquals("----15T10:30", read("15-UNK-UNKN 10:30", "DD-MON-YYYY HH:MM"));
        assertEquals("-----T10:30", read("UN-UNK-UNKN 10:30", "DD-MON-YYYY HH:MM"),
                "a time is a component: only a date-only value can be fully unknown");
        assertEquals("2020-01-15", read("15-JAN-2020 ", "DD-MON-YYYY HH:MM"),
                "a blank time part reads the date alone");
        assertEquals("2020-01-15", read("15-JAN-2020", "DD-MON-YYYY HH:MM"));
        assertEquals("", read(" 10:30", "DD-MON-YYYY HH:MM"),
                "a blank date part is blank whatever the time (DS-D18)");
        assertEquals("", read("", "DD-MON-YYYY"));
        assertEquals("", read("   ", "DD-MON-YYYY"));
        assertEquals("10:30", read("10:30", "HH:MM"));
        assertEquals("10", read("10", "HH"));
        assertEquals("25:00", read("25:00", "HH:MM"), "range is the ISO time reader's");
    }


    @Test
    void anOffFormatOrMalformedValueIsUnreadableAndAFullyUnknownOneIsNot()
    {
        for (String[] unreadable : new String[][]
        {
                {
                        "15-JNA-2020", "DD-MON-YYYY"
                },
                {
                        "5-JAN-2020", "DD-MON-YYYY"
                },
                {
                        "15-JAN-20", "DD-MON-YYYY"
                },
                {
                        "2020-01-15", "DD-MON-YYYY"
                },
                {
                        "15-JAN-2020 10:30", "DD-MON-YYYY"
                },
                {
                        "15-JAN-2020-01", "DD-MON-YYYY"
                },
                {
                        "15-JAN-2020 10", "DD-MON-YYYY HH:MM"
                },
                {
                        "15-JAN-2020  10:30", "DD-MON-YYYY HH:MM"
                },
                {
                        "10:3", "HH:MM"
                },
                {
                        "10:30", "HH"
                },
                {
                        "1O:30", "HH:MM"
                }
        })
        {
            assertEquals(new CollectedDate(unreadable[0], CollectedDate.State.UNREADABLE),
                    read(unreadable[0], unreadable[1]), unreadable[0] + " / " + unreadable[1]);
        }
        assertEquals(new CollectedDate("UN-UNK-UNKN", CollectedDate.State.FULLY_UNKNOWN),
                read("UN-UNK-UNKN", "DD-MON-YYYY"));
        assertEquals(new CollectedDate("UNK-UN-UNKN ", CollectedDate.State.FULLY_UNKNOWN),
                read("UNK-UN-UNKN ", "DD-MON-YYYY HH:MM"));
    }


    @Test
    void aCollectedValueIsAnIdentityNeverATokenString()
    {
        CollectedDate a = new CollectedDate("15-JNA-2020", CollectedDate.State.UNREADABLE);
        CollectedDate b = new CollectedDate("15-JAN-202O", CollectedDate.State.UNREADABLE);
        assertEquals(a, new CollectedDate("15-JNA-2020", CollectedDate.State.UNREADABLE));
        assertNotEquals(a, b, "two distinct unreadable values stay distinct");
        assertNotEquals(a, new CollectedDate("15-JNA-2020", CollectedDate.State.FULLY_UNKNOWN));
        assertNotEquals("15-JNA-2020", a, "equal to no string");
        assertEquals("15-JNA-2020", a.toString(), "it reads as what was collected");
        assertEquals("15-JAN-202O", b.toString());
    }


    @Test
    void theTokenSetsAreUpperCaseWordsOfTheirPart()
    {
        CollectedDateTokens t = CollectedDateTokens.DEFAULT.with("YEAR", Set.of("nk", " xxxx "));
        assertEquals(Set.of("NK", "XXXX"), t.year());
        assertEquals(CollectedDateTokens.DEFAULT.day(), t.day());
        assertEquals("2020-01", CollectedDates.read("UN-JAN-2020", DATE, t));
        assertEquals("--01-15", CollectedDates.read("15-JAN-nk", DATE, t));
        assertEquals(new CollectedDate("15-JAN-UNKN", CollectedDate.State.UNREADABLE),
                CollectedDates.read("15-JAN-UNKN", DATE, t), "UNKN is no year token of this run");
        for (String bad : new String[]
        {
                "", "U-N", "U N", "U:N"
        })
        {
            assertThrows(IllegalArgumentException.class,
                    () -> CollectedDateTokens.DEFAULT.with("day", Set.of(bad)), bad);
        }
        assertThrows(IllegalArgumentException.class,
                () -> CollectedDateTokens.DEFAULT.with("week", Set.of("UN")));
    }


    @Test
    void twoRunsInOneJvmReadTheirOwnTokens()
    {
        IDataTable t = mb();
        Expr partial = CheckExpressionParser.parse("is_partial_date(MBDAT, " + F + ")");
        Expr before = CheckExpressionParser.parse("date(MBDAT, " + F + ") < date(\"2020-02-01\")");
        assertEquals(bits(0), eval(partial, t, CollectedDateTokens.DEFAULT));
        assertEquals(bits(), eval(partial, t, STRICT_DAY), "UNK is no day token of this run");
        assertEquals(bits(0), eval(partial, t, CollectedDateTokens.DEFAULT),
                "the shared plan read no token set of its own");
        assertEquals(bits(0, 1), eval(before, t, CollectedDateTokens.DEFAULT));
        assertEquals(bits(1), eval(before, t, STRICT_DAY));
    }


    @Test
    void aFilterAndAGroupedCountReadTheRunsTokens()
    {
        IDataTable t = mb();
        Expr ungrouped = CheckExpressionParser
                .parse("record_count(filter=is_partial_date(MBDAT, " + F + ")) > 0");
        Expr grouped = CheckExpressionParser.parse(
                "record_count(group=[USUBJID], filter=is_partial_date(MBDAT, " + F + ")) > 0");
        assertEquals(bits(0, 1), eval(ungrouped, t, CollectedDateTokens.DEFAULT));
        assertEquals(bits(), eval(ungrouped, t, STRICT_DAY));
        assertEquals(bits(0), eval(grouped, t, CollectedDateTokens.DEFAULT));
        assertEquals(bits(), eval(grouped, t, STRICT_DAY));
    }


    @Test
    void aFilterOverAnotherDatasetReadsTheRunsTokens()
    {
        IDataTable dm = RealTables.of("DM").str("STUDYID", "S1").str("USUBJID", "01").build();
        Expr foreign = CheckExpressionParser
                .parse("record_count(domain=\"MB\", filter=is_partial_date(MBDAT, " + F + ")) > 0");
        assertEquals(bits(0), eval(foreign, dm, CollectedDateTokens.DEFAULT, mb()));
        assertEquals(bits(), eval(foreign, dm, STRICT_DAY, mb()));
    }


    @Test
    void aMatchDatasetsFilterReadsTheRunsTokens() throws Exception
    {
        String json = "{\"rules\":{\"X-1\":{\"Core\":{\"Id\":\"X-1\"},\"Sensitivity\":\"Record\","
                + "\"Match_Datasets\":[{\"Name\":\"MB\",\"Keys\":[\"STUDYID\",\"USUBJID\"],"
                + "\"Join_Type\":\"left\",\"Filter\":\"is_partial_date(MBDAT, format=\\\"DD-MON-YYYY"
                + "\\\")\"}],\"Check\":{\"expression\":\"not empty(MB.MBDAT)\"},"
                + "\"Outcome\":{\"Message\":\"m\"}}}}";
        Rule rule = RulePackageLoader.loadFromString(KeyedJoinFixtures.declared(json)).getRules()
                .get("X-1");
        assertNull(rule.getLoadError(), rule.getLoadError());
        IDataTable dm = RealTables.of("DM").str("STUDYID", "S1", "S1").str("USUBJID", "01", "02")
                .build();
        assertEquals(List.of(0L), rows(run(rule, dm, CollectedDateTokens.DEFAULT)),
                "subject 01's MB record is partial under the default tokens and survives the Filter");
        assertEquals(List.of(), rows(run(rule, dm, STRICT_DAY)),
                "under a strict day token it is unreadable, so the Filter drops it");
    }


    @Test
    void theRuleRunnersContextCarriesTheRunsTokens() throws Exception
    {
        Rule rule = load("is_partial_date(MBDAT, " + ESCAPED_F + ")");
        assertNull(rule.getLoadError(), rule.getLoadError());
        IDataTable mb = mb();
        assertEquals(List.of(0L),
                rows(RuleRunner.execute(rule, mb, RealTables.inventoryOf(mb), "MB", null, null,
                        null, Integer.MAX_VALUE, null, null, null, DefinePresence.ABSENT, Set.of(),
                        Set.of(), EngineLimits.DEFAULT_SEVERITY_THRESHOLD, null,
                        CollectedDateTokens.DEFAULT)));
        assertEquals(List.of(),
                rows(RuleRunner.execute(rule, mb, RealTables.inventoryOf(mb), "MB", null, null,
                        null, Integer.MAX_VALUE, null, null, null, DefinePresence.ABSENT, Set.of(),
                        Set.of(), EngineLimits.DEFAULT_SEVERITY_THRESHOLD, null, STRICT_DAY)));
    }


    @Test
    void aMisplacedCollectedDateIsALoadErrorAlsoWhereTheCompilerRunsOnlyAtEvaluation()
        throws Exception
    {
        assertNull(load("date(MBDAT, " + ESCAPED_F + ") < date(\\\"2020-02-01\\\")").getLoadError(),
                "an ordering operand is a reading position");
        assertNull(load("not is_complete_date(MBDAT, " + ESCAPED_F + ")").getLoadError());
        for (String check : new String[]
        {
                "max_date(date(MBDAT, " + ESCAPED_F
                        + "), group=[USUBJID]) < date(\\\"2020-02-01\\\")",
                "len(date(MBDAT, " + ESCAPED_F + ")) > 0"
        })
        {
            String error = load(check).getLoadError();
            assertTrue(error != null && error.contains("format="), check + ": " + error);
        }
    }

    /** {@link #F} escaped for a JSON string inside a Java string. */
    private static final String ESCAPED_F = "format=\\\"DD-MON-YYYY\\\"";

    private static Rule load(String check) throws Exception
    {
        String json = "{\"rules\":{\"X-1\":{\"Core\":{\"Id\":\"X-1\"},"
                + "\"Sensitivity\":\"Record\",\"Check\":{\"expression\":\"" + check + "\"},"
                + "\"Outcome\":{\"Message\":\"m\"}}}}";
        return RulePackageLoader.loadFromString(json).getRules().get("X-1");
    }


    private static RuleExecutionResult run(Rule rule, IDataTable dm, CollectedDateTokens tokens)
    {
        return RuleRunner.execute(rule, dm, RealTables.inventoryOf(dm, mb()), "DM", null, null,
                null, Integer.MAX_VALUE, null, null, null, DefinePresence.ABSENT, Set.of(),
                Set.of(), EngineLimits.DEFAULT_SEVERITY_THRESHOLD, null, tokens);
    }


    private static List<Long> rows(RuleExecutionResult result)
    {
        assertEquals(RuleExecutionStatus.EXECUTED, result.getStatus(), result.getStatusMessage());
        return result.getViolations().stream().map(Violation::getRow).toList();
    }

}
