package net.cumba.corej.core.model;

import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import com.fasterxml.jackson.databind.annotation.JsonSerialize;

/**
 * A rule's {@code Check} tree: an expression leaf ({@link CheckConditionExpression}) or the
 * {@code all} / {@code any} / {@code not} combinators over sub-trees. Read and written by
 * {@link CheckConditionDeserializer} / {@link CheckConditionSerializer}.
 */
@JsonDeserialize(using = CheckConditionDeserializer.class)
@JsonSerialize(using = CheckConditionSerializer.class)
public sealed interface CheckCondition
        permits
        CheckConditionAll,
        CheckConditionAny,
        CheckConditionNot,
        CheckConditionExpression
{

}
