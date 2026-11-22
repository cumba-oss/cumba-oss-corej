package net.cumba.corej.core.exec;

import static net.cumba.datatable.testkit.TestMetadataFixtures.column;
import static net.cumba.datatable.testkit.TestMetadataFixtures.lib;
import static net.cumba.datatable.testkit.TestMetadataFixtures.table;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import net.cumba.cdisc.define.DefineXmlParser;
import net.cumba.cdisc.define.ODM;
import net.cumba.corej.core.RulePackageLoader;
import net.cumba.corej.core.expr.eval.EvalRun;
import net.cumba.corej.core.expr.eval.ProviderNeed;
import net.cumba.corej.core.expr.eval.UnusableProviderAnswerException;
import net.cumba.corej.core.metadata.DefineXmlMetadataProvider;
import net.cumba.corej.core.metadata.MetadataLibraryProvider;
import net.cumba.corej.core.metadata.OdmDefineXMLProvider;
import net.cumba.corej.core.model.Rule;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.testkit.MockTable;
import net.cumba.datatable.values.DataValueType;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/**
 * {@code PLAN-engine-gap-define-has-no-data} (EG-2, board G-612):
 * {@code define_no_data_dataset_names()} serves the Define-XML 2.1 {@code def:HasNoData="Yes"}
 * dataset definitions (§5.3.11), so a rule can tell a planned, data-less definition from a
 * described dataset:
 * {@code minus(define_dataset_names(), subtract=define_no_data_dataset_names())}.
 *
 * <p>
 * Real {@link OdmDefineXMLProvider} over a real parsed 2.1 document
 * ({@code define-has-no-data.xml}, which also measures HND-M1: the namespaced attribute binds
 * through the cumba-cdisc model's local-name binding), Mockito-free. Red-first: with the interface
 * defaults in place but neither the ODM reader nor the {@link DefineXmlMetadataProvider} forward
 * written, HND-T1, -T2 (first case), -T4 (first case) and -T5 fail — the function answered the
 * empty list for a define marking two datasets.
 * </p>
 */
class DefineNoDataDatasetNamesTest
{

    private static final String RESOURCE = "/define/define-has-no-data.xml";

    private static ODM parse(String resource) throws IOException
    {
        try (InputStream in = DefineNoDataDatasetNamesTest.class.getResourceAsStream(resource))
        {
            return new DefineXmlParser().parse(in);
        }
    }


