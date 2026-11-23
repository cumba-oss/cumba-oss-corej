package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import net.cumba.cdisc.metadata.store.standards.LibraryVariableAttributes;
import net.cumba.corej.core.RulePackageLoader;
import net.cumba.corej.core.expr.CheckExpressionParser;
import net.cumba.corej.core.expr.RuleDefinitionException;
import net.cumba.corej.core.expr.ast.Expr;
import net.cumba.corej.core.expr.eval.BindingDomains;
import net.cumba.corej.core.expr.eval.ComputedVector;
import net.cumba.corej.core.expr.eval.ConstVector;
import net.cumba.corej.core.expr.eval.Domain;
import net.cumba.corej.core.expr.eval.DomainScan;
import net.cumba.corej.core.expr.eval.EvalRun;
import net.cumba.corej.core.expr.eval.FunctionDescriptor;
import net.cumba.corej.core.expr.eval.FunctionRegistry;
import net.cumba.corej.core.expr.eval.ProviderNeed;
import net.cumba.corej.core.expr.eval.UnusableProviderAnswerException;
import net.cumba.corej.core.expr.eval.Vector;
import net.cumba.corej.core.expr.typed.ElementTable;
import net.cumba.corej.core.expr.typed.ExprType;
import net.cumba.corej.core.model.Rule;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.testkit.LoggerCapture;
import net.cumba.datatable.testkit.MockTable;
import net.cumba.datatable.values.DataValueType;
import net.cumba.datatable.values.MissingValue;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/**
 * Wave 4 ({@code PLAN-list-functions} §4.2): the 21 dataset-level list functions — their
 * descriptors, every empty / unusable arm of §2.2 carried from the retired operations (D-W4-1,
 * D-W4-9), the per-row parent walk with the D2 fix, the loud non-inventory arm (D-W4-5),
 * {@code minus} with the I6 structural tuple comparison (D-W4-4), the study-level classification
 * carried over (D-W4-6), the compile seam's vocabularies (D-W4-3) and a handful of rule-level runs.
 * Real objects and small fakes throughout — no Mockito (owner, 2026-09-28).
 */
class ListFunctionsTest
{

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static final DatasetResolver NO_INVENTORY = _ -> null;

    // ============================================================ the descriptors

    @Test
    void everyListFunctionIsARegisteredListTypedAggregateWithItsCapability()
    {
        for (String name : ListFunctionSupport.FUNCTION_NAMES)
        {
            FunctionDescriptor d = Objects.requireNonNull(FunctionRegistry.descriptor(name), name);
            assertTrue(ElementTable.resultType(name) instanceof ExprType.ListOf,
                    name + " is list-typed (D-W4-11)");
            boolean perRow = ParentModelColumnOrder.NAME.equals(name);
            assertEquals(!perRow, d.aggregate(), name + ": registered as one list for the dataset"
                    + " (D-W4-10) — only the parent walk is registered per row; ct_class_terms turns"
                    + " per row per call when instrument= is bound (FunctionDescriptor.aggregateAt,"
                    + " PLAN-corej-engine-sdtm-increment-gaps ENG-D11)");
        }
        for (String name : List.of(LibraryLists.REQUIRED_VARIABLES, LibraryLists.EXPECTED_VARIABLES,
                LibraryLists.GET_COLUMN_ORDER_FROM_LIBRARY, LibraryLists.GET_MODEL_COLUMN_ORDER,
                LibraryLists.GET_PERMITTED_COLUMN_ORDER, LibraryLists.VARIABLE_NAMES,
                LibraryLists.STANDARD_DOMAINS, LibraryLists.GET_DATASET_FILTERED_VARIABLES,
                LibraryLists.NATURAL_KEY_VARIABLES, LibraryLists.GET_MODEL_FILTERED_VARIABLES,
                LibraryLists.VALID_CODELIST_DATES, LibraryLists.CODELIST_TERMS,
                LibraryLists.CT_CLASS_TERMS, LibraryLists.REFERENCE_TERMS,
                ParentModelColumnOrder.NAME, CdashModelReads.ROOTS, CdashModelReads.TIMING_FIELDS))
        {
            assertEquals(ProviderNeed.LIBRARY, descriptor(name).provider(), name);
        }
        for (String name : List.of(DefineLists.DEFINE_VARIABLE_NAMES,
                DefineLists.DEFINE_DATASET_NAMES, DefineLists.DEFINE_KEY_VARIABLES,
                DefineLists.DEFINE_NO_DATA_DATASET_NAMES))
        {
            assertEquals(ProviderNeed.DEFINE, descriptor(name).provider(), name);
        }
        for (String name : List.of(InventoryLists.GET_COLUMN_ORDER_FROM_DATASET,
                InventoryLists.DATASET_NAMES, InventoryLists.STUDY_DOMAINS,
                InventoryLists.SPLIT_SIBLING_LENGTH_MISMATCH,
                InventoryLists.DUPLICATE_LABEL_VARIABLES, Minus.NAME, "union"))
        {
            assertNull(descriptor(name).provider(), name + " needs no provider");
        }
        // +1 ct_class_terms (PLAN-ct-class-exemption-data-rules CC1); +2 the CDASH Model reads
        // (PLAN-corej-engine-pack-l-gaps G-513); +1 pk_unit_terms (U4); +1
        // collected_date_convention (P10b); +1 define_no_data_dataset_names
        // (PLAN-engine-gap-define-has-no-data row 6b); +1 reference_terms
        // (PLAN-feature-store-iso3166-countries ISO-D7)
        assertEquals(30, ListFunctionSupport.FUNCTION_NAMES.size());
    }

    // ============================================================ the LIBRARY walks


    @Test
    void columnOrderFromLibraryAnswersTheProvidersListAndSkipsOnNothing()
    {
        Library lib = new Library();
        lib.columnOrder = List.of("STUDYID", "USUBJID", "DOMAIN");
        assertEquals(List.of("STUDYID", "USUBJID", "DOMAIN"),
                list(LibraryLists.columnOrderFromLibrary(run(dm(), lib), List.of())));
        // J10: a domain absent from the library variable model resolves to an empty order, and
        // that SKIPs — an empty list would defeat `not empty($column_order_from_library)`.
        lib.columnOrder = List.of();
        assertUnusable(LibraryLists.GET_COLUMN_ORDER_FROM_LIBRARY, ProviderNeed.Kind.LIBRARY,
                () -> LibraryLists.columnOrderFromLibrary(run(dm(), lib), List.of()));
        lib.columnOrder = null;
        assertUnusable(LibraryLists.GET_COLUMN_ORDER_FROM_LIBRARY, ProviderNeed.Kind.LIBRARY,
                () -> LibraryLists.columnOrderFromLibrary(run(dm(), lib), List.of()));
    }


    /**
     * {@code PLAN-permitted-addition-position} C9: the permitted order SKIPs exactly where the
     * model order does, and answers the model order itself on a dataset the class gate keeps closed
     * (this fake answers no class) — the placement is {@code PermittedColumnOrderTest}'s.
     */
    @Test
    void permittedColumnOrderSkipsWithTheModelOrderAndElseBroadcastsIt()
    {
        Library lib = new Library();
        lib.modelColumnOrder.put("AE", List.of("STUDYID", "USUBJID", "AESEQ"));
        assertEquals(List.of("STUDYID", "USUBJID", "AESEQ"), list(LibraryLists
                .permittedColumnOrder(run(table("AE", "AESPID", "1"), lib), List.of())));
        assertUnusable(LibraryLists.GET_PERMITTED_COLUMN_ORDER, ProviderNeed.Kind.LIBRARY,
                () -> LibraryLists.permittedColumnOrder(run(table("XYZ", "X", "1"), lib),
                        List.of()));
        lib.modelColumnOrder.put("XYZ", List.of());
        assertUnusable(LibraryLists.GET_PERMITTED_COLUMN_ORDER, ProviderNeed.Kind.LIBRARY,
                () -> LibraryLists.permittedColumnOrder(run(table("XYZ", "X", "1"), lib),
                        List.of()));
    }


    /**
     * Final review R1 follow-up (the M1 split on the sibling sites):
     * {@code get_permitted_column_order} SKIPs with the model order's cause, verbatim (P10) —
     * {@code null} the store's, an empty walk of a dataset no class places the data's, an empty
     * walk of a placed one the store's.
     */
    @Test
    void permittedColumnOrderSkipCauseIsTheModelOrdersCause()
    {
        Library lib = new Library();
        IDataTable xyz = table("XYZ", "X", "1");
        assertUnusable(LibraryLists.GET_PERMITTED_COLUMN_ORDER, ProviderNeed.Kind.LIBRARY,
                () -> LibraryLists.permittedColumnOrder(run(xyz, lib), List.of()),
                ProviderSkipCause.STORE_UNSERVABLE);
        lib.modelColumnOrder.put("XYZ", List.of());
        assertUnusable(LibraryLists.GET_PERMITTED_COLUMN_ORDER, ProviderNeed.Kind.LIBRARY,
                () -> LibraryLists.permittedColumnOrder(run(xyz, lib), List.of()),
                ProviderSkipCause.INPUT_UNRESOLVED);
        lib.datasetClass.put("XYZ", "EVENTS");
        assertUnusable(LibraryLists.GET_PERMITTED_COLUMN_ORDER, ProviderNeed.Kind.LIBRARY,
                () -> LibraryLists.permittedColumnOrder(run(xyz, lib), List.of()),
                ProviderSkipCause.STORE_UNSERVABLE);
    }


    /**
     * Final review R1 follow-up: an empty {@code get_column_order_from_library} is the data's when
     * the run's standard does not define the dataset's domain (a sponsor domain), the store's when
     * it does, when the provider cannot enumerate its datasets, or when the order is {@code null}.
     */
    @Test
    void columnOrderFromLibrarySkipCauseIsTheDataForADomainTheStandardDoesNotDefine()
    {
        Library lib = new Library();
        lib.columnOrder = List.of();
        lib.standardDatasetNames = List.of("DM", "AE");
        IDataTable xyz = table("XYZ", "X", "1");
        assertUnusable(LibraryLists.GET_COLUMN_ORDER_FROM_LIBRARY, ProviderNeed.Kind.LIBRARY,
                () -> LibraryLists.columnOrderFromLibrary(run(xyz, lib), List.of()),
                ProviderSkipCause.INPUT_UNRESOLVED);
        assertUnusable(LibraryLists.GET_COLUMN_ORDER_FROM_LIBRARY, ProviderNeed.Kind.LIBRARY,
                () -> LibraryLists.columnOrderFromLibrary(run(dm(), lib), List.of()),
                ProviderSkipCause.STORE_UNSERVABLE);
        lib.columnOrder = null;
        assertUnusable(LibraryLists.GET_COLUMN_ORDER_FROM_LIBRARY, ProviderNeed.Kind.LIBRARY,
                () -> LibraryLists.columnOrderFromLibrary(run(xyz, lib), List.of()),
                ProviderSkipCause.STORE_UNSERVABLE);
        lib.columnOrder = List.of();
        lib.standardDatasetNames = null;
        assertUnusable(LibraryLists.GET_COLUMN_ORDER_FROM_LIBRARY, ProviderNeed.Kind.LIBRARY,
                () -> LibraryLists.columnOrderFromLibrary(run(xyz, lib), List.of()),
                ProviderSkipCause.STORE_UNSERVABLE);
    }


    /**
     * Final review R1 follow-up, the structure-keyed (ADaM) arm: a dataset whose columns support no
     * structure ({@code ADAM OTHER} only) is the data's; a structure the product publishes no order
     * for is the store's.
     */
    @Test
    void structureKeyedColumnOrderSkipCauseIsTheDataWhenNoStructurePlacesTheDataset()
    {
        StructureLibrary lib = new StructureLibrary();
        IDataTable adsl = MockTable.of().col("STUDYID", "S").col("USUBJID", "1").name("ADSL")
                .build();
        assertUnusable(LibraryLists.GET_COLUMN_ORDER_FROM_LIBRARY, ProviderNeed.Kind.LIBRARY,
                () -> LibraryLists.columnOrderFromLibrary(run(adsl, lib), List.of()),
                ProviderSkipCause.STORE_UNSERVABLE);
        IDataTable other = table("ADXX", "X", "1");
        assertUnusable(LibraryLists.GET_COLUMN_ORDER_FROM_LIBRARY, ProviderNeed.Kind.LIBRARY,
                () -> LibraryLists.columnOrderFromLibrary(run(other, lib), List.of()),
                ProviderSkipCause.INPUT_UNRESOLVED);
    }


    /**
     * Final review R1 follow-up: an empty {@code get_codelist_attributes} answer is the data's when
     * the store publishes its CT release list and the rows name no release on it (a
     * {@code TSVCDVER} date of no release), the store's for a published release or when the
     * provider publishes no list.
     */
    @Test
    void codelistAttributesSkipCauseIsTheDataWhenTheRowsNameNoPublishedRelease()
    {
        Library lib = new Library();
        lib.publishedCtPackages = List.of("sdtmct-2024-03-29");
        IDataTable noRelease = MockTable.of().col("TSVCDREF", "CDISC CT")
                .col("TSVCDVER", "2099-01-01").name("TS").build();
        IDataTable release = MockTable.of().col("TSVCDREF", "CDISC CT")
                .col("TSVCDVER", "2024-03-29").name("TS").build();
        assertUnusable(
                CodelistAttributes.NAME, ProviderNeed.Kind.LIBRARY, () -> CodelistAttributes
                        .evaluate(run(noRelease, lib), codelistAttributeArgs(noRelease)),
                ProviderSkipCause.INPUT_UNRESOLVED);
        assertUnusable(
                CodelistAttributes.NAME, ProviderNeed.Kind.LIBRARY, () -> CodelistAttributes
                        .evaluate(run(release, lib), codelistAttributeArgs(release)),
                ProviderSkipCause.STORE_UNSERVABLE);
        lib.publishedCtPackages = List.of();
        assertUnusable(
                CodelistAttributes.NAME, ProviderNeed.Kind.LIBRARY, () -> CodelistAttributes
                        .evaluate(run(noRelease, lib), codelistAttributeArgs(noRelease)),
                ProviderSkipCause.STORE_UNSERVABLE);
    }


