package net.cumba.corej.core.exec;

import static net.cumba.corej.core.exec.SequenceFunctionTest.loadError;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import net.cumba.corej.core.model.Rule;
import net.cumba.datatable.IDataTable;
import org.junit.jupiter.api.Test;

/**
 * Runbook W4 KP ({@code PLAN-binding-substitutability} C6 note; coordinator W4-D3) refused a
 * positional {@code $} key of {@code is_unique_relationship} (its {@code value}) and of
 * {@code is_inconsistent_across_dataset} (its {@code key}) with the hint that a binding of column
 * names is spliced through {@code keys=[$k]} — before KP the compiler passed the {@code $} name RAW
 * as a column name and the key was dropped like an absent column. Since
 * {@code PLAN-language-retirements} P3 / P4 the positional key / value is retired outright: every
 * positional after the name — a column, a {@code $} of any content, a later slot — is the one
 * retired-parameter refusal naming {@code keys=}, and {@code keys=[$k]} splices the names the
 * binding holds.
 */
class KeyMemberShapeLoadTest
{

    private static final String P4 = "the positional value of is_unique_relationship is retired"
            + " \u2014 write is_unique_relationship(X, keys=[Y]) (same meaning)";

    private static final String P3 = "the positional key of is_inconsistent_across_dataset is"
            + " retired";

    @Test
    void aPositionalKeyIsTheRetiredParameterRefusalWhateverItHolds()
    {
        for (String call : List.of("is_unique_relationship(AETERM, $k)",
                "not is_unique_relationship(AETERM, $k)"))
        {
            for (String holds : List.of("\"AEDECOD\"", "[AEDECOD]", "upper(\"aedecod\")"))
            {
                assertEquals(P4, loadError(call, "$k", holds), call + " with $k: " + holds);
            }
        }
        assertEquals(P4, loadError("is_unique_relationship(AETERM, AEDECOD)"));
        assertEquals(P4,
                loadError("is_unique_relationship(AETERM, AEDECOD, $k)", "$k", "\"AEDECOD\""),
                "a later positional too");
        assertTrue(loadError("is_inconsistent_across_dataset(AETERM, $k)", "$k", "\"AEDECOD\"")
                .contains(P3));
        assertTrue(loadError("is_inconsistent_across_dataset(AETERM, AEDECOD, [AESEQ], $k)", "$k",
                "true").contains(P3));
    }


    @Test
    void aPositionalKeyIsRefusedInABindingAndInACheckLessRule()
    {
        assertEquals(P4,
                loadError("$b", "$k", "\"AEDECOD\"", "$b", "is_unique_relationship(AETERM, $k)"));
        Rule checkless = SequenceFunctionTest.loadBesideNeutralCheck("$k", "\"AEDECOD\"", "$b",
                "not is_unique_relationship(AETERM, $k)");
        assertEquals(P4, checkless.getLoadError());
    }


    @Test
    void keysSplicesTheBindingAsTheWrittenColumn()
    {
        IDataTable ae = WithinOrderingSpliceTest.ae();
        List<Long> written = SequenceFunctionTest.fired(ae,
                "not is_unique_relationship(AETERM, keys=[AEDECOD])");
        assertTrue(!written.isEmpty(), "premise: AETERM A maps to D1 and D2");
        assertEquals(written, SequenceFunctionTest.fired(ae,
                "not is_unique_relationship(AETERM, keys=[$k])", "$k", "\"AEDECOD\""));
        assertEquals("null", loadError("is_inconsistent_across_dataset(AETERM, keys=[AEDECOD])"));
    }
}
