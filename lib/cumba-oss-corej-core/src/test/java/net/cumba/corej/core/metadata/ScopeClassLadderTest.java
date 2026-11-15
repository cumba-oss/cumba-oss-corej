package net.cumba.corej.core.metadata;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.text.MessageFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.logging.Level;
import net.cumba.corej.core.exec.DatasetResolver;
import net.cumba.corej.core.exec.MetadataProvider;
import net.cumba.corej.core.exec.RealTables;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.testkit.LoggerCapture;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/**
 * Runbook W2 AP (§3 table B; W2-D4): an Associated Persons dataset inherits its class from the
 * parent domain the AP suffix names, and the parent is resolved the way every other dataset NAME is
 * — a split parent ({@code LB1} + {@code LB2}, each {@code DOMAIN = LB}) is its union, a lower-case
 * member ({@code lb}) answers for {@code LB} — instead of the exact {@code resolver.resolve} that
 * saw neither. A split parent whose members cannot be unioned never throws (W2-D4).
 *
 * <p>
 * {@code G-610} (PLAN-corej-engine-coverage-gaps EG-D1, EG-C2, 2026-11-14): a parent that is not in
 * the study, or a split one whose members cannot be unioned, is classified by its <b>code</b> — the
 * provider's code-keyed tiers (the IG view, the product walk, the curated map) and, for a sponsor
 * parent, the sniffer over the AP dataset's own columns with the parent code as prefix — instead of
 * leaving the class undetermined. A parent in the study is classified by its own columns, as
 * before.
 * </p>
 */
class ScopeClassLadderTest
{

    private static final MetadataProvider PROVIDER = CustomDomainWalkFixture.igViewProvider();

    private static IDataTable aplb()
    {
        return RealTables.of("APLB").str("STUDYID", "S1").str("DOMAIN", "APLB").str("USUBJID", "U1")
                .str("APID", "P1").build();
    }


    private static String classOfAplb(DatasetResolver.WithInventory study)
    {
        IDataTable ap = aplb();
        return ScopeClassLadder.classOf(PROVIDER, "APLB", "APLB", ap, study);
    }


    @Test
    void anApDatasetInheritsTheClassOfAnUnsplitParent()
    {
        // the baseline the other cases are measured against
        IDataTable lb = RealTables.of("LB").str("STUDYID", "S1").str("DOMAIN", "LB")
                .str("USUBJID", "U1").str("LBTESTCD", "GLUC").build();
        assertEquals("Findings", classOfAplb(RealTables.inventoryOf(aplb(), lb)));
    }


    @Test
    void anApDatasetInheritsTheClassOfASplitParent()
    {
        IDataTable lb1 = RealTables.of("LB1").str("STUDYID", "S1").str("DOMAIN", "LB")
                .str("USUBJID", "U1").str("LBTESTCD", "GLUC").build();
        IDataTable lb2 = RealTables.of("LB2").str("STUDYID", "S1").str("DOMAIN", "LB")
                .str("USUBJID", "U2").str("LBTESTCD", "ALB").build();
        assertEquals("Findings", classOfAplb(RealTables.inventoryOf(aplb(), lb1, lb2)),
                "the parent LB is the union of LB1 and LB2");
    }


    @Test
    void anApDatasetInheritsTheClassOfALowerCaseParent()
    {
        // a lower-case DOMAIN cell ("aplb") names the parent "lb"; the resolver registers the
        // product's upper-case names and looks them up exactly, as production's does
        IDataTable ap = RealTables.of("APLB").str("STUDYID", "S1").str("DOMAIN", "aplb")
                .str("USUBJID", "U1").str("APID", "P1").build();
        IDataTable lb = RealTables.of("LB").str("STUDYID", "S1").str("DOMAIN", "LB")
                .str("USUBJID", "U1").str("LBTESTCD", "GLUC").build();
        Map<String, IDataTable> byName = new LinkedHashMap<>();
        byName.put("APLB", ap);
        byName.put("LB", lb);
        DatasetResolver.WithInventory exact = new DatasetResolver.WithInventory()
        {

            @Override
            public @Nullable IDataTable resolve(String aName)
            {
                return byName.get(aName);
            }


            @Override
            public Set<String> availableDatasets()
            {
                return byName.keySet();
            }
        };
        assertEquals("Findings", ScopeClassLadder.classOf(PROVIDER, "APLB", "aplb", ap, exact),
                "dataset names match ignoring case (owner 2026-09-28)");
    }


    /**
     * EG-C2 (CL-EG L3): LBSEQ is a number in LB1 and text in LB2, so the union is Invalid (ruling
     * 1). The no-throw half of W2-D4 holds; the parent is classified by its code exactly like an
     * absent one — the IG view's LB — where the class used to stay undetermined.
     */
    @Test
    void aSplitParentThatCannotBeUnionedIsClassifiedByItsCodeWithoutThrowing()
    {
        IDataTable lb1 = RealTables.of("LB1").str("STUDYID", "S1").str("DOMAIN", "LB")
                .str("USUBJID", "U1").str("LBTESTCD", "GLUC").lng("LBSEQ", 1L).build();
        IDataTable lb2 = RealTables.of("LB2").str("STUDYID", "S1").str("DOMAIN", "LB")
                .str("USUBJID", "U2").str("LBTESTCD", "ALB").str("LBSEQ", "x").build();
        DatasetResolver.WithInventory study = RealTables.inventoryOf(aplb(), lb1, lb2);
        String className = assertDoesNotThrow(() -> classOfAplb(study),
                "an un-unionable parent must not abort the dataset (W2-D4)");
        assertEquals("Findings", className, "the code LB, as for an absent parent");
    }


