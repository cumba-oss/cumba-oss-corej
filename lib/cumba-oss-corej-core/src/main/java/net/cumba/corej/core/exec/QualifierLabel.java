package net.cumba.corej.core.exec;

import java.util.Objects;

/**
 * The three-state answer of {@link MetadataProvider#getModelQualifierLabel}
 * ({@code PLAN-corej-engine-sdtm-increment-gaps} G-400, review L5): a {@link Label}, a fragment
 * that is {@link NotAQualifier not a qualifier} the FA domain may borrow (or whose two class roots
 * disagree), or a library that cannot {@link Unservable serve} the question. Sealed, so every
 * consumer handles all three; never {@code null}.
 */
public sealed interface QualifierLabel
{

    /** The shared not-a-qualifier answer. */
    QualifierLabel NOT_A_QUALIFIER = new NotAQualifier();

    /** The shared cannot-serve answer. */
    QualifierLabel UNSERVABLE = new Unservable();

    /**
     * The model's label of the qualifier.
     *
     * @param text
     *            the label, non-blank
     */
    record Label(String text) implements QualifierLabel
    {

        /** Refuses a {@code null} or blank label: a blank one is no label (never-null doctrine). */
        public Label
        {
            Objects.requireNonNull(text, "text");
            if (text.isBlank())
            {
                throw new IllegalArgumentException("a qualifier label is never blank");
            }
        }
    }


    /**
     * The fragment names no Events / Interventions qualifier the FA domain may borrow, or its two
     * class roots carry different labels (ENG-D7).
     */
    record NotAQualifier() implements QualifierLabel
    {
    }


    /** No model product is bound, or the provider has no lookup: the rule SKIPs (ENG-D8). */
    record Unservable() implements QualifierLabel
    {
    }
}
