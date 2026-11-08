package net.cumba.corej.core.exec;

import org.jspecify.annotations.Nullable;

/**
 * What a Define-XML states about a dataset's standard ({@code PLAN-corej-engine-pack-l-gaps} P4,
 * EG-FSC-01, EP-D5): the {@code ItemGroupDef}'s Define-XML 2.1 {@code def:IsNonStandard} /
 * {@code def:StandardOID}, read by {@code ds_is_nonstandard([name,] "DEFINE")}.
 *
 * <p>
 * Only {@link #NON_STANDARD} and {@link #STANDARD} are answers. {@link #UNDECLARED} is the
 * accessor's missing (the define does not know the dataset, as for every DEFINE accessor); every
 * other value SKIPs the rule with its reason, because no answer would be a plausible wrong value
 * (G-503, fail-closed): a Define-XML 2.0 states no standard reference for any dataset, and reading
 * it as "standard" would make a rule over custom domains silently pass.
 * </p>
 */
public enum DefineStandardReference
{

    /** {@code def:IsNonStandard="Yes"}: the dataset follows no declared standard. */
    NON_STANDARD,

    /**
     * {@code def:StandardOID} without {@code def:IsNonStandard}: the dataset names its standard.
     */
    STANDARD,

    /** The define does not declare the dataset. */
    UNDECLARED,

    /**
     * The define declares no {@code def:Standards} — structurally the Define-XML 2.0 shape (the
     * element and both attributes exist only from 2.1), so no dataset states a standard reference.
     */
    NO_STANDARDS,

    /**
     * A define with {@code def:Standards} whose {@code ItemGroupDef} states neither attribute (a
     * define defect, Define-XML 2.1 rule 122's business): standard and non-standard cannot be told
     * apart.
     */
    UNSTATED,

    /** The provider reads no Define-XML standard reference (the interface default). */
    NOT_SERVED;

    /**
     * Why the read cannot answer for {@code dataset}, or {@code null} when it answers (an answer or
     * the missing of an undeclared dataset).
     *
     * @param dataset
     *            the dataset the read asked about
     * @return the SKIP reason, or {@code null}
     */
    public @Nullable String unanswerableReason(String dataset)
    {
        return switch (this)
        {
        case NON_STANDARD, STANDARD, UNDECLARED -> null;
        case NO_STANDARDS -> "the Define-XML declares no def:Standards (the Define-XML 2.0 shape),"
                + " so no dataset states def:IsNonStandard / def:StandardOID";
        case UNSTATED -> "the Define-XML ItemGroupDef of " + dataset
                + " states neither def:IsNonStandard nor def:StandardOID";
        case NOT_SERVED -> "the Define-XML provider of this run reads no def:IsNonStandard /"
                + " def:StandardOID";
        };
    }
}
