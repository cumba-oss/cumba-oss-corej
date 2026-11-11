package net.cumba.corej.core.metadata;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import net.cumba.cdisc.metadata.store.CodetableEdition;
import net.cumba.cdisc.metadata.store.CodetableFixtures;
import net.cumba.cdisc.metadata.store.CodetablePairing;
import net.cumba.cdisc.metadata.store.CodetableRole;
import net.cumba.cdisc.metadata.store.CodetableSheet;
import net.cumba.cdisc.metadata.store.StoredCodelist;
import net.cumba.cdisc.metadata.store.StoredCodetables;
import net.cumba.cdisc.metadata.store.StoredCtPackage;
import net.cumba.cdisc.metadata.store.StoredProduct;
import net.cumba.cdisc.metadata.store.StoredTerm;
import net.cumba.cdisc.metadata.store.seed.codetable.CodetableFolderReader;
import net.cumba.corej.core.exec.CodetableAnswer;
import net.cumba.datatable.study.CdiscLibraryMetadataLibrary;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/**
 * {@code PLAN-corej-engine-sdtm-increment-gaps} G-350 (U2-23, U2-31): the store-backed codetable
 * answer of {@link MetadataLibraryProvider#getCodetableTerms} — the SKIP arms 1–6 of ENG-D23 in
 * order, each with its reason, and the per-tuple truth table of ENG-D16 — over the production
 * provider ({@link MetadataLibraryProvider} over
 * {@link CdiscLibraryMetadataLibrary#fromStoredSdtm}) and a real bound CT built from
 * {@link StoredCtPackage} / {@link StoredCodelist} / {@link StoredTerm}, so extensibility and
 * whole-codelist terms are read the way a run reads them. The part is either the store module's own
 * fixture ({@link CodetableFixtures#seeded()}) or a small {@link StoredCodetables.Seeded} built
 * here.
 */
class MetadataLibraryProviderCodetableTest
{

    private static final String CT_2026 = "sdtmct-2026-03-27";

    /** NY: non-extensible — its listed pairings are judged. */
    private static final StoredCodelist NY = codelist("NY", "C66742", false, term("N", "C49487"),
            term("Y", "C49488"), term("U", "C17998"), term("NA", "C48660"));

    /** AGEU: a unit codelist, non-extensible. */
    private static final StoredCodelist AGEU = codelist("AGEU", "C66781", false,
            term("YEARS", "C29848"), term("MONTHS", "C29846"), term("DAYS", "C25301"));

    /** SETTING: extensible — a pairing with it drops its tuple (contract (c), review L1). */
    private static final StoredCodelist SETTING = codelist("SETTING", "C127262", true,
            term("HOSPITAL", "C16696"), term("HOME", "C18002"));

    /** ONCRSR: extensible in the bound CT (the held scenarios' measured fact, §11.2). */
    private static final StoredCodelist ONCRSR = codelist("ONCRSR", "C96785", true,
            term("CR", "C4870"), term("PR", "C18213"));

    /** A non-extensible codelist a whole-codelist pairing names. */
    private static final StoredCodelist WHOLE = codelist("WHOLECL", "C900001", false,
            term("ALPHA", "C900002"), term("BETA", "C900003"));

    private static final StoredCtPackage CT = new StoredCtPackage(CT_2026,
            List.of(NY, AGEU, SETTING, ONCRSR, WHOLE));

    // -----------------------------------------------------------------------
    // the SKIP arms, in order (arm 0 — no provider — is the function's: CodetableTermsTest)
    // -----------------------------------------------------------------------

    @Test
    void arm1_noPartIsNotSeeded()
    {
        assertUnservable(CodetableAnswer.NOT_SEEDED, provider(StoredCodetables.notSeeded(), CT)
                .getCodetableTerms("DD", "DD", List.of("DDTESTCD"), CodetableRole.RESULT));
    }


    @Test
    void arm2_aPartOfAnOlderReaderIsOutdated()
    {
        assertUnservable(CodetableAnswer.OUTDATED, provider(CodetableFixtures.seeded(0), CT)
                .getCodetableTerms("DD", "DD", List.of("DDTESTCD"), CodetableRole.RESULT));
    }


    @Test
    void arm3_noEditionOfTheCodetable()
    {
        assertUnservable(CodetableAnswer.NO_EDITION + "SC", provider(CodetableFixtures.seeded(), CT)
                .getCodetableTerms("SC", "SC", List.of("SCTESTCD"), CodetableRole.RESULT));
    }


