package net.cumba.corej.core.expr.eval;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import net.cumba.corej.core.RulePackageLoader;
import net.cumba.corej.core.exec.EvaluationContext;
import net.cumba.corej.core.exec.MetadataProvider;
import net.cumba.corej.core.expr.CheckExpressionParser;
import net.cumba.corej.core.expr.RuleDefinitionException;
import net.cumba.corej.core.model.Rule;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.testkit.MockTable;
import org.junit.jupiter.api.Test;

/**
 * {@code ds_subclass([name,] "DEFINE")} — {@code PLAN-corej-engine-followups-0e} EF5 (a) (D20,
 * catalog Q155, engine gap G-32): the define's <b>own</b> declared {@code def:SubClass} list of a
 * dataset, as {@code list<string>} — the first list-valued dataset attribute. DEFINE only: no
 * structure precondition ({@code AdamSubclassDetector} drops a declared TIME-TO-EVENT on a non-BDS
 * dataset, which is exactly the population {@code COREJ-ADAM-0051} must reach), no library fallback
 * (the define fact, not a merged guess). A dataset the define does not know answers a missing; a
 * declared dataset without a subclass answers the empty list.
 */
class DatasetSubclassAccessorTest
{

    /**
     * A define declaring ADTTE with two subclasses and ADAE with none; it knows no other dataset.
     */
    private static class Define implements MetadataProvider
    {

        @Override
        public List<String> getRequiredVariables(String domain)
        {
            return List.of();
        }


        @Override
        public List<String> getExpectedVariables(String domain)
        {
            return List.of();
        }


        @Override
        public List<String> getColumnOrder(String domain)
        {
            return List.of();
        }


        @Override
        public boolean isDomainCustom(String domain)
        {
            return false;
        }


        @Override
        public List<String> getCodelistTerms(String codelistCode)
        {
            return List.of();
        }


        @Override
        public Map<String, String> getVariableMetadata(String domain, String variable)
        {
            return Map.of();
        }


        @Override
        public List<Map<String, String>> getDomainVariables(String domain)
        {
            return List.of();
        }


        @Override
        public Map<String, String> getDatasetMetadata(String domain)
        {
            return "ADTTE".equals(domain) || "ADAE".equals(domain)
                    ? Map.of("name", domain, "className", "OCCURRENCE DATA STRUCTURE")
                    : Map.of();
        }


        @Override
        public List<String> getDeclaredSubClasses(String datasetName)
        {
            return "ADTTE".equals(datasetName)
                    ? List.of("TIME-TO-EVENT", "MEDICAL DEVICE TIME-TO-EVENT")
                    : List.of();
        }


        @Override
        public Optional<Boolean> isCodelistExtensible(String codelistName)
        {
            return Optional.empty();
        }


        @Override
        public String getStandard()
        {
            return "adamig";
        }
    }

    private static IDataTable table(String name)
    {
        return MockTable.of().name(name).col("USUBJID", "01-001").col("CNSR", "0").build();
    }


    private static EvaluationContext ctx(String dataset)
    {
        return EvaluationContext.builder().table(table(dataset)).domainName(dataset)
                .variables(Map.of()).defineProvider(new Define()).build();
    }


    private static boolean holds(String expr, EvaluationContext ctx)
    {
        return NativeExprEvaluator.evaluate(CheckExpressionParser.parse(expr), ctx).get(0);
    }


    @Test
    void theDefineLevelAnswersTheDatasetsOwnDeclaredList()
    {
        EvaluationContext adtte = ctx("ADTTE");
        assertTrue(holds("\"TIME-TO-EVENT\" in ds_subclass(\"DEFINE\")", adtte));
        assertTrue(holds("\"MEDICAL DEVICE TIME-TO-EVENT\" in ds_subclass(\"DEFINE\")", adtte));
        assertFalse(holds("\"ADVERSE EVENT\" in ds_subclass(\"DEFINE\")", adtte));
        assertTrue(holds("count(ds_subclass(\"DEFINE\")) == 2", adtte));
        // the 0051 shape: a TIME-TO-EVENT dataset declared under a class other than BDS
        assertTrue(holds(
                "\"TIME-TO-EVENT\" in ds_subclass(\"DEFINE\") and upper(ds_class(\"DEFINE\"))"
                        + " not in [\"BASIC DATA STRUCTURE\", \"MEDICAL DEVICE BASIC DATA STRUCTURE\"]",
                adtte));
    }


