package net.cumba.corej.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.util.List;
import net.cumba.corej.core.model.Rule;
import org.junit.jupiter.api.Test;

/**
 * {@code PLAN-in-cell-member-exact-value} T2 fold M2: {@link TupleJoinTokenLint}'s load WARNING — a
 * tuple position comparing a bare numeric {@code --SEQ} with the character {@code IDVARVAL} join
 * token, a membership that since CM-1 (b′) never holds. The rule still loads and runs.
 */
class TupleJoinTokenLintTest
{

    private static final String SUPP_KEYS = "distinct([USUBJID, IDVARVAL], domain=\\\"SUPPAE\\\","
            + " filter=(QNAM == \\\"AESOSP\\\"))";

    private static Rule load(String binding, String check) throws IOException
    {
        String json = "{\"rules\":{\"T\":{\"Core\":{\"Id\":\"T-TJ\"},\"Scope\":{\"Domains\":"
                + "{\"Include\":[\"AE\"]}},\"Bindings\":[{\"name\":\"$keys\",\"expression\":\""
                + binding + "\"}],\"Check\":{\"expression\":\"" + check + "\"},"
                + "\"Outcome\":{\"Message\":\"m\",\"Output_Variables\":[\"USUBJID\"]}}}}";
        Rule rule = RulePackageLoader.loadFromString(json).getRules().get("T");
        assertNull(rule.getLoadError(), rule.getLoadError());
        return rule;
    }


    @Test
    void aBareSeqFacingIdvarvalWarnsAndNamesTheConversion() throws IOException
    {
        List<String> warnings = load(SUPP_KEYS, "tuple(USUBJID, AESEQ) not in $keys")
                .getLoadWarnings();
        assertEquals(1, warnings.size(), warnings.toString());
        assertTrue(warnings.get(0).contains("[T-TJ]") && warnings.get(0).contains("AESEQ")
                && warnings.get(0).contains("str(AESEQ)"), warnings.get(0));
        assertEquals(1,
                load(SUPP_KEYS,
                        "tuple(USUBJID, AESEQ) in distinct([USUBJID, IDVARVAL],"
                                + " domain=\\\"SUPPAE\\\") or tuple(USUBJID, str(AESEQ)) in $keys")
                                        .getLoadWarnings().size(),
                "an inline right side too");
    }


    @Test
    void theConversionACharacterIdentifierAndAnotherColumnDoNotWarn() throws IOException
    {
        assertEquals(List.of(),
                load(SUPP_KEYS, "tuple(USUBJID, str(AESEQ)) not in $keys").getLoadWarnings(),
                "str(--SEQ) is the remedy");
        assertEquals(List.of(),
                load(SUPP_KEYS, "tuple(USUBJID, AEGRPID) not in $keys").getLoadWarnings(),
                "a character IDVAR value (--GRPID) meets the token");
        assertEquals(List.of(),
                load("distinct([USUBJID, QNAM], domain=\\\"SUPPAE\\\")",
                        "tuple(USUBJID, AESEQ) not in $keys").getLoadWarnings(),
                "the --SEQ faces no join token");
    }
}
