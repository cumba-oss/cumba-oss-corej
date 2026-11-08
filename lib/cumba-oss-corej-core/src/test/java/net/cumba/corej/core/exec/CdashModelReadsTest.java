package net.cumba.corej.core.exec;

import static net.cumba.datatable.testkit.TestMetadataFixtures.lib;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import net.cumba.corej.core.expr.eval.ConstVector;
import net.cumba.corej.core.expr.eval.EvalRun;
import net.cumba.corej.core.expr.eval.UnusableProviderAnswerException;
import net.cumba.corej.core.metadata.MetadataKeys;
import net.cumba.corej.core.metadata.MetadataLibraryProvider;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.testkit.MockTable;
import org.junit.jupiter.api.Test;

/**
 * G-513 ({@code PLAN-corej-engine-pack-l-gaps} P3): the {@link CdashModel} projections and the SKIP
 * of the {@code cdash_model_*} reads on every run that binds no CDASH Model. The CDASHIG run over a
 * written store is {@code CdashModelReadsRunTest}'s.
 */
class CdashModelReadsTest
{

    private static final CdashModel MODEL = CdashModel.of("CDASH Model 1-3",
            Map.of("Findings", List.of("--YN", "--TESTCD", "--ORRES", "--TESTCD"), "Timing",
                    List.of("VISITNUM", "VISDAT", "--DAT", "--STDAT"), "Identifiers",
                    List.of("STUDYID", "--SPID"), "Special-Purpose", List.of()));

    @Test
    void rootsAreTheDashedFieldsWithoutTheDashes_deduplicated()
    {
        assertEquals(List.of("YN", "TESTCD", "ORRES"), MODEL.roots("Findings"));
        assertEquals(List.of("SPID"), MODEL.roots("identifiers"), "class names case-folded");
        assertEquals(List.of(), MODEL.roots("Special-Purpose"));
        assertEquals(List.of(), MODEL.roots("Not A Class"));
        assertTrue(MODEL.holdsClass("Special-Purpose"));
        assertFalse(MODEL.holdsClass("Not A Class"));
    }


    @Test
    void timingFieldsTakeTheDomainCodeInPlaceOfTheDashes()
    {
        assertEquals(List.of("VISITNUM", "VISDAT", "AEDAT", "AESTDAT"),
                MODEL.fieldsFor("Timing", "AE"));
    }


    @Test
    void anUnboundModelCarriesItsReason()
    {
        assertFalse(CdashModel.NONE.isBound());
        assertTrue(String.valueOf(CdashModel.NONE.unavailableReason()).contains("CDASH Model"));
        CdashModel missing = CdashModel.unavailable("the metadata store holds no CDASH Model");
        assertFalse(missing.isBound());
        assertTrue(MODEL.isBound());
    }


    private static EvalRun run(MetadataProvider aProvider)
    {
        IDataTable ae = MockTable.of().name("AE").col("STUDYID", "S1").col("AESTDAT", "x").build();
        return EvalRun.fullRange(
                EvaluationContext.builder().table(ae).libraryProvider(aProvider).build());
    }


    /** An SDTM run binds no CDASH Model: both reads SKIP with the reason, never an answer. */
    @Test
    void aRunThatBindsNoCdashModelSkipsBothReads()
    {
        MetadataProvider sdtm = new MetadataLibraryProvider(
                lib("study").meta(MetadataKeys.STANDARD_NAME, "sdtmig")
                        .meta(MetadataKeys.STANDARD_VERSION, "3-4").build());
        UnusableProviderAnswerException roots = assertThrows(UnusableProviderAnswerException.class,
                () -> CdashModelReads.roots(run(sdtm), List.of(ConstVector.of("Findings"))));
        assertTrue(roots.getMessage().contains("binds no CDASH Model"), roots.getMessage());
        assertThrows(UnusableProviderAnswerException.class,
                () -> CdashModelReads.timingFields(run(sdtm), List.of()));
    }


    @Test
    void aBoundModelAnswers_andAnEmptyClassSkips()
    {
        MetadataProvider cdash = new MetadataLibraryProvider(lib("study").build())
                .withCdashModel(MODEL);
        assertEquals(List.of("YN", "TESTCD", "ORRES"), CdashModelReads
                .roots(run(cdash), List.of(ConstVector.of("Findings"))).value(0).present());
        assertEquals(List.of("VISITNUM", "VISDAT", "AEDAT", "AESTDAT"),
                CdashModelReads.timingFields(run(cdash), List.of()).value(0).present());
        assertThrows(UnusableProviderAnswerException.class, () -> CdashModelReads.roots(run(cdash),
                List.of(ConstVector.of("Special-Purpose"))));
    }
}