    @Test
    void arm4_noBoundCtOrNoEditionOnOrBeforeIt()
    {
        CodetableAnswer noCt = providerWithHead(CodetableFixtures.seeded(), CT, null)
                .getCodetableTerms("DD", "DD", List.of("DDTESTCD"), CodetableRole.RESULT);
        assertUnservable("no SDTM CT package is bound", noCt);
        assertUnservable("DD@2023-06-30", noCt);
        // review REV-A L2: a bound head whose id carries no date is named, not "no CT bound"
        CodetableAnswer undated = providerWithHead(CodetableFixtures.seeded(), CT, "sdtmct-head")
                .getCodetableTerms("DD", "DD", List.of("DDTESTCD"), CodetableRole.RESULT);
        assertUnservable("the bound CT package sdtmct-head carries no yyyy-MM-dd date, so no"
                + " edition of codetable DD is in force (seeded: DD@2023-06-30", undated);
        // ONCOLOGY's only edition is 2026-09-25, after the bound 2026-03-27 CT
        CodetableAnswer newer = provider(CodetableFixtures.seeded(), CT).getCodetableTerms(
                "ONCOLOGY", "RS", List.of("RSCAT", "RSTESTCD"), CodetableRole.RESULT);
        assertUnservable("no edition of codetable ONCOLOGY is dated on or before the bound CT "
                + CT_2026 + " (seeded: ONCOLOGY@2026-09-25)", newer);
    }


    @Test
    void arm5_noSheetKeysTheDomainByTheKeySet()
    {
        MetadataLibraryProvider p = provider(CodetableFixtures.seeded(), CT);
        assertUnservable("codetable DD@2023-06-30 has no sheet keying domain DD by [DDCAT]",
                p.getCodetableTerms("DD", "DD", List.of("DDCAT"), CodetableRole.RESULT));
        assertUnservable("has no sheet keying domain RS",
                p.getCodetableTerms("DD", "RS", List.of("DDTESTCD"), CodetableRole.RESULT));
        // a superset of the sheet's keys is not the sheet's key set
        assertUnservable("has no sheet keying domain DD", p.getCodetableTerms("DD", "DD",
                List.of("DDCAT", "DDTESTCD"), CodetableRole.RESULT));
    }


    @Test
    void arm6_aCodelistOfTheRequestedRoleAbsentFromTheBoundCt()
    {
        StoredCtPackage withoutAgeu = new StoredCtPackage(CT_2026, List.of(NY, SETTING));
        MetadataLibraryProvider p = provider(CodetableFixtures.seeded(), withoutAgeu);
        // PLAN-feature-codelist-names-not-ccodes CN-C1: the codelist by its submission value, the
        // C-code in brackets (the pairing carries both)
        assertUnservable(
                "codelist AGEU (C66781) paired by codetable DD@2023-06-30 is not in the bound CT "
                        + CT_2026,
                p.getCodetableTerms("DD", "DD", List.of("DDTESTCD"), CodetableRole.UNIT));
        // control: the RESULT pairings name only NY and SETTING, both bound — answered
        assertInstanceOf(CodetableAnswer.Pairings.class,
                p.getCodetableTerms("DD", "DD", List.of("DDTESTCD"), CodetableRole.RESULT));
    }


    @Test
    void aProviderNotBuiltOverAStoreCannotServe()
    {
        StoredProduct ig = ig();
        CdiscLibraryMetadataLibrary library = CdiscLibraryMetadataLibrary.fromStoredSdtm("sdtmig",
                "3-4", ig, List.of(CT), List.of());
        MetadataLibraryProvider bare = MetadataLibraryProvider.forStoredSdtm(library, ig, null,
                "sdtmig", "3-4", CT.id(), CT, null);
        assertUnservable("no metadata store is bound",
                bare.getCodetableTerms("DD", "DD", List.of("DDTESTCD"), CodetableRole.RESULT));
    }

    // -----------------------------------------------------------------------
    // the per-tuple truth table (ENG-D16)
    // -----------------------------------------------------------------------


