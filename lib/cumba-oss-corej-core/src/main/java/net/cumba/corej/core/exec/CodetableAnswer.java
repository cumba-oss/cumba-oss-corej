package net.cumba.corej.core.exec;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * The answer of {@link MetadataProvider#getCodetableTerms}
 * ({@code PLAN-corej-engine-sdtm-increment-gaps} G-350, ENG-D16 / ENG-D23): <b>one answer per
 * (rule, dataset)</b>, never a provider call per row. Sealed, so every consumer handles both
 * states; never {@code null}.
 */
public sealed interface CodetableAnswer
{

    /**
     * ENG-D23 arm 1's reason: the store holds no codetable part (the report header reads it, V3).
     */
    String NOT_SEEDED = "no codetables are seeded: put the CDISC codetable files in a folder and"
            + " re-seed with it";

    /** ENG-D23 arm 2's reason: an older reader wrote the part (V3). */
    String OUTDATED = "the codetables were read by an older build: re-seed with the codetables"
            + " folder";

    /** ENG-D23 arm 3's reason, before the codetable id: the part holds no edition of it (V3). */
    String NO_EDITION = "the metadata store holds no edition of codetable ";

    /** The default answer of a provider that has no codetable lookup. */
    CodetableAnswer NO_LOOKUP = new Unservable("this metadata provider serves no codetables");

    /**
     * The terms the codetable pairs with each key tuple, for the requested role, in the edition in
     * force. A tuple the map does not hold answers the empty list (no pairing, only other-role or
     * extensible pairings, ENG-D16).
     *
     * @param termsByKeyTuple
     *            key tuple (in the rule's {@code key=} order) to its terms, order-preserving and
     *            de-duplicated; immutable
     */
    record Pairings(Map<List<String>, List<String>> termsByKeyTuple) implements CodetableAnswer
    {

        /** Copies the map (and its lists) immutably. */
        public Pairings
        {
            Objects.requireNonNull(termsByKeyTuple, "termsByKeyTuple");
            Map<List<String>, List<String>> copy = new LinkedHashMap<>();
            termsByKeyTuple.forEach((k, v) -> copy.put(List.copyOf(k), List.copyOf(v)));
            termsByKeyTuple = Collections.unmodifiableMap(copy);
        }


        /**
         * The terms of one key tuple.
         *
         * @param aKeyTuple
         *            the row's key values, in the rule's {@code key=} order
         * @return its terms; empty when the codetable pairs the tuple with nothing answerable
         */
        public List<String> termsOf(List<String> aKeyTuple)
        {
            return termsByKeyTuple.getOrDefault(aKeyTuple, List.of());
        }
    }


    /**
     * The codetable cannot be served for this (rule, dataset): the rule is SKIPPED with
     * {@code reason} (ENG-D23 arms 1–6).
     *
     * @param reason
     *            the arm's reason, as the report prints it
     */
    record Unservable(String reason) implements CodetableAnswer
    {

        /** Refuses a {@code null} or blank reason: a SKIP always names why. */
        public Unservable
        {
            Objects.requireNonNull(reason, "reason");
            if (reason.isBlank())
            {
                throw new IllegalArgumentException("a codetable SKIP names its reason");
            }
        }
    }
}
