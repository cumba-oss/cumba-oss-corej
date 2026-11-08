package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import net.cumba.cdisc.define.DefineXmlParser;
import net.cumba.corej.core.RulePackageLoader;
import net.cumba.corej.core.metadata.CompanionDomainsProvider;
import net.cumba.corej.core.metadata.DefineXmlMetadataProvider;
import net.cumba.corej.core.metadata.OdmDefineXMLProvider;
import net.cumba.corej.core.model.Rule;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.testkit.MockTable;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/**
 * {@code ds_is_nonstandard([name,] "DEFINE")} — {@code PLAN-corej-engine-pack-l-gaps} P4, EG-FSC-01
 * (EP-D5): whether the Define-XML 2.1 {@code ItemGroupDef} of a dataset declares it non-standard
 * ({@code def:IsNonStandard="Yes"}) or names its standard ({@code def:StandardOID}). The three §3.5
 * scenarios of the plan, end to end through {@link RuleRunner} with the {@code CDISC-CG0312} shape
 * ({@code ds_is_nonstandard("DEFINE") == true and DOMAIN in <the
 * DOMAIN codelist>}, the codelist written as a literal here so no CT is needed):
 * <ul>
 * <li>a Define-XML 2.0 (no {@code def:Standards}) — the rule is <b>SKIPPED</b>, visibly and with
 * the reason, and never passes: a 2.0 define states no dataset's standard reference, and the read
 * never falls back to {@code domain_is_custom()} (the form P0c rejected for reporting conforming
 * data);</li>
 * <li>a 2.1 define declaring the custom domain {@code def:IsNonStandard="Yes"} — a finding;</li>
 * <li>a 2.1 define naming the domain's standard ({@code def:StandardOID}) — no finding.</li>
 * </ul>
 * <p>
 * ⚠ The EP-D5 trap is not reachable here: {@code cumba-cdisc}'s {@code Step20To21} stamps a
 * synthesised {@code StandardOID} on every {@code ItemGroupDef} of a 2.0 define it upgrades, and
 * such a define reads all-standard; the engine's own read path ({@code DefineXmlParser} →
 * {@code OdmDefineXMLProvider}) never upgrades (P0.3). The 2.0 test is the absence of
 * {@code def:Standards}, as {@code OdmDefineXMLProvider.declaredCtPackages} states it.
 * </p>
 */
class DatasetNonStandardAccessorTest
{

    /** CG0312's Check, with the DOMAIN codelist as a literal (no CT bound in this test). */
    private static final String CG0312_SHAPE = "ds_is_nonstandard(\"DEFINE\") == true"
            + " and DOMAIN in [\"AE\", \"CM\", \"LB\", \"PR\"]";

    /** A Define-XML 2.0: no def:Standards, the class as a def:Class attribute. */
    private static final String DEFINE_20 = """
            <?xml version="1.0" encoding="UTF-8"?>
            <ODM xmlns="http://www.cdisc.org/ns/odm/v1.3" xmlns:def="http://www.cdisc.org/ns/def/v2.0"
                 ODMVersion="1.3.2" FileType="Snapshot" FileOID="DEF.20"
                 CreationDateTime="2026-01-01T00:00:00">
              <Study OID="S1">
                <MetaDataVersion OID="MDV.1" Name="Define 2.0" def:DefineVersion="2.0.0"
                                 def:StandardName="SDTM-IG" def:StandardVersion="3.2">
                  <ItemGroupDef OID="IG.XP" Name="XP" Domain="XP" Repeating="Yes"
                                Purpose="Tabulation" def:Class="EVENTS"/>
                  <ItemGroupDef OID="IG.AE" Name="AE" Domain="AE" Repeating="Yes"
                                Purpose="Tabulation" def:Class="EVENTS"/>
                </MetaDataVersion>
              </Study>
            </ODM>
            """;