    private static List<Vector> codelistAttributeArgs(IDataTable aTs)
    {
        return List.of(column(aTs, "TSVCDREF"), column(aTs, "TSVCDVER"),
                ConstVector.of("Term CCODE"));
    }


    @Test
    void modelColumnOrderAnswersTheModelWalkAndSkipsOnNullOrEmpty()
    {
        Library lib = new Library();
        lib.modelColumnOrder.put("AE", List.of("STUDYID", "USUBJID", "AESEQ"));
        assertEquals(List.of("STUDYID", "USUBJID", "AESEQ"),
                list(LibraryLists.modelColumnOrder(run(table("AE", "X", "1"), lib), List.of())));
        // Fix #55: null (no product / degraded) and empty both SKIP — the alternative is the
        // FDA-SD0058 fan-out, one finding per column against an empty allowed set.
        assertUnusable(LibraryLists.GET_MODEL_COLUMN_ORDER, ProviderNeed.Kind.LIBRARY,
                () -> LibraryLists.modelColumnOrder(run(table("XYZ", "X", "1"), lib), List.of()));
        lib.modelColumnOrder.put("XYZ", List.of());
        assertUnusable(LibraryLists.GET_MODEL_COLUMN_ORDER, ProviderNeed.Kind.LIBRARY,
                () -> LibraryLists.modelColumnOrder(run(table("XYZ", "X", "1"), lib), List.of()));
    }


    /**
     * BACKLOG row "data-driven skips carry the store's skip cause" (member review RV-O22-M-A
     * LOW-4): {@code null} (no product) is the store's; an empty walk of a dataset no class places
     * follows from the data ({@code INPUT_UNRESOLVED}, judged by the {@code #library-ref} harness,
     * not counted unservable); an empty walk of a dataset a class places is the store's.
     */
    @Test
    void modelColumnOrderSkipCauseIsTheDataWhenNoClassPlacesTheDataset()
    {
        Library lib = new Library();
        IDataTable xyz = table("XYZ", "X", "1");
        assertUnusable(LibraryLists.GET_MODEL_COLUMN_ORDER, ProviderNeed.Kind.LIBRARY,
                () -> LibraryLists.modelColumnOrder(run(xyz, lib), List.of()),
                ProviderSkipCause.STORE_UNSERVABLE);
        lib.modelColumnOrder.put("XYZ", List.of());
        assertUnusable(LibraryLists.GET_MODEL_COLUMN_ORDER, ProviderNeed.Kind.LIBRARY,
                () -> LibraryLists.modelColumnOrder(run(xyz, lib), List.of()),
                ProviderSkipCause.INPUT_UNRESOLVED);
        lib.datasetClass.put("XYZ", "SPECIAL PURPOSE");
        assertUnusable(LibraryLists.GET_MODEL_COLUMN_ORDER, ProviderNeed.Kind.LIBRARY,
                () -> LibraryLists.modelColumnOrder(run(xyz, lib), List.of()),
                ProviderSkipCause.STORE_UNSERVABLE);
    }


    @Test
    void variableNamesAndStandardDomainsSkipOnAnEmptyOrAbsentEnumeration()
    {
        Library lib = new Library();
        IDataTable supp = table("SUPPAE", "QNAM", "AESEQ");
        lib.standardVariableNames = List.of("STUDYID", "USUBJID", "AESEQ", "AETERM");
        assertEquals(List.of("STUDYID", "USUBJID", "AESEQ", "AETERM"),
                list(LibraryLists.variableNames(run(supp, lib), List.of())));
        lib.standardVariableNames = List.of();
        assertUnusable(LibraryLists.VARIABLE_NAMES, ProviderNeed.Kind.LIBRARY,
                () -> LibraryLists.variableNames(run(supp, lib), List.of()));
        lib.standardVariableNames = null;
        assertUnusable(LibraryLists.VARIABLE_NAMES, ProviderNeed.Kind.LIBRARY,
                () -> LibraryLists.variableNames(run(supp, lib), List.of()));
        // EC-14: the empty-enumeration guard is critical — SRCDOM is_not_contained_by [] would
        // fire on every populated SRCDOM in a degraded run.
        IDataTable relrec = table("RELREC", "SRCDOM", "DM");
        lib.standardDatasetNames = List.of("DM", "AE", "LB", "RELREC");
        assertEquals(List.of("DM", "AE", "LB", "RELREC"),
                list(LibraryLists.standardDomains(run(relrec, lib), List.of())));
        lib.standardDatasetNames = List.of();
        assertUnusable(LibraryLists.STANDARD_DOMAINS, ProviderNeed.Kind.LIBRARY,
                () -> LibraryLists.standardDomains(run(relrec, lib), List.of()));
        lib.standardDatasetNames = null;
        assertUnusable(LibraryLists.STANDARD_DOMAINS, ProviderNeed.Kind.LIBRARY,
                () -> LibraryLists.standardDomains(run(relrec, lib), List.of()));
    }


    @Test
    void requiredAndExpectedVariablesAnswerTheDomainKeyedListsAndAnEmptyOneIsAPass()
    {
        Library lib = new Library();
        lib.requiredVariables = List.of("STUDYID", "USUBJID");
        lib.expectedVariables = List.of("AESTDTC");
        IDataTable ae = table("AE", "X", "1");
        assertEquals(List.of("STUDYID", "USUBJID"),
                list(LibraryLists.requiredVariables(run(ae, lib), List.of())));
        assertEquals(List.of("AESTDTC"),
                list(LibraryLists.expectedVariables(run(ae, lib), List.of())));
        lib.requiredVariables = List.of();
        assertEquals(List.of(), list(LibraryLists.requiredVariables(run(ae, lib), List.of())),
                "a domain that publishes nothing is a legitimate pass (Fix #368 step 4)");
    }


    @Test
    void structureKeyedRequiredVariablesTryEveryTokenAndSkipWhenNoneResolves()
    {
        // ADaM: the provider is structure-keyed; ADSL resolves through its structure token and
        // the published naming template TRTxxP is substituted against the real columns.
        StructureLibrary lib = new StructureLibrary();
        lib.published.put("SUBJECT LEVEL ANALYSIS DATASET",
                List.of("STUDYID", "USUBJID", "TRTxxP"));
        IDataTable adsl = MockTable.of().col("STUDYID", "S").col("USUBJID", "1").col("TRT01P", "A")
                .col("TRT02P", "B").name("ADSL").build();
        assertEquals(List.of("STUDYID", "USUBJID", "TRT01P", "TRT02P"),
                list(LibraryLists.requiredVariables(run(adsl, lib), List.of())));
        // A template no column matches contributes the template verbatim — reported as missing.
        IDataTable bare = MockTable.of().col("STUDYID", "S").col("USUBJID", "1").name("ADSL")
                .build();
        assertEquals(List.of("STUDYID", "USUBJID", "TRTxxP"),
                list(LibraryLists.requiredVariables(run(bare, lib), List.of())));
        // No token resolves ⇒ SKIP, never a green pass (the ADaM invisibility of Fix #368).
        lib.published.clear();
        assertUnusable(LibraryLists.REQUIRED_VARIABLES, ProviderNeed.Kind.LIBRARY,
                () -> LibraryLists.requiredVariables(run(adsl, lib), List.of()));
    }


    /**
     * PLAN-library-template-label-resolution round-2 ruling R2-1, as
     * {@code PLAN-occds-source-domain-by-ig} D1–D4 restate it: an occurrence structure's {@code --}
     * names resolve to the dataset's source domain — the two-letter prefix of the occurrence
     * variables it carries ({@code --SEQ}, {@code --TERM}, {@code --TRT}; a {@code --DECOD} alone
     * is no evidence, owner ruling MED-1 (a)), never its name — and a name carrying another
     * domain's prefix (the store's {@code CM.CMTRT} / {@code AE.AESER} source token) is not
     * demanded of a dataset whose occurrence variables name a different domain.
     */
    @Test
    void theAdamCoreWalkResolvesTheSourceDomainAndDemandsOnlyItsOwnDomainsPrefixedNames()
    {
        StructureLibrary lib = new StructureLibrary();
        lib.published.put("OCCURRENCE DATA STRUCTURE", List.of("STUDYID", "USUBJID", "--SEQ",
                "--TERM", "CMTRT", "AESER", "EXDOSE", "AOCCzzFL"));
        lib.attributes.put("--SEQ", Map.of("description", "XX.--SEQ This would be copied"));
        lib.attributes.put("CMTRT", Map.of("description", "CM.CMTRT"));
        lib.attributes.put("AESER", Map.of("description", "AE.AESER"));
        lib.attributes.put("EXDOSE", Map.of("description", "EX.EXDOSE"));
        lib.attributes.put("STUDYID", Map.of("description", "XX.STUDYID"));
        IDataTable adae = MockTable.of().col("STUDYID", "S").col("USUBJID", "1").col("AESEQ", "1")
                .col("AETERM", "HEADACHE").col("AEDECOD", "HEADACHE").col("AESER", "N")
                .col("AOCC01FL", "Y").name("ADAE").build();
        assertEquals(List.of("STUDYID", "USUBJID", "AESEQ", "AETERM", "AESER", "AOCC01FL"),
                list(LibraryLists.requiredVariables(run(adae, lib), List.of())),
                "AESEQ + AETERM name AE: -- becomes AE, CMTRT (CM) is not demanded, AESER (AE) is");
        assertEquals(List.of("STUDYID", "USUBJID", "AESEQ", "AETERM", "AESER", "AOCC01FL"),
                list(LibraryLists.columnOrderFromLibrary(run(adae, lib), List.of())),
                "the column order is the same walk");
        IDataTable adaeNoTerm = MockTable.of().col("STUDYID", "S").col("USUBJID", "1")
                .col("AESEQ", "1").col("AEDECOD", "HEADACHE").col("AESER", "N").name("ADAE")
                .build();
        assertEquals(List.of("STUDYID", "USUBJID", "AESEQ", "AETERM", "AESER", "AOCCzzFL"),
                list(LibraryLists.requiredVariables(run(adaeNoTerm, lib), List.of())),
                "a resolved --TERM is demanded as AETERM, present or not (and an index template no"
                        + " column matches stays verbatim, as substituteNamingTemplates keeps it)");
        IDataTable adcm = MockTable.of().col("STUDYID", "S").col("USUBJID", "1").col("CMSEQ", "1")
                .col("CMTRT", "ASPIRIN").col("CMDECOD", "ASPIRIN").name("ADCM").build();
        assertEquals(List.of("STUDYID", "USUBJID", "CMSEQ", "CMTRT", "AOCCzzFL"),
                list(LibraryLists.requiredVariables(run(adcm, lib), List.of())),
                "CMSEQ + CMTRT name CM: CMTRT is demanded, AESER (AE) is not — and CMTRT names the"
                        + " Interventions class, so --TERM is not demanded as CMTERM, which SDTM"
                        + " CM does not define (PLAN-bugfix-engine-define BD4 (a) / BD8 (a))");
        IDataTable adcmSeqOnly = MockTable.of().col("STUDYID", "S").col("USUBJID", "1")
                .col("CMSEQ", "1").col("CMDECOD", "ASPIRIN").name("ADCM").build();
        assertEquals(List.of("STUDYID", "USUBJID", "CMSEQ", "CMTERM", "CMTRT", "AOCCzzFL"),
                list(LibraryLists.requiredVariables(run(adcmSeqOnly, lib), List.of())),
                "the BD8 (a) control: CMSEQ alone names no class, so both templates are demanded"
                        + " as before (the pinned gap for that case)");
        // PLAN-bugfix-engine-define BD2 (a): one --SEQ outranks a copied topic column
        IDataTable copiedExtrt = MockTable.of().col("STUDYID", "S").col("USUBJID", "1")
                .col("AESEQ", "1").col("AETERM", "HEADACHE").col("EXTRT", "DRUG").col("AESER", "N")
                .name("ADAE").build();
        assertEquals(List.of("STUDYID", "USUBJID", "AESEQ", "AETERM", "AESER", "AOCCzzFL"),
                list(LibraryLists.requiredVariables(run(copiedExtrt, lib), List.of())),
                "AESEQ is the one --SEQ: the copied EXTRT does not make the dataset multi-domain,"
                        + " so the AE -- names are demanded and EX's carried EXDOSE is not");
        // T16: the same domain set feeds predicate (ii) — a copied AETERM beside CMSEQ is {CM}
        IDataTable cmWithCopiedAeterm = MockTable.of().col("STUDYID", "S").col("USUBJID", "1")
                .col("CMSEQ", "1").col("AETERM", "HEADACHE").name("ADCM").build();
        assertEquals(List.of("STUDYID", "USUBJID", "CMSEQ", "CMTERM", "CMTRT", "AOCCzzFL"),
                list(LibraryLists.requiredVariables(run(cmWithCopiedAeterm, lib), List.of())),
                "CMSEQ + a copied AETERM is {CM}: the published AESER (a carried AE name) is"
                        + " dropped where the two-domain set demanded it; CMSEQ names no class, so"
                        + " CMTERM is demanded");
        // the multi-domain control: two --SEQ prefixes keep every evidenced domain's carried names
        IDataTable twoSeq = MockTable.of().col("STUDYID", "S").col("USUBJID", "1").col("AESEQ", "1")
                .col("CMSEQ", "1").col("EXTRT", "DRUG").name("ADAE").build();
        assertEquals(List.of("STUDYID", "USUBJID", "CMTRT", "AESER", "EXDOSE", "AOCCzzFL"),
                list(LibraryLists.requiredVariables(run(twoSeq, lib), List.of())),
                "AESEQ + CMSEQ (+ EXTRT) is multi-domain {AE, CM, EX}: no -- name is demanded,"
                        + " every carried name of an evidenced domain is, as today");
        IDataTable unconfirmed = MockTable.of().col("STUDYID", "S").col("USUBJID", "1")
                .col("AETERM", "HEADACHE").col("AEDECOD", "HEADACHE").name("ADAE").build();
        assertEquals(List.of("STUDYID", "USUBJID", "AESEQ", "AETERM", "AESER", "AOCCzzFL"),
                list(LibraryLists.requiredVariables(run(unconfirmed, lib), List.of())),
                "no AESEQ: AETERM names AE, so --SEQ is demanded as AESEQ and reported"
                        + " missing (D2: a missing --SEQ must not disarm its own requirement);"
                        + " CMTRT (CM) is dropped");
        IDataTable adaeWithDomain = MockTable.of().col("STUDYID", "S").col("DOMAIN", "AE")
                .col("USUBJID", "1").col("AESEQ", "1").col("AETERM", "HEADACHE")
                .col("AEDECOD", "HEADACHE").col("AESER", "N").col("AOCC01FL", "Y").name("ADAE")
                .build();
        assertEquals(List.of("STUDYID", "USUBJID", "AESEQ", "AETERM", "AESER", "AOCC01FL"),
                list(LibraryLists.requiredVariables(run(adaeWithDomain, lib), List.of())),
                "the occurrence variables give the domain, never a kept SDTM DOMAIN cell");
        IDataTable events = MockTable.of().col("STUDYID", "S").col("USUBJID", "1").col("AESEQ", "1")
                .col("AETERM", "HEADACHE").col("AEDECOD", "HEADACHE").name("ADEVENT").build();
        assertEquals(List.of("STUDYID", "USUBJID", "AESEQ", "AETERM", "AESER", "AOCCzzFL"),
                list(LibraryLists.requiredVariables(run(events, lib), List.of())),
                "D1: the dataset name is not used — ADEVENT's AESEQ / AETERM name AE, so -- is"
                        + " AE and AESER is demanded, CMTRT not");
        IDataTable multi = MockTable.of().col("STUDYID", "S").col("USUBJID", "1").col("AESEQ", "1")
                .col("MHSEQ", "1").col("MHTERM", "ASTHMA").col("AESER", "N").name("ADAE").build();
        assertEquals(List.of("STUDYID", "USUBJID", "AESER", "AOCCzzFL"),
                list(LibraryLists.requiredVariables(run(multi, lib), List.of())),
                "D3: AE and MH both present — no -- name is demanded (so no AETERM), AESER (AE,"
                        + " present) is, CMTRT (CM, absent from the evidence) is not");
        IDataTable copiedAdslDecod = MockTable.of().col("STUDYID", "S").col("USUBJID", "1")
                .col("AETERM", "HEADACHE").col("AEDECOD", "HEADACHE").col("AESER", "N")
                .col("DCDECOD", "COMPLETED").name("ADAE").build();
        assertEquals(List.of("STUDYID", "USUBJID", "AESEQ", "AETERM", "AESER", "AOCCzzFL"),
                list(LibraryLists.requiredVariables(run(copiedAdslDecod, lib), List.of())),
                "owner ruling MED-1 (a): a copied ADSL DCDECOD is no evidence of a DC domain, so"
                        + " the dataset is AE alone and the missing AESEQ is demanded (read as"
                        + " {AE, DC} before, D3 demanded no -- name and AESEQ went unreported)");
        IDataTable dcDecodOnly = MockTable.of().col("STUDYID", "S").col("USUBJID", "1")
                .col("AESER", "N").col("DCDECOD", "COMPLETED").name("ADAE").build();
        assertEquals(List.of("STUDYID", "USUBJID", "CMTRT", "AESER", "EXDOSE", "AOCCzzFL"),
                list(LibraryLists.requiredVariables(run(dcDecodOnly, lib), List.of())),
                "MED-1 (a): DCDECOD alone is no evidence, so the set is empty — -- is not"
                        + " demanded (D4) and no carried name is dropped (review H1); read as {DC}"
                        + " before, -- became DCSEQ / DCTERM and AESER was dropped");
        IDataTable aeDecodOnly = MockTable.of().col("STUDYID", "S").col("USUBJID", "1")
                .col("AEDECOD", "HEADACHE").col("AESER", "N").name("ADAE").build();
        assertEquals(List.of("STUDYID", "USUBJID", "CMTRT", "AESER", "EXDOSE", "AOCCzzFL"),
                list(LibraryLists.requiredVariables(run(aeDecodOnly, lib), List.of())),
                "MED-1 (a): AEDECOD alone names no domain either — the same empty-evidence"
                        + " answer, so -- is not resolved to AE");
        IDataTable noEvidence = MockTable.of().col("STUDYID", "S").col("USUBJID", "1")
                .col("AESER", "N").name("ADAE").build();
        // No occurrence column, so no column heuristic: the define declares the structure.
        StubMetadataProvider define = new StubMetadataProvider().declares("ADAE",
                "OCCURRENCE DATA STRUCTURE");
        assertEquals(List.of("STUDYID", "USUBJID", "CMTRT", "AESER", "EXDOSE", "AOCCzzFL"),
                list(LibraryLists.requiredVariables(run(noEvidence, lib, define, NO_INVENTORY),
                        List.of())),
                "D4 as sharpened (review H1): no occurrence variable — -- stays unresolved and"
                        + " is not demanded, and with no evidence of ANY domain no concrete"
                        + " carried name is dropped (CMTRT and AESER both stay demanded)");
        // A source token whose domain the NAME does not carry (ADSL's DM.ARM) is a copied value,
        // not a prefix: still demanded.
        lib.published.put("SUBJECT LEVEL ANALYSIS DATASET", List.of("STUDYID", "ARM"));
        lib.attributes.put("ARM", Map.of("description", "DM.ARM"));
        IDataTable adsl = MockTable.of().col("STUDYID", "S").col("USUBJID", "1").name("ADSL")
                .build();
        assertEquals(List.of("STUDYID", "ARM"),
                list(LibraryLists.requiredVariables(run(adsl, lib), List.of())));
    }


