package net.cumba.corej.core.exec;

import static net.cumba.datatable.testkit.TestMetadataFixtures.lib;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import net.cumba.cdisc.define.DefineXmlParser;
import net.cumba.corej.core.RulePackageLoader;
import net.cumba.corej.core.expr.eval.ConstVector;
import net.cumba.corej.core.expr.eval.EvalRun;
import net.cumba.corej.core.expr.eval.ProviderNeed;
import net.cumba.corej.core.expr.eval.TypedValue;
import net.cumba.corej.core.expr.eval.UnusableProviderAnswerException;
import net.cumba.corej.core.expr.eval.Vector;
import net.cumba.corej.core.metadata.DefineXmlMetadataProvider;
import net.cumba.corej.core.metadata.MetadataLibraryProvider;
import net.cumba.corej.core.metadata.OdmDefineXMLProvider;
import net.cumba.corej.core.model.Rule;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.metadata.IMetadataLibrary;
import net.cumba.datatable.testkit.MockTable;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/**
 * {@code PLAN-engine-gap-define-version-accessor} (EG-3, board G-613): {@code define_version()}
 * serves the bound Define-XML's {@code def:DefineVersion}, verbatim, so a rule can apply an
 * obligation only one version funds — the Define-XML 2.1 §4.3.1 Note (a {@code Date} definition may
 * not hold a partial date) that 2.0 §4.2.1 contradicts.
 *
 * <p>
 * Real {@link OdmDefineXMLProvider}s over real parsed 2.0 / 2.1 documents, Mockito-free. Red-first:
 * before the function existed every loaded rule here carried a load error (unknown function), and
 * with {@link DefineXmlMetadataProvider#getBoundDefineVersion()} not reading the ODM the
 * {@code .cdt} shape ({@code new DefineXmlMetadataProvider(parsed, null)}) answered the computed
 * missing for every define.
 * </p>
 */
class DefineVersionTest
{

    private static final String RULE_21 = "starts_with(define_version(), \"2.1\")";