    /**
     * A Define-XML 2.1: XP non-standard, AE standard, YY stating neither (a define defect,
     * Define-XML 2.1 rule 122's business).
     */
    private static final String DEFINE_21 = """
            <?xml version="1.0" encoding="UTF-8"?>
            <ODM xmlns="http://www.cdisc.org/ns/odm/v1.3" xmlns:def="http://www.cdisc.org/ns/def/v2.1"
                 ODMVersion="1.3.2" FileType="Snapshot" FileOID="DEF.21"
                 CreationDateTime="2026-01-01T00:00:00">
              <Study OID="S1">
                <MetaDataVersion OID="MDV.1" Name="Define 2.1" def:DefineVersion="2.1.0">
                  <def:Standards>
                    <def:Standard OID="STD.SDTMIG" Name="SDTMIG" Type="IG" Version="3.4"
                                  Status="Final"/>
                    <def:Standard OID="STD.CT" Name="CDISC/NCI" Type="CT"
                                  PublishingSet="SDTM" Version="2023-12-15" Status="Final"/>
                  </def:Standards>
                  <ItemGroupDef OID="IG.XP" Name="XP" Domain="XP" Repeating="Yes"
                                Purpose="Tabulation" def:IsNonStandard="Yes">
                    <def:Class Name="EVENTS"/>
                  </ItemGroupDef>
                  <ItemGroupDef OID="IG.AE" Name="AE" Domain="AE" Repeating="Yes"
                                Purpose="Tabulation" def:StandardOID="STD.SDTMIG">
                    <def:Class Name="EVENTS"/>
                  </ItemGroupDef>
                  <ItemGroupDef OID="IG.YY" Name="YY" Domain="YY" Repeating="Yes"
                                Purpose="Tabulation">
                    <def:Class Name="EVENTS"/>
                  </ItemGroupDef>
                </MetaDataVersion>
              </Study>
            </ODM>
            """;

