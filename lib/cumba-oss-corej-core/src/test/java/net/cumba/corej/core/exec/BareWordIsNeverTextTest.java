package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import net.cumba.corej.core.KeyedJoinFixtures;
import net.cumba.corej.core.RulePackageLoader;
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
 * list (T5) — the bare word is a <b>load error</b> whose advice names the quoted spelling; it is
 * never re-read as a column. A list of bare words at a set operator's operand (T6) was already a
 * load error (the operand's level); its advice now names the quoted spelling too. Inline, in a
 * binding read by the Check, and in a Check-less rule's binding alike (N3: one path).
 *
 * <p>
 * Review r3 (coordinator decisions, 2026-10-21):
 * </p>
 * <ul>
 * <li><b>M1</b> — a quoted value is never prefix-resolved, so a bare {@code --TERM} is advised as
 * its resolved spelling {@code "AETERM"} where the rule names one domain, and with the generic
 * advice elsewhere — never as {@code "--TERM"}; {@code varname() == --TERM} and
 * {@code varname() == AE.AETERM} were column reads (never rewritten to text) and load again.</li>
 * <li><b>L1</b> — <b>every spelling an advice names after "write" loads</b>: each row lists the
 * suggestions its message makes, the message makes no other, and each, written in place of the bare
 * fragment, loads in the same form.</li>
 * <li><b>L2</b> — the bound forms name the quoted spelling too; {@code $v == AETERM} with
 * {@code $v: varname()} reads the column AETERM (a bare word is a column) and is pinned so.</li>
 * <li><b>L3</b> — the F14 refusals in a Match_Datasets Filter are load errors.</li>
 * <li>Speculative, probed: a reference that is no bare column word ({@code variable_name}) or one
 * under {@code upper(…)} / {@code date(…)} in a membership list was read as its name — refused like
 * the other T4 cases.</li>
 * </ul>
 */
class BareWordIsNeverTextTest
{

    /**
     * Each row: site, expression (read by the Check inline, as a binding $m read by the Check, and
     * as a Check-less rule's binding $m), other bindings, the hint every message carries, the bare
     * fragment, and the spellings the message suggests after "write" (each written in place of the
     * fragment must load).
     */
    private record Row(String site, String expression, List<String> bindings, String hint,
            String bare, List<String> suggestions)
    {
    }


    /**
     * L2, the bound forms: each row's Check reads a binding holding the bare form; the advice names
     * the spelling the binding is to hold, and the rule loads with the binding so written.
     */
    private record BoundRow(String site, String check, List<String> bindings, String binding,
            String suggestion)
    {
    }

    private static final List<String> A = List.of("$a", "[\"A\", \"B\"]");

    /** The generic advice: the list has no quoted spelling that loads. */
    private static final String QUOTE_EACH = "quote each member as the text it stands for";

    private static final List<Row> REFUSED = List.of(
            row("T1", "not contains_all(AETERM, keys=[A, B])", List.of(), "keys=[A, B]",
                    "keys=[\"A\", \"B\"]"),
            row("T1 mixed", "not contains_all(AETERM, keys=[\"A\", B])", List.of(),
                    "keys=[\"A\", B]", "keys=[\"A\", \"B\"]"),
            // M1: the AE rule's --TERM was read as "AETERM"; "--TERM" would be the text --TERM
            row("T1 --", "not contains_all(AETERM, keys=[--TERM])", List.of(), "keys=[--TERM]",
                    "keys=[\"AETERM\"]"),
            // L1: ["A", 1] is no quoted list, so no spelling is offered
            generic("T1 number", "not contains_all(AETERM, keys=[A, 1])", List.of(), QUOTE_EACH,
                    "keys=[A, 1]"),
            row("T2", "shares_no_elements_with($a, keys=[A, Z])", A, "keys=[A, Z]",
                    "keys=[\"A\", \"Z\"]"),
            row("T2 positive", "shares_elements_with($a, keys=[A])", A, "keys=[A]", "keys=[\"A\"]"),
            row("T2 --", "shares_elements_with($a, keys=[--TERM])", A, "keys=[--TERM]",
                    "keys=[\"AETERM\"]"),
            row("T2 dotted", "shares_elements_with($a, keys=[AE.AETERM])", A, "keys=[AE.AETERM]",
                    "keys=[\"AE.AETERM\"]"),
            row("T3", "varname() == AETERM", List.of(), "varname() == AETERM",
                    "varname() == \"AETERM\""),
            row("T3 !=", "varname() != AETERM", List.of(), "varname() != AETERM",
                    "varname() != \"AETERM\""),
            row("T3 left", "AETERM == varname()", List.of(), "AETERM == varname()",
                    "\"AETERM\" == varname()"),
            // M1: a template name the expander makes a plain column was text on each copy
            generic("T3 template", "varname() == TRTxxP", List.of(), "quote the full variable name",
                    "varname() == TRTxxP"),
            row("T3 in", "varname() in [AETERM, AESEQ]", List.of(), "[AETERM, AESEQ]",
                    "[\"AETERM\", \"AESEQ\"]", "values([AETERM, AESEQ])"),
            row("T3 not in", "varname() not in [AETERM]", List.of(), "[AETERM]", "[\"AETERM\"]",
                    "values([AETERM])"),
            row("T3 in --", "varname() in [--TERM]", List.of(), "[--TERM]", "[\"AETERM\"]",
                    "values([--TERM])"),
            row("T4", "AETERM in [A, B]", List.of(), "[A, B]", "[\"A\", \"B\"]", "values([A, B])"),
            row("T4 not in", "AETERM not in [A, B]", List.of(), "[A, B]", "[\"A\", \"B\"]",
                    "values([A, B])"),
            row("T4 mixed", "AETERM in [A, \"B\"]", List.of(), "[A, \"B\"]", "[\"A\", \"B\"]"),
            row("T4 upper", "upper(AETERM) in [A, B]", List.of(), "[A, B]", "[\"A\", \"B\"]",
                    "values([A, B])"),
            row("T4 --", "AETERM in [--TERM, AESEQ]", List.of(), "[--TERM, AESEQ]",
                    "[\"AETERM\", \"AESEQ\"]", "values([--TERM, AESEQ])"),
            row("T4 dotted", "AETERM in [AE.AETERM]", List.of(), "[AE.AETERM]", "[\"AE.AETERM\"]",
                    "values([AE.AETERM])"),
            generic("T4 number", "AETERM in [A, 1]", List.of(), QUOTE_EACH, "[A, 1]"),
            // L1: no values([*FL]) either — values' columns parameter refuses a * marker
            generic("T4 wildcard", "AETERM in [*FL]", List.of(),
                    "never prefix-resolved or expanded", "[*FL]"),
            row("T4 SUPP--", "AETERM in [SUPP--.QVAL]", List.of(), "[SUPP--.QVAL]",
                    "[\"SUPPAE.QVAL\"]"),
            // speculative (probed): read as the reference's name by literalText
            generic("T4 builtin", "AETERM in [variable_name]", List.of(),
                    "the member variable_name is no quoted value", "[variable_name]"),
            generic("T4 upper(A)", "AETERM in [upper(A)]", List.of(),
                    "the member upper(A) is no quoted value", "[upper(A)]"),
            generic("T4 date(A)", "AETERM in [date(A)]", List.of(),
                    "the member date(A) is no quoted value", "[date(A)]"),
            row("T5", "not contains_all($a, [A, B])", A, "[A, B]", "[\"A\", \"B\"]",
                    "values([A, B])"),
            row("T5 required=", "not contains_all($a, required=[A, D])", A, "[A, D]",
                    "[\"A\", \"D\"]", "values([A, D])"),
            row("T5 mixed", "not contains_all($a, [\"A\", D])", A, "[\"A\", D]", "[\"A\", \"D\"]"),
            row("T5 column source", "not contains_all(AETERM, [A, D])", List.of(), "[A, D]",
                    "[\"A\", \"D\"]", "values([A, D])"),
            generic("T5 number", "not contains_all($a, [A, 1])", A, QUOTE_EACH, "[A, 1]"),
            row("T6", "shares_elements_with($a, [A, Z])", A, "[A, Z]", "[\"A\", \"Z\"]"),
            row("T6 no", "shares_no_elements_with($a, [A, Z])", A, "[A, Z]", "[\"A\", \"Z\"]"),
            row("T6 ordered name", "is_ordered_subset_of([A, B], $a)", A, "[A, B]",
                    "[\"A\", \"B\"]"),
            row("T6 ordered value", "is_not_ordered_subset_of($a, [A, B])", A, "[A, B]",
                    "[\"A\", \"B\"]"),
            generic("T6 number", "shares_elements_with($a, [A, 1])", A, QUOTE_EACH, "[A, 1]"),
            // F14's quoted value, beside the bare forms: its list spelling loads too
            row("F14 quoted", "not contains_all($a, \"Q\")", A, "\"Q\"", "[\"Q\"]"));

    private static final List<BoundRow> BOUND = List.of(
            new BoundRow("$q at required", "not contains_all($a, $q)",
                    List.of("$a", "[\"A\", \"B\"]", "$q", "\"Q\""), "$q", "[\"Q\"]"),
            new BoundRow("$q at ordered name", "is_ordered_subset_of($q, $a)",
                    List.of("$a", "[\"A\", \"B\"]", "$q", "\"Q\""), "$q", "[\"Q\"]"),
            new BoundRow("name list", "AETERM in $l", List.of("$l", "[A, B]"), "$l",
                    "[\"A\", \"B\"]"),
            new BoundRow("name list --", "AETERM in $l", List.of("$l", "[--TERM, B]"), "$l",
                    "[\"AETERM\", \"B\"]"),
            new BoundRow("mixed list", "AETERM in $l", List.of("$l", "[A, \"B\"]"), "$l",
                    "[\"A\", \"B\"]"));

    /** The quoted spellings of the same positions load and answer as the text they write. */
    private static final List<Row> QUOTED = List.of(
            quoted("T1", "not contains_all(AETERM, keys=[\"A\", \"D\"])", List.of(), "[1]"),
            quoted("T2", "shares_elements_with($a, keys=[\"A\", \"Z\"])", A, "[1]"),
            quoted("T3", "varname() == \"AETERM\"", List.of(), "[2]"),
            quoted("T4", "AETERM in [\"A\", \"B\"]", List.of(), "[1, 2]"),
            quoted("T4 numeric", "AESEQ in [1, 2]", List.of(), "[1, 2]"),
            quoted("T5", "not contains_all($a, [\"A\", \"D\"])", A, "[1]"),
            quoted("T6", "shares_elements_with($a, [\"A\", \"Z\"])", A, "[1]"));

    private static Row row(String site, String expression, List<String> bindings, String bare,
            String... suggestions)
    {
        return new Row(site, expression, bindings, suggestions[0], bare, List.of(suggestions));
    }


    private static Row generic(String site, String expression, List<String> bindings, String hint,
            String bare, String... suggestions)
    {
        return new Row(site, expression, bindings, hint, bare, List.of(suggestions));
    }


    private static Row quoted(String site, String expression, List<String> bindings,
            String findings)
    {
        return new Row(site, expression, bindings, findings, "", List.of());
    }


    private static IDataTable ae()
    {
        // a column named A exists, so a bare A re-read as a column would answer differently from
        // its text — the refusal is what keeps either from happening silently
        return MockTable.of().name("AE").col("USUBJID", "S1", "S2", "S3")
                .col("AETERM", "A", "B", "C").colLong("AESEQ", 1L, 2L, 3L).col("A", "x", "y", "z")
                .build();
    }


    /** An AE table whose AETERM cells name its variables (AESEQ on row 1, AETERM on row 3). */
    private static IDataTable namesInCells()
    {
        return MockTable.of().name("AE").col("USUBJID", "S1", "S2", "S3")
                .col("AETERM", "AESEQ", "x", "AETERM").colLong("AESEQ", 1L, 2L, 3L).build();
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


    /** The load error of {@code expression} in {@code form}: inline, bound or Check-less. */
    private static @Nullable String error(String form, String expression, List<String> bindings)
    {
        return switch (form)
        {
        case "inline" -> error(expression, bindings);
        case "bound" -> error("$m", with(bindings, "$m", expression));
        default -> error(null, with(bindings, "$m", expression));
        };
    }

    private static final List<String> FORMS = List.of("inline", "bound", "Check-less");

    private static int writes(String message)
    {
        int count = 0;
        for (int at = message.indexOf("write "); at >= 0; at = message.indexOf("write ", at + 1))
        {
            count++;
        }
        return count;
    }


    private static List<Long> rows(RuleExecutionResult result)
    {
        assertEquals(RuleExecutionStatus.EXECUTED, result.getStatus(), result.getMessage());
        return result.getViolations().stream().map(Violation::getRowNumber).sorted().toList();
    }


    @Test
    @DisplayName("BW: a bare word read as text is a load error naming the quoted spelling — inline, bound, Check-less")
    void aBareWordWhereTextIsReadIsALoadErrorNamingTheQuotedSpelling()
    {
        List<String> wrong = new ArrayList<>();
        for (Row row : REFUSED)
        {
            for (String form : FORMS)
            {
                String message = error(form, row.expression(), row.bindings());
                if (message == null || !message.contains(row.hint()))
                {
                    wrong.add(row.site() + " " + form + " (" + row.expression() + "): " + message);
                }
            }
        }
        assertEquals(List.of(), wrong);
    }


    @Test
    @DisplayName("BW L1: every spelling a refusal suggests loads, in the same form, and it suggests no other")
    void everySuggestedSpellingLoads()
    {
        List<String> wrong = new ArrayList<>();
        for (Row row : REFUSED)
        {
            assertTrue(row.expression().contains(row.bare()), row.site());
            for (String form : FORMS)
            {
                String message = String.valueOf(error(form, row.expression(), row.bindings()));
                if (writes(message) != row.suggestions().size())
                {
                    wrong.add(row.site() + " " + form + ": suggests " + writes(message)
                            + " spellings, the row lists " + row.suggestions() + ": " + message);
                }
                for (String suggestion : row.suggestions())
                {
                    if (!message.contains("write " + suggestion)
                            && !message.contains("write the list " + suggestion))
                    {
                        wrong.add(row.site() + " " + form + ": no 'write " + suggestion + "' in "
                                + message);
                    }
                    String fixed = row.expression().replace(row.bare(), suggestion);
                    String again = error(form, fixed, row.bindings());
                    if (again != null)
                    {
                        wrong.add(row.site() + " " + form + ": the suggested " + fixed
                                + " does not load: " + again);
                    }
                }
            }
        }
        assertEquals(List.of(), wrong);
    }


    @Test
    @DisplayName("BW L2: a bound bare form names the spelling the binding is to hold, and that spelling loads")
    void theBoundFormsNameTheQuotedSpelling()
    {
        List<String> wrong = new ArrayList<>();
        for (BoundRow row : BOUND)
        {
            List<String> fixedBindings = new ArrayList<>(row.bindings());
            fixedBindings.set(fixedBindings.indexOf(row.binding()) + 1, row.suggestion());
            for (String form : List.of("inline", "Check-less"))
            {
                String message = error(form, row.check(), row.bindings());
                String again = error(form, row.check(), fixedBindings);
                String label = row.site() + " " + form;
                if (message == null || writes(message) != 1
                        || (!message.contains("write the binding as " + row.suggestion())
                                && !message.contains("write " + row.suggestion())))
                {
                    wrong.add(label + ": " + message);
                }
                if (again != null)
                {
                    wrong.add(label + ": " + row.binding() + ": " + row.suggestion()
                            + " does not load: " + again);
                }
            }
        }
        assertEquals(List.of(), wrong);
    }


    @Test
    @DisplayName("BW M1: a --name refused in a rule of no single domain gets the generic advice, never \"--TERM\"")
    void aTemplateNameWithoutADomainGetsTheGenericAdvice() throws Exception
    {
        for (String include : List.of("\"ALL\"", "\"AE\", \"CM\""))
        {
            String body = "{\"rules\":{\"R\":{\"Core\":{\"Id\":\"R\"},\"Sensitivity\":\"Record\","
                    + "\"Scope\":{\"Domains\":{\"Include\":[" + include + "]}},"
                    + "\"Check\":{\"expression\":\"AETERM in [--TERM]\"},"
                    + "\"Outcome\":{\"Message\":\"m\",\"Output_Variables\":[\"USUBJID\"]}}}}";
            Rule r = RulePackageLoader.loadFromString(body).getRules().get("R");
            assertNotNull(r);
            String error = String.valueOf(r.getLoadError());
            assertTrue(error.contains(QUOTE_EACH) && error.contains("never prefix-resolved"),
                    include + " => " + error);
            assertTrue(!error.contains("\"--TERM\"") && writes(error) == 1
                    && error.contains("write values([--TERM])"), include + " => " + error);
        }
    }


    @Test
    @DisplayName("BW M1: varname() beside a --name or a dotted name is a column read, as before the ruling")
    void varnameBesideATemplateOrADottedNameIsAColumnRead()
    {
        for (String check : List.of("varname() == --TERM", "--TERM == varname()",
                "varname() != AE.AETERM", "AE.AETERM == varname()"))
        {
            assertNull(error(check, List.of()), check);
        }
        // and it reads the column per row, exactly as the bound $v == AETERM below does
        IDataTable t = namesInCells();
        Rule specialised = RuleSpecialiser.specialise(CheckLessBindingJudgementTest
                .load("varname() == --TERM", List.of("USUBJID"), List.of()), t, "AE");
        assertNotNull(specialised);
        assertEquals(List.of(1L, 3L), rows(RuleRunnerCalls.execute(specialised, t)));
    }


    @Test
    @DisplayName("BW L2: $v: varname() then $v == AETERM reads the column AETERM — a bare word is a column")
    void aBoundVarnameBesideABareWordReadsTheColumn()
    {
        IDataTable t = namesInCells();
        Rule column = CheckLessBindingJudgementTest.load("$v == AETERM", List.of("USUBJID"),
                List.of("$v", "varname()"));
        assertNull(column.getLoadError());
        RuleExecutionResult read = RuleRunnerCalls.execute(column, t);
        // per row: the variable whose name is the row's AETERM cell — AESEQ on row 1, AETERM on
        // row 3; the text "AETERM" would instead name the one variable AETERM (finding 2)
        assertEquals(List.of(1L, 3L), rows(read));
        assertEquals(List.of("AESEQ", "AETERM"),
                read.getViolations().stream()
                        .sorted(Comparator.comparingLong(Violation::getRowNumber))
                        .map(v -> v.getValues().get("$v")).toList());
        Rule text = CheckLessBindingJudgementTest.load("$v == \"AETERM\"", List.of("USUBJID"),
                List.of("$v", "varname()"));
        assertEquals(List.of(2L), rows(RuleRunnerCalls.execute(text, t)));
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
    @DisplayName("BW: a bare word read as text in a Match_Datasets Filter is a load error too — and so are F14's refusals (L3)")
    void aBareWordReadAsTextInAFilterIsALoadError() throws Exception
    {
        for (String[] filter : new String[][]
        {
                {
                        "AEOUT in [FATAL]", "[\"FATAL\"]"
                },
                {
                        "not contains_all(AEOUT, keys=[FATAL])", "keys=[\"FATAL\"]"
                },
                {
                        // L3: F14's bare column at the required operand
                        "not contains_all(AEOUT, FATAL)", "not the column FATAL"
                },
                {
                        // L3: F14's quoted value at the required operand
                        "not contains_all(AEOUT, \"FATAL\")", "write the list [\"FATAL\"]"
                },
                {
                        // speculative: an engine value in a membership list
                        "AEOUT in [variable_name]", "the member variable_name is no quoted value"
                }
        })
        {
            String body = "{\"rules\":{\"R1\":{\"Core\":{\"Id\":\"BW-FLT\"},"
                    + "\"Sensitivity\":\"Record\",\"Match_Datasets\":[{\"Name\":\"AE\","
                    + "\"Keys\":[\"USUBJID\"],\"Join_Type\":\"left\",\"Filter\":\""
                    + filter[0].replace("\"", "\\\"") + "\"}],"
                    + "\"Check\":{\"expression\":\"not AE._matched_\"},"
                    + "\"Outcome\":{\"Message\":\"m\",\"Output_Variables\":[\"USUBJID\"]}}}}";
            Rule r = RulePackageLoader.loadFromString(KeyedJoinFixtures.declared(body)).getRules()
                    .get("R1");
            String error = r == null ? "no rule" : String.valueOf(r.getLoadError());
            assertTrue(error.contains(filter[1]), filter[0] + " => " + error);
        }
    }
}