    @Test
    void theFilteredWalksAnswerTheLegacyRowsAndAnEmptySourceIsAnEmptyList()
    {
        Library lib = new Library();
        lib.domainVariables = List.of(Map.of("name", "USUBJID", "role", "Identifier"),
                Map.of("name", "AESEQ", "role", "Identifier"),
                Map.of("name", "STUDYID", "role", "Other"));
        IDataTable ae = MockTable.of().col("STUDYID", "S").col("USUBJID", "X").col("AESEQ", "1")
                .name("AE").build();
        List<Object> ids = list(
                LibraryLists.datasetFilteredVariables(run(ae, lib), args("role", "Identifier")));
        assertEquals(List.of("USUBJID", "AESEQ"), ids);
        assertEquals(List.of("USUBJID", "AESEQ", "STUDYID"),
                list(LibraryLists.datasetFilteredVariables(run(ae, lib), args(null, null))),
                "no filter: every served variable present in the dataset, in library order");
        lib.domainVariables = List.of();
        assertEquals(List.of(),
                list(LibraryLists.datasetFilteredVariables(run(ae, lib), args("role", "Timing"))));
        // The Model walk substitutes the `--` names with the dataset's prefix on the legacy path.
        lib.modelVariables = List.of(Map.of("name", "--SEQ", "role", "Identifier"),
                Map.of("name", "--TERM", "role", "Topic"),
                Map.of("name", "USUBJID", "role", "Identifier"));
        assertEquals(List.of("AESEQ", "USUBJID"), list(LibraryLists
                .modelFilteredVariables(run(ae, lib), args("role", "Identifier", null))));
        lib.modelVariables = List.of();
        assertEquals(List.of(),
                list(LibraryLists.modelFilteredVariables(run(ae, lib),
                        args("role", "Identifier", null))),
                "own-class walk: an empty source stays an empty list (the old arm)");
    }


    @Test
    void naturalKeyVariablesKeepTheNaturalKeyRolesPresentInTheDataset()
    {
        IDataTable lb = MockTable.of().col("STUDYID", "S").col("USUBJID", "X")
                .col("LBTESTCD", "GLUC").col("VISITNUM", "1").col("LBSPEC", "BLOOD")
                .col("LBMETHOD", "M").col("LBSCAT", "C").name("LB").build();
        Library lib = new Library();
        lib.domainVariables = List.of(Map.of("name", "USUBJID", "role", "Identifier"),
                Map.of("name", "LBTESTCD", "role", "Topic"),
                Map.of("name", "VISITNUM", "role", "Timing"),
                Map.of("name", "LBSPEC", "role", "Grouping Qualifier"),
                Map.of("name", "LBORRES", "role", "Result Qualifier"),
                Map.of("name", "LBMETHOD", "role", "Record Qualifier"),
                Map.of("name", "--SCAT", "role", "Variable Qualifier"),
                Map.of("name", "--SYN", "role", "Synonym Qualifier"));
        assertEquals(List.of("VISITNUM", "LBSPEC", "LBMETHOD", "LBSCAT"),
                list(LibraryLists.naturalKeyVariables(run(lb, lib), List.of())),
                "Identifier / Topic excluded, absent LBORRES / LBSYN dropped, --SCAT resolved");
        lib.domainVariables = List.of();
        assertEquals(List.of(), list(LibraryLists.naturalKeyVariables(run(lb, lib), List.of())));
        assertUnusable(LibraryLists.NATURAL_KEY_VARIABLES, ProviderNeed.Kind.LIBRARY,
                () -> LibraryLists.naturalKeyVariables(run(lb, null), List.of()));
    }


    @Test
    void modelFilteredVariablesWithAModelClassWalksThatClassAndSkipsWhenUnserved()
    {
        IDataTable bw = table("BW", "DOMAIN", "BW");
        Library lib = new Library();
        lib.standardModelVariablesDetailed = List.of(Map.of("name", "BWTESTCD", "role", "Topic"));
        lib.standardModelVariablesForClass = List.of(Map.of("name", "BWTERM", "role", "Topic"),
                Map.of("name", "BWDECOD", "role", "Synonym Qualifier"),
                Map.of("name", "BWSEV", "role", "Record Qualifier"));
        assertEquals(List.of("BWTERM", "BWDECOD", "BWSEV"), list(
                LibraryLists.modelFilteredVariables(run(bw, lib), args(null, null, "EVENTS"))));
        assertEquals("EVENTS", lib.lastModelClassAsked, "the own-class walk is not consulted");
        assertEquals(List.of("BWTERM"),
                list(LibraryLists.modelFilteredVariables(run(bw, lib),
                        args("role", "Topic", "events"))),
                "composes with the role filter; normalised");
        // The legacy fallback is the CLASS-keyed map, with prefix substitution.
        lib.standardModelVariablesForClass = null;
        lib.modelVariables = List.of(Map.of("name", "--TESTCD", "role", "Topic"));
        lib.modelVariablesForClass = List.of(Map.of("name", "--TERM", "role", "Topic"),
                Map.of("name", "STUDYID", "role", "Identifier"));
        assertEquals(List.of("BWTERM", "STUDYID"), list(
                LibraryLists.modelFilteredVariables(run(bw, lib), args(null, null, "EVENTS"))));
        // D-6: a class the library cannot serve SKIPs — never an empty set a membership leaf
        // could silently never-fire against; the own-class arm above keeps List.of().
        lib.modelVariablesForClass = List.of();
        assertUnusable(LibraryLists.GET_MODEL_FILTERED_VARIABLES, ProviderNeed.Kind.LIBRARY,
                () -> LibraryLists.modelFilteredVariables(run(bw, lib),
                        args(null, null, "EVENTS")));
        lib.standardModelVariablesForClass = List.of();
        assertUnusable(LibraryLists.GET_MODEL_FILTERED_VARIABLES, ProviderNeed.Kind.LIBRARY,
                () -> LibraryLists.modelFilteredVariables(run(bw, lib),
                        args(null, null, "EVENTS")));
    }


    @Test
    void validCodelistDatesFiltersByTheStandardOrTheNamedTypesAndSortsTheDates()
    {
        IDataTable dm = dm();
        Library lib = new Library();
        lib.standard = "sdtmig";
        lib.publishedCtPackages = List.of("sdtmct-2024-12-13", "sdtmct-2024-09-26",
                "adamct-2024-09-26", "unknown-pkg", "nodash");
        assertEquals(List.of("2024-09-26", "2024-12-13"),
                list(LibraryLists.validCodelistDates(run(dm, lib), args((String) null))));
        assertEquals(List.of("2024-09-26"), list(LibraryLists.validCodelistDates(run(dm, lib),
                List.of(ConstVector.of(List.of("ADAM"))))), "ct_package_types overrides");
        lib.standard = "unknownstandard";
        assertEquals(List.of(),
                list(LibraryLists.validCodelistDates(run(dm, lib), args((String) null))));
        lib.standard = null;
        assertEquals(List.of(),
                list(LibraryLists.validCodelistDates(run(dm, lib), args((String) null))));
        lib.publishedCtPackages = List.of();
        assertEquals(List.of(),
                list(LibraryLists.validCodelistDates(run(dm, lib), args((String) null))),
                "no published package is an empty answer on a working Library");
    }


    /**
     * C-2 / CE-D4 (PLAN-corej-engine-cdash-metadata): a CDASHIG run's CT is {@code cdashct} AND
     * {@code sdtmct} — 420 of CDASHIG 2.3's 455 codelist references are SDTM CT — so the dates of
     * both roots are valid codelist dates; never another root's.
     */
    @Test
    void validCodelistDatesOfACdashigRunAreTheCdashctAndSdtmctDates()
    {
        Library lib = new Library();
        lib.standard = "cdashig";
        lib.publishedCtPackages = List.of("cdashct-2024-03-29", "sdtmct-2024-09-27",
                "adamct-2024-06-28", "sendct-2024-09-27");
        assertEquals(List.of("2024-03-29", "2024-09-27"),
                list(LibraryLists.validCodelistDates(run(dm(), lib), args((String) null))));
    }


