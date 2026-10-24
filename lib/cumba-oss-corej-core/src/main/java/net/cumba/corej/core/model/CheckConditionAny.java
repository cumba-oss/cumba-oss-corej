package net.cumba.corej.core.model;

import java.util.List;

import lombok.NonNull;
import lombok.Value;

/**
 * The {@code any} combinator of a {@code Check} tree: holds when at least one sub-condition holds.
 * Immutable.
 */
@Value
public class CheckConditionAny implements CheckCondition
{

    @NonNull
    List<CheckCondition> conditions;

}
