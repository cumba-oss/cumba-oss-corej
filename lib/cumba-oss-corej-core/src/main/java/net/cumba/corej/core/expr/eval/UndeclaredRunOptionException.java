package net.cumba.corej.core.expr.eval;

import java.io.Serial;

/**
 * A rule reads a fact only the run itself can declare, and the run declares none
 * ({@code PLAN-corej-engine-pack-l-gaps} P10b, G-511, EP-Q1 (a), owner 2026-11-07): the study's
 * collected-date convention — its local-language month names, its further collected layouts — read
 * by {@code collected_date_convention(part)}.
 *
 * <p>
 * ⭐ <b>Undeclared runs keep today's verdicts.</b> EP-Q1 (a) makes the convention a <b>run
 * option</b>, declared per study (the CLI's {@code --date-month-names} / {@code --date-layout}, the
 * REST request's {@code collectedDates}, the data browser's coreJ check dialog); a run may declare
 * none. A rule whose judgement needs the declaration therefore cannot be judged on such a run: an
 * empty answer would read as "nothing declared, so nothing is conforming" and report every
 * local-language month, or as "nothing to compare" and pass silently. Neither is a verdict. So the
 * read throws this instead, and {@code RuleRunner}'s terminal catch turns it into a rule-level
 * {@code SKIPPED} that names what the run did not declare — visible, never a silent pass (the
 * {@link UnresolvableCodelistException} precedent).
 * </p>
 *
 * <p>
 * ⚠ Not a provider signal ({@link UnusableProviderAnswerException}): no provider is consulted, so
 * the SKIP carries no {@code ProviderSkipCause} and no store wording.
 * </p>
 */
public final class UndeclaredRunOptionException extends RuntimeException
{

    @Serial
    private static final long serialVersionUID = 1L;

    /**
     * @param aFunction
     *            the read whose run option is undeclared
     * @param aReason
     *            what the run did not declare, and how a run declares it
     */
    public UndeclaredRunOptionException(String aFunction, String aReason)
    {
        super(aFunction + ": " + aReason);
    }
}