    @Test
    void codelistTermsUnionsTheNamedCodelistsAndSkipsOnAnEmptyUnion()
    {
        Library lib = new Library();
        lib.codelistTerms.put("DOMAIN", List.of("C1", "C2"));
        lib.codelistTerms.put("EXTRA", List.of("C2", "C3"));
        IDataTable dm = dm();
        assertEquals(List.of("C1", "C2", "C3"),
                list(LibraryLists.codelistTerms(run(dm, lib),
                        codelists(List.of("DOMAIN", "EXTRA"), "term", "value"))),
                "union, de-duplicated, order preserved");
        assertEquals(List.of("C1", "C2"), list(LibraryLists.codelistTerms(run(dm, lib),
                codelists(List.of("DOMAIN", "DOMAIN"), "term", "value"))));
        // (term, code) resolves through the getCodelist view's concept ids — getCodelistTerms
        // (submission values) must NOT be consulted for that shape.
        lib.codelists.put("DOMAIN",
                new Codelist("DOMAIN", List.of(new Entry("DM", "Demographics", "C12345"),
                        new Entry("AE", "Adverse Events", "C67890"))));
        assertEquals(List.of("C12345", "C67890"), list(LibraryLists.codelistTerms(run(dm, lib),
                codelists(List.of("DOMAIN"), "term", "code"))));
        assertEquals(List.of("C12345", "C67890"),
                list(LibraryLists.codelistTerms(run(dm, lib),
                        codelists(List.of("DOMAIN"), "term", null))),
                "term level defaults to code");
        // An empty union — no CT package, an unknown codelist — SKIPs: `X not in []` would flag
        // every row.
        lib.codelistTerms.clear();
        assertUnusable(LibraryLists.CODELIST_TERMS, ProviderNeed.Kind.LIBRARY, () -> LibraryLists
                .codelistTerms(run(dm, lib), codelists(List.of("NOSUCH"), "term", "value")));
    }


    @Test
    void theThreeLibraryConditionsAreUnusableOnEveryLibraryWalk()
    {
        Library degraded = new Library();
        degraded.unavailable = true;
        degraded.columnOrder = List.of("STUDYID");
        degraded.domainVariables = List.of(Map.of("name", "STUDYID", "role", "Identifier"));
        IDataTable dm = dm();
        // Condition 1: no provider. Condition 2: degraded and not answerable (fn not applied —
        // the provider is never asked, so the seeded answers above cannot leak through).
        for (Library lib : Arrays.asList(null, degraded))
        {
            assertUnusable(LibraryLists.GET_COLUMN_ORDER_FROM_LIBRARY, ProviderNeed.Kind.LIBRARY,
                    () -> LibraryLists.columnOrderFromLibrary(run(dm, lib), List.of()));
            assertUnusable(LibraryLists.GET_DATASET_FILTERED_VARIABLES, ProviderNeed.Kind.LIBRARY,
                    () -> LibraryLists.datasetFilteredVariables(run(dm, lib),
                            args("role", "Identifier")));
            assertUnusable(LibraryLists.CODELIST_TERMS, ProviderNeed.Kind.LIBRARY,
                    () -> LibraryLists.codelistTerms(run(dm, lib),
                            codelists(List.of("DOMAIN"), "term", "value")));
            assertUnusable(ParentModelColumnOrder.NAME, ProviderNeed.Kind.LIBRARY,
                    () -> ParentModelColumnOrder.evaluate(run(dm, lib),
                            List.of(ConstVector.of("DM"))));
            // PLAN-feature-store-iso3166-countries ISO-T9
            assertUnusable(LibraryLists.REFERENCE_TERMS, ProviderNeed.Kind.LIBRARY,
                    () -> LibraryLists.referenceTerms(run(dm, lib),
                            List.of(ConstVector.of("ISO3166-1-ALPHA3"))));
        }
        assertEquals(0, degraded.asked, "a degraded Library that cannot answer is never asked");
    }


    /**
     * CJ-2 W4 (LOG): every LIBRARY walk that SKIPs says so at INFO before it signals — the rule id,
     * the function and what it resolved, so a skipped rule can be traced to its empty answer.
     */
    @Test
    void everyLibraryWalkSkipLogsTheRuleTheFunctionAndWhatItResolved()
    {
        Library lib = new Library();
        lib.columnOrder = List.of();
        assertEquals(List.of("W4-FN", LibraryLists.GET_COLUMN_ORDER_FROM_LIBRARY, "DM"),
                libraryListsSkip(LibraryLists.GET_COLUMN_ORDER_FROM_LIBRARY,
                        () -> LibraryLists.columnOrderFromLibrary(run(dm(), lib), List.of())));
        IDataTable xyz = table("XYZ", "X", "1");
        assertEquals(
                List.of("W4-FN", LibraryLists.GET_MODEL_COLUMN_ORDER,
                        "null (no product / degraded mode)", "XYZ"),
                libraryListsSkip(LibraryLists.GET_MODEL_COLUMN_ORDER,
                        () -> LibraryLists.modelColumnOrder(run(xyz, lib), List.of())));
        assertEquals(List.of("W4-FN", LibraryLists.GET_PERMITTED_COLUMN_ORDER, "XYZ"),
                libraryListsSkip(LibraryLists.GET_PERMITTED_COLUMN_ORDER,
                        () -> LibraryLists.permittedColumnOrder(run(xyz, lib), List.of())));
        lib.modelColumnOrder.put("XYZ", List.of());
        assertEquals(List.of("W4-FN", LibraryLists.GET_MODEL_COLUMN_ORDER, "empty", "XYZ"),
                libraryListsSkip(LibraryLists.GET_MODEL_COLUMN_ORDER,
                        () -> LibraryLists.modelColumnOrder(run(xyz, lib), List.of())));
        assertEquals(List.of("W4-FN", LibraryLists.VARIABLE_NAMES),
                libraryListsSkip(LibraryLists.VARIABLE_NAMES,
                        () -> LibraryLists.variableNames(run(dm(), lib), List.of())));
        assertEquals(List.of("W4-FN", LibraryLists.STANDARD_DOMAINS),
                libraryListsSkip(LibraryLists.STANDARD_DOMAINS,
                        () -> LibraryLists.standardDomains(run(dm(), lib), List.of())));
        IDataTable bw = table("BW", "DOMAIN", "BW");
        lib.modelVariablesForClass = List.of();
        assertEquals(List.of("W4-FN", LibraryLists.GET_MODEL_FILTERED_VARIABLES, "EVENTS"),
                libraryListsSkip(LibraryLists.GET_MODEL_FILTERED_VARIABLES, () -> LibraryLists
                        .modelFilteredVariables(run(bw, lib), args(null, null, "EVENTS"))));
        assertEquals(List.of("W4-FN", LibraryLists.CODELIST_TERMS, List.of("NOSUCH")),
                libraryListsSkip(LibraryLists.CODELIST_TERMS,
                        () -> LibraryLists.codelistTerms(run(dm(), lib),
                                codelists(List.of("NOSUCH"), "term", "value"))));
    }


    /**
     * CJ-2 W4 (LOG): a structure-keyed walk no token resolves logs the run's declared products —
     * {@code <unknown>} when it declares none — the dataset, and the tokens and subclasses tried.
     */
    @Test
    void aStructureKeyedSkipLogsTheDeclaredProductsOrUnknown()
    {
        StructureLibrary lib = new StructureLibrary();
        IDataTable adsl = MockTable.of().col("STUDYID", "S").col("USUBJID", "1").name("ADSL")
                .build();
        List<Object> declared = libraryListsSkip(LibraryLists.REQUIRED_VARIABLES,
                () -> LibraryLists.requiredVariables(run(adsl, lib), List.of()));
        assertEquals(
                List.of("W4-FN", LibraryLists.REQUIRED_VARIABLES, List.of("adamig-1-3"), "ADSL"),
                declared.subList(0, 4));
        assertEquals(6, declared.size(), "the tokens and the subclasses tried close the record");
        lib.declaredProducts = List.of();
        assertEquals(List.of("W4-FN", LibraryLists.EXPECTED_VARIABLES, "<unknown>", "ADSL"),
                libraryListsSkip(LibraryLists.EXPECTED_VARIABLES,
                        () -> LibraryLists.expectedVariables(run(adsl, lib), List.of())).subList(0,
                                4));
    }


    /**
     * CJ-2 W4 (LOG): the shared provider gate ({@code ListFunctionSupport.library}) logs which of
     * its SKIP conditions applied — no provider; a Library that could not be consulted, worded
     * apart for a run that asked for the Define-XML fallback but has no define — and condition 3
     * ({@code degradedAnswer}) logs the empty answer of an engaged fallback.
     */
    @Test
    void theProviderGateLogsWhichSkipConditionApplied()
    {
        IDataTable dm = dm();
        LogRecord none = supportSkip(LibraryLists.VARIABLE_NAMES,
                () -> LibraryLists.variableNames(run(dm, null), List.of()));
        assertTrue(none.getMessage().contains("Library provider not available"), none.getMessage());
        Library degraded = new Library();
        degraded.unavailable = true;
        LogRecord unconsulted = supportSkip(LibraryLists.VARIABLE_NAMES,
                () -> LibraryLists.variableNames(run(dm, degraded), List.of()));
        assertTrue(unconsulted.getMessage().contains("the CDISC Library could not be consulted"),
                unconsulted.getMessage());
        System.setProperty(LibraryAnswerability.DEGRADED_DEFINE_FALLBACK_PROPERTY, "true");
        try
        {
            LogRecord requested = supportSkip(LibraryLists.VARIABLE_NAMES,
                    () -> LibraryLists.variableNames(run(dm, degraded), List.of()));
            assertTrue(requested.getMessage().contains("define fallback requested"),
                    requested.getMessage());
        }
        finally
        {
            System.clearProperty(LibraryAnswerability.DEGRADED_DEFINE_FALLBACK_PROPERTY);
        }
        LogRecord engaged = supportSkip("fn", () -> ListFunctionSupport.degradedAnswer(degraded,
                run(dm, degraded), "fn", List.of()));
        assertTrue(engaged.getMessage().contains("define fallback engaged"), engaged.getMessage());
        assertEquals(List.of("W4-FN", "fn"), Arrays.asList(engaged.getParameters()));
    }


    /** The one INFO record a LIBRARY walk's SKIP logged, as its parameters. */
    private static List<Object> libraryListsSkip(String function, Runnable body)
    {
        try (LoggerCapture log = LoggerCapture.attach(LibraryLists.class.getName()))
        {
            assertUnusable(function, ProviderNeed.Kind.LIBRARY, body);
            List<LogRecord> records = log.records();
            assertEquals(1, records.size(), () -> function + ": " + log.messages());
            assertEquals(Level.INFO, records.get(0).getLevel(), function);
            return Arrays.asList(records.get(0).getParameters());
        }
    }


    /** The one INFO record the provider gate logged for a SKIP, its parameters checked. */
    private static LogRecord supportSkip(String function, Runnable body)
    {
        try (LoggerCapture log = LoggerCapture.attach(ListFunctionSupport.class.getName()))
        {
            assertUnusable(function, ProviderNeed.Kind.LIBRARY, body);
            List<LogRecord> records = log.records();
            assertEquals(1, records.size(), () -> function + ": " + log.messages());
            assertEquals(Level.INFO, records.get(0).getLevel(), function);
            assertEquals(List.of("W4-FN", function), Arrays.asList(records.get(0).getParameters()),
                    function);
            return records.get(0);
        }
    }

    // ============================================================ the parent walk (per row, D2)


    @Test
    void parentModelColumnOrderAnswersEachRowsParentAndSharesOneListPerParent()
    {
        // One SUPPQUAL carrying several parents: each row is checked against ITS parent's model
        // order; rows naming the same parent share one list instance (the per-row membership arm
        // folds it once per run of rows); a blank or unresolved parent answers the empty list.
        IDataTable supp = MockTable.of().col("RDOMAIN", "AE", "DM", "", "ZZ", "AE")
                .col("QNAM", "AETERM", "ARM", "X", "AETERM", "AEDECOD").name("SUPPQUAL").build();
        Library lib = new Library();
        lib.modelColumnOrder.put("AE", List.of("STUDYID", "AETERM", "AEDECOD"));
        lib.modelColumnOrder.put("DM", List.of("STUDYID", "ARM"));
        DatasetResolver.WithInventory study = inventory(
                Map.of("AE", table("AE", "AETERM", "x"), "DM", table("DM", "ARM", "x")));
        Vector answer = ParentModelColumnOrder.evaluate(run(supp, lib, null, study),
                List.of(column(supp, "RDOMAIN")));
        assertTrue(answer instanceof ComputedVector, "a per-row list, not a broadcast constant");
        assertEquals(List.of("STUDYID", "AETERM", "AEDECOD"), answer.value(0).present());
        assertEquals(List.of("STUDYID", "ARM"), answer.value(1).present());
        assertEquals(List.of(), answer.value(2).present(), "a blank parent");
        assertEquals(List.of(), answer.value(3).present(), "a parent no dataset carries");
        assertSame(answer.value(0).present(), answer.value(4).present(),
                "the same parent shares the same list instance");
    }


    @Test
    void d2_aSplitParentResolvesThroughEveryMemberOfItsFamily()
    {
        // The shape census defect D2: LB is submitted as LBCH + LBHE, no dataset is named LB.
        // The retired operation resolved the parent by member name and SKIPPED the rule; the
        // function unions the model orders of every member whose data-driven domain is LB.
        IDataTable supplb = MockTable.of().col("RDOMAIN", "LB", "LB").col("QNAM", "LBTESTCD", "LBX")
                .name("SUPPLB").build();
        IDataTable lbch = table("LBCH", "DOMAIN", "LB");
        IDataTable lbhe = table("LBHE", "DOMAIN", "LB");
        Library lib = new Library();
        lib.modelColumnOrder.put("LBCH", List.of("STUDYID", "LBTESTCD"));
        lib.modelColumnOrder.put("LBHE", List.of("STUDYID", "LBTEST"));
        Map<String, IDataTable> family = new LinkedHashMap<>();
        family.put("LBCH", lbch);
        family.put("LBHE", lbhe);
        Vector answer = ParentModelColumnOrder.evaluate(run(supplb, lib, null, inventory(family)),
                List.of(column(supplb, "RDOMAIN")));
        assertEquals(List.of("STUDYID", "LBTESTCD", "LBTEST"), answer.value(0).present(),
                "the union over the members, in inventory order");
        // A resolver without an inventory keeps the direct resolve (the pre-D2 reach).
        assertUnusable(ParentModelColumnOrder.NAME, ProviderNeed.Kind.LIBRARY,
                () -> ParentModelColumnOrder.evaluate(run(supplb, lib, null, NO_INVENTORY),
                        List.of(column(supplb, "RDOMAIN"))));
        lib.modelColumnOrder.put("LB", List.of("STUDYID", "LBTESTCD"));
        Vector direct = ParentModelColumnOrder.evaluate(
                run(supplb, lib, null, name -> "LB".equals(name) ? lbch : null),
                List.of(column(supplb, "RDOMAIN")));
        assertEquals(List.of("STUDYID", "LBTESTCD"), direct.value(1).present());
    }