    @Test
    void theFixturePartAnswersListedTermsAndLeavesUnitsAndExtensibleCodelistsOut()
    {
        CodetableAnswer.Pairings result = pairings(provider(CodetableFixtures.seeded(), CT)
                .getCodetableTerms("DD", "DD", List.of("DDTESTCD"), CodetableRole.RESULT));
        // XXTEST2 -> NY {N, Y} as the codetable LISTS them (NY's U and NA are not paired)
        assertEquals(List.of("N", "Y"), result.termsOf(List.of("XXTEST2")));
        // XXTEST1 is paired with a UNIT codelist only: no result terms (DDSTRESC 65 never fires)
        assertEquals(List.of(), result.termsOf(List.of("XXTEST1")));
        // XXTEST3 -> the whole SETTING codelist, extensible in the bound CT: dropped (contract (c))
        assertEquals(List.of(), result.termsOf(List.of("XXTEST3")));
        // a test code the codetable does not pair (contract (a))
        assertEquals(List.of(), result.termsOf(List.of("NOTPAIRED")));
        assertEquals(Map.of(List.of("XXTEST2"), List.of("N", "Y")), result.termsByKeyTuple());
    }


    @Test
    void roleUnitAnswersTheUnitPairings()
    {
        CodetableAnswer.Pairings unit = pairings(provider(CodetableFixtures.seeded(), CT)
                .getCodetableTerms("DD", "DD", List.of("DDTESTCD"), CodetableRole.UNIT));
        assertEquals(List.of("YEARS"), unit.termsOf(List.of("XXTEST1")));
        // a result-only tuple answers nothing under role=unit
        assertEquals(List.of(), unit.termsOf(List.of("XXTEST2")));
    }


    @Test
    void anUnclassifiedPairingEmptiesItsTupleUnderEveryRole()
    {
        StoredCodetables part = part("DD", "2023-06-30",
                sheet("DD", List.of("DDTESTCD"), listed("XXTEST2", NY, "N", CodetableRole.RESULT),
                        listed("XXTEST2", NY, "Y", CodetableRole.RESULT),
                        listed("XXTEST2", AGEU, "YEARS", CodetableRole.UNCLASSIFIED),
                        listed("XXTEST1", AGEU, "YEARS", CodetableRole.UNIT),
                        listed("XXTEST1", AGEU, "DAYS", CodetableRole.UNCLASSIFIED),
                        listed("OTHER", NY, "N", CodetableRole.RESULT)));
        MetadataLibraryProvider p = provider(part, CT);
        CodetableAnswer.Pairings result = pairings(
                p.getCodetableTerms("DD", "DD", List.of("DDTESTCD"), CodetableRole.RESULT));
        assertEquals(List.of(), result.termsOf(List.of("XXTEST2")));
        assertEquals(List.of("N"), result.termsOf(List.of("OTHER")), "control");
        CodetableAnswer.Pairings unit = pairings(
                p.getCodetableTerms("DD", "DD", List.of("DDTESTCD"), CodetableRole.UNIT));
        assertEquals(List.of(), unit.termsOf(List.of("XXTEST1")));
    }


    @Test
    void reviewL1_oneExtensibleAndOneNonExtensibleResultPairingEmptyTheTuple()
    {
        StoredCodetables part = part("DD", "2023-06-30",
                sheet("DD", List.of("DDTESTCD"), listed("XXTEST3", NY, "Y", CodetableRole.RESULT),
                        whole("XXTEST3", SETTING, CodetableRole.RESULT),
                        listed("XXTEST2", NY, "N", CodetableRole.RESULT)));
        CodetableAnswer.Pairings result = pairings(provider(part, CT).getCodetableTerms("DD", "DD",
                List.of("DDTESTCD"), CodetableRole.RESULT));
        // a value may belong to the dropped SETTING codelist: the whole tuple answers empty
        assertEquals(List.of(), result.termsOf(List.of("XXTEST3")));
        assertEquals(List.of("N"), result.termsOf(List.of("XXTEST2")), "control");
    }


    @Test
    void aWholeCodelistPairingExpandsThroughTheBoundCtAndUnionsWithListedTerms()
    {
        StoredCodetables part = part("DD", "2023-06-30",
                sheet("DD", List.of("DDTESTCD"), listed("MIXED", NY, "Y", CodetableRole.RESULT),
                        whole("MIXED", WHOLE, CodetableRole.RESULT),
                        listed("MIXED", NY, "Y", CodetableRole.RESULT)));
        CodetableAnswer.Pairings result = pairings(provider(part, CT).getCodetableTerms("DD", "DD",
                List.of("DDTESTCD"), CodetableRole.RESULT));
        // order-preserving, de-duplicated union over the store's pairing order
        assertEquals(List.of("Y", "ALPHA", "BETA"), result.termsOf(List.of("MIXED")));
    }


