package net.cumba.corej.core.model;

import java.util.List;

/**
 * A {@code Grouping:} block over a key list — the one rule-level grouping shape since the flat
 * {@code Grouping_Variables:} key is retired ({@code PLAN-language-retirements} R1).
 */
public final class TestGrouping
{

    private TestGrouping()
    {
    }


    /**
     * The block {@code Grouping: {Variables: variables}}.
     *
     * @param variables
     *            the grouping key
     * @return the block
     */
    public static GroupingSpec of(List<String> variables)
    {
        GroupingSpec spec = new GroupingSpec();
        spec.setVariables(variables);
        return spec;
    }
}