    @Test
    void parentModelColumnOrderSkipsWhenNoParentResolvesOrTheLibraryHasNoProduct()
    {
        Library lib = new Library();
        lib.modelColumnOrder.put("AE", List.of("AETERM"));
        DatasetResolver.WithInventory study = inventory(Map.of("AE", table("AE", "AETERM", "x")));
        IDataTable supp = MockTable.of().col("RDOMAIN", "ZZ", "").col("QNAM", "A", "B")
                .name("SUPPZZ").build();
        assertUnusable(
                ParentModelColumnOrder.NAME, ProviderNeed.Kind.LIBRARY, () -> ParentModelColumnOrder
                        .evaluate(run(supp, lib, null, study), List.of(column(supp, "RDOMAIN"))),
                "no row resolves a parent");
        // An absent RDOMAIN column folds to blank on every row (D4) — the same SKIP the retired
        // operation gave for a table without the column (D-W4-2 keeps the verdict).
        assertUnusable(ParentModelColumnOrder.NAME, ProviderNeed.Kind.LIBRARY,
                () -> ParentModelColumnOrder.evaluate(run(supp, lib, null, study),
                        List.of(ConstVector.of(""))));
        // A resolved parent the Library cannot serve (null: no product) SKIPs the whole rule, as
        // get_model_column_order does.
        IDataTable suppae = MockTable.of().col("RDOMAIN", "AE").col("QNAM", "A").name("SUPPAE")
                .build();
        lib.modelColumnOrder.clear();
        assertUnusable(ParentModelColumnOrder.NAME, ProviderNeed.Kind.LIBRARY,
                () -> ParentModelColumnOrder.evaluate(run(suppae, lib, null, study),
                        List.of(column(suppae, "RDOMAIN"))));
    }


    /**
     * CL-F1 LOW-3: with several parents whose walks are all empty, the cause is the store's when a
     * class places ANY of them, whatever order the rows name them in; the data's when none is
     * placed. It used to follow the first empty parent only.
     */
    @Test
    void parentModelColumnOrderSkipCauseDoesNotDependOnTheParentsOrder()
    {
        Library lib = new Library();
        lib.modelColumnOrder.put("AE", List.of());
        lib.modelColumnOrder.put("ZZ", List.of());
        DatasetResolver.WithInventory study = inventory(
                Map.of("AE", table("AE", "AETERM", "x"), "ZZ", table("ZZ", "ZZX", "x")));
        IDataTable aeFirst = MockTable.of().col("RDOMAIN", "AE", "ZZ").col("QNAM", "A", "B")
                .name("SUPPQUAL").build();
        IDataTable zzFirst = MockTable.of().col("RDOMAIN", "ZZ", "AE").col("QNAM", "A", "B")
                .name("SUPPQUAL").build();
        for (IDataTable supp : List.of(aeFirst, zzFirst))
        {
            assertUnusable(ParentModelColumnOrder.NAME, ProviderNeed.Kind.LIBRARY,
                    () -> ParentModelColumnOrder.evaluate(run(supp, lib, null, study),
                            List.of(column(supp, "RDOMAIN"))),
                    ProviderSkipCause.INPUT_UNRESOLVED);
        }
        lib.datasetClass.put("AE", "EVENTS");
        for (IDataTable supp : List.of(aeFirst, zzFirst))
        {
            assertUnusable(ParentModelColumnOrder.NAME, ProviderNeed.Kind.LIBRARY,
                    () -> ParentModelColumnOrder.evaluate(run(supp, lib, null, study),
                            List.of(column(supp, "RDOMAIN"))),
                    ProviderSkipCause.STORE_UNSERVABLE);
        }
    }


    /**
     * BACKLOG row "data-driven skips carry the store's skip cause" (member review RV-O22-M-A
     * LOW-4): no parent resolving follows from the data ({@code INPUT_UNRESOLVED}: no row names a
     * parent, or the study has no dataset of that name), as does an empty walk of a parent no class
     * places; {@code null} for a parent, and an empty walk of a parent a class places, are the
     * store's.
     */
    @Test
    void parentModelColumnOrderSkipCauseIsTheDataWhenTheDataResolvesNoParent()
    {
        Library lib = new Library();
        lib.modelColumnOrder.put("AE", List.of("AETERM"));
        DatasetResolver.WithInventory study = inventory(Map.of("AE", table("AE", "AETERM", "x")));
        IDataTable suppzz = MockTable.of().col("RDOMAIN", "ZZ", "").col("QNAM", "A", "B")
                .name("SUPPZZ").build();
        assertUnusable(ParentModelColumnOrder.NAME, ProviderNeed.Kind.LIBRARY,
                () -> ParentModelColumnOrder.evaluate(run(suppzz, lib, null, study),
                        List.of(column(suppzz, "RDOMAIN"))),
                ProviderSkipCause.INPUT_UNRESOLVED);
        assertUnusable(
                ParentModelColumnOrder.NAME, ProviderNeed.Kind.LIBRARY, () -> ParentModelColumnOrder
                        .evaluate(run(suppzz, lib, null, study), List.of(ConstVector.of(""))),
                ProviderSkipCause.INPUT_UNRESOLVED);
        IDataTable suppae = MockTable.of().col("RDOMAIN", "AE").col("QNAM", "A").name("SUPPAE")
                .build();
        lib.modelColumnOrder.put("AE", List.of());
        assertUnusable(ParentModelColumnOrder.NAME, ProviderNeed.Kind.LIBRARY,
                () -> ParentModelColumnOrder.evaluate(run(suppae, lib, null, study),
                        List.of(column(suppae, "RDOMAIN"))),
                ProviderSkipCause.INPUT_UNRESOLVED);
        lib.datasetClass.put("AE", "EVENTS");
        assertUnusable(ParentModelColumnOrder.NAME, ProviderNeed.Kind.LIBRARY,
                () -> ParentModelColumnOrder.evaluate(run(suppae, lib, null, study),
                        List.of(column(suppae, "RDOMAIN"))),
                ProviderSkipCause.STORE_UNSERVABLE);
        lib.modelColumnOrder.clear();
        assertUnusable(ParentModelColumnOrder.NAME, ProviderNeed.Kind.LIBRARY,
                () -> ParentModelColumnOrder.evaluate(run(suppae, lib, null, study),
                        List.of(column(suppae, "RDOMAIN"))),
                ProviderSkipCause.STORE_UNSERVABLE);
    }

    // ============================================================ the DEFINE walks


    @Test
    void theDefineWalksReadTheDefineAndOnlyTheKeySetSkipsWhenEmpty()
    {
        Define define = new Define();
        define.datasetNames = List.of("dm", "Ae");
        define.columnOrder.put("DM", List.of("STUDYID", "USUBJID", "SEX"));
        define.keys.put("DM", List.of("STUDYID", "USUBJID"));
        IDataTable dm = dm();
        assertEquals(
                List.of("DM", "AE"), list(DefineLists
                        .defineDatasetNames(run(dm, null, define, NO_INVENTORY), List.of())),
                "upper-cased (FU-2)");
        assertEquals(List.of("STUDYID", "USUBJID", "SEX"), list(
                DefineLists.defineVariableNames(run(dm, null, define, NO_INVENTORY), List.of())));
        assertEquals(List.of("STUDYID", "USUBJID"), list(
                DefineLists.defineKeyVariables(run(dm, null, define, NO_INVENTORY), List.of())));
        define.columnOrder.clear();
        define.datasetNames = List.of();
        assertEquals(List.of(), list(
                DefineLists.defineVariableNames(run(dm, null, define, NO_INVENTORY), List.of())));
        assertEquals(List.of(), list(
                DefineLists.defineDatasetNames(run(dm, null, define, NO_INVENTORY), List.of())));
        // PMDA-SD1152 M4: an empty key set would collapse the uniqueness key to the constant
        // anchor and flag every record — it SKIPs.
        define.keys.clear();
        assertUnusable(DefineLists.DEFINE_KEY_VARIABLES, ProviderNeed.Kind.DEFINE, () -> DefineLists
                .defineKeyVariables(run(dm, null, define, NO_INVENTORY), List.of()));
        EvalRun noDefine = run(dm, null, null, NO_INVENTORY);
        assertUnusable(DefineLists.DEFINE_VARIABLE_NAMES, ProviderNeed.Kind.DEFINE,
                () -> DefineLists.defineVariableNames(noDefine, List.of()), "no Define-XML");
        assertUnusable(DefineLists.DEFINE_DATASET_NAMES, ProviderNeed.Kind.DEFINE,
                () -> DefineLists.defineDatasetNames(noDefine, List.of()), "no Define-XML");
        assertUnusable(DefineLists.DEFINE_KEY_VARIABLES, ProviderNeed.Kind.DEFINE,
                () -> DefineLists.defineKeyVariables(noDefine, List.of()), "no Define-XML");
    }

    // ============================================================ the inventory / schema walks


    @Test
    void theInventoryWalksEnumerateTheStudyAndAreLoudWithoutAnInventory()
    {
        IDataTable lbch = table("LBCH", "DOMAIN", "LB");
        IDataTable supp = MockTable.of().col("RDOMAIN", "LB").name("SUPPLB").build();
        DatasetResolver.WithInventory study = inventory(new LinkedHashMap<>(
                Map.of("lbch", lbch, "dm", table("DM", "DOMAIN", "DM"), "supplb", supp)));
        List<Object> names = list(
                InventoryLists.datasetNames(run(supp, null, null, study), List.of()));
        assertEquals(Set.of("LBCH", "DM", "SUPPLB"), Set.copyOf(names),
                "member names, upper-cased");
        List<Object> domains = list(
                InventoryLists.studyDomains(run(supp, null, null, study), List.of()));
        assertEquals(Set.of("LB", "DM", ""), Set.copyOf(domains),
                "J7: the DOMAIN cell, so a split LB matches RDOMAIN=LB; SUPP contributes \"\"");
        assertEquals(List.of("RDOMAIN"), list(InventoryLists
                .columnOrderFromDataset(run(supp, null, null, NO_INVENTORY), List.of())));
        // D-W4-5: a resolver that cannot enumerate the study is a wiring defect — loud, never [].
        EvalRun noInventory = run(supp, null, null, NO_INVENTORY);
        assertLoud(InventoryLists.DATASET_NAMES,
                () -> InventoryLists.datasetNames(noInventory, List.of()));
        assertLoud(InventoryLists.STUDY_DOMAINS,
                () -> InventoryLists.studyDomains(noInventory, List.of()));
        assertLoud(InventoryLists.SPLIT_SIBLING_LENGTH_MISMATCH,
                () -> InventoryLists.splitSiblingLengthMismatch(noInventory, List.of()));
    }


    /**
     * Runbook W2 SD (owner 2026-10-04, "compare both values upper case"; W2-D13): study_domains()
     * lists each DOMAIN value upper-cased (Locale.ROOT) and once after upper-casing, so a lower- or
     * mixed-case DOMAIN cell ({@code lb}, {@code Lb}) is listed once as {@code LB} and an
     * upper-case {@code RDOMAIN} compare matches it; the no-domain {@code ""} is kept.
     */
    @Test
    void studyDomainsListsEachDomainUpperCasedAndOnce()
    {
        Map<String, IDataTable> tables = new LinkedHashMap<>();
        tables.put("lb1", table("LB1", "DOMAIN", "lb"));
        tables.put("lb2", table("LB2", "DOMAIN", "Lb"));
        tables.put("lb3", table("LB3", "DOMAIN", "LB"));
        tables.put("dm", table("DM", "DOMAIN", "dm"));
        tables.put("supplb", MockTable.of().col("RDOMAIN", "LB").name("SUPPLB").build());
        IDataTable dm = tables.get("dm");
        List<Object> domains = list(
                InventoryLists.studyDomains(run(dm, null, null, inventory(tables)), List.of()));
        assertEquals(List.of("LB", "DM", ""), domains,
                "upper-cased, de-duplicated after upper-casing, first-seen order, \"\" kept");
    }


    @Test
    void splitSiblingLengthMismatchReportsTheDivergingVariablesOfAFamily()
    {
        IDataTable lb1 = MockTable.of().col("DOMAIN", "LB").col("LBORRES", "x").col("LBTEST", "t")
                .colMeta("LBORRES", null, 20, null).colMeta("LBTEST", null, 30, null).name("LB1")
                .build();
        IDataTable lb2 = MockTable.of().col("DOMAIN", "LB").col("LBORRES", "y").col("LBTEST", "u")
                .colMeta("LBORRES", null, 40, null).colMeta("LBTEST", null, 30, null).name("LB2")
                .build();
        assertEquals(List.of("LBORRES"),
                list(InventoryLists.splitSiblingLengthMismatch(
                        run(lb1, null, null, inventory(Map.of("LB1", lb1, "LB2", lb2))),
                        List.of())),
                "only LBORRES diverges (20 vs 40)");
        assertEquals(List.of(),
                list(InventoryLists.splitSiblingLengthMismatch(
                        run(lb1, null, null, inventory(Map.of("LB1", lb1))), List.of())),
                "a single-member family cannot diverge");
    }


