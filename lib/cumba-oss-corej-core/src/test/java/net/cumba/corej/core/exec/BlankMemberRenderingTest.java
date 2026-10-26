package net.cumba.corej.core.exec;

import static net.cumba.corej.core.exec.QualifiedNameFixture.exactInventory;
import static net.cumba.corej.core.exec.QualifiedNameFixture.executed;
import static net.cumba.corej.core.exec.QualifiedNameFixture.loadClean;
import static net.cumba.corej.core.exec.QualifiedNameFixture.values;
import static org.junit.jupiter.api.Assertions.assertEquals;

import net.cumba.corej.core.model.Rule;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.testkit.MockTable;
import org.junit.jupiter.api.Test;

/**
 * Review RB4 M1 (TAKEN): a collection rendered into a finding value shows a blank member as
 * {@code ""} — VS2 made {@code distinct} keep it, so {@code [""]} is a one-member set, and it
 * printed as {@code []}, the empty set, while {@code count()} said 1 (FDA/PMDA-SD0006's
 * {@code $blfl}, VS-Q2's absent column). Red-first: at {@code ad2ddcaf} both values below read
 * {@code []} and {@code [, A]}.
 */
class BlankMemberRenderingTest
{

    private static String reported(String binding)
    {
        Rule rule = loadClean(
                "{\"rules\":{\"R\":{\"Core\":{\"Id\":\"R\"},\"Sensitivity\":\"Record\","
                        + "\"Bindings\":[{\"name\":\"$s\",\"expression\":\"" + binding + "\"}],"
                        + "\"Check\":{\"expression\":\"K == \\\"k1\\\"\"},"
                        + "\"Outcome\":{\"Message\":\"m\",\"Output_Variables\":[\"K\",\"$s\"]}}}}",
                false);
        IDataTable t = MockTable.of().name("P").col("K", "k1", "k2").col("B", "", "A").build();
        return values(executed(rule, t, exactInventory(t))).get(0).get("$s");
    }


    @Test
    void aBlankMemberIsShownAsTheEmptyText()
    {
        assertEquals("[\"\"]", reported("distinct(ABSENT)"),
                "an absent column's one member, VS-Q2 (b)");
        assertEquals("[\"\", A]", reported("distinct(B)"), "a blank member beside a present one");
    }
}