    /**
     * An AP dataset whose parent domain is not in the study is classified by the parent's code (the
     * IG view's LB here), and the DEBUG trace names the dataset and the parent it looked for (Pack
     * CJ-2 W4) and says the code classifies it. The FORMATTED line is asserted, not the raw
     * pattern: a lone apostrophe in a MessageFormat pattern is swallowed ("the parents code"), and
     * only the formatted text shows it.
     */
    @Test
    void anApDatasetWhoseParentIsAbsentIsClassifiedByItsCodeAndSaysWhich()
    {
        DatasetResolver.WithInventory study = RealTables.inventoryOf(aplb());
        try (LoggerCapture log = LoggerCapture.attach(ScopeClassLadder.class.getName()))
        {
            assertEquals("Findings", classOfAplb(study), "no LB in the study: the code LB");
            int at = log.indexOfMessageContaining("parent domain");
            assertTrue(at >= 0, log.messages().toString());
            assertEquals(
                    "AP dataset APLB: parent domain LB not in study (or a split that cannot"
                            + " be unioned); classifying by the parent's code",
                    MessageFormat.format(log.messages().get(at), log.parametersOf(at)));
            assertEquals(Level.FINE, log.records().get(at).getLevel(), "System.Logger DEBUG");
            assertEquals(List.of("APLB", "LB"), List.of(log.parametersOf(at)));
        }
    }


    /**
     * {@code G-610} (EG-D1): an AP dataset alone in the study takes the class its parent's code has
     * in the code-keyed tiers — MH is not in the fixture IG, so the curated map's EVENTS. The AP
     * dataset carries no topic variable, so the sniffer cannot be what answers.
     */
    @Test
    void anApDatasetAloneTakesTheCuratedClassOfItsParentCode()
    {
        IDataTable apmh = RealTables.of("APMH").str("STUDYID", "S1").str("DOMAIN", "APMH")
                .str("APID", "P1").str("RSUBJID", "U1").str("SREL", "MOTHER").build();
        assertEquals("EVENTS", ScopeClassLadder.classOf(PROVIDER, "APMH", "APMH", apmh,
                RealTables.inventoryOf(apmh)));
    }


    /**
     * {@code G-610} (EG-D1): a sponsor parent has no code-keyed answer, so the sniffer reads the AP
     * dataset's own columns with the parent code as prefix ({@code XXTESTCD} → FINDINGS). A sponsor
     * parent whose prefix names no topic among those columns stays undetermined.
     */
    @Test
    void anApDatasetOfAnAbsentSponsorParentIsSniffedUnderTheParentPrefix()
    {
        IDataTable apxx = RealTables.of("APXX").str("STUDYID", "S1").str("DOMAIN", "APXX")
                .str("APID", "P1").str("XXSEQ", "1").str("XXTESTCD", "T1").build();
        assertEquals("FINDINGS", ScopeClassLadder.classOf(PROVIDER, "APXX", "APXX", apxx,
                RealTables.inventoryOf(apxx)));
        IDataTable noTopic = RealTables.of("APXX").str("STUDYID", "S1").str("DOMAIN", "APXX")
                .str("APID", "P1").str("XXSEQ", "1").build();
        assertNull(ScopeClassLadder.classOf(PROVIDER, "APXX", "APXX", noTopic,
                RealTables.inventoryOf(noTopic)), "no XX topic: nothing places the code");
    }


    /**
     * EG-C2 for a sponsor parent: XX1 and XX2 cannot be unioned (XXSEQ a number and a text), so the
     * code XX is sniffed over the AP dataset's columns ({@code XXTERM} → EVENTS).
     */
    @Test
    void anUnUnionableSplitSponsorParentIsSniffedUnderTheParentPrefix()
    {
        IDataTable xx1 = RealTables.of("XX1").str("STUDYID", "S1").str("DOMAIN", "XX")
                .str("USUBJID", "U1").str("XXTESTCD", "T1").lng("XXSEQ", 1L).build();
        IDataTable xx2 = RealTables.of("XX2").str("STUDYID", "S1").str("DOMAIN", "XX")
                .str("USUBJID", "U2").str("XXTESTCD", "T2").str("XXSEQ", "x").build();
        IDataTable apxx = RealTables.of("APXX").str("STUDYID", "S1").str("DOMAIN", "APXX")
                .str("APID", "P1").str("XXSEQ", "1").str("XXTERM", "T").build();
        assertEquals("EVENTS", ScopeClassLadder.classOf(PROVIDER, "APXX", "APXX", apxx,
                RealTables.inventoryOf(apxx, xx1, xx2)));
    }


    /**
     * Unchanged by {@code G-610}: a parent in the study is classified by its own columns, never by
     * the code head over the AP dataset's columns ({@code XXTERM} would sniff EVENTS; the parent XX
     * is a FINDINGS dataset).
     */
    @Test
    void aPresentParentIsClassifiedByItsOwnColumnsNotByItsCode()
    {
        IDataTable xx = RealTables.of("XX").str("STUDYID", "S1").str("DOMAIN", "XX")
                .str("USUBJID", "U1").str("XXSEQ", "1").str("XXTESTCD", "T1").build();
        IDataTable apxx = RealTables.of("APXX").str("STUDYID", "S1").str("DOMAIN", "APXX")
                .str("APID", "P1").str("XXSEQ", "1").str("XXTERM", "T").build();
        assertEquals("FINDINGS", ScopeClassLadder.classOf(PROVIDER, "APXX", "APXX", apxx,
                RealTables.inventoryOf(apxx, xx)));
    }
}