    @Test
    void duplicateLabelVariablesReportsEveryColumnOfASharedLabelInColumnOrder()
    {
        IDataTable ae = MockTable.of().col("AESTDTC", "x").col("AEENDTC", "y").col("AETERM", "z")
                .col("AEDECOD", "w").col("AELLT", "v").col("AESEV", "u")
                .colMeta("AESTDTC", "Start Date/Time", 0, null)
                .colMeta("AEENDTC", "End Date/Time", 0, null)
                .colMeta("AETERM", "Reported Term", 0, null)
                .colMeta("AEDECOD", "Reported Term", 0, null)
                .colMeta("AELLT", "Reported Term", 0, null).colMeta("AESEV", "Severity", 0, null)
                .name("AE").build();
        assertEquals(List.of("AETERM", "AEDECOD", "AELLT"), list(InventoryLists
                .duplicateLabelVariables(run(ae, null, null, NO_INVENTORY), List.of())));
        IDataTable unique = MockTable.of().col("AESTDTC", "x").col("AETERM", "z")
                .colMeta("AESTDTC", "Start Date/Time", 0, null)
                .colMeta("AETERM", "Reported Term", 0, null).name("AE").build();
        assertEquals(List.of(), list(InventoryLists
                .duplicateLabelVariables(run(unique, null, null, NO_INVENTORY), List.of())));
        IDataTable unlabelled = MockTable.of().col("AAA", "x").col("BBB", "y").name("AE").build();
        assertEquals(List.of(),
                list(InventoryLists.duplicateLabelVariables(
                        run(unlabelled, null, null, NO_INVENTORY), List.of())),
                "blank / absent labels are not a duplicate bucket");
    }

    // ============================================================ minus


    @Test
    void minusIsTheOrderPreservingDifferenceOfItsListOperands()
    {
        assertEquals(List.of("A", "C"), minus(List.of("A", "B", "C"), List.of("B")));
        assertEquals(List.of(), minus(List.of(), List.of("B")), "an empty minuend");
        assertEquals(List.of("A", "B"), minus(List.of("A", "B"), List.of()));
        assertEquals(List.of("A", "B", "A"), minus(List.of("A", "B", "A", "C"), List.of("C")),
                "duplicates in the minuend are preserved");
        // runbook W4 M2: a scalar operand is a rule ERROR, no longer its own singleton
        assertThrows(RuleDefinitionException.class, () -> minus("SOLO", "OTHER"));
        assertThrows(RuleDefinitionException.class, () -> minus("X", List.of("X")));
        assertEquals(List.of("A", "B"), minus(List.of("A", "B"), null),
                "a subtrahend binding that evaluates to nothing removes nothing");
        assertEquals(List.of("SDESIGN"),
                minus(List.of("AGEU", "SDESIGN", "ARM"), List.of("AGEU", "ARM")),
                "the SEND-0247 shape: the authored literals absent from the data");
    }


    @Test
    void minusKeepsAMissingElementsIdentityAndComparesATupleByItsComponents()
    {
        // D34 #5-2: subtracting a present "." does not remove the missing element, and the
        // missing survives as itself, not as its "." rendering.
        assertEquals(List.of("X", MissingValue.MIS),
                minus(List.of("X", MissingValue.MIS), List.of(".")));
        assertEquals(List.of("."),
                minus(List.of(".", MissingValue.MIS), List.of(MissingValue.MIS)));
        assertEquals(List.of("X"),
                minus(List.of("X", MissingValue.MIS_A), List.of(MissingValue.MIS_A)),
                "the same missing is removed");
        // I6 (PLAN-no-null-list-elements residual, fixed in W4): a tuple element compares by its
        // components — the rendering "[A, B]" is NOT the tuple ["A", "B"].
        List<Object> ab = List.of("A", "B");
        List<Object> cd = List.of("C", "D");
        assertEquals(List.of(List.of("C", "D")),
                minus(List.of(ab, cd), List.of(List.of("A", "B"))));
        assertEquals(List.of(List.of("A", "B"), List.of("C", "D")),
                minus(List.of(ab, cd), List.of("[A, B]")),
                "a present string equal to the tuple's rendering removes nothing");
        assertEquals(List.of(List.of("A", MissingValue.MIS)),
                minus(List.of(List.of("A", MissingValue.MIS)), List.of(List.of("A", "."))),
                "a missing component keeps its identity inside the tuple");
    }


    @Test
    void minusRefusesAnArrayLoudlyAndAPerRowOperandAtLoad() throws Exception
    {
        EvalRun run = run(dm(), null, null, NO_INVENTORY);
        IllegalStateException array = assertThrows(IllegalStateException.class,
                () -> Minus.evaluate(run, List.of(ConstVector.of(new String[]
                {
                        "A", "B"
                }), ConstVector.of(List.of("B")))));
        assertEquals("an array is not a list value (NNL §1)", array.getMessage());
        // A list binding computed per row over a dataset-level list (upper($list)) holds the same
        // list on every row — its dataset-level value is what minus reads (the SEND-0012 chain).
        Vector sameEveryRow = new ComputedVector(3, DataValueType.STRING, _ -> List.of("A", "B"));
        assertEquals(List.of("A"),
                list(Minus.evaluate(run, List.of(sameEveryRow, ConstVector.of(List.of("B"))))));
        // A genuinely per-row binding is the retired operation's runtime refusal, kept at load.
        Rule perRow = rule("not empty($m)", List.of("$m"), "$u", "upper(USUBJID)", "$s",
                "distinct(DOMAIN)", "$m", "minus($u, subtract=$s)");
        assertNotNull(perRow.getLoadError());
        assertTrue(
                perRow.getLoadError().contains("OPERATION_READS_CURSOR_BINDING")
                        && perRow.getLoadError().contains("the list function minus(…)"),
                perRow.getLoadError());
    }

    // ============================================================ classification (D-W4-6)


    @Test
    void theStudyLevelListFunctionsDoNotReadThePrimaryDatasetAndMinusFollowsItsOperands()
        throws Exception
    {
        // The study-level arm is reached through Output_Variables (a `$` output is walked) and
        // through a binary Check; a Check that is itself a call (contains_all, empty, …) reads the
        // primary dataset by the classifier's standing rule, before and after wave 4.
        Rule outputs = rule("ds_exists(\"DM\")", List.of("$missing_datasets"), "$study_datasets",
                "dataset_names()", "$define_datasets", "define_dataset_names()",
                "$missing_datasets", "minus($define_datasets, subtract=$study_datasets)");
        assertNull(outputs.getLoadError(), outputs.getLoadError());
        assertFalse(StudyRuleClassifier.readsPrimaryDataset(outputs),
                "dataset_names / define_dataset_names / minus over them: the study inventory");
        Rule overAColumn = rule("ds_exists(\"DM\")", List.of("$missing"), "$present",
                "distinct(TSPARMCD)", "$missing",
                "minus([\"AGEU\", \"SDESIGN\"], subtract=$present)");
        assertNull(overAColumn.getLoadError(), overAColumn.getLoadError());
        assertTrue(StudyRuleClassifier.readsPrimaryDataset(overAColumn),
                "minus is study-safe only when every operand is");
        Rule domains = rule("SRCDOM not in $sdtm_domains", List.of("SRCDOM"), "$sdtm_domains",
                "standard_domains()");
        assertTrue(StudyRuleClassifier.readsPrimaryDataset(domains), "SRCDOM is a column read");
        Rule sd0061 = rule("not contains_all($study_datasets, $define_datasets)",
                List.of("$missing_datasets"), "$study_datasets", "dataset_names()",
                "$define_datasets", "define_dataset_names()", "$missing_datasets",
                "minus($define_datasets, subtract=$study_datasets)");
        assertTrue(StudyRuleClassifier.readsPrimaryDataset(sd0061),
                "a call Check reads the primary dataset — unchanged by the port");
    }


    @Test
    void aMinusBindingDerivesAsAnOutputWhileTheOtherListBindingsAreBulk() throws Exception
    {
        // D-W4-13: the deriver's one list-valued exception — minus's result IS the finding.
        Rule rule = rule("record_count() > 0", List.of(), "$terms",
                "codelist_terms(codelists=[\"DOMAIN\"], level=\"term\", returntype=\"value\")",
                "$present", "distinct(DOMAIN)", "$missing",
                "minus([\"AE\", \"DM\"], subtract=$present)");
        assertNull(rule.getLoadError(), rule.getLoadError());
        List<String> derived = OutputVariableDeriver.derive(rule);
        assertTrue(derived.contains("$missing"), derived.toString());
        assertFalse(derived.contains("$terms"), derived.toString());
    }


    @Test
    void aDefineWalkIsACallNotAMetadataOperandDespiteItsNamePrefix()
    {
        // DomainScan / MetadataExprScan key the define_variable_* / define_dataset_* OPERANDS by
        // prefix; a registry CALL takes the call arm — an aggregate with no operands is a
        // dataset-level fact, and its provider need is the descriptor's DEFINE capability.
        Expr call = CheckExpressionParser.parse("define_variable_names()");
        assertEquals(Domain.DATASET, DomainScan.infer(call, BindingDomains.NONE));
        assertTrue(ProviderNeeds.ofExpr(call).define());
        assertFalse(ProviderNeeds.ofExpr(call).library());
        assertEquals(Domain.ROW,
                DomainScan.infer(
                        CheckExpressionParser
                                .parse("QNAM in get_parent_model_column_order(RDOMAIN)"),
                        BindingDomains.NONE),
                "the parent column carries the ROW demand (D-W4-2)");
        assertEquals(Domain.DATASET, DomainScan.infer(CheckExpressionParser.parse(
                "not contains_all($dataset_vars, get_model_filtered_variables(model_class=\"Findings\"))"),
                BindingDomains.NONE));
    }


    /**
     * Combined review of runbook W2–W8, W4 M2 (root cause): {@code upper} / {@code lower} over a
     * dataset-level operand is ONE constant — the fold runs once and answers a {@link ConstVector}
     * — so {@code $dataset_variables_upper = upper($dataset_variables)} stays a dataset-level list
     * on a zero-row dataset too, and {@code minus} over it answers the real set difference. Pre-fix
     * the fold answered a per-row {@link ComputedVector} with no row 0 (the assertInstanceOf is
     * red), and minus read an empty subtrahend ([STUDYID, DOMAIN, USUBJID]).
     */
    @Test
    void upperOverADatasetLevelListIsOneConstantAndMinusOverItHoldsOnAZeroRowTable()
    {
        IDataTable empty = MockTable.of().col("STUDYID").col("DOMAIN").name("DM").build();
        EvalRun run = EvalRun.fullRange(EvaluationContext.builder().table(empty).build());
        assertEquals(0, run.rowCount(), "the fixture is a zero-row dataset");
        ConstVector folded = assertInstanceOf(ConstVector.class,
                caseFold("upper").apply(run, List.of(ConstVector.of(List.of("studyid", "Domain")))),
                "upper over a broadcast list is one broadcast constant");
        assertEquals(List.of("STUDYID", "DOMAIN"), folded.typed().present());
        Vector answer = Minus.evaluate(run,
                List.of(ConstVector.of(List.of("STUDYID", "DOMAIN", "USUBJID")), folded));
        assertEquals(List.of("USUBJID"),
                assertInstanceOf(ConstVector.class, answer).typed().present(),
                "the set difference, not the whole minuend");
        // The scalar and missing arms of the same fast path: a string constant folds once; a
        // missing constant is handed through as the very same vector (identity kept, D36).
        assertEquals("ab",
                assertInstanceOf(ConstVector.class,
                        caseFold("lower").apply(run, List.of(ConstVector.of("AB")))).typed()
                                .present());
        ConstVector missing = ConstVector.computedMissing();
        assertSame(missing, caseFold("upper").apply(run, List.of(missing)));
    }


    private static net.cumba.corej.core.expr.eval.EvalFunction caseFold(String name)
    {
        return Objects.requireNonNull(
                Objects.requireNonNull(FunctionRegistry.descriptor(name), name).fn(), name);
    }

    // ============================================================ the compile seam (D-W4-3)


    @Test
    void theSeamHoldsTheStaticParametersToLiteralsAndTheirVocabularies() throws Exception
    {
        assertLoadError("codelist_terms(codelists=[DOMAIN], level=\"term\", returntype=\"value\")",
                "takes a list of string literals", "\"DOMAIN\"");
        assertLoadError("codelist_terms(codelists=\"DOMAIN\", level=\"term\")",
                "argument 'codelists'", "takes a list of strings");
        assertLoadError("codelist_terms(codelists=[\"DOMAIN\"], level=DOMAIN)", "argument 'level'",
                "static string literal");
        assertLoadError("codelist_terms(codelists=[\"DOMAIN\"], level=\"bogus\")",
                "unknown `level` value `bogus`", "codelist", "term");
        assertLoadError(
                "codelist_terms(codelists=[\"DOMAIN\"], level=\"term\", returntype=\"text\")",
                "unknown `returntype` value `text`", "pref_term");
        assertLoadError("valid_codelist_dates(ct_package_types=[SDTM])",
                "takes a list of string literals", "\"SDTM\"");
        assertLoadError("minus(value=[AGEU, SDESIGN], subtract=$p)",
                "takes a list of string literals", "\"AGEU\"");
        assertLoadError("get_model_filtered_variables(key_name=\"valueList\", key_value=\"DM\")",
                "`key_name` `valueList`", "can never match");
        for (String key : LibraryVariableAttributes.KEYS)
        {
            assertLoadError("get_dataset_filtered_variables(key_name=\"Core\")", key);
        }
        assertLoadError("get_model_filtered_variables(model_class=\"EVENT\")",
                "unknown `model_class` value `EVENT`", "EVENTS");
        assertLoadError("get_model_filtered_variables(model_class=\"special-purpose datasets\")",
                "unknown `model_class`");
        assertLoadError("get_column_order_from_library(key_name=\"role\")", "key_name");
        assertLoadError("get_model_column_order(model_class=\"EVENTS\")", "model_class");
        assertLoadError("required_variables(USUBJID)", "required_variables");
        assertLoadError("minus($p)", "subtract");
        assertLoadError("get_parent_model_column_order(\"RDOMAIN\")",
                "takes a column reference, not the literal RDOMAIN");
        assertLoadError("get_parent_model_column_order()", "get_parent_model_column_order");
    }