    @Test
    void aDeclaredDatasetWithoutASubclassAnswersTheEmptyList()
    {
        EvaluationContext adae = ctx("ADAE");
        assertFalse(holds("\"TIME-TO-EVENT\" in ds_subclass(\"DEFINE\")", adae));
        assertTrue(holds("count(ds_subclass(\"DEFINE\")) == 0", adae));
    }


    @Test
    void anotherDatasetIsReadByName()
    {
        EvaluationContext adae = ctx("ADAE");
        assertTrue(holds("\"TIME-TO-EVENT\" in ds_subclass(\"ADTTE\", \"DEFINE\")", adae));
        assertFalse(holds("\"TIME-TO-EVENT\" in ds_subclass(\"ADAE\", \"DEFINE\")", adae));
    }


    /**
     * A dataset the define does not know: the provider answers {@code null}, which the list channel
     * decodes to {@code []} — the convention of every list accessor
     * ({@code var_codelist_coded_codes} on an undeclared variable), so {@code ds_subclass} never
     * fires on an undeclared dataset and {@code empty()} holds on both shapes.
     */
    @Test
    void aDatasetTheDefineDoesNotKnowAnswersTheEmptyList()
    {
        EvaluationContext adae = ctx("ADAE");
        assertFalse(holds("\"TIME-TO-EVENT\" in ds_subclass(\"ZZ\", \"DEFINE\")", adae));
        assertTrue(holds("count(ds_subclass(\"ZZ\", \"DEFINE\")) == 0", adae));
        assertTrue(holds("empty(ds_subclass(\"ZZ\", \"DEFINE\"))", adae));
        assertTrue(holds("empty(ds_subclass(\"ADAE\", \"DEFINE\"))", adae));
    }


    @Test
    void theAccessorIsDefineOnly()
    {
        EvaluationContext adtte = ctx("ADTTE");
        RuleDefinitionException noData = assertThrows(RuleDefinitionException.class,
                () -> holds("\"TIME-TO-EVENT\" in ds_subclass()", adtte));
        assertTrue(noData.getMessage().contains("DEFINE"), noData.getMessage());
        RuleDefinitionException library = assertThrows(RuleDefinitionException.class,
                () -> holds("\"TIME-TO-EVENT\" in ds_subclass(\"LIBRARY\")", adtte));
        assertTrue(library.getMessage().contains("LIBRARY"), library.getMessage());
    }


    private static Rule load(String check) throws IOException
    {
        return RulePackageLoader.loadFromString("{\"rules\":{\"x\":{\"Core\":{\"Id\":\"T-DS\"},"
                + "\"Scope\":{\"Domains\":{\"Include\":[\"ADTTE\"]}},"
                + "\"Check\":{\"expression\":\"" + check + "\"},"
                + "\"Outcome\":{\"Message\":\"m\"}}}}").getRules().get("x");
    }


    @Test
    void theLoaderAcceptsTheDefineFormAndRefusesALevellessCall() throws IOException
    {
        Rule fine = load("\\\"TIME-TO-EVENT\\\" in ds_subclass(\\\"DEFINE\\\")");
        assertNotNull(fine);
        assertNull(fine.getLoadError(), fine.getLoadError());
        Rule levelless = load("\\\"TIME-TO-EVENT\\\" in ds_subclass()");
        assertNotNull(levelless.getLoadError());
        assertTrue(levelless.getLoadError().contains("ds_subclass(\"DEFINE\")"),
                levelless.getLoadError());
        assertEquals(MetadataAttribute.Scope.DATASET,
                MetadataAttribute.fromFunction("ds_subclass").scope());
        assertTrue(MetadataAttribute.fromFunction("ds_subclass").isList());
    }


