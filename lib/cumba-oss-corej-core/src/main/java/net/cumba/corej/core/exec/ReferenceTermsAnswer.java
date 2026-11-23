package net.cumba.corej.core.exec;

import java.util.List;
import java.util.Objects;

/**
 * The answer of {@link MetadataProvider#getReferenceTerms} (PLAN-feature-store-iso3166-countries
 * ISO-D7 / ISO-D8): the codes of one reference list the metadata store ships, or — when none can be
 * served — the reason the rule SKIPs with, naming what to do (re-seed, upgrade). Never
 * {@code null}; {@link #codes()} is empty exactly when {@link #reason()} is set.
 *
 * <p>
 * One answer carries both, the {@link CodetableAnswer} precedent (ENG-D23): the SKIP names its
 * cause, and a decorator forwards ONE method.
 * </p>
 *
 * @param codes
 *            the list's codes, sorted; empty when unservable
 * @param reason
 *            why nothing is served; empty when served
 */
public record ReferenceTermsAnswer(List<String> codes, String reason)
{

    /** The default answer of a provider without a metadata store (never re-seedable). */
    public static final ReferenceTermsAnswer NO_STORE = new ReferenceTermsAnswer(List.of(),
            "no metadata store is bound to this run, so no reference list can be served");

    /** Copies the codes; one of the two is set. */
    public ReferenceTermsAnswer
    {
        codes = List.copyOf(Objects.requireNonNull(codes, "codes"));
        Objects.requireNonNull(reason, "reason");
        if (codes.isEmpty() == reason.isEmpty())
        {
            throw new IllegalArgumentException("exactly one of codes and reason is set");
        }
    }


    /**
     * The codes of a served list.
     *
     * @param aCodes
     *            the codes, at least one
     * @return the answer
     */
    public static ReferenceTermsAnswer served(List<String> aCodes)
    {
        return new ReferenceTermsAnswer(aCodes, "");
    }


    /**
     * An unservable answer.
     *
     * @param aReason
     *            why, naming the remedy
     * @return the answer
     */
    public static ReferenceTermsAnswer unservable(String aReason)
    {
        return new ReferenceTermsAnswer(List.of(), aReason);
    }


    /**
     * Whether codes are served.
     *
     * @return {@code true} when {@link #codes()} is not empty
     */
    public boolean isServed()
    {
        return !codes.isEmpty();
    }
}