    @Test
    void theSeamAcceptsEverySpellingTheCorpusAuthors() throws Exception
    {
        assertLoads("codelist_terms(codelists=[\"DOMAIN\"], level=\"term\", returntype=\"value\")");
        assertLoads("codelist_terms(codelists=[\"DOMAIN\"], level=\"term\", returntype=\"code\")");
        assertLoads("valid_codelist_dates(ct_package_types=[\"SDTM\"])");
        assertLoads("valid_codelist_dates()");
        assertLoads("get_model_filtered_variables(model_class=\" Findings About \")");
        assertLoads("get_model_filtered_variables(model_class=\"EVENTS\", key_name=\"role\","
                + " key_value=\"Topic\")");
        assertLoads("get_model_filtered_variables(key_name=\"core\", key_value=\"Perm\")");
        for (String key : LibraryVariableAttributes.KEYS)
        {
            assertLoads("get_model_filtered_variables(key_name=\"" + key + "\")");
            assertLoads("get_dataset_filtered_variables(key_name=\"" + key + "\")");
        }
        assertLoads("get_parent_model_column_order(RDOMAIN)");
        assertLoads("minus([\"AGEU\", \"SDESIGN\"], subtract=$p)", "$p", "distinct(TSPARMCD)");
        assertLoads("minus(subtract=$p, value=[\"AGEU\"])", "$p", "distinct(TSPARMCD)");
        for (String zeroArg : List.of("required_variables", "expected_variables",
                "get_column_order_from_library", "get_model_column_order",
                "get_permitted_column_order", "variable_names", "standard_domains",
                "get_dataset_filtered_variables", "natural_key_variables",
                "get_model_filtered_variables", "define_variable_names", "define_dataset_names",
                "define_key_variables", "define_no_data_dataset_names",
                "get_column_order_from_dataset", "dataset_names", "study_domains",
                "split_sibling_length_mismatch", "duplicate_label_variables"))
        {
            assertLoads(zeroArg + "()");
        }
    }

    // ============================================================ union (PLAN-union-function)


    /**
     * {@code PLAN-union-function} §3.3 (runbook W1a U1): the list-literal member rule holds at
     * every operand of a collector call — the 4th and later operands were never checked because the
     * seam walked {@code i < params.size()} over the flat positional list.
     */
    @Test
    void unionHoldsTheStringLiteralMemberRuleAtEveryOperand() throws Exception
    {
        for (String union : List.of("union([DOMAIN], $p)", "union($p, [DOMAIN])",
                "union($p, $p, [DOMAIN])", "union($p, $p, $p, [DOMAIN])"))
        {
            assertLoadError(union, "takes a list of string literals", "\"DOMAIN\"");
        }
        Rule ok = rule("not empty($v)", List.of("$v"), "$p", "distinct(TSPARMCD)", "$v",
                "union($p, [\"A\"], $p, [\"B\"])");
        assertNull(ok.getLoadError(), "four dataset-level operands load: " + ok.getLoadError());
        Rule one = rule("not empty($v)", List.of("$v"), "$p", "distinct(TSPARMCD)", "$v",
                "union($p)");
        assertNotNull(one.getLoadError(), "union needs two operands");
        assertTrue(one.getLoadError().contains("requires at least 2 argument(s)"),
                one.getLoadError());
    }


    @Test
    void unionIsAStudyLevelListFunctionBesideMinus()
    {
        FunctionDescriptor d = Objects.requireNonNull(FunctionRegistry.descriptor("union"),
                "union is registered");
        assertTrue(d.aggregate());
        assertNull(d.provider());
        assertTrue(d.parameters().get(2).collector(), "more... collects the 3rd operand on");
        assertEquals(List.of("first", "second", "more"), d.parameters().stream()
                .map(net.cumba.corej.core.expr.eval.Parameter::name).toList());
        assertTrue(ListFunctionSupport.FUNCTION_NAMES.contains("union"));
        assertInstanceOf(ExprType.ListOf.class, ElementTable.resultType("union"));
        assertTrue(StudyRuleClassifier.isStudyLevelFunction("union"),
                "a Check over union(…) alone is study-level, as minus");
    }

    // ============================================================ rule-level runs


    @Test
    void theSd0061ShapeReportsTheMissingDatasetsThroughTheMinusChain() throws Exception
    {
        Rule rule = rule("not contains_all($study_datasets, $define_datasets)",
                List.of("$missing_datasets"), "$study_datasets", "dataset_names()",
                "$define_datasets", "define_dataset_names()", "$missing_datasets",
                "minus($define_datasets, subtract=$study_datasets)");
        Define define = new Define();
        define.datasetNames = List.of("DM", "AE");
        IDataTable dm = dm();
        RuleExecutionResult result = RuleRunnerCalls.execute(rule, dm, inventory(Map.of("DM", dm)),
                null, null, null, define);
        assertEquals(RuleExecutionStatus.EXECUTED, result.getStatus(), result.getStatusMessage());
        assertEquals(1, result.getViolations().size());
        assertEquals("[AE]", result.getViolations().get(0).getValues().get("$missing_datasets"),
                "the report renders the difference exactly as the operation's list rendered");
        RuleExecutionResult complete = RuleRunnerCalls.execute(rule, dm,
                inventory(Map.of("DM", dm, "AE", table("AE", "DOMAIN", "AE"))), null, null, null,
                define);
        assertTrue(complete.getViolations().isEmpty());
        RuleExecutionResult noDefine = RuleRunnerCalls.execute(rule, dm,
                inventory(Map.of("DM", dm)), null, null, null, null);
        assertEquals(RuleExecutionStatus.SKIPPED, noDefine.getStatus());
    }


    @Test
    void theSend0012ChainReportsTheMissingRequiredVariables() throws Exception
    {
        Rule rule = rule("not contains_all($dataset_variables_upper, $required_variables_upper)",
                List.of("$missing_required_variables"), "$required_variables",
                "required_variables()", "$required_variables_upper", "upper($required_variables)",
                "$dataset_variables", "get_column_order_from_dataset()", "$dataset_variables_upper",
                "upper($dataset_variables)", "$required_variables_absent_upper",
                "minus($required_variables, subtract=$dataset_variables_upper)",
                "$missing_required_variables",
                "minus($required_variables_absent_upper, subtract=$dataset_variables)");
        Library lib = new Library();
        lib.requiredVariables = List.of("STUDYID", "USUBJID", "SEX");
        IDataTable dm = MockTable.of().col("STUDYID", "S").col("USUBJID", "1").name("DM").build();
        RuleExecutionResult result = RuleRunnerCalls.execute(rule, dm, NO_INVENTORY, null, lib);
        assertEquals(RuleExecutionStatus.EXECUTED, result.getStatus(), result.getStatusMessage());
        assertEquals(1, result.getViolations().size());
        assertEquals("[SEX]",
                result.getViolations().get(0).getValues().get("$missing_required_variables"));
        RuleExecutionResult noLibrary = RuleRunnerCalls.execute(rule, dm, NO_INVENTORY, null, null);
        assertEquals(RuleExecutionStatus.SKIPPED, noLibrary.getStatus());
        assertEquals("Rule skipped — no Library access", noLibrary.getStatusMessage());
    }


    @Test
    void theCg0016ShapeIsADatasetVerdictThatNamesNoRow() throws Exception
    {
        // FOLD-CORE second fold (D-ROW0): CDISC-CG0016's chain — $-only Check over library and
        // dataset lists, no Sensitivity — is a verdict about the dataset; it names no record
        Rule rule = rule("not contains_all($dataset_variables_upper, $expected_variables_upper)",
                List.of("!$dataset_variables_upper", "!$expected_variables_upper",
                        "!$expected_variables_absent_upper"),
                "$expected_variables", "expected_variables()", "$expected_variables_upper",
                "upper($expected_variables)", "$dataset_variables",
                "get_column_order_from_dataset()", "$dataset_variables_upper",
                "upper($dataset_variables)", "$expected_variables_absent_upper",
                "minus($expected_variables, subtract=$dataset_variables_upper)");
        Library lib = new Library();
        lib.expectedVariables = List.of("STUDYID", "AESER");
        IDataTable ae = MockTable.of().col("STUDYID", "S", "S", "S").col("USUBJID", "1", "2", "3")
                .name("AE").build();
        RuleExecutionResult result = RuleRunnerCalls.execute(rule, ae, NO_INVENTORY, null, lib);
        assertEquals(RuleExecutionStatus.EXECUTED, result.getStatus(), result.getStatusMessage());
        assertEquals(List.of(Violation.NO_ROW),
                result.getViolations().stream().map(Violation::getRow).toList(),
                rule.getEvaluationDomain() + " sensitivity=" + rule.getSensitivity() + " units="
                        + result.getViolations().stream().map(Violation::getUnit).toList());
        // the Record twin collapses the same {} verdict the same way
        rule.setSensitivity(net.cumba.corej.core.model.Sensitivity.RECORD);
        RuleExecutionResult record = RuleRunnerCalls.execute(rule, ae, NO_INVENTORY, null, lib);
        assertEquals(List.of(Violation.NO_ROW),
                record.getViolations().stream().map(Violation::getRow).toList());
    }


    @Test
    void theCg0314ShapeFiresOnASplitParentAndSkipsWhenTheLibraryAnswersNothing() throws Exception
    {
        Rule rule = rule("QNAM in $model_variables", List.of("QNAM", "$model_variables"),
                "$model_variables", "get_parent_model_column_order(RDOMAIN)");
        IDataTable supplb = MockTable.of().col("RDOMAIN", "LB", "LB").col("QNAM", "LBTESTCD", "LBX")
                .name("SUPPLB").build();
        IDataTable lbch = table("LBCH", "DOMAIN", "LB");
        IDataTable lbhe = table("LBHE", "DOMAIN", "LB");
        Library lib = new Library();
        lib.modelColumnOrder.put("LBCH", List.of("STUDYID", "LBTESTCD"));
        lib.modelColumnOrder.put("LBHE", List.of("STUDYID", "LBTEST"));
        RuleExecutionResult result = RuleRunnerCalls.execute(rule, supplb,
                inventory(Map.of("LBCH", lbch, "LBHE", lbhe)), null, lib);
        assertEquals(RuleExecutionStatus.EXECUTED, result.getStatus(), result.getStatusMessage());
        assertEquals(1, result.getViolations().size(), "LBTESTCD is a model variable of LB");
        assertEquals("LBTESTCD", result.getViolations().get(0).getValues().get("QNAM"));
        lib.modelColumnOrder.clear();
        RuleExecutionResult skipped = RuleRunnerCalls.execute(rule, supplb,
                inventory(Map.of("LBCH", lbch, "LBHE", lbhe)), null, lib);
        assertEquals(RuleExecutionStatus.SKIPPED, skipped.getStatus());
        assertEquals("Rule skipped — library returned no data for get_parent_model_column_order",
                skipped.getStatusMessage());
        assertEquals(ProviderSkipCause.STORE_UNSERVABLE, skipped.getProviderSkipCause(),
                "no product: the store's");
        // RV-O22-M-A LOW-4: a study without the parent dataset is the data's, same status words
        lib.modelColumnOrder.put("LBCH", List.of("STUDYID", "LBTESTCD"));
        RuleExecutionResult noParent = RuleRunnerCalls.execute(rule, supplb, inventory(Map.of()),
                null, lib);
        assertEquals(RuleExecutionStatus.SKIPPED, noParent.getStatus());
        assertEquals("Rule skipped — library returned no data for get_parent_model_column_order",
                noParent.getStatusMessage());
        assertEquals(ProviderSkipCause.INPUT_UNRESOLVED, noParent.getProviderSkipCause(),
                "no parent dataset in the study: the data's");
    }


    @Test
    void anEmptyCodelistUnionAndAnEmptyDefineKeySetSkipTheRuleNamingTheFunction() throws Exception
    {
        Rule terms = rule("DOMAIN not in $codes", List.of("DOMAIN"), "$codes",
                "codelist_terms(codelists=[\"DOMAIN\"], level=\"term\", returntype=\"value\")");
        Library lib = new Library();
        RuleExecutionResult noTerms = RuleRunnerCalls.execute(terms, dm(), NO_INVENTORY, null, lib);
        assertEquals(RuleExecutionStatus.SKIPPED, noTerms.getStatus());
        assertEquals("Rule skipped — library returned no data for codelist_terms",
                noTerms.getStatusMessage());
        lib.codelistTerms.put("DOMAIN", List.of("AE", "LB"));
        RuleExecutionResult fires = RuleRunnerCalls.execute(terms, dm(), NO_INVENTORY, null, lib);
        assertEquals(RuleExecutionStatus.EXECUTED, fires.getStatus(), fires.getStatusMessage());
        assertEquals(1, fires.getViolations().size(), "DM is not in [AE, LB]");
        Rule keys = rule("not is_unique_set([STUDYID, $define_key_variables])", List.of("STUDYID"),
                "$define_key_variables", "define_key_variables()");
        Define define = new Define();
        RuleExecutionResult noKeys = RuleRunnerCalls.execute(keys, dm(), NO_INVENTORY, null, null,
                null, define);
        assertEquals(RuleExecutionStatus.SKIPPED, noKeys.getStatus());
        assertEquals("Rule skipped — Define-XML returned no data for define_key_variables",
                noKeys.getStatusMessage());
    }

    // ============================================================ helpers


    private static FunctionDescriptor descriptor(String name)
    {
        return Objects.requireNonNull(FunctionRegistry.descriptor(name), name);
    }


    private static IDataTable dm()
    {
        return MockTable.of().col("STUDYID", "S").col("DOMAIN", "DM").col("USUBJID", "1").name("DM")
                .build();
    }


    private static IDataTable table(String name, String column, String value)
    {
        return MockTable.of().col(column, value).name(name).build();
    }


    private static EvalRun run(IDataTable table, @Nullable MetadataProvider library)
    {
        return run(table, library, null, NO_INVENTORY);
    }


    private static EvalRun run(IDataTable table, @Nullable MetadataProvider library,
            @Nullable MetadataProvider define, DatasetResolver resolver)
    {
        return EvalRun.fullRange(EvaluationContext.builder().table(table).ruleId("W4-FN")
                .libraryProvider(library).defineProvider(define).datasetResolver(resolver).build());
    }


