package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import net.cumba.corej.core.RulePackageLoader;
import net.cumba.corej.core.model.Rule;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.testkit.MockTable;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * EL5 ({@code PLAN-engine-limits-unowned} §6b, owner EL-Q3 (a); rulings R6, R7) —
 * {@code not is_increasing_by_date(key, date=COL, group=[…], filter=(…), keep_missings=)} end to
 * end, from the authored rule JSON through {@code RulePackageLoader} and {@code RuleRunner}: §6b's
 * red-first scenario list on {@code CDISC-CG0546-A}'s own check shape, the parameter table (key,
 * date, group, filter, keep_missings), the missing / unpositionable dispositions, the kinds rules
 * and every load error §6b lists. Deliberately written against the rule language only (no engine
 * symbol), so the class compiles on the parent commit and is red there.
 */
@Timeout(value = 3, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class DateOrderViolationsTest
{

    private static final ObjectMapper JSON = new ObjectMapper();

    /** {@code CDISC-CG0546-A}'s check after EL5, the repeatable types written as a list. */
    private static final String CG0546 = "MIDSTYPE in [\"HYPO\"] and MIDS =~ /[0-9]$/ and not"
            + " is_increasing_by_date(MIDS ~ /^.*?([0-9]+)$/$1/, date=SMSTDTC,"
            + " group=[USUBJID, MIDSTYPE], filter=(MIDS =~ /[0-9]$/ and not empty(SMSTDTC)))";

    /** The bare function over a numeric key column, grouped by subject. */
    private static final String BARE = "not is_increasing_by_date(SEQ, date=DT, group=[USUBJID])";

    private static Rule load(String check, Map<String, String> bindings) throws IOException
    {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("Core", Map.of("Id", "EL5-TEST"));
        body.put("Sensitivity", "Record");
        if (!bindings.isEmpty())
        {
            List<Map<String, String>> list = new ArrayList<>();
            bindings.forEach(
                    (name, expression) -> list.add(Map.of("name", name, "expression", expression)));
            body.put("Bindings", list);
        }
        body.put("Check", Map.of("expression", check));
        body.put("Outcome", Map.of("Message", "m"));
        Rule rule = RulePackageLoader
                .loadFromString(JSON.writeValueAsString(Map.of("rules", Map.of("x", body))))
                .getRules().get("x");
        assertNotNull(rule);
        return rule;
    }


    private static @Nullable String loadError(String check) throws IOException
    {
        return load(check, Map.of()).getLoadError();
    }


    private static Set<Long> fired(String check, IDataTable table) throws IOException
    {
        return fired(check, Map.of(), table);
    }


    private static Set<Long> fired(String check, Map<String, String> bindings, IDataTable table)
        throws IOException
    {
        Rule rule = load(check, bindings);
        assertNull(rule.getLoadError(), rule.getLoadError());
        RuleExecutionResult result = RuleRunnerCalls.execute(rule, table);
        assertEquals(RuleExecutionStatus.EXECUTED, result.getStatus(),
                () -> String.valueOf(result.getStatusMessage()));
        return result.getViolations().stream().map(Violation::getRowNumber)
                .collect(Collectors.toSet());
    }


    private static Set<Long> rows(String expected)
    {
        if (expected.isBlank())
        {
            return Set.of();
        }
        return java.util.Arrays.stream(expected.split(" ")).map(Long::valueOf)
                .collect(Collectors.toSet());
    }


    /**
     * One subject's SM rows, {@code "MIDS@SMSTDTC"} each ({@code MIDS@} alone for a missing date);
     * a MIDS starting {@code TREAT} has the non-repeatable type TREAT.
     */
    private static IDataTable sm(String... instances)
    {
        int n = instances.length;
        String[] subject = new String[n];
        String[] type = new String[n];
        String[] mids = new String[n];
        String[] start = new String[n];
        for (int i = 0; i < n; i++)
        {
            String[] parts = instances[i].split("@", -1);
            subject[i] = "S-001";
            mids[i] = parts[0];
            type[i] = parts[0].startsWith("TREAT") ? "TREAT" : "HYPO";
            start[i] = parts[1].equals("<null>") ? null : parts[1];
        }
        return MockTable.of().name("SM").col("USUBJID", subject).col("MIDSTYPE", type)
                .col("MIDS", mids).col("SMSTDTC", start).build();
    }


    /**
     * §6b's red-first scenario list on {@code CDISC-CG0546-A}'s check: each instance list, the rows
     * that fire (1-based), and why.
     */
    @ParameterizedTest(name = "{2}")
    @CsvSource(delimiter = ';', value =
    {
            "HYPO1@2014-02 HYPO2@2014-01-10; 1; the hint pair: 2014-02 is after 2014-01-10 whatever its day",
            "HYPO1@2014-01 HYPO2@2014-01-05; ; undetermined: 2014-01 may be before or after 2014-01-05",
            "HYPO1@2014-01-05 HYPO2@2014-01; ; undetermined the other way round",
            "HYPO1@2014-01-10 HYPO2@2014-01-05; 1; same precision, out of order",
            "HYPO1@2014-01-01 HYPO1@2014-01-05; 1 2; R6 (ii): an equal number fires on ordered dates",
            "HYPO1@2020-01-05 HYPO01@2020-01-05; 1 2; R6 (ii): HYPO1 and HYPO01 carry the number 1",
            "HYPO1@2020-01-05 HYPO2@2020-01-05; ; the same date, different numbers",
            "HYPO1@2020-01-05 HYPO1@; ; a duplicate number with a blank SMSTDTC: outside the filter",
            "HYPO1@2020-01-05 HYPO1@<null>; ; a duplicate number with a missing SMSTDTC: outside the filter",
            "HYPO1@2020-01-05 HYPO1@----06-15; 1 2; a duplicate number with an unpositionable SMSTDTC",
            "TREAT1@2014-02 TREAT2@2014-01-10; ; a non-repeatable milestone type",
            "HYPO1@----06-15 HYPO2@2014-01-01; ; an unpositionable SMSTDTC orders nothing",
            "HYPO1@2014-01-10 HYPO2@2014-02; ; mixed precision in order",
            "HYPO1@2014 HYPO2@2013-12-31; 1; year precision against a date it certainly follows",
            "HYPO1@2014 HYPO2@2014-06-01; ; a year and a date inside it: undetermined",
            "HYPO9@2014-01-01 HYPO10@2014-01-02; ; numeric order: 9 before 10",
            "HYPO10@2014-01-01 HYPO9@2014-01-02; 2; numeric order: 10 after 9, dated earlier",
            "HYPO1@2014-01-10T10 HYPO2@2014-01-10T09; 1; N4 hour precision is compared",
            "HYPO1@2014-01-10T10:00:00.5 HYPO2@2014-01-10T09:59:59; 1; N4 fractional seconds are compared",
            "HYPO1@2014-01-10T10:00-02:00 HYPO2@2014-01-10T11:00Z; 1; N4 an offset: 12:00Z after 11:00Z",
            "HYPO1@2014-01-10T10:00+02:00 HYPO2@2014-01-10T09:30Z; ; N4 an offset: 08:00Z before 09:30Z",
            "HYPO1@2014-01-10T10:30 HYPO2@2014-01-10; ; a minute inside the day: undetermined",
            "HYPO3@2014-03 HYPO1@2014-01 HYPO2@2014-02-15; ; three instances in order",
            "HYPO1@2014-03 HYPO2@2014-01 HYPO3@2014-02-15; 1; only the row with a later date than a larger number fires",
            "HYPO1@2003-12-01T10/2003-12-15 HYPO2@2003-11-30/2003-12-01T05; ; mixed-precision intervals: undetermined at the day the pair clips to",
    })
    void theRedFirstScenarios(String instances, @Nullable String expected, String label)
        throws IOException
    {
        assertEquals(rows(expected == null ? "" : expected),
                fired(CG0546, sm(instances.split(" "))), label);
    }


    /** Two subjects are two groups: an out-of-order pair across subjects never fires. */
    @Test
    void groupsDoNotInteract() throws IOException
    {
        IDataTable t = MockTable.of().name("SM").col("USUBJID", "S-001", "S-002")
                .col("MIDSTYPE", "HYPO", "HYPO").col("MIDS", "HYPO1", "HYPO2")
                .col("SMSTDTC", "2014-02", "2014-01-10").build();
        assertEquals(Set.of(), fired(CG0546, t));
    }


    private static IDataTable seq(String[] subjects, @Nullable Long[] seq, @Nullable String[] dt)
    {
        return MockTable.of().name("XX").col("USUBJID", subjects).colLong("SEQ", seq).col("DT", dt)
                .build();
    }


    /**
     * The general function: R6 (ii) holds on a blank, missing or unpositionable date (the filter of
     * {@code CDISC-CG0546-A} is that rule's choice); a missing key takes no part at all.
     */
    @Test
    void duplicatesFireWhateverTheDatesAndAMissingKeyTakesNoPart() throws IOException
    {
        String[] s =
        {
                "S", "S"
        };
        assertEquals(Set.of(1L, 2L), fired(BARE, seq(s, new Long[]
        {
                1L, 1L
        }, new String[]
        {
                "", "2020-01-01"
        })));
        assertEquals(Set.of(1L, 2L), fired(BARE, seq(s, new Long[]
        {
                1L, 1L
        }, new String[]
        {
                null, "UNKNOWN"
        })));
        assertEquals(Set.of(), fired(BARE, seq(s, new Long[]
        {
                null, 1L
        }, new String[]
        {
                "2020-02-01", "2020-01-01"
        })));
        assertEquals(Set.of(), fired(BARE, seq(s, new Long[]
        {
                null, null
        }, new String[]
        {
                "2020-02-01", "2020-01-01"
        })));
    }


    /** {@code filter=}: a row outside it neither fires nor serves as a witness. */
    @Test
    void aRowOutsideTheFilterNeitherFiresNorWitnesses() throws IOException
    {
        String check = "not is_increasing_by_date(SEQ, date=DT, group=[USUBJID],"
                + " filter=(FLAG == \"Y\"))";
        IDataTable witnessOut = MockTable.of().name("XX").col("USUBJID", "S", "S")
                .colLong("SEQ", 1L, 2L).col("DT", "2020-02-01", "2020-01-01").col("FLAG", "Y", "N")
                .build();
        assertEquals(Set.of(), fired(check, witnessOut));
        IDataTable both = MockTable.of().name("XX").col("USUBJID", "S", "S").colLong("SEQ", 1L, 2L)
                .col("DT", "2020-02-01", "2020-01-01").col("FLAG", "Y", "Y").build();
        assertEquals(Set.of(1L), fired(check, both));
        IDataTable firingOut = MockTable.of().name("XX").col("USUBJID", "S", "S")
                .colLong("SEQ", 1L, 2L).col("DT", "2020-02-01", "2020-01-01").col("FLAG", "N", "Y")
                .build();
        assertEquals(Set.of(), fired(check, firingOut));
    }


    /**
     * The key order: numeric when every present key reads as a number (a Char column too), else
     * text; {@code ""} is a present value and makes the group text.
     */
    @Test
    void theKeyOrderIsNumericOrText() throws IOException
    {
        String check = "not is_increasing_by_date(K, date=DT)";
        IDataTable numericText = MockTable.of().name("XX").col("K", "9", "10")
                .col("DT", "2020-01-01", "2020-01-02").build();
        assertEquals(Set.of(), fired(check, numericText), "9 before 10, numerically");
        IDataTable text = MockTable.of().name("XX").col("K", "9", "10", "A")
                .col("DT", "2020-01-01", "2020-01-02", "2020-01-03").build();
        assertEquals(Set.of(2L), fired(check, text), "\"10\" sorts before \"9\" as text");
        IDataTable blankKey = MockTable.of().name("XX").col("K", "", "1")
                .col("DT", "2020-01-02", "2020-01-01").build();
        assertEquals(Set.of(1L), fired(check, blankKey), "\"\" is present and sorts first");
    }


    /** No {@code group=}: the filtered dataset is one group. */
    @Test
    void ungroupedIsOneGroup() throws IOException
    {
        IDataTable t = seq(new String[]
        {
                "S-1", "S-2"
        }, new Long[]
        {
                1L, 2L
        }, new String[]
        {
                "2020-02-01", "2020-01-01"
        });
        assertEquals(Set.of(1L), fired("not is_increasing_by_date(SEQ, date=DT)", t));
        assertEquals(Set.of(), fired(BARE, t));
    }


    /**
     * {@code keep_missings=} as {@code sequence}'s: by default a missing group key is its own
     * group; {@code false} drops those rows, so they can neither fire nor witness.
     */
    @Test
    void keepMissingsGovernsTheGroupKey() throws IOException
    {
        IDataTable t = seq(new String[]
        {
                null, null
        }, new Long[]
        {
                1L, 2L
        }, new String[]
        {
                "2020-02-01", "2020-01-01"
        });
        assertEquals(Set.of(1L), fired(BARE, t));
        assertEquals(Set.of(1L), fired(
                "not is_increasing_by_date(SEQ, date=DT, group=[USUBJID], keep_missings=true)", t));
        assertEquals(Set.of(), fired(
                "not is_increasing_by_date(SEQ, date=DT, group=[USUBJID], keep_missings=false)",
                t));
    }


    /**
     * EC-44: an absent key or date column fires no row; an absent group column is dropped (the
     * whole dataset is then one group).
     */
    @Test
    void absentColumns() throws IOException
    {
        IDataTable t = seq(new String[]
        {
                "S-1", "S-2"
        }, new Long[]
        {
                1L, 2L
        }, new String[]
        {
                "2020-02-01", "2020-01-01"
        });
        assertEquals(Set.of(), fired("not is_increasing_by_date(NOSUCH, date=DT)", t));
        assertEquals(Set.of(), fired("not is_increasing_by_date(NOSUCH ~ /x/y/, date=DT)", t));
        assertEquals(Set.of(), fired("not is_increasing_by_date(SEQ, date=NOSUCH)", t));
        assertEquals(Set.of(1L),
                fired("not is_increasing_by_date(SEQ, date=DT, group=[NOSUCH])", t));
    }


    /**
     * Kinds: an all-blank date column is decided first whatever its declared type (XLSX types it
     * Num) — no ERROR, only a duplicate key can fire; a Num date column otherwise is the rule's
     * ERROR naming the column (R7, D35).
     */
    @Test
    void theDateColumnKinds() throws IOException
    {
        IDataTable blankNum = MockTable.of().name("XX").col("USUBJID", "S", "S", "S")
                .colLong("SEQ", 1L, 1L, 2L).colLong("DT", null, null, null).build();
        assertEquals(Set.of(1L, 2L), fired(BARE, blankNum));
        IDataTable num = MockTable.of().name("XX").col("USUBJID", "S", "S").colLong("SEQ", 1L, 2L)
                .colLong("DT", 20200201L, 20200101L).build();
        Rule rule = load(BARE, Map.of());
        assertNull(rule.getLoadError(), rule.getLoadError());
        RuleExecutionResult res = RuleRunnerCalls.execute(rule, num);
        assertEquals(RuleExecutionStatus.ERROR, res.getStatus());
        String msg = String.valueOf(res.getStatusMessage());
        assertTrue(
                msg.contains("DT is declared Num")
                        && msg.contains("is_increasing_by_date's date= compares ISO 8601 dates"),
                msg);
    }


    /**
     * The key slot: a per-row {@code $}-binding is the expression it holds; a {@code date=} binding
     * holding a bare column is written in place at load.
     */
    @Test
    void bindingsAtTheKeyAndTheDate() throws IOException
    {
        IDataTable t = sm("HYPO1@2014-02", "HYPO2@2014-01-10");
        String check = "not is_increasing_by_date($n, date=$d, group=[USUBJID, MIDSTYPE])";
        assertEquals(Set.of(1L),
                fired(check, Map.of("$n", "MIDS ~ /^.*?([0-9]+)$/$1/", "$d", "SMSTDTC"), t));
    }


    /** §6b's load errors, each on the inline Check surface. */
    @Test
    void theLoadErrors() throws IOException
    {
        assertLoadError("not is_increasing_by_date(SEQ, DT)", "write date=DT");
        assertLoadError("not is_increasing_by_date(SEQ, DT, [USUBJID])", "write date=DT");
        assertLoadError("not is_increasing_by_date(\"SEQ\", date=DT)",
                "a quoted name is a string, never a column");
        assertLoadError("not is_increasing_by_date([SEQ, DT], date=DT)", "takes one key");
        assertLoadError("not is_increasing_by_date(SEQ, date=DT, keep_missings=false)",
                "`keep_missings` on `is_increasing_by_date` requires a non-empty `group=`");
        assertLoadError("not is_increasing_by_date(SEQ, date=DT, group=[], keep_missings=true)",
                "`keep_missings` on `is_increasing_by_date` requires a non-empty `group=`");
        assertLoadError("not is_increasing_by_date(SEQ, date=DT, group=[USUBJID],"
                + " keep_missings=\"no\")", "`keep_missings` must be a boolean literal");
        assertLoadError("is_increasing_by_date(SEQ, date=DT)",
                "'is_increasing_by_date' is authored under `not`");
        assertLoadError("not is_increasing_by_date(SEQ, date=DT, by=SEQ)", "has no parameter 'by'");
        assertLoadError("not is_increasing_by_date(SEQ, date=DT, within=USUBJID)",
                "has no parameter 'within'");
        assertLoadError("not is_increasing_by_date(SEQ, date=DT, domain=\"AE\")",
                "has no parameter 'domain'");
        assertLoadError("not is_increasing_by_date(SEQ, date=[DT])",
                "argument 'date' of 'is_increasing_by_date' takes one column reference, not a list");
        assertLoadError("not is_increasing_by_date(SEQ, date=\"DT\")",
                "argument 'date' of 'is_increasing_by_date' takes one column reference, not the"
                        + " literal");
        assertLoadError("not is_increasing_by_date(SEQ, date=upper(DT))",
                "argument 'date' of 'is_increasing_by_date' takes one column reference, not the"
                        + " expression upper(DT)");
        assertLoadError("not is_increasing_by_date(SEQ, date=duration(DT))",
                "argument 'date' of 'is_increasing_by_date' takes one column reference, not the"
                        + " expression duration(DT)");
        assertLoadError("not is_increasing_by_date(SEQ, date=DT, filter=FLAG)",
                "filter= is a boolean expression");
        assertNull(loadError("not is_increasing_by_date(SEQ, date=DT, group=[USUBJID],"
                + " filter=(FLAG == \"Y\"), keep_missings=false)"));
    }


    /** A dataset-level {@code $}-binding as the key is one value for every row: a load error. */
    @Test
    void aDatasetLevelKeyIsALoadError() throws IOException
    {
        String error = load("not is_increasing_by_date($k, date=DT)",
                Map.of("$k", "record_count()")).getLoadError();
        assertNotNull(error);
        assertTrue(error.contains("reads the dataset-level value `$k`"), error);
        String perRow = load("not is_increasing_by_date($k, date=DT)", Map.of("$k", "SEQ + 1"))
                .getLoadError();
        assertNull(perRow, perRow);
    }


    private static void assertLoadError(String check, String expected) throws IOException
    {
        String error = loadError(check);
        assertNotNull(error, check);
        assertTrue(error.contains(expected), () -> check + " -> " + error);
    }
}