    private static OdmDefineXMLProvider odm(String xml) throws IOException
    {
        try (InputStream in = new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)))
        {
            return new OdmDefineXMLProvider(new DefineXmlParser().parse(in));
        }
    }


    private static MetadataProvider define(String xml) throws IOException
    {
        return new DefineXmlMetadataProvider(odm(xml), null);
    }


    private static Rule rule(String expression) throws IOException
    {
        String json = "{\"Core\":{\"Id\":\"T-NONSTD\"},\"Sensitivity\":\"Record\","
                + "\"Scope\":{\"Domains\":{\"Include\":[\"ALL\"]}},\"Check\":{\"expression\":\""
                + expression.replace("\"", "\\\"") + "\"},"
                + "\"Outcome\":{\"Message\":\"m\",\"Output_Variables\":[\"DOMAIN\"]}}";
        Rule r = RulePackageLoader.loadFromString("{\"rules\":{\"T-NONSTD\":" + json + "}}")
                .getRules().get("T-NONSTD");
        assertNotNull(r);
        return r;
    }


    /** A dataset whose every record carries {@code domain} as its DOMAIN value. */
    private static IDataTable table(String name, String domain)
    {
        return MockTable.of().name(name).col("DOMAIN", domain, domain).col("USUBJID", "S-1", "S-2")
                .build();
    }


    private static RuleExecutionResult run(Rule rule, IDataTable table,
            @Nullable MetadataProvider define)
    {
        return RuleRunnerCalls.execute(rule, table, _ -> null, table.getMetaData().getName(), null,
                null, define);
    }

    // ---- the three §3.5 scenarios ---------------------------------------------------------------


    /**
     * §3.5 scenario 1: a 2.0 define with a custom domain that uses a DOMAIN-codelist code — the
     * rule SKIPs with the reason, never passes.
     */
    @Test
    void aDefine20SkipsTheRuleVisiblyAndNeverPasses() throws IOException
    {
        Rule r = rule(CG0312_SHAPE);
        assertNull(r.getLoadError(), r.getLoadError());
        RuleExecutionResult result = run(r, table("XP", "PR"), define(DEFINE_20));
        assertTrue(result.isSkipped(),
                "2.0 define: SKIPPED, got " + result.getStatus() + " " + result.getStatusMessage());
        assertEquals(List.of(), result.getViolations());
        assertNotNull(result.getStatusMessage());
        assertTrue(result.getStatusMessage().contains("ds_is_nonstandard"),
                result.getStatusMessage());
        assertTrue(result.getStatusMessage().contains("def:Standards"),
                "the SKIP names why: " + result.getStatusMessage());
        // a standard dataset of the same 2.0 define skips too: nothing is stated for any dataset
        assertTrue(run(r, table("AE", "AE"), define(DEFINE_20)).isSkipped());
    }


    /** §3.5 scenario 2: a 2.1 define, the custom domain declared non-standard — a finding. */
    @Test
    void aDefine21NonStandardDomainUsingADomainCodeIsAFinding() throws IOException
    {
        RuleExecutionResult result = run(rule(CG0312_SHAPE), table("XP", "PR"), define(DEFINE_21));
        assertFalse(result.isSkipped(), String.valueOf(result.getStatusMessage()));
        assertEquals(2, result.getViolations().size(), "both XP records carry DOMAIN=PR");
    }


    /** §3.5 scenario 3: a 2.1 define, a standard domain — no finding. */
    @Test
    void aDefine21StandardDomainIsNoFinding() throws IOException
    {
        RuleExecutionResult result = run(rule(CG0312_SHAPE), table("AE", "AE"), define(DEFINE_21));
        assertFalse(result.isSkipped(), String.valueOf(result.getStatusMessage()));
        assertEquals(List.of(), result.getViolations());
    }

    // ---- the edges ------------------------------------------------------------------------------


    /**
     * A 2.1 ItemGroupDef stating neither attribute: the read cannot tell standard from
     * non-standard, so the rule SKIPs with the reason (fail-closed, G-503) — never a plausible
     * "standard".
     */
    @Test
    void anItemGroupDefStatingNeitherSkipsWithTheReason() throws IOException
    {
        RuleExecutionResult result = run(rule(CG0312_SHAPE), table("YY", "PR"), define(DEFINE_21));
        assertTrue(result.isSkipped(), String.valueOf(result.getStatusMessage()));
        assertTrue(result.getStatusMessage().contains("YY"), result.getStatusMessage());
    }


    /** A dataset the define does not declare reads as missing: {@code == true} does not hold. */
    @Test
    void aDatasetTheDefineDoesNotDeclareIsMissing() throws IOException
    {
        RuleExecutionResult result = run(rule(CG0312_SHAPE), table("ZZ", "PR"), define(DEFINE_21));
        assertFalse(result.isSkipped(), String.valueOf(result.getStatusMessage()));
        assertEquals(List.of(), result.getViolations());
        RuleExecutionResult missing = run(rule("empty(ds_is_nonstandard(\"DEFINE\"))"),
                table("ZZ", "PR"), define(DEFINE_21));
        assertEquals(1, missing.getViolations().size(),
                "the read is a missing, not false (a dataset-level verdict reports once)");
    }


    /** The false arm, and another dataset read by name. */
    @Test
    void theStandardArmReadsFalseAndAnotherDatasetIsReadByName() throws IOException
    {
        // a dataset-level verdict reports once per dataset
        MetadataProvider d = define(DEFINE_21);
        assertEquals(1, run(rule("ds_is_nonstandard(\"DEFINE\") == false"), table("AE", "AE"), d)
                .getViolations().size());
        assertEquals(1,
                run(rule("ds_is_nonstandard(\"XP\", \"DEFINE\") == true"), table("AE", "AE"), d)
                        .getViolations().size());
        assertEquals(List.of(),
                run(rule("ds_is_nonstandard(\"AE\", \"DEFINE\") == true"), table("XP", "PR"), d)
                        .getViolations());
    }


    /** No define at all: the DEFINE provider gate SKIPs the rule. */
    @Test
    void noDefineSkipsTheRule() throws IOException
    {
        assertTrue(run(rule(CG0312_SHAPE), table("XP", "PR"), null).isSkipped());
    }


    @Test
    void theAccessorIsDefineOnly() throws IOException
    {
        Rule levelless = rule("ds_is_nonstandard() == true");
        assertNotNull(levelless.getLoadError());
        assertTrue(levelless.getLoadError().contains("ds_is_nonstandard(\"DEFINE\")"),
                levelless.getLoadError());
        Rule library = rule("ds_is_nonstandard(\"LIBRARY\") == true");
        assertNotNull(library.getLoadError());
        assertTrue(library.getLoadError().contains("LIBRARY"), library.getLoadError());
        Rule data = rule("ds_is_nonstandard(\"DATA\") == true");
        assertNotNull(data.getLoadError());
    }

    // ---- the provider chain ---------------------------------------------------------------------


    /** The parsed define's own statement, per dataset and per define version. */
    @Test
    void theOdmProviderReadsTheItemGroupDefStatement() throws IOException
    {
        OdmDefineXMLProvider v21 = odm(DEFINE_21);
        assertEquals(DefineStandardReference.NON_STANDARD, v21.getStandardReference("XP"));
        assertEquals(DefineStandardReference.STANDARD, v21.getStandardReference("AE"));
        assertEquals(DefineStandardReference.UNSTATED, v21.getStandardReference("YY"));
        assertEquals(DefineStandardReference.UNDECLARED, v21.getStandardReference("ZZ"));
        assertEquals(DefineStandardReference.STANDARD, v21.getStandardReference("ae"),
                "dataset names match ignoring case");
        OdmDefineXMLProvider v20 = odm(DEFINE_20);
        assertEquals(DefineStandardReference.NO_STANDARDS, v20.getStandardReference("XP"));
        assertEquals(DefineStandardReference.NO_STANDARDS, v20.getStandardReference("AE"));
        assertEquals(DefineStandardReference.NO_STANDARDS, v20.getStandardReference("ZZ"));
    }


    /**
     * The define's own statement, never a fallback's: a fallback cannot state a standard reference
     * (its default is NOT_SERVED), and the decorator does not ask it.
     */
    @Test
    void theDefineProviderAnswersItsOwnDefineAndTheDecoratorsForwardIt() throws IOException
    {
        MetadataProvider fallback = new StubMetadataProvider();
        assertEquals(DefineStandardReference.NOT_SERVED, fallback.getDefineStandardReference("XP"),
                "the interface default: a provider that reads no define cannot answer");
        DefineXmlMetadataProvider define = new DefineXmlMetadataProvider(odm(DEFINE_21), fallback);
        assertEquals(DefineStandardReference.NON_STANDARD, define.getDefineStandardReference("XP"));
        assertEquals(DefineStandardReference.UNDECLARED, define.getDefineStandardReference("ZZ"));
        CompanionDomainsProvider companion = new CompanionDomainsProvider(define,
                new StubMetadataProvider());
        assertEquals(DefineStandardReference.NON_STANDARD,
                companion.getDefineStandardReference("XP"));
        assertEquals(DefineStandardReference.STANDARD, companion.getDefineStandardReference("AE"));
    }


    /** A provider that reads no define standard reference SKIPs the rule with the reason. */
    @Test
    void aDefineProviderThatCannotReadTheReferenceSkips() throws IOException
    {
        RuleExecutionResult result = run(rule(CG0312_SHAPE), table("XP", "PR"),
                new StubMetadataProvider());
        assertTrue(result.isSkipped(), String.valueOf(result.getStatusMessage()));
        assertTrue(result.getStatusMessage().contains("ds_is_nonstandard"),
                result.getStatusMessage());
    }
}