    private static Vector column(IDataTable table, String name)
    {
        int idx = table.getMetaData().getColumnIndex(name);
        return new net.cumba.corej.core.expr.eval.ColumnVector(name, table.getColumn(idx),
                table.getMetaData().getColumn(idx).getType());
    }


    private static List<@Nullable Vector> args(@Nullable String... statics)
    {
        List<@Nullable Vector> out = new ArrayList<>();
        for (String s : statics)
        {
            out.add(s == null ? null : ConstVector.of(s));
        }
        return out;
    }


    private static List<@Nullable Vector> codelists(List<String> names, @Nullable String level,
            @Nullable String returntype)
    {
        return Arrays.asList(ConstVector.of(names), level == null ? null : ConstVector.of(level),
                returntype == null ? null : ConstVector.of(returntype));
    }


    @SuppressWarnings("unchecked")
    private static List<Object> list(Vector v)
    {
        assertTrue(v instanceof ConstVector, "a dataset-level list is one broadcast constant");
        return (List<Object>) Objects.requireNonNull(v.value(0).present());
    }


    private static List<Object> minus(@Nullable Object minuend, @Nullable Object subtrahend)
    {
        return list(
                Minus.evaluate(EvalRun.fullRange(EvaluationContext.builder().table(dm()).build()),
                        Arrays.asList(constant(minuend), constant(subtrahend))));
    }


    /** A broadcast of {@code value}; {@code null} is the computed missing (NF §1). */
    private static ConstVector constant(@Nullable Object value)
    {
        return value == null ? ConstVector.computedMissing() : ConstVector.of(value);
    }


    private static void assertLoud(String function, Runnable body)
    {
        IllegalStateException loud = assertThrows(IllegalStateException.class, body::run, function);
        assertTrue(loud.getMessage().startsWith(function + " needs a dataset inventory"),
                loud.getMessage());
        assertTrue(loud.getMessage().contains("WithInventory"), loud.getMessage());
    }


    private static void assertUnusable(String function, ProviderNeed.Kind kind, Runnable body)
    {
        assertUnusable(function, kind, body, function);
    }


    private static void assertUnusable(String function, ProviderNeed.Kind kind, Runnable body,
            ProviderSkipCause cause)
    {
        UnusableProviderAnswerException ex = assertThrows(UnusableProviderAnswerException.class,
                body::run, function);
        assertEquals(function, ex.function(), function);
        assertEquals(kind, ex.kind(), function);
        assertEquals(cause, ex.skipCause(), function + ": " + ex.getMessage());
    }


    private static void assertUnusable(String function, ProviderNeed.Kind kind, Runnable body,
            String message)
    {
        UnusableProviderAnswerException ex = assertThrows(UnusableProviderAnswerException.class,
                body::run, message);
        assertEquals(function, ex.function(), message);
        assertEquals(kind, ex.kind(), message);
    }


    private static DatasetResolver.WithInventory inventory(Map<String, IDataTable> tables)
    {
        Map<String, IDataTable> upper = new LinkedHashMap<>();
        tables.forEach((k, v) -> upper.put(k.toUpperCase(Locale.ROOT), v));
        return new DatasetResolver.WithInventory()
        {

            @Override
            public @Nullable IDataTable resolve(String name)
            {
                return name == null ? null : upper.get(name.toUpperCase(Locale.ROOT));
            }


            @Override
            public Set<String> availableDatasets()
            {
                return upper.keySet();
            }
        };
    }


    private static Rule rule(String check, List<String> outputs, String... bindings)
        throws Exception
    {
        Map<String, Object> rule = new LinkedHashMap<>();
        rule.put("Core", Map.of("Id", "W4-LIST"));
        List<Map<String, String>> declared = new ArrayList<>();
        for (int i = 0; i < bindings.length; i += 2)
        {
            declared.add(Map.of("name", bindings[i], "expression", bindings[i + 1]));
        }
        if (!declared.isEmpty())
        {
            rule.put("Bindings", declared);
        }
        rule.put("Check", Map.of("expression", check));
        rule.put("Outcome", Map.of("Message", "m", "Output_Variables", outputs));
        String json = MAPPER.writeValueAsString(Map.of("rules", Map.of("x", rule)));
        return Objects.requireNonNull(RulePackageLoader.loadFromString(json).getRules().get("x"));
    }


    private static void assertLoadError(String binding, String... fragments) throws Exception
    {
        Rule rule = binding.contains("$p")
                ? rule("not empty($v)", List.of("$v"), "$p", "distinct(TSPARMCD)", "$v", binding)
                : rule("not empty($v)", List.of("$v"), "$v", binding);
        String error = rule.getLoadError();
        assertNotNull(error, binding + " must be a load error");
        for (String fragment : fragments)
        {
            assertTrue(error.contains(fragment),
                    binding + " → " + error + " // missing " + fragment);
        }
    }


    private static void assertLoads(String binding, String... more) throws Exception
    {
        List<String> bindings = new ArrayList<>(List.of(more));
        bindings.add("$v");
        bindings.add(binding);
        Rule rule = rule("not empty($v)", List.of("$v"), bindings.toArray(new String[0]));
        assertNull(rule.getLoadError(), binding + " → " + rule.getLoadError());
    }

    // ------------------------------------------------------------ the fakes

    /** A Library answering from fields; every unset field is the interface's empty default. */
    private static class Library implements MetadataProvider
    {

        List<String> requiredVariables = List.of();

        List<String> expectedVariables = List.of();

        @Nullable
        List<String> columnOrder = List.of();

        final Map<String, List<String>> modelColumnOrder = new LinkedHashMap<>();

        final Map<String, List<String>> codelistTerms = new LinkedHashMap<>();

        /** The class each CDISC domain code is placed in; none unless a test names one. */
        final Map<String, String> datasetClass = new LinkedHashMap<>();

        final Map<String, ICodeListFake> codelists = new LinkedHashMap<>();

        List<Map<String, String>> domainVariables = List.of();

        List<Map<String, String>> modelVariables = List.of();

        @Nullable
        List<Map<String, String>> standardModelVariablesDetailed;

        @Nullable
        List<Map<String, String>> standardModelVariablesForClass;

        List<Map<String, String>> modelVariablesForClass = List.of();

        @Nullable
        List<String> standardVariableNames;

        @Nullable
        List<String> standardDatasetNames;

        List<String> publishedCtPackages = List.of();

        @Nullable
        String standard = "sdtmig";

        boolean unavailable;

        int asked;

        @Nullable
        String lastModelClassAsked;

        @Override
        public boolean isLibraryUnavailable()
        {
            return unavailable;
        }


        @Override
        public List<String> getRequiredVariables(String d)
        {
            asked++;
            return requiredVariables;
        }


        @Override
        public List<String> getExpectedVariables(String d)
        {
            asked++;
            return expectedVariables;
        }


        @Override
        public @Nullable List<String> getColumnOrder(String d)
        {
            asked++;
            return columnOrder;
        }


        @Override
        public @Nullable List<String> getStandardModelVariables(IDataTable t, DatasetResolver r)
        {
            asked++;
            return modelColumnOrder.get(t.getMetaData().getName());
        }


        @Override
        public boolean isDomainCustom(String d)
        {
            return false;
        }


        @Override
        public @Nullable String getDatasetClass(String aDomain)
        {
            return datasetClass.get(aDomain);
        }


        @Override
        public List<String> getCodelistTerms(String c)
        {
            asked++;
            return codelistTerms.getOrDefault(c, List.of());
        }


        @Override
        public Optional<net.cumba.datatable.metadata.ICodeList> getCodelist(String name)
        {
            asked++;
            return Optional.ofNullable(codelists.get(name));
        }


        @Override
        public Map<String, String> getVariableMetadata(String d, String v)
        {
            return Map.of();
        }


        @Override
        public List<Map<String, String>> getDomainVariables(String d)
        {
            asked++;
            return domainVariables;
        }


        @Override
        public List<Map<String, String>> getModelVariables(String d)
        {
            asked++;
            return modelVariables;
        }


        @Override
        public @Nullable List<Map<String, String>> getStandardModelVariablesDetailed(IDataTable t,
                DatasetResolver r)
        {
            asked++;
            return standardModelVariablesDetailed;
        }


        @Override
        public @Nullable List<Map<String, String>> getStandardModelVariablesForClass(IDataTable t,
                DatasetResolver r, String aModelClass)
        {
            asked++;
            lastModelClassAsked = aModelClass;
            return standardModelVariablesForClass;
        }


        @Override
        public List<Map<String, String>> getModelVariablesForClass(String aModelClass)
        {
            asked++;
            lastModelClassAsked = aModelClass;
            return modelVariablesForClass;
        }


        @Override
        public @Nullable List<String> getStandardVariableNames()
        {
            asked++;
            return standardVariableNames;
        }


        @Override
        public @Nullable List<String> getStandardDatasetNames()
        {
            asked++;
            return standardDatasetNames;
        }


        @Override
        public List<String> getPublishedCtPackages()
        {
            asked++;
            return publishedCtPackages;
        }


        @Override
        public Map<String, String> getDatasetMetadata(String d)
        {
            return Map.of();
        }


        @Override
        public Optional<Boolean> isCodelistExtensible(String cl)
        {
            return Optional.empty();
        }


        @Override
        public @Nullable String getStandard()
        {
            return standard;
        }
    }


    /** A structure-keyed (ADaM) Library: {@code supportsStructureKeyedVariables} is true. */
    private static final class StructureLibrary extends Library
    {

        final Map<String, List<String>> published = new LinkedHashMap<>();

        /** The run's declared structure-keyed products. */
        List<String> declaredProducts = List.of("adamig-1-3");

        /** The published attributes by name (R2-1: the description's source token). */
        final Map<String, Map<String, String>> attributes = new LinkedHashMap<>();

        @Override
        public boolean supportsStructureKeyedVariables()
        {
            return true;
        }


        @Override
        public Map<String, String> getVariableMetadata(IDataTable table, List<String> structures,
                List<String> subclasses, String domain, String variable)
        {
            return attributes.getOrDefault(variable, Map.of());
        }


        @Override
        public List<String> getColumnOrderForStructures(List<String> structures,
                List<String> subclasses, String domain)
        {
            for (String token : structures)
            {
                List<String> order = published.get(token);
                if (order != null)
                {
                    return order;
                }
            }
            return List.of();
        }


        @Override
        public @Nullable List<String> getRequiredVariablesForStructure(String token,
                List<String> subclasses)
        {
            return published.get(token);
        }


        @Override
        public @Nullable List<String> getExpectedVariablesForStructure(String token,
                List<String> subclasses)
        {
            return published.get(token);
        }


        @Override
        public List<String> declaredStructureKeyedProducts()
        {
            return declaredProducts;
        }
    }


    /** A sponsor Define-XML answering from fields. */
    private static final class Define implements MetadataProvider
    {

        List<String> datasetNames = List.of();

        final Map<String, List<String>> columnOrder = new LinkedHashMap<>();

        final Map<String, List<String>> keys = new LinkedHashMap<>();

        @Override
        public List<String> getDatasetNames()
        {
            return datasetNames;
        }


        @Override
        public List<String> getColumnOrder(String d)
        {
            return columnOrder.getOrDefault(d, List.of());
        }


        @Override
        public List<String> getKeyVariables(String d)
        {
            return keys.getOrDefault(d, List.of());
        }


        @Override
        public List<String> getRequiredVariables(String d)
        {
            return List.of();
        }


        @Override
        public List<String> getExpectedVariables(String d)
        {
            return List.of();
        }


        @Override
        public boolean isDomainCustom(String d)
        {
            return false;
        }


        @Override
        public List<String> getCodelistTerms(String c)
        {
            return List.of();
        }


        @Override
        public Map<String, String> getVariableMetadata(String d, String v)
        {
            return Map.of();
        }


        @Override
        public List<Map<String, String>> getDomainVariables(String d)
        {
            return List.of();
        }


        @Override
        public Map<String, String> getDatasetMetadata(String d)
        {
            return Map.of();
        }


        @Override
        public Optional<Boolean> isCodelistExtensible(String cl)
        {
            return Optional.empty();
        }


        @Override
        public @Nullable String getStandard()
        {
            return "sdtmig";
        }
    }


    private record Entry(String code, String decode,
            String conceptId) implements net.cumba.datatable.metadata.ICodelistEntry
    {

        @Override
        public String getCodeValue()
        {
            return code;
        }


        @Override
        public String getDecodeValue()
        {
            return decode;
        }


        @Override
        public @Nullable String getConceptId()
        {
            return conceptId;
        }


        @Override
        public Set<String> getMetaKeys()
        {
            return Set.of();
        }


        @Override
        public Optional<Object> getMetaValue(String key)
        {
            return Optional.empty();
        }
    }


    private record Codelist(String name,
            List<net.cumba.datatable.metadata.ICodelistEntry> entries) implements ICodeListFake
    {

        @Override
        public String getName()
        {
            return name;
        }


        @Override
        public DataValueType getValueType()
        {
            return DataValueType.STRING;
        }


        @Override
        public List<net.cumba.datatable.metadata.ICodelistEntry> getEntries()
        {
            return entries;
        }


        @Override
        public @Nullable Boolean isExtensible()
        {
            return null;
        }


        @Override
        public Set<String> getMetaKeys()
        {
            return Set.of();
        }


        @Override
        public Optional<Object> getMetaValue(String key)
        {
            return Optional.empty();
        }
    }


    private interface ICodeListFake extends net.cumba.datatable.metadata.ICodeList
    {
    }

    /**
     * CJ-2 W5 (RETVAL): a dataset-level list argument as its texts — a list's items, one scalar as
     * the one-item list, an absent argument as none.
     */
    @Test
    void aStaticStringsArgumentIsReadAsItsTexts()
    {
        assertEquals(List.of("AE", "CM"),
                ListFunctionSupport.staticStrings(ConstVector.of(List.of("AE", "CM")), 1));
        assertEquals(List.of("AE"), ListFunctionSupport.staticStrings(ConstVector.of("AE"), 1));
        assertEquals(List.of("2"), ListFunctionSupport.staticStrings(ConstVector.of(2L), 1));
        assertEquals(List.of(), ListFunctionSupport.staticStrings(null, 1));
    }
}