    @Test
    void aKeyListReadsTheSheetOfThatKeySetInTheRulesOrder()
    {
        StoredCodetables part = part("ONCOLOGY", "2025-09-26",
                sheet("RS", List.of("RSCAT", "RSTESTCD"),
                        pairing(List.of("XXCAT 1.1", "XXTEST4"), NY, "Y", CodetableRole.RESULT),
                        pairing(List.of("XXCAT2", "XXTEST4"), NY, "N", CodetableRole.RESULT)),
                sheet("RS", List.of("RSTESTCD"),
                        pairing(List.of("XXTEST4"), NY, "U", CodetableRole.RESULT)));
        MetadataLibraryProvider p = provider(part, CT);
        CodetableAnswer.Pairings byTwo = pairings(p.getCodetableTerms("ONCOLOGY", "RS",
                List.of("RSCAT", "RSTESTCD"), CodetableRole.RESULT));
        assertEquals(List.of("Y"), byTwo.termsOf(List.of("XXCAT 1.1", "XXTEST4")));
        assertEquals(List.of("N"), byTwo.termsOf(List.of("XXCAT2", "XXTEST4")));
        // the rule's key= order, not the sheet's: the same sheet, tuples reversed
        CodetableAnswer.Pairings reversed = pairings(p.getCodetableTerms("ONCOLOGY", "RS",
                List.of("RSTESTCD", "RSCAT"), CodetableRole.RESULT));
        assertEquals(List.of("Y"), reversed.termsOf(List.of("XXTEST4", "XXCAT 1.1")));
        // RSTESTCD alone reads the general sheet
        CodetableAnswer.Pairings byOne = pairings(
                p.getCodetableTerms("ONCOLOGY", "RS", List.of("RSTESTCD"), CodetableRole.RESULT));
        assertEquals(Map.of(List.of("XXTEST4"), List.of("U")), byOne.termsByKeyTuple());
    }


    @Test
    void theEditionInForceFollowsTheBoundCtsDate()
    {
        StoredCodetables part = new StoredCodetables.Seeded(
                CodetableFolderReader.REVISION, List.of(
                        edition("DD", "2023-06-30",
                                sheet("DD", List.of("DDTESTCD"),
                                        listed("XXTEST2", NY, "N", CodetableRole.RESULT))),
                        edition("DD", "2025-12-19",
                                sheet("DD", List.of("DDTESTCD"),
                                        listed("XXTEST2", NY, "Y", CodetableRole.RESULT)))),
                List.of());
        // bound 2026-03-27: the newest edition on or before it (2025-12-19)
        assertEquals(List.of("Y"), pairings(provider(part, CT).getCodetableTerms("DD", "DD",
                List.of("DDTESTCD"), CodetableRole.RESULT)).termsOf(List.of("XXTEST2")));
        // bound 2024-09-27: the 2023 edition is in force, the 2025 one is not yet
        StoredCtPackage ct2024 = new StoredCtPackage("sdtmct-2024-09-27", CT.codelists());
        assertEquals(List.of("N"), pairings(provider(part, ct2024).getCodetableTerms("DD", "DD",
                List.of("DDTESTCD"), CodetableRole.RESULT)).termsOf(List.of("XXTEST2")));
        // bound on the edition's own date: in force (on or before)
        StoredCtPackage ctSameDay = new StoredCtPackage("sdtmct-2023-06-30", CT.codelists());
        assertEquals(List.of("N"), pairings(provider(part, ctSameDay).getCodetableTerms("DD", "DD",
                List.of("DDTESTCD"), CodetableRole.RESULT)).termsOf(List.of("XXTEST2")));
    }


    @Test
    void theAnswerIsBuiltOncePerCodetableDomainKeysAndRole()
    {
        MetadataLibraryProvider p = provider(CodetableFixtures.seeded(), CT);
        CodetableAnswer first = p.getCodetableTerms("DD", "DD", List.of("DDTESTCD"),
                CodetableRole.RESULT);
        assertSame(first,
                p.getCodetableTerms("DD", "DD", List.of("DDTESTCD"), CodetableRole.RESULT));
        assertNotSame(first,
                p.getCodetableTerms("DD", "DD", List.of("DDTESTCD"), CodetableRole.UNIT),
                "another role is another answer");
    }


