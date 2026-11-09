package net.cumba.corej.core.exec;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import net.cumba.corej.core.expr.eval.CollectedDateLayout;
import net.cumba.corej.core.expr.eval.CollectedDateTokens;
import net.cumba.corej.core.expr.eval.EvalRun;
import net.cumba.corej.core.expr.eval.UndeclaredRunOptionException;
import net.cumba.corej.core.expr.eval.Vector;
import net.cumba.datatable.values.IDataValue;

/**
 * ⭐ {@code collected_date_convention(part)} — the study's collected-date convention as the run
 * declares it ({@code PLAN-corej-engine-pack-l-gaps} P10b, G-511, EP-Q1 (a), owner 2026-11-07).
 *
 * <p>
 * CDASHIG admits a month <i>"in the local language"</i> and a <i>"similarly unambiguous format"</i>
 * but names no language and no layout, so the run declares them
 * ({@link CollectedDateTokens#monthNames()}, {@link CollectedDateTokens#layouts()}; the CLI's
 * {@code --date-month-names} / {@code --date-layout}, the REST request's {@code collectedDates}).
 * The collected reader reads them beside the house convention whatever the rule; this read lets a
 * rule whose <b>judgement</b> needs the declaration see it — {@code COREJ-CDASH-0228} (a month of
 * birth in a language the run never named cannot be called "not a month") and
 * {@code COREJ-CDASH-6175} (a value two declared layouts read as two dates).
 * </p>
 *
 * <ul>
 * <li>{@code part="month_names"}: every declared month name, table by table in declaration order,
 * each table January first, upper case (the English abbreviations, always read, are not
 * listed);</li>
 * <li>{@code part="layouts"}: the declared layouts' spellings, upper case, in declaration order
 * ({@code DD.MM.YYYY}; the house layout {@code DD-MON-YYYY}, always read, is not listed).</li>
 * </ul>
 *
 * <p>
 * ⛔ <b>An undeclared part SKIPs the rule</b>, naming it ({@link UndeclaredRunOptionException}):
 * EP-Q1 (a) keeps an undeclared run's verdicts, and a run that declares nothing (on any surface:
 * the CLI, REST, the data browser) leaves it undeclared, so a rule that needs the declaration is
 * not judged there — never an empty list a {@code not empty(...)} reads as {@code false} and passes
 * silently. The answer is one list per dataset (a broadcast). The SKIP is decided before any row is
 * read — by the run-level arm ({@code RunLevelReads}, T2 E-L1 / T2fix2) wherever the read stands: a
 * binding, the Precondition, the Check of every level the run asks or a {@code Match_Datasets}
 * Filter, behind any {@code and} part — so it does not depend on the data: an empty dataset, or one
 * whose earlier part leaves no row, SKIPs as loudly as a populated one (a level below the run's
 * severity threshold is not evaluated, so its read decides nothing). No provider is consulted.
 * </p>
 */
public final class CollectedDateConvention
{

    /** {@code collected_date_convention(part)}. */
    public static final String NAME = "collected_date_convention";

    /** The one parameter: which part of the convention. */
    public static final String PART_PARAMETER = "part";

    /** The declared local-language month names. */
    public static final String MONTH_NAMES = "month_names";

    /** The declared collected layouts. */
    public static final String LAYOUTS = "layouts";

    /** The {@code part} vocabulary — a literal, checked at load. */
    public static final Set<String> PARTS = Set.of(MONTH_NAMES, LAYOUTS);

    private CollectedDateConvention()
    {
    }


    /**
     * {@code collected_date_convention(part)}.
     *
     * @param run
     *            the evaluation run
     * @param args
     *            the bound {@code part} (a literal of {@link #PARTS})
     * @return the broadcast list, never empty
     * @throws UndeclaredRunOptionException
     *             when the run declares nothing of that part
     */
    public static Vector evaluate(EvalRun run, List<Vector> args)
    {
        net.cumba.corej.core.expr.eval.TypedValue carried = Minus.operandValue(args.get(0),
                run.rowCount());
        IDataValue cell = carried == null ? null : carried.cell();
        String part = cell == null || cell.isMissingOrInvalid() ? "" : cell.getValueAsString();
        return ListFunctionSupport.broadcast(NAME,
                requireDeclared(run.ctx().getCollectedDateTokens(), part));
    }


    /**
     * What {@code tokens} declares of {@code part}, or the SKIP signal when nothing — the one
     * decision, shared by {@link #evaluate} and the run-level arm that decides it before any row
     * ({@code RunLevelReads}, T2 E-L1).
     *
     * @param tokens
     *            the run's collected-date convention
     * @param part
     *            {@value #MONTH_NAMES} or {@value #LAYOUTS}
     * @return the declared names or layout spellings, never empty
     * @throws UndeclaredRunOptionException
     *             when the run declares nothing of that part
     */
    static List<String> requireDeclared(CollectedDateTokens tokens, String part)
    {
        List<String> declared = declared(tokens, part);
        if (declared.isEmpty())
        {
            throw new UndeclaredRunOptionException(NAME, undeclaredReason(part));
        }
        return declared;
    }


    /**
     * What {@code tokens} declares of {@code part} — empty when nothing.
     *
     * @param tokens
     *            the run's collected-date convention
     * @param part
     *            {@value #MONTH_NAMES} or {@value #LAYOUTS}
     * @return the declared names or layout spellings, in declaration order
     */
    static List<String> declared(CollectedDateTokens tokens, String part)
    {
        List<String> out = new ArrayList<>();
        if (MONTH_NAMES.equals(part))
        {
            tokens.monthNames().forEach(out::addAll);
        }
        else if (LAYOUTS.equals(part))
        {
            for (CollectedDateLayout layout : tokens.layouts())
            {
                out.add(layout.spelling());
            }
        }
        return List.copyOf(out);
    }


    /** The SKIP's reason: what the run did not declare, and how a run declares it. */
    private static String undeclaredReason(String part)
    {
        String what = MONTH_NAMES.equals(part)
                ? "local-language month names for its collected dates (CLI --date-month-names, REST"
                        + " collectedDates, data browser \"Collected Date Month Names\")"
                : "collected-date layouts (CLI --date-layout, REST collectedDates, data browser"
                        + " \"Collected Date Layouts\")";
        return "the run declares no " + what + " — a rule that needs the study's declared"
                + " convention is not judged on a run that declares none";
    }
}
