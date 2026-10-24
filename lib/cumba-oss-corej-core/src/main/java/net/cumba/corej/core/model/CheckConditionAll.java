package net.cumba.corej.core.model;

import java.util.List;

import lombok.NonNull;
import lombok.Value;

/**
 * The {@code all} combinator of a {@code Check} tree: holds when every sub-condition holds.
 * Immutable.
 */
@Value
public class CheckConditionAll implements CheckCondition
{

    @NonNull
    List<CheckCondition> conditions;

}
