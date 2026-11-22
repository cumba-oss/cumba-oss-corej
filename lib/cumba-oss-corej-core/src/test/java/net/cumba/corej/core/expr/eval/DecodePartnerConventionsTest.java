package net.cumba.corej.core.expr.eval;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * EDP-T1 ({@code PLAN-engine-gap-vlm-decode-partner-pairs}) — the closed table of decode pairs the
 * plain suffix cannot tell: every row by its IG names, the index carried, letter case ignored, and
 * the names no row matches answered with the empty list.
 */
class DecodePartnerConventionsTest
{

    /** Every row with exactly one partner: the code variable and the partner it names. */
    @ParameterizedTest
    @CsvSource(
    {
            // the four ADaMIG (C) secondaries (§3.1.1 item 6)
            "AVAL, AVALC", "BASE, BASEC", "APERIOD, APERIODC", "ASPER, ASPERC",
            // the tabulation pairs (SE, SUPP--)
            "ETCD, ELEMENT", "QNAM, QLABEL",
            // the BDS shortened names (item 7), the index carried and never re-numbered
            "AVALCA3N, AVALCAT3", "AVALCA1N, AVALCAT1", "BASECA2N, BASECAT2", "PCHGCA4N, PCHGCAT4",
            "BCHGCA5N, BCHGCAT5", "PBCHGC6N, PBCHGCA6", "MCRIT7MN, MCRIT7ML", "AVALCA12N, AVALCAT12"
    })
    void aRowNamesItsPartner(String code, String partner)
    {
        assertEquals(List.of(partner), DecodePartnerConventions.partnersOf(code));
    }


    /**
     * The two-digit index spellings the catalog infers for COREJ-ADAM-0250 (BDS.md, G13.1): each
     * character partner form, in the order that rule's Check names them.
     */
    @Test
    void theTwoDigitSpellingsNameEveryPartnerFormInOrder()
    {
        assertEquals(List.of("AVALCAT10", "AVALCA10", "AVALC10"),
                DecodePartnerConventions.partnersOf("AVALC10N"));
        assertEquals(List.of("BASECAT11", "BASECA11", "BASEC11"),
                DecodePartnerConventions.partnersOf("BASEC11N"));
        assertEquals(List.of("CHGCAT12", "CHGCA12"),
                DecodePartnerConventions.partnersOf("CHGCA12N"));
        assertEquals(List.of("PCHGCAT13", "PCHGCA13", "PCHGC13"),
                DecodePartnerConventions.partnersOf("PCHGC13N"));
        assertEquals(List.of("BCHGCAT14", "BCHGCA14", "BCHGC14"),
                DecodePartnerConventions.partnersOf("BCHGC14N"));
        assertEquals(List.of("PBCHGCA15", "PBCHGC15", "PBCHG15"),
                DecodePartnerConventions.partnersOf("PBCHG15N"));
        assertEquals(List.of("MCRIT99ML", "MCRI99ML"),
                DecodePartnerConventions.partnersOf("MCRI99MN"));
    }


    /** Letter case is ignored on the way in; the partner is answered in the CDISC spelling. */
    @Test
    void letterCaseIsIgnored()
    {
        assertEquals(List.of("AVALC"), DecodePartnerConventions.partnersOf("aval"));
        assertEquals(List.of("AVALCAT2"), DecodePartnerConventions.partnersOf("avalCa2n"));
        assertEquals(List.of("ELEMENT"), DecodePartnerConventions.partnersOf("Etcd"));
    }


    /**
     * Names no row matches have no conventional partner: suffix pairs (the suffix step's business),
     * no general X→XC rule ({@code TRTPN}, {@code LBSTRESN}), the numeric flags (EDP-D3, RV-EG7
     * HIGH-1: {@code CRIT1FN}, {@code ABLFN}), an index that is not one ({@code AVALCA0N},
     * {@code AVALCAXN}), a one-digit index on a two-digit-only spelling ({@code AVALC1N},
     * {@code CHGCA1N}), a three-digit index, and a name that only contains a row's name.
     */
    @ParameterizedTest
    @ValueSource(strings =
    {
            "TRTPN", "LBSTRESN", "CRIT1FN", "ABLFN", "PARAMCD", "VISITNUM", "AVALCA0N", "AVALCAXN",
            "AVALC1N", "CHGCA1N", "AVALCA100N", "MCRI5MN", "XAVAL", "AVALX", "QNAMX", "AVALC",
            "ELEMENT", ""
    })
    void aNameNoRowMatchesHasNoPartner(String code)
    {
        assertEquals(List.of(), DecodePartnerConventions.partnersOf(code));
    }
}