    private static OdmDefineXMLProvider odm(@Nullable String version) throws IOException
    {
        String attribute = version == null ? "" : " def:DefineVersion=\"" + version + "\"";
        String ns = version != null && version.startsWith("2.0") ? "v2.0" : "v2.1";
        String xml = """
                <ODM xmlns="http://www.cdisc.org/ns/odm/v1.3"
                     xmlns:def="http://www.cdisc.org/ns/def/%s" ODMVersion="1.3.2"
                     FileType="Snapshot" FileOID="DEF.VERSION" CreationDateTime="2026-11-22T00:00:00">
                  <Study OID="S1"><MetaDataVersion OID="MDV.1" Name="version"%s>
                    <ItemGroupDef OID="IG.DM" Name="DM" Domain="DM" Repeating="No"
                                  Purpose="Tabulation" SASDatasetName="DM">
                      <ItemRef ItemOID="IT.STUDYID" OrderNumber="1" Mandatory="Yes"/>
                    </ItemGroupDef>
                    <ItemDef OID="IT.STUDYID" Name="STUDYID" DataType="text" Length="20"/>
                  </MetaDataVersion></Study>
                </ODM>"""
                .formatted(ns, attribute);
        try (InputStream in = new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)))
        {
            return new OdmDefineXMLProvider(new DefineXmlParser().parse(in));
        }
    }


    /** The datatable-backed define conversion {@code StudyValidationService} binds as fallback. */
    private static MetadataProvider datatableDefine(@Nullable String version)
    {
        return MetadataLibraryProvider.forDefine(version == null ? lib("define").build()
                : lib("define").meta(IMetadataLibrary.META_KEY_DEFINE_VERSION, version).build());
    }


    private static IDataTable dm()
    {
        return MockTable.of().name("DM").col("STUDYID", "S1", "S1").build();
    }


    /** {@code define_version()} over {@code define}, dispatched as the registry does. */
    private static TypedValue run(@Nullable MetadataProvider define)
    {
        Vector v = ScalarMetadataFunctions.defineVersion(EvalRun.fullRange(EvaluationContext
                .builder().table(dm()).defineProvider(define).ruleId("T-DV").build()), List.of());
        assertInstanceOf(ConstVector.class, v, "a run-level value is one broadcast constant");
        return v.value(0);
    }


    private static RuleExecutionResult execute(String check, @Nullable MetadataProvider define)
        throws IOException
    {
        return execute(null, check, define);
    }


    /** A rule whose Check reads the version through {@code $define_version} when it is bound. */
    private static RuleExecutionResult execute(@Nullable String binding, String check,
            @Nullable MetadataProvider define)
        throws IOException
    {
        String bindings = binding == null ? ""
                : "\"Bindings\":[{\"name\":\"$define_version\",\"expression\":" + quote(binding)
                        + "}],";
        Rule rule = RulePackageLoader.loadFromString("""
                {"rules":{"x":{"Core":{"Id":"T-DV-RULE"},
                 "Scope":{"Domains":{"Include":["ALL"]}}, %s
                 "Check":{"expression":%s},
                 "Outcome":{"Message":"m"}}}}""".formatted(bindings, quote(check))).getRules()
                .get("x");
        assertNull(rule.getLoadError(), rule.getLoadError());
        return RuleRunnerCalls.execute(rule, dm(), _ -> null, "DM", null, null, define);
    }


    private static String quote(String s)
    {
        return "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
    }


    /**
     * EGV-T1: the version verbatim, for a 2.1 and a 2.0 define, through the {@code .cdt} shape (no
     * fallback) — the parsed ODM's {@code MetaDataVersion} answers.
     */
    @Test
    void theBoundDefinesVersionIsServedVerbatim() throws IOException
    {
        assertEquals("2.1.0", run(new DefineXmlMetadataProvider(odm("2.1.0"), null)).present());
        assertEquals("2.0.0", run(new DefineXmlMetadataProvider(odm("2.0.0"), null)).present());
        assertEquals("2.1.1", run(new DefineXmlMetadataProvider(odm("2.1.1"), null)).present(),
                "verbatim: a patch value is not normalised");
    }


    /**
     * EGV-T1 / EGV-D2: {@code getDefineVersion()} keeps its Fix #369 meaning ("the fallback is a
     * Define-XML library", {@code LibraryAnswerability}) — {@code null} without a fallback — while
     * the bound version reads the ODM first, before the fallback's own statement.
     */
    @Test
    void theOdmComesFirstAndGetDefineVersionKeepsItsMeaning() throws IOException
    {
        DefineXmlMetadataProvider cdtShape = new DefineXmlMetadataProvider(odm("2.1.0"), null);
        assertNull(cdtShape.getDefineVersion(), "no fallback: not define-backed for Fix #369");
        assertEquals("2.1.0", cdtShape.getBoundDefineVersion());

        DefineXmlMetadataProvider studyShape = new DefineXmlMetadataProvider(odm("2.1.0"),
                datatableDefine("2.0.0"));
        assertEquals("2.0.0", studyShape.getDefineVersion(), "the fallback's, as before");
        assertEquals("2.1.0", studyShape.getBoundDefineVersion(), "the parsed ODM wins");
    }


    /**
     * EGV-T2 / EGV-D3: a define without {@code def:DefineVersion} answers the computed missing —
     * unless the datatable fallback states one; the degraded path (the datatable conversion alone)
     * still answers; no define is the DEFINE-kind unusable signal the rule SKIPs on.
     */
    @Test
    void anAbsentVersionIsTheComputedMissingAndNoDefineSkips() throws IOException
    {
        assertTrue(run(new DefineXmlMetadataProvider(odm(null), null)).isMissing(),
                "a define without the attribute: the computed missing, never null");
        assertTrue(
                run(new DefineXmlMetadataProvider(odm(null), datatableDefine(null))).isMissing());
        assertEquals("2.1.0",
                run(new DefineXmlMetadataProvider(odm(null), datatableDefine("2.1.0"))).present(),
                "the ODM states none: the fallback's statement");
        assertEquals("2.1.0", run(datatableDefine("2.1.0")).present(),
                "the degraded path (the define could not be parsed): the datatable conversion");

        UnusableProviderAnswerException e = assertThrows(UnusableProviderAnswerException.class,
                () -> run(null));
        assertEquals(ProviderNeed.Kind.DEFINE, e.kind(), "the DEFINE need, not another arm");
    }


    /**
     * EGV-T1 through a real loaded rule: the version prefix decides (EGV-D5) — one finding for the
     * dataset at 2.1, none at 2.0; no define SKIPs the rule (the DEFINE need).
     */
    @Test
    void aRuleReadsTheVersionPrefix() throws IOException
    {
        RuleExecutionResult r21 = execute(RULE_21,
                new DefineXmlMetadataProvider(odm("2.1.0"), null));
        assertEquals(RuleExecutionStatus.EXECUTED, r21.getStatus(), r21.getStatusMessage());
        assertEquals(1, r21.getViolations().size(), "run-level: one finding for the dataset");

        RuleExecutionResult r20 = execute(RULE_21,
                new DefineXmlMetadataProvider(odm("2.0.0"), null));
        assertEquals(RuleExecutionStatus.EXECUTED, r20.getStatus(), r20.getStatusMessage());
        assertEquals(0, r20.getViolations().size());

        RuleExecutionResult none = execute(RULE_21, null);
        assertEquals(RuleExecutionStatus.SKIPPED, none.getStatus(), "no define: the DEFINE need");
    }


    /**
     * EGV-T2 / EGV-D3 through a real loaded rule, in the shape the COREJ rules use: read through a
     * binding (never gated rule-wide by the loader's {@code available(<call>)} term), a missing
     * version makes only the leg that reads it quiet — the rule EXECUTES and its other leg still
     * fires per record; the binding is no derived finding column.
     */
    @Test
    void aMissingVersionQuietsOnlyTheLegThatReadsIt() throws IOException
    {
        String leg = "starts_with($define_version, \"2.1\")";
        RuleExecutionResult absent = execute("define_version()", leg,
                new DefineXmlMetadataProvider(odm(null), null));
        assertEquals(RuleExecutionStatus.EXECUTED, absent.getStatus(), absent.getStatusMessage());
        assertEquals(0, absent.getViolations().size(), "a missing version is not a 2.1 prefix");

        RuleExecutionResult otherLeg = execute("define_version()", leg + " or STUDYID == \"S1\"",
                new DefineXmlMetadataProvider(odm(null), null));
        assertEquals(RuleExecutionStatus.EXECUTED, otherLeg.getStatus(),
                otherLeg.getStatusMessage());
        assertEquals(2, otherLeg.getViolations().size(), "the other leg still runs, per record");
        assertFalse(otherLeg.getViolations().get(0).getValues().containsKey("$define_version"),
                "the run-level constant is no finding column (OutputVariableDeriver bulk)");

        RuleExecutionResult bound21 = execute("define_version()", leg + " and STUDYID == \"S1\"",
                new DefineXmlMetadataProvider(odm("2.1.0"), null));
        assertEquals(2, bound21.getViolations().size(), "the bound form reads the version too");

        RuleExecutionResult none = execute("define_version()", leg, null);
        assertEquals(RuleExecutionStatus.SKIPPED, none.getStatus(), "no define: the DEFINE need");
    }
}
