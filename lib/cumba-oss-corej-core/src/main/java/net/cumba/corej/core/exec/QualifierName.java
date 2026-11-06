package net.cumba.corej.core.exec;

import java.util.Objects;

/**
 * The three-state answer of {@link MetadataProvider#getModelQualifierName}
 * ({@code PLAN-engine-model-qualifier-fragment} G-414, FQ-D7) — the reverse of
 * {@link QualifierLabel}: the {@link Name} of the one Events or Interventions qualifier whose SDTM
 * model label a value is, a value that is {@link NotAQualifierLabel not such a label}, or a library
 * that cannot {@link Unservable serve} the question. Sealed, so every consumer handles all three;
 * never {@code null}.
 *
 * <ul>
 * <li>A label carried by <b>two or more</b> different qualifiers names none of them
 * ({@link NotAQualifierLabel}, FQ-D3): the record's claim cannot be decided against one name. No
 * model the metadata store holds has such a label today; the arm is a contract.</li>
 * <li>A <b>two-class</b> qualifier ({@code DECOD}, {@code LOC}, {@code MODIFY}; {@code PRESP} at
 * SDTMIG 3.3) answers for <b>each</b> of its class labels, because each names that one qualifier —
 * while its forward answer, {@link QualifierLabel.NotAQualifier}, has no one label to give.</li>
 * <li>The Topic variables {@code --TERM} / {@code --TRT} are no qualifiers (FQ-D16): their labels
 * are {@link NotAQualifierLabel}.</li>
 * </ul>
 */
public sealed interface QualifierName
{

    /** The shared not-a-qualifier-label answer. */
    QualifierName NOT_A_QUALIFIER_LABEL = new NotAQualifierLabel();

    /** The shared cannot-serve answer. */
    QualifierName UNSERVABLE = new Unservable();

    /**
     * The model's name of the qualifier, without its {@code --} prefix.
     *
     * @param name
     *            the name, non-blank (e.g. {@code SEV})
     */
    record Name(String name) implements QualifierName
    {

        /** Refuses a {@code null} or blank name: a blank one is no name (never-null doctrine). */
        public Name
        {
            Objects.requireNonNull(name, "name");
            if (name.isBlank())
            {
                throw new IllegalArgumentException("a qualifier name is never blank");
            }
        }
    }


    /**
     * The value is the label of no Events / Interventions qualifier the FA domain may borrow, or of
     * two or more different ones (FQ-D3).
     */
    record NotAQualifierLabel() implements QualifierName
    {
    }


    /** No model product is bound, or the provider has no lookup: the rule SKIPs (ENG-D8). */
    record Unservable() implements QualifierName
    {
    }
}
