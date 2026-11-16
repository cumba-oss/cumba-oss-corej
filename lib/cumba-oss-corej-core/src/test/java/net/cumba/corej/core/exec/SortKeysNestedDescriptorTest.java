package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.util.List;
import net.cumba.corej.core.RulePackageLoader;
import net.cumba.corej.core.model.Rule;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/**
 * SPEC (sort keys): a key is {@code asc(COL)}, {@code desc(COL)} or a bare column — a descriptor
 * wraps one written column or {@code num(COL)}, never another descriptor. A nested descriptor is a
 * load error in the bare {@code by=} form and in the list form alike (red before PF-cumba-corej
 * round 3: both loaded, except the list form holding a {@code num()}, which stage A refused).
 */
class SortKeysNestedDescriptorTest
{

    private static @Nullable String loadError(String aCheck) throws IOException
    {
        String json = "{\"rules\":{\"R\":{\"Core\":{\"Id\":\"R\"},\"Sensitivity\":\"Record\","
                + "\"Check\":{\"expression\":\"" + aCheck.replace("\"", "\\\"")
                + "\"},\"Outcome\":{\"Message\":\"m\"}}}}";
        Rule rule = RulePackageLoader.loadFromString(json).getRules().get("R");
        assertNotNull(rule);
        return rule.getLoadError();
    }


    @Test
    void aNestedDescriptorIsRefusedInEitherSlotForm() throws IOException
    {
        for (String by : List.of("asc(asc(X))", "[asc(asc(X))]", "desc(asc(X))",
                "asc(asc(num(upper(X))))", "[asc(asc(num(upper(X))))]"))
        {
            String error = loadError("not is_sorted_by(ORD, by=" + by + ", within=USUBJID)");
            assertNotNull(error, by);
            assertTrue(error.contains("must be a column, num(COL), asc(COL) or desc(COL)")
                    || error.contains("takes one written column"), () -> by + ": " + error);
        }
        assertNull(loadError("not is_sorted_by(ORD, by=[asc(X), desc(num(Y))], within=USUBJID)"),
                "control: one descriptor around a column or num(COL) loads");
    }
}
