package net.cumba.corej.core.model;

import lombok.Value;

/**
 * The {@code not} combinator of a {@code Check} tree: holds when its one sub-condition does not.
 * Immutable.
 */
@Value
public class CheckConditionNot implements CheckCondition
{

    CheckCondition condition;

}
