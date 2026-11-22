package net.cumba.corej.core.expr.eval;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.List;
import net.cumba.datatable.DataTableMeta;
import net.cumba.datatable.testkit.SyntheticDataTable;
import org.junit.jupiter.api.Test;

/**
 * Fix #123's decode-partner resolution ({@code ExprCompiler.resolvePartner}) matches column names
 * ignoring letter case (owner ruling 2026-09-28, {@code PLAN-case-insensitive-templates}, register
 * {@code CIT §1}) and names the partner in the dataset's own spelling. Mockito-free: the column set
 * is a real {@link SyntheticDataTable}'s metadata.
 */
class ResolvePartnerCaseTest
{

    private static DataTableMeta columns(String... names)
    {
        return new SyntheticDataTable("ADSL", List.of(names), new String[]
        {
                "x"
        }, 1).getMetaData();
    }


    /**
     * The suffix step on a lowercase cursor: {@code trtpn} proposes {@code trtp}. Compared
     * case-sensitively no suffix matched and the metadata-less fallback found nothing.
     */
    @Test
    void theSuffixStepProposesAPartnerForALowercaseCodeVariable()
    {
        assertEquals("trtp", ExprCompiler.resolvePartner("trtpn", columns("trtp", "trtpn", "trta"),
                _ -> ExprCompiler.PartnerVerdict.UNKNOWN));
    }


    /** An upper-case cursor over lowercase data resolves to the dataset's spelling. */
    @Test
    void thePartnerIsNamedInTheDatasetsSpelling()
    {
        assertEquals("trtp", ExprCompiler.resolvePartner("TRTPN", columns("trtp", "trtpn"),
                _ -> ExprCompiler.PartnerVerdict.UNKNOWN));
    }


    /**
     * The unique-match fallback excludes the cursor itself in any case: with {@code spcode}
     * excluded, {@code splabel} is the one confirmed candidate. Compared case-sensitively
     * {@code spcode} was a second candidate for the cursor {@code SPCODE} and the ambiguity
     * answered {@code null}. (Until P41 this claim was held by {@code ETCD} → {@code ELEMENT},
     * which the conventions step now resolves before the fallback; {@code SPCODE} is in no table
     * row and has no suffix.)
     */
    @Test
    void theFallbackExcludesTheCursorIgnoringCase()
    {
        assertEquals("splabel", ExprCompiler.resolvePartner("SPCODE", columns("spcode", "splabel"),
                _ -> ExprCompiler.PartnerVerdict.CONFIRMED));
    }


    /**
     * EDP-T2 — the regression pin that no pair the suffix step resolves moves: the suffix candidate
     * wins whenever it is a column, before the conventions step is asked.
     */
    @Test
    void theSuffixStepStillAnswersFirst()
    {
        assertEquals("TRTP", ExprCompiler.resolvePartner("TRTPN", columns("TRTP", "TRTPN", "TRTA"),
                _ -> ExprCompiler.PartnerVerdict.UNKNOWN));
        assertEquals("PARAM", ExprCompiler.resolvePartner("PARAMCD", columns("PARAM", "PARAMCD"),
                _ -> ExprCompiler.PartnerVerdict.UNKNOWN));
        assertEquals("VISIT", ExprCompiler.resolvePartner("VISITNUM", columns("VISIT", "VISITNUM"),
                _ -> ExprCompiler.PartnerVerdict.UNKNOWN));
    }


    /**
     * EDP-T2 — the conventions step answers when no suffix stem is a column, with no metadata
     * evidence (every verdict {@code UNKNOWN}, as {@code vlm_decode_matches} asks), and names the
     * partner in the dataset's spelling. Red first: {@code AVAL} resolved to {@code null}.
     */
    @Test
    void theConventionsStepPairsWhatNoSuffixTells()
    {
        assertEquals("avalc", ExprCompiler.resolvePartner("AVAL",
                columns("aval", "avalc", "paramcd"), _ -> ExprCompiler.PartnerVerdict.UNKNOWN));
        assertEquals("ELEMENT", ExprCompiler.resolvePartner("ETCD", columns("ETCD", "ELEMENT"),
                _ -> ExprCompiler.PartnerVerdict.UNKNOWN));
        assertEquals("AVALCAT2",
                ExprCompiler.resolvePartner("AVALCA2N", columns("AVALCA2N", "AVALCAT1", "AVALCAT2"),
                        _ -> ExprCompiler.PartnerVerdict.UNKNOWN));
        // two-digit: the first named form that is a column
        assertEquals("AVALCA10", ExprCompiler.resolvePartner("AVALC10N",
                columns("AVALC10N", "AVALCA10"), _ -> ExprCompiler.PartnerVerdict.UNKNOWN));
    }


    /**
     * EDP-T2 — a table partner that is not a column proposes nothing; the fallback then decides.
     */
    @Test
    void anAbsentConventionPartnerProposesNothing()
    {
        assertNull(ExprCompiler.resolvePartner("AVAL", columns("AVAL", "PARAMCD"),
                _ -> ExprCompiler.PartnerVerdict.UNKNOWN));
    }


    /**
     * EDP-T2 — a REJECTED convention candidate falls through to the unique-match fallback, which
     * accepts the one confirmed column.
     */
    @Test
    void aRejectedConventionCandidateFallsThroughToTheFallback()
    {
        assertEquals("ETDESC",
                ExprCompiler.resolvePartner("ETCD", columns("ETCD", "ELEMENT", "ETDESC"),
                        c -> "ELEMENT".equals(c) ? ExprCompiler.PartnerVerdict.REJECTED
                                : "ETDESC".equals(c) ? ExprCompiler.PartnerVerdict.CONFIRMED
                                        : ExprCompiler.PartnerVerdict.UNKNOWN));
    }


    /**
     * EDP-T2 / EDP-D3 (RV-EG7 HIGH-1) — {@code CRIT1FN} with {@code CRIT1FL} present and every
     * verdict {@code UNKNOWN} has no partner: the numeric flag is not paired by name.
     */
    @Test
    void aNumericFlagHasNoPartnerByName()
    {
        assertNull(ExprCompiler.resolvePartner("CRIT1FN", columns("CRIT1FN", "CRIT1FL"),
                _ -> ExprCompiler.PartnerVerdict.UNKNOWN));
    }
}