    @Test
    void theAnswersListsAreImmutable()
    {
        CodetableAnswer.Pairings result = pairings(provider(CodetableFixtures.seeded(), CT)
                .getCodetableTerms("DD", "DD", List.of("DDTESTCD"), CodetableRole.RESULT));
        List<String> terms = result.termsOf(List.of("XXTEST2"));
        assertThrows(UnsupportedOperationException.class, () -> terms.add("X"));
    }

    // -----------------------------------------------------------------------
    // helpers
    // -----------------------------------------------------------------------


    private static void assertUnservable(String aReasonFragment, CodetableAnswer aAnswer)
    {
        CodetableAnswer.Unservable u = assertInstanceOf(CodetableAnswer.Unservable.class, aAnswer);
        assertTrue(u.reason().contains(aReasonFragment),
                "'" + u.reason() + "' must contain '" + aReasonFragment + "'");
    }


    private static CodetableAnswer.Pairings pairings(CodetableAnswer aAnswer)
    {
        return assertInstanceOf(CodetableAnswer.Pairings.class, aAnswer,
                () -> "expected an answer, got " + aAnswer);
    }


    private static StoredProduct ig()
    {
        return StoredProduct.builder().key("standards/sdtmig/3-4").name("SDTMIG").version("3-4")
                .build();
    }


    private static MetadataLibraryProvider provider(StoredCodetables aPart, StoredCtPackage aCt)
    {
        return providerWithHead(aPart, aCt, aCt.id());
    }


    private static MetadataLibraryProvider providerWithHead(StoredCodetables aPart,
            StoredCtPackage aCt, @Nullable String aHead)
    {
        StoredProduct ig = ig();
        CdiscLibraryMetadataLibrary library = CdiscLibraryMetadataLibrary.fromStoredSdtm("sdtmig",
                "3-4", ig, List.of(aCt), List.of());
        return MetadataLibraryProvider
                .forStoredSdtm(library, ig, null, "sdtmig", "3-4", aCt.id(), aCt, null)
                .withCodetables(aPart, aHead);
    }


    private static StoredCodetables part(String aId, String aEdition, CodetableSheet... aSheets)
    {
        return new StoredCodetables.Seeded(CodetableFolderReader.REVISION,
                List.of(edition(aId, aEdition, aSheets)), List.of());
    }


    private static CodetableEdition edition(String aId, String aEdition, CodetableSheet... aSheets)
    {
        return new CodetableEdition(aId, aEdition, List.of(aSheets));
    }


    private static CodetableSheet sheet(String aDomain, List<String> aKeys,
            CodetablePairing... aPairings)
    {
        return new CodetableSheet(aDomain + " " + String.join("+", aKeys), aDomain, aKeys, null,
                List.of(aPairings));
    }


    private static CodetablePairing listed(String aKey, StoredCodelist aCodelist, String aTerm,
            CodetableRole aRole)
    {
        return pairing(List.of(aKey), aCodelist, aTerm, aRole);
    }


    private static CodetablePairing pairing(List<String> aKeys, StoredCodelist aCodelist,
            String aTerm, CodetableRole aRole)
    {
        String conceptId = aCodelist.terms().stream().filter(t -> aTerm.equals(t.submissionValue()))
                .map(StoredTerm::conceptId).findFirst().orElse(null);
        return new CodetablePairing(aKeys, String.valueOf(aCodelist.conceptId()),
                aCodelist.submissionValue(), conceptId, aTerm, aRole);
    }


    private static CodetablePairing whole(String aKey, StoredCodelist aCodelist,
            CodetableRole aRole)
    {
        return new CodetablePairing(List.of(aKey), String.valueOf(aCodelist.conceptId()),
                aCodelist.submissionValue(), null, null, aRole);
    }


    private static StoredCodelist codelist(String aSubmissionValue, String aConceptId,
            boolean aExtensible, StoredTerm... aTerms)
    {
        return new StoredCodelist(aSubmissionValue, aConceptId, aSubmissionValue,
                aSubmissionValue + " (preferred)", null, null, aExtensible, List.of(aTerms));
    }


    private static StoredTerm term(String aSubmissionValue, String aConceptId)
    {
        return new StoredTerm(aSubmissionValue, aConceptId, aSubmissionValue + " (preferred)", null,
                null);
    }
}