    private static ODM parseText(String xml) throws IOException
    {
        try (InputStream in = new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)))
        {
            return new DefineXmlParser().parse(in);
        }
    }


    private static IDataTable dm()
    {
        return MockTable.of().name("DM").col("STUDYID", "S1").build();
    }


    /**
     * {@code define_no_data_dataset_names()} over {@code define}, dispatched as the registry does.
     */
    private static Object run(@Nullable MetadataProvider define)
    {
        return DefineLists
                .defineNoDataDatasetNames(EvalRun.fullRange(EvaluationContext.builder().table(dm())
                        .defineProvider(define).ruleId("T-HND").build()), List.of())
                .value(0).present();
    }


    /**
     * HND-T1 (HND-D2, HND-D3): exactly the two definitions marked {@code "Yes"} — {@code "No"},
     * {@code "yes"}, an unmarked one, a nameless and a blank-named marked one name nothing — in
     * document order; the ODM reader keeps the authored case, the function upper-cases.
     */
    @Test
    void theOdmReaderServesExactlyTheDefinitionsMarkedYes() throws IOException
    {
        OdmDefineXMLProvider odm = new OdmDefineXMLProvider(parse(RESOURCE));

        assertEquals(List.of("PC", "ex"), odm.getNoDataDatasetNames(),
                "PC and ex are marked \"Yes\"; TU \"No\", TR \"yes\", DM unmarked, the nameless and"
                        + " the blank-named marked group name nothing");
        assertEquals(List.of("DM", "PC", "TU", "TR", "ex"), odm.getDatasetNames(),
                "define_dataset_names()'s reader still lists every named definition, marked or not");
        assertEquals(List.of("PC", "EX"), run(new DefineXmlMetadataProvider(odm, null)),
                "upper-cased like define_dataset_names(), so the two compare inside minus");
    }


    /**
     * HND-T2 (HND-D4): {@link DefineXmlMetadataProvider} forwards to the ODM reader, and has no
     * datatable fallback for the mark — an ODM without {@code ItemGroupDef}s answers the empty list
     * even when the fallback would name a marked dataset.
     */
    @Test
    void theDefineProviderForwardsTheOdmAndNeverFallsBack() throws IOException
    {
        assertEquals(List.of("PC", "ex"),
                new DefineXmlMetadataProvider(new OdmDefineXMLProvider(parse(RESOURCE)), null)
                        .getNoDataDatasetNames());

        ODM empty = parseText("""
                <ODM xmlns:def="http://www.cdisc.org/ns/def/v2.1" ODMVersion="1.3.2"
                     FileType="Snapshot" FileOID="DEF.EMPTY" CreationDateTime="2026-11-22T00:00:00">
                  <Study OID="S1"><MetaDataVersion OID="MDV.1" Name="none"
                    def:DefineVersion="2.1.0"/></Study>
                </ODM>""");
        MetadataProvider fallback = new StubMetadataProvider().defineDataset("AE")
                .noDataDataset("AE");
        DefineXmlMetadataProvider withFallback = new DefineXmlMetadataProvider(
                new OdmDefineXMLProvider(empty), fallback);

        assertEquals(List.of("AE"), withFallback.getDatasetNames(),
                "the dataset list does fall back when the ODM declares none (the contrast)");
        assertEquals(List.of(), withFallback.getNoDataDatasetNames(),
                "the mark is read from the ODM only: no fallback");
    }


    /** HND-T3: a non-define provider answers the default empty list. */
    @Test
    void aLibraryProviderMarksNothing()
    {
        assertEquals(List.of(),
                MetadataLibraryProvider.forDefine(lib("x").build()).getNoDataDatasetNames());
    }


    /**
     * HND-T4 (HND-D5): dispatch — a bound define answers its list (empty when nothing is marked, a
     * real answer); no define is the DEFINE-kind unusable signal the rule SKIPs on, as for
     * {@code define_dataset_names()}.
     */
    @Test
    void dispatchAnswersTheListAndSkipsWithoutADefine() throws IOException
    {
        assertEquals(List.of("PC", "EX"), run(
                new DefineXmlMetadataProvider(new OdmDefineXMLProvider(parse(RESOURCE)), null)));
        assertEquals(List.of(),
                run(new DefineXmlMetadataProvider(
                        new OdmDefineXMLProvider(parse("/define/define-keys-none-e2e.xml")), null)),
                "a bound 2.1 define marking nothing answers the empty list, not a SKIP");

        UnusableProviderAnswerException e = assertThrows(UnusableProviderAnswerException.class,
                () -> run(null));
        assertEquals(ProviderNeed.Kind.DEFINE, e.kind(), "the DEFINE need, not another arm");
    }


    /**
     * HND-T5: the rule-level shape the three COREJ rules use — the described datasets minus the
     * marked ones — over the HND-T1 define, through a real loaded rule, reported as the binding.
     */
    @Test
    void minusOfTheTwoDefineListsLeavesTheDatasetsThatCarryData() throws IOException
    {
        Rule rule = RulePackageLoader.loadFromString("""
                {"rules":{"x":{"Core":{"Id":"T-HND-MINUS"},
                 "Scope":{"Domains":{"Include":["ALL"]}},
                 "Bindings":[
                   {"name":"$no_data_datasets","expression":"define_no_data_dataset_names()"},
                   {"name":"$define_datasets",
                    "expression":"minus(define_dataset_names(), subtract=$no_data_datasets)"}],
                 "Check":{"expression":"not empty($define_datasets)"},
                 "Outcome":{"Message":"m","Output_Variables":["$define_datasets"]}}}}""").getRules()
                .get("x");
        assertNull(rule.getLoadError(), rule.getLoadError());

        RuleExecutionResult r = RuleRunnerCalls.execute(rule, dm(), _ -> null, "DM", null, null,
                new DefineXmlMetadataProvider(new OdmDefineXMLProvider(parse(RESOURCE)), null));

        assertEquals(RuleExecutionStatus.EXECUTED, r.getStatus(), r.getStatusMessage());
        assertEquals(1, r.getViolations().size());
        assertEquals("[DM, TU, TR]", r.getViolations().get(0).getValues().get("$define_datasets"),
                "PC and EX (marked) leave the described set; TU (\"No\") and TR (\"yes\") stay");
    }


    /**
     * HND-T6 (HND-D13), the provider-level form of the plan's fallback (CL-EG LOW-1): on the
     * degraded path the datatable-backed define conversion stands alone (no
     * {@link DefineXmlMetadataProvider} in the chain), and the function answers the empty list —
     * the bound is asserted, not filtered. Measured with it: that provider serves no
     * {@code define_dataset_names()} either (the {@link MetadataProvider#getDatasetNames()}
     * default; {@code MetadataLibraryProvider} does not override it), so on that path the marked
     * definition is not reported by the subtracting rules — there is nothing to subtract it from.
     */
    @Test
    void theDegradedPathMarksNothing()
    {
        MetadataProvider datatableDefine = MetadataLibraryProvider
                .forDefine(lib("define")
                        .table(table("PC")
                                .column(column("STUDYID", 0, DataValueType.STRING).build()).build())
                        .build());

        assertEquals(List.of(), run(datatableDefine),
                "no ODM in the chain: define_no_data_dataset_names() answers the empty list");
        assertEquals(List.of(), datatableDefine.getDatasetNames(),
                "and the datatable conversion serves no dataset list either (the documented"
                        + " MetadataProvider default)");
    }
}