    /**
     * The define half alone ({@code DefineXmlMetadataProvider.getDefineDeclaredSubClasses}): a
     * parsed Define-XML 2.1 declaring ADTTE under {@code def:Class OCCURRENCE DATA STRUCTURE} with
     * {@code def:SubClass TIME-TO-EVENT}, and a fallback library that would declare BDS for the
     * same dataset — {@code ds_subclass("DEFINE")} answers the define's list, the fallback's never
     * reaches it ({@code getDeclaredSubClasses} keeps its fallback for the scope determination);
     * ADAE, declared without a subclass, answers the empty list; a dataset the define does not
     * declare answers {@code null} at the provider, {@code []} in the expression.
     */
    @Test
    void theDefineProviderAnswersItsOwnDeclarationWithoutTheFallback() throws IOException
    {
        String xml = """
                <?xml version="1.0" encoding="UTF-8"?>
                <ODM xmlns="http://www.cdisc.org/ns/odm/v1.3" xmlns:def="http://www.cdisc.org/ns/def/v2.1"
                     ODMVersion="1.3.2" FileType="Snapshot" FileOID="DEF.SUB"
                     CreationDateTime="2026-01-01T00:00:00">
                  <Study OID="S1">
                    <MetaDataVersion OID="MDV.1" Name="Define subclass" def:DefineVersion="2.1.0">
                      <ItemGroupDef OID="IG.ADTTE" Name="ADTTE" Repeating="Yes" Purpose="Analysis"
                                    def:Structure="One record per subject per parameter">
                        <def:Class Name="OCCURRENCE DATA STRUCTURE">
                          <def:SubClass Name="TIME-TO-EVENT"/>
                        </def:Class>
                      </ItemGroupDef>
                      <ItemGroupDef OID="IG.ADAE" Name="ADAE" Repeating="Yes" Purpose="Analysis"
                                    def:Structure="One record per subject per adverse event">
                        <def:Class Name="OCCURRENCE DATA STRUCTURE"/>
                      </ItemGroupDef>
                    </MetaDataVersion>
                  </Study>
                </ODM>
                """;
        net.cumba.corej.core.metadata.OdmDefineXMLProvider odm;
        try (java.io.InputStream in = new java.io.ByteArrayInputStream(
                xml.getBytes(java.nio.charset.StandardCharsets.UTF_8)))
        {
            odm = new net.cumba.corej.core.metadata.OdmDefineXMLProvider(
                    new net.cumba.cdisc.define.DefineXmlParser().parse(in));
        }
        assertEquals(List.of("TIME-TO-EVENT"), odm.getDeclaredSubClasses("ADTTE"),
                "premise: the parser reads def:SubClass");
        // a fallback that declares a subclass for ADTTE and for the unknown ZZ
        MetadataProvider fallback = new Define()
        {

            @Override
            public List<String> getDeclaredSubClasses(String datasetName)
            {
                return List.of("ADVERSE EVENT");
            }
        };
        net.cumba.corej.core.metadata.DefineXmlMetadataProvider define = new net.cumba.corej.core.metadata.DefineXmlMetadataProvider(
                odm, fallback);
        assertEquals(List.of("TIME-TO-EVENT"), define.getDefineDeclaredSubClasses("ADTTE"));
        assertEquals(List.of(), define.getDefineDeclaredSubClasses("ADAE"),
                "declared without a subclass: the empty list, never the fallback's");
        assertNull(define.getDefineDeclaredSubClasses("ZZ"), "not in the define: null");
        assertEquals(List.of("ADVERSE EVENT"), define.getDeclaredSubClasses("ADAE"),
                "the scope determination's accessor keeps its fallback (Fix #119)");
        EvaluationContext adtte = EvaluationContext.builder().table(table("ADTTE"))
                .domainName("ADTTE").variables(Map.of()).defineProvider(define).build();
        assertTrue(holds("\"TIME-TO-EVENT\" in ds_subclass(\"DEFINE\")", adtte));
        assertFalse(holds("\"ADVERSE EVENT\" in ds_subclass(\"DEFINE\")", adtte));
        assertTrue(holds("count(ds_subclass(\"ADAE\", \"DEFINE\")) == 0", adtte));
        assertTrue(holds("count(ds_subclass(\"ZZ\", \"DEFINE\")) == 0", adtte));
    }
}
