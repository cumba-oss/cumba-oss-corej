package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import net.cumba.corej.core.KeyedJoinFixtures;
import net.cumba.corej.core.model.Rule;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.testkit.MockTable;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Unit BW (owner 2026-10-21: <i>"A bare word should never be treated as text. A text literal should
 * always be in quotation marks."</i>): at every position that read a bare word as its TEXT —
 * {@code contains_all}'s {@code keys=} (T1), {@code shares_*_with}'s {@code keys=} (T2), a
 * comparison with {@code varname()} (T3), a membership list (T4), {@code contains_all}'s required
 * list (T5) — the bare word is a <b>load error</b> whose hint names the quoted spelling; it is
 * never re-read as a column. A list of bare words at a set operator's operand (T6) was already a
 * load error (the operand's level); its hint now names the quoted spelling too. Inline, in a
 * binding read by the Check, and in a Check-less rule's binding alike (N3: one path).
 */
class BareWordIsNeverTextTest
{

    /**
     * Each row: site, Check (null: the expression is a binding $m, read by the Check), bindings,
     * the hint.
     */
    private record Row(String site, String expression, List<String> bindings, String hint)
    {
    }

    private static final List<String> A = List.of("$a", "[\"A\", \"B\"]");

    private static final List<Row> REFUSED = List.of(
            new Row("T1", "not contains_all(AETERM, keys=[A, B])", List.of(),
                    "keys=[\"A\", \"B\"]"),
            new Row("T1 mixed", "not contains_all(AETERM, keys=[\"A\", B])", List.of(),
                    "keys=[\"A\", \"B\"]"),
            new Row("T1 --", "not contains_all(AETERM, keys=[--TERM])", List.of(),
                    "keys=[\"--TERM\"]"),
            new Row("T2", "shares_no_elements_with($a, keys=[A, Z])", A, "keys=[\"A\", \"Z\"]"),
            new Row("T2 positive", "shares_elements_with($a, keys=[A])", A, "keys=[\"A\"]"),
            new Row("T3", "varname() == AETERM", List.of(), "varname() == \"AETERM\""),
            new Row("T3 !=", "varname() != AETERM", List.of(), "varname() != \"AETERM\""),
            new Row("T3 left", "AETERM == varname()", List.of(), "\"AETERM\" == varname()"),
            new Row("T3 in", "varname() in [AETERM, AESEQ]", List.of(), "[\"AETERM\", \"AESEQ\"]"),
            new Row("T3 not in", "varname() not in [AETERM]", List.of(), "[\"AETERM\"]"),
            new Row("T4", "AETERM in [A, B]", List.of(), "[\"A\", \"B\"]"),
            new Row("T4 not in", "AETERM not in [A, B]", List.of(), "[\"A\", \"B\"]"),
            new Row("T4 mixed", "AETERM in [A, \"B\"]", List.of(), "[\"A\", \"B\"]"),
            new Row("T4 upper", "upper(AETERM) in [A, B]", List.of(), "[\"A\", \"B\"]"),
            new Row("T5", "not contains_all($a, [A, B])", A, "[\"A\", \"B\"]"),
            new Row("T5 required=", "not contains_all($a, required=[A, D])", A, "[\"A\", \"D\"]"),
            new Row("T5 mixed", "not contains_all($a, [\"A\", D])", A, "[\"A\", \"D\"]"),
            new Row("T5 column source", "not contains_all(AETERM, [A, D])", List.of(),
                    "[\"A\", \"D\"]"),
            new Row("T6", "shares_elements_with($a, [A, Z])", A, "[\"A\", \"Z\"]"),
            new Row("T6 no", "shares_no_elements_with($a, [A, Z])", A, "[\"A\", \"Z\"]"),
            new Row("T6 ordered name", "is_ordered_subset_of([A, B], $a)", A, "[\"A\", \"B\"]"),
            new Row("T6 ordered value", "is_not_ordered_subset_of($a, [A, B])", A,
                    "[\"A\", \"B\"]"));

    /** The quoted spellings of the same positions load and answer as the text they write. */
    private static final List<Row> QUOTED = List.of(
            new Row("T1", "not contains_all(AETERM, keys=[\"A\", \"D\"])", List.of(), "[1]"),
            new Row("T2", "shares_elements_with($a, keys=[\"A\", \"Z\"])", A, "[1]"),
            new Row("T3", "varname() == \"AETERM\"", List.of(), "[2]"),
            new Row("T4", "AETERM in [\"A\", \"B\"]", List.of(), "[1, 2]"),
            new Row("T4 numeric", "AESEQ in [1, 2]", List.of(), "[1, 2]"),
            new Row("T5", "not contains_all($a, [\"A\", \"D\"])", A, "[1]"),
            new Row("T6", "shares_elements_with($a, [\"A\", \"Z\"])", A, "[1]"));

    private static IDataTable ae()
    {
        // a column named A exists, so a bare A re-read as a column would answer differently from
        // its text — the refusal is what keeps either from happening silently
        return MockTable.of().name("AE").col("USUBJID", "S1", "S2", "S3")
                .col("AETERM", "A", "B", "C").colLong("AESEQ", 1L, 2L, 3L).col("A", "x", "y", "z")
                .build();
    }


    private static List<String> with(List<String> bindings, String... more)
    {
        List<String> all = new ArrayList<>(bindings);
        all.addAll(List.of(more));
        return all;
    }


    private static @Nullable String error(@Nullable String check, List<String> bindings)
    {
        Rule r = CheckLessBindingJudgementTest.load(check, List.of("USUBJID"), bindings);
        return r.getLoadError();
    }


    @Test
    @DisplayName("BW: a bare word read as text is a load error naming the quoted spelling — inline, bound, Check-less")
    void aBareWordWhereTextIsReadIsALoadErrorNamingTheQuotedSpelling()
    {
        List<String> wrong = new ArrayList<>();
        for (Row row : REFUSED)
        {
            String inline = error(row.expression(), row.bindings());
            String bound = error("$m", with(row.bindings(), "$m", row.expression()));
            String checkLess = error(null, with(row.bindings(), "$m", row.expression()));
            for (String[] form : new String[][]
            {
                    {
                            "inline", inline
                    },
                    {
                            "bound", bound
                    },
                    {
                            "Check-less", checkLess
                    }
            })
            {
                if (form[1] == null || !form[1].contains(row.hint()))
                {
                    wrong.add(
                            row.site() + " " + form[0] + " (" + row.expression() + "): " + form[1]);
                }
            }
        }
        assertEquals(List.of(), wrong);
    }


    @Test
    @DisplayName("BW controls: the quoted spellings load and answer as the text they write")
    void theQuotedSpellingsLoadAndAnswerAsText()
    {
        for (Row row : QUOTED)
        {
            Rule r = CheckLessBindingJudgementTest.load(row.expression(), List.of("USUBJID"),
                    row.bindings());
            assertNull(r.getLoadError(), row.site() + ": " + row.expression());
            RuleExecutionResult res = RuleRunnerCalls.execute(r, ae());
            assertEquals(RuleExecutionStatus.EXECUTED, res.getStatus(), row.site());
            assertEquals(row.hint(),
                    res.getViolations().stream().map(Violation::getRowNumber).toList().toString(),
                    row.site() + ": " + row.expression());
        }
    }


    @Test
    @DisplayName("BW: a bare word at a column slot still names the column")
    void aBareWordAtAColumnSlotStillNamesTheColumn()
    {
        // the ruling's other half: a bare word is a column wherever a column is read — AETERM
        // (A, B, C) against the column A (x, y, z), never against the text "A"
        Rule r = CheckLessBindingJudgementTest.load("AETERM != A", List.of("USUBJID"), List.of());
        assertNull(r.getLoadError());
        assertEquals(List.of(1L, 2L, 3L), RuleRunnerCalls.execute(r, ae()).getViolations().stream()
                .map(Violation::getRowNumber).toList());
    }


    @Test
    @DisplayName("BW: a bare word read as text in a Match_Datasets Filter is a load error too")
    void aBareWordReadAsTextInAFilterIsALoadError() throws Exception
    {
        for (String[] filter : new String[][]
        {
                {
                        "AEOUT in [FATAL]", "[\"FATAL\"]"
                },
                {
                        "not contains_all(AEOUT, keys=[FATAL])", "keys=[\"FATAL\"]"
                }
        })
        {
            String body = "{\"rules\":{\"R1\":{\"Core\":{\"Id\":\"BW-FLT\"},"
                    + "\"Sensitivity\":\"Record\",\"Match_Datasets\":[{\"Name\":\"AE\","
                    + "\"Keys\":[\"USUBJID\"],\"Join_Type\":\"left\",\"Filter\":\""
                    + filter[0].replace("\"", "\\\"") + "\"}],"
                    + "\"Check\":{\"expression\":\"not AE._matched_\"},"
                    + "\"Outcome\":{\"Message\":\"m\",\"Output_Variables\":[\"USUBJID\"]}}}}";
            Rule r = net.cumba.corej.core.RulePackageLoader
                    .loadFromString(KeyedJoinFixtures.declared(body)).getRules().get("R1");
            String error = r == null ? "no rule" : String.valueOf(r.getLoadError());
            assertTrue(error.contains(filter[1]), filter[0] + " => " + error);
        }
    }
}
