package net.cumba.corej.core.run;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import net.cumba.cdisc.metadata.store.MetadataStoreFixtures;
import net.cumba.cdisc.metadata.store.StoredClass;
import net.cumba.cdisc.metadata.store.StoredCodelist;
import net.cumba.cdisc.metadata.store.StoredCtPackage;
import net.cumba.cdisc.metadata.store.StoredDataStructure;
import net.cumba.cdisc.metadata.store.StoredDataset;
import net.cumba.cdisc.metadata.store.StoredDomain;
import net.cumba.cdisc.metadata.store.StoredField;
import net.cumba.cdisc.metadata.store.StoredProduct;
import net.cumba.cdisc.metadata.store.StoredTerm;
import net.cumba.cdisc.metadata.store.StoredVariable;
import net.cumba.cdisc.metadata.store.StoredVariableSet;
import net.cumba.corej.core.RulePackageManifest;
import net.cumba.corej.core.model.StandardRef;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.testkit.MockTable;
import net.cumba.datatable.testkit.TestMetadataFixtures;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * {@code PLAN-engine-tig-standard-runs} P2 (rows X-10 … X-19, X-39, X-40; TX-D1 … TX-D5, TX-D10) —
 * a run whose own standard is {@code tig} takes the <b>kind of its leg</b>: the SDTM and SEND legs
 * run as SDTM-kind, the CDASH leg as CDASH, the ADaM leg as ADaM, each bound to its own store
 * product {@code standards/tig/1-0/<leg>} with its family's CT roots. Driven through
 * {@link StudyValidationService#validate}, the entry point of every surface, with one per-leg rule
 * package each (TX-D7, PN-C11: standard {@code TIG-<LEG>}, version {@code 1.0}, one primary).
 *
 * <p>
 * Before P2 every non-ADaM leg was {@code UNKNOWN}-kind: its library reads SKIPPED <em>"not served
 * by the metadata store"</em>, it consumed no CT root and never read the Trial Summary; the ADaM
 * leg was served (the {@code isTigAdamRun} path) but {@code valid_codelist_dates()} without types
 * answered nothing for the standard name {@code tig}.
 * </p>
 *
 * <p>
 * The synthetic store gives each leg a dataset or domain no other product holds — {@code IN} (SDTM
 * leg), {@code GT} (SEND leg), {@code EM} (CDASH leg) and a {@code REFERENDS} structure (ADaM leg)
 * — so an answer proves it came from the leg's own product; the CT packages are dated so each leg's
 * {@code valid_codelist_dates()} differs (SEND: {@code sendct} only, as a SENDIG run). No Mockito.
 * </p>
 */
class TigLegRunKindTest
{

    private static final String SDTM_LEG = "standards/tig/1-0/sdtm";

    private static final String SEND_LEG = "standards/tig/1-0/send";

    private static final String CDASH_LEG = "standards/tig/1-0/cdash";

    private static final String ADAM_LEG = "standards/tig/1-0/adam";

    /** Held, and the date the study's Trial Summary states. */
    private static final String SENDCT = "sendct-2023-06-30";

    /** Published only: a date no other root has. */
    private static final String CDASHCT = "cdashct-2025-01-01";

    /** Published only: a date no other root has. */
    private static final String ADAMCT = "adamct-2025-06-27";

    /** The one term of the SEND-only codelist (in {@link #SENDCT}). */
    private static final String SEND_TERM = "C900201";

    private static final String NOT_SERVED = "is not served by the metadata store";

    @TempDir
    Path tempDir;

    // ------------------------------------------------------------------
    // Fixture: the store
    // ------------------------------------------------------------------

    private static StoredVariable req(String aName, String aOrdinal)
    {
        return StoredVariable.builder().name(aName).label(aName).ordinal(aOrdinal).core("Req")
                .simpleDatatype("Char").build();
    }


    /** An SDTM-shaped leg product: its own dataset {@code aOwn} (Req STUDYID, USUBJID, own). */
    private static StoredProduct sdtmShaped(String aKey, String aName, String aOwn,
            String aOwnVariable)
    {
        StoredDataset own = new StoredDataset(aOwn, aOwn, "1", null,
                List.of(req("STUDYID", "1"), req("USUBJID", "2"), req(aOwnVariable, "3")), null,
                null);
        return StoredProduct.builder().key(aKey).name(aName).version("1-0")
                .modelHref("/mdr/sdtm/2-0").classes(List.of(new StoredClass("Findings", "Findings",
                        "1", List.of(), List.of(own), null, List.of(), List.of(), List.of())))
                .build();
    }


    private static StoredField field(String aName, String aOrdinal)
    {
        return StoredField.builder().name(aName).label(aName).ordinal(aOrdinal).core("HR")
                .simpleDatatype("Char").build();
    }


    /** The CDASH leg: domain EM, fields listed out of ordinal order. */
    private static StoredProduct cdashLeg()
    {
        StoredDomain em = new StoredDomain("EM", "Exposure Management", "1", null,
                List.of(field("EMTERM", "3"), field("SUBJID", "2"), field("STUDYID", "1")));
        return StoredProduct.builder().key(CDASH_LEG).name("CDASH for TIG v1.0").version("1-0")
                .modelHref("/mdr/cdash/1-2")
                .classes(List.of(new StoredClass("Interventions", "Interventions", "1", List.of(),
                        List.of(), null, List.of(em), List.of(), List.of())))
                .build();
    }


    /** The ADaM leg: ADSL plus REFERENDS (class {@code REFERENCE DATA STRUCTURE}). */
    private static StoredProduct adamLeg()
    {
        StoredVariable usubjid = req("USUBJID", "1");
        StoredVariable refcat = req("REFCAT", "2");
        return StoredProduct.builder().key(ADAM_LEG).name("ADaM for TIG v1.0").version("1-0")
                .dataStructures(List.of(
                        new StoredDataStructure("ADSL", "Subject-Level Analysis Dataset", "1",
                                "SUBJECT LEVEL ANALYSIS DATASET", null,
                                List.of(new StoredVariableSet("Identifier", "Identifier", "1",
                                        List.of(usubjid), null)),
                                null),
                        new StoredDataStructure("REFERENDS", "Reference Data Structure", "2",
                                "REFERENCE DATA STRUCTURE", null,
                                List.of(new StoredVariableSet("Identifier", "Identifier", "1",
                                        List.of(req("STUDYID", "1"), refcat), null)),
                                null)))
                .build();
    }


    private Path store() throws IOException
    {
        Path file = tempDir.resolve("store.zip");
        StoredCodelist sendOnly = new StoredCodelist("SENDONLY", "C900200", null, null, null, null,
                Boolean.FALSE, List.of(new StoredTerm("ALPHA", SEND_TERM, null, null, null)));
        MetadataStoreFixtures.populatedWriter()
                .addProduct(sdtmShaped(SDTM_LEG, "SDTM for TIG v1.0", "IN", "INTESTCD"))
                .addProduct(sdtmShaped(SEND_LEG, "SEND for TIG v1.0", "GT", "GTTESTCD"))
                .addProduct(cdashLeg()).addProduct(adamLeg())
                .addCtPackage(new StoredCtPackage(SENDCT, List.of(sendOnly)))
                .publishedCtPackages(List.of(MetadataStoreFixtures.PKG_SDTM_1,
                        MetadataStoreFixtures.PKG_SDTM_2, MetadataStoreFixtures.PKG_QSFT,
                        MetadataStoreFixtures.PKG_PUBLISHED_ONLY, SENDCT, CDASHCT, ADAMCT))
                .productCatalogue(List.of(MetadataStoreFixtures.IG_KEY,
                        MetadataStoreFixtures.ADAM_KEY, SDTM_LEG, SEND_LEG, CDASH_LEG, ADAM_LEG))
                .write(file);
        return file;
    }

    // ------------------------------------------------------------------
    // Fixture: the study
    // ------------------------------------------------------------------


    private static IDataTable one(String aName, String... aColumns)
    {
        MockTable b = MockTable.of().name(aName);
        for (String c : aColumns)
        {
            b.col(c, "X");
        }
        return b.build();
    }


    /** IN, GT, EM, ADRF and a TS stating CDISC CT 2023-06-30. */
    private static Map<String, Supplier<IDataTable>> members()
    {
        Map<String, Supplier<IDataTable>> m = new LinkedHashMap<>();
        m.put("IN", () -> one("IN", "STUDYID", "USUBJID", "INTESTCD"));
        m.put("GT", () -> one("GT", "STUDYID", "USUBJID", "GTTESTCD"));
        m.put("EM", () -> one("EM", "STUDYID", "SUBJID", "EMTERM"));
        m.put("ADRF", () -> one("ADRF", "STUDYID", "REFCAT"));
        m.put("TS", () -> TsTestSupport
                .sdtmTs(List.of(TsTestSupport.row("S1", "TCNTRL", "X", "CDISC", "2023-06-30"))));
        return m;
    }

    // ------------------------------------------------------------------
    // Fixture: the rules
    // ------------------------------------------------------------------


    private static String rule(String id, String domain, String binding, String expression)
    {
        String bindings = binding.isEmpty() ? ""
                : "\"Bindings\": [{\"name\": \"$list\", \"expression\": \""
                        + binding.replace("\"", "\\\"") + "\"}],";
        return """
                "%s": {
                  "Core": {"Id": "%s"},
                  "Scope": {"Domains": {"Include": ["%s"]}},
                  %s
                  "Check": {"expression": "%s"},
                  "Outcome": {"Message": "%s fired"}
                }""".formatted(id, id, domain, bindings, expression.replace("\"", "\\\""), id);
    }


    /** A rule firing when {@code valid_codelist_dates()} holds exactly the dates of the roots. */
    private static String dates(String aDomain, List<String> aHeld, List<String> aNotHeld)
    {
        StringBuilder sb = new StringBuilder("count($list) > 0");
        for (String d : aHeld)
        {
            sb.append(" and \"").append(d).append("\" in $list");
        }
        for (String d : aNotHeld)
        {
            sb.append(" and \"").append(d).append("\" not in $list");
        }
        return rule("DATES", aDomain, "valid_codelist_dates()", sb.toString());
    }


    /** The TS package {@code get_codelist_attributes} derives holds (or not) the SEND-only term. */
    private static String tsPackage(boolean aSendRoot)
    {
        return rule("TS-PKG", "TS",
                "get_codelist_attributes(TSVCDREF, TSVCDVER, ct_attribute=\"Term CCODE\")",
                "count($list) > 0 and \"" + SEND_TERM + "\"" + (aSendRoot ? " in" : " not in")
                        + " $list");
    }


    private static String sdtmRules()
    {
        return String.join(",\n",
                rule("REQ", "IN", "required_variables()",
                        "contains_all(upper($list), [\"STUDYID\", \"USUBJID\", \"INTESTCD\"])"),
                dates("IN", List.of("2023-06-30", "2023-09-29"),
                        List.of("2024-03-29", "2025-01-01", "2025-06-27")),
                tsPackage(false));
    }


    private static String sendRules()
    {
        return String.join(",\n",
                rule("REQ", "GT", "required_variables()",
                        "contains_all(upper($list), [\"STUDYID\", \"USUBJID\", \"GTTESTCD\"])"),
                dates("GT", List.of("2023-06-30", "2024-03-29"),
                        List.of("2023-09-29", "2025-01-01", "2025-06-27")),
                tsPackage(true));
    }


    private static String cdashRules()
    {
        return String.join(",\n",
                rule("ORDER", "EM", "get_column_order_from_library()",
                        "contains_all(upper($list), [\"STUDYID\", \"SUBJID\", \"EMTERM\"])"),
                dates("EM", List.of("2025-01-01", "2023-06-30", "2023-09-29"),
                        List.of("2024-03-29", "2025-06-27")),
                // refused per call on every CDASH provider (M4); the reason names the product
                rule("REQ", "EM", "required_variables()", "count($list) > 0"),
                // the leg's model link names a CDASH Model the store does not hold
                rule("MODEL", "EM", "cdash_model_roots(class=\"Interventions\")",
                        "count($list) > 0"));
    }


    private static String adamRules()
    {
        return String.join(",\n",
                rule("REQ", "ADRF", "required_variables()",
                        "contains_all(upper($list), [\"STUDYID\", \"REFCAT\"])"),
                dates("ADRF", List.of("2025-06-27", "2023-06-30", "2023-09-29"),
                        List.of("2024-03-29", "2025-01-01")),
                // the explicit companion is the TIG SDTM leg: IN is its own dataset (a row read
                // keeps
                // the rule a dataset rule; standard_domains() alone is a study-level read)
                rule("COMPANION", "ADRF", "standard_domains()",
                        "REFCAT == \"X\" and \"IN\" in $list"));
    }

    // ------------------------------------------------------------------
    // Running
    // ------------------------------------------------------------------


    private Path rulesDir(String aPackageId, String aStandard, String aRules,
            List<StandardRef> aDeclared)
        throws IOException
    {
        Path dir = Files.createDirectory(tempDir.resolve("rules-" + System.nanoTime()));
        String fileName = "rules-" + aPackageId + ".json";
        Files.writeString(dir.resolve(fileName), "{ \"rules\": {\n" + aRules + "\n} }");
        new RulePackageManifest("test", List.of(
                new RulePackageManifest.Entry(fileName, "DRAFT", aStandard, "1.0", 3, aDeclared)))
                        .writeTo(dir);
        return dir;
    }


    private static List<StandardRef> primary(String aLeg)
    {
        return List.of(new StandardRef("tig/1-0/" + aLeg, StandardRef.Role.PRIMARY));
    }


    private StudyValidationParams.Builder params(String aLeg, String aRules,
            List<StandardRef> aDeclared, List<String> aUserProducts)
        throws IOException
    {
        String pkg = "draft-tig-" + aLeg + "-1-0";
        return StudyValidationParams.builder()
                .manager(
                        TsTestSupport.manager(members(), TestMetadataFixtures.lib("study").build()))
                .dataLibrary(tempDir.toString()).metadataStore(store().toString())
                .rulesDir(rulesDir(pkg, "TIG-" + aLeg.toUpperCase(java.util.Locale.ROOT), aRules,
                        aDeclared).toString())
                .rulesPackages(List.of(pkg)).metadataProducts(aUserProducts);
    }


    private StudyValidationResult run(String aLeg, String aRules) throws IOException
    {
        return run(aLeg, aRules, primary(aLeg), List.of(), null);
    }


    private StudyValidationResult run(String aLeg, String aRules, List<StandardRef> aDeclared,
            List<String> aUserProducts, @Nullable String aDefineXml)
        throws IOException
    {
        StudyValidationParams.Builder p = params(aLeg, aRules, aDeclared, aUserProducts);
        if (aDefineXml != null)
        {
            p.defineXmlPath(
                    Files.writeString(tempDir.resolve("define-" + System.nanoTime() + ".xml"),
                            aDefineXml).toString());
        }
        return new StudyValidationService("0.0.0-test").validate(p.build());
    }

    // ------------------------------------------------------------------
    // Report accessors
    // ------------------------------------------------------------------


    private static long findings(StudyValidationResult result, String coreId)
    {
        return result.sections().issueDetails().stream()
                .filter(row -> coreId.equals(row.get("core_id"))).count();
    }


    private static DatasetExecutionSummary.RuleExecution on(StudyValidationResult result,
            String domain, String coreId)
    {
        List<DatasetExecutionSummary.RuleExecution> out = result.executionSummaries().stream()
                .filter(s -> domain.equals(s.domain())).flatMap(s -> s.ruleExecutions().stream())
                .filter(e -> coreId.equals(e.coreId())).toList();
        assertEquals(1, out.size(), () -> coreId + " on " + domain + ": " + out);
        return out.get(0);
    }


    /** EXECUTED on {@code domain} with exactly one finding (each rule fires once per dataset). */
    private static void assertFires(StudyValidationResult result, String domain, String coreId)
    {
        DatasetExecutionSummary.RuleExecution e = on(result, domain, coreId);
        assertNotEquals("SKIPPED", e.status(), () -> coreId + " must run on " + domain + ": " + e);
        assertEquals(1, findings(result, coreId), () -> coreId + " must fire once: " + e);
    }


    private static void assertSkipReason(StudyValidationResult result, String domain, String coreId,
            String aReason)
    {
        DatasetExecutionSummary.RuleExecution e = on(result, domain, coreId);
        assertEquals("SKIPPED", e.status(), () -> coreId + " must SKIP: " + e);
        String reason = String.valueOf(e.notExecutedReason());
        assertTrue(reason.contains(aReason) && !reason.contains("CDASHIG"),
                () -> coreId + ": the reason names the leg's product, got: " + reason);
    }


    private static Object conformance(StudyValidationResult result, String aKey)
    {
        return result.sections().conformanceDetails().get(aKey);
    }


    private static void assertServed(StudyValidationResult result)
    {
        Object basis = conformance(result, "Library_Metadata_Basis");
        assertTrue(!String.valueOf(basis).contains(NOT_SERVED),
                () -> "a served TIG leg states no not-served cause, got: " + basis);
        assertEquals("tig",
                String.valueOf(conformance(result, "Standard")).toLowerCase(java.util.Locale.ROOT),
                "the run standard stays tig");
    }

    // ------------------------------------------------------------------
    // Per leg
    // ------------------------------------------------------------------


    @Test
    void theSdtmLegIsServedFromItsOwnProduct_withTheSdtmctRootAndTheTrialSummaryCt()
        throws IOException
    {
        StudyValidationResult result = run("sdtm", sdtmRules());
        assertFires(result, "IN", "REQ");
        assertFires(result, "IN", "DATES");
        assertFires(result, "TS", "TS-PKG");
        assertServed(result);
        assertEquals("sdtm", conformance(result, "Sub_Standard"));
        // CTD-2: an SDTM-kind run with a blank CT field reads the Trial Summary's sdtmct
        assertEquals(MetadataStoreFixtures.PKG_SDTM_1, conformance(result, "CT_Version"));
    }


    @Test
    void theSendLegIsServedFromItsOwnProduct_withTheSendRoots() throws IOException
    {
        StudyValidationResult result = run("send", sendRules());
        assertFires(result, "GT", "REQ");
        assertFires(result, "GT", "DATES");
        // get_codelist_attributes on TS derives the sendct package, as a SENDIG run does
        assertFires(result, "TS", "TS-PKG");
        assertServed(result);
        assertEquals("send", conformance(result, "Sub_Standard"));
        // the Trial Summary root is sendct, as for SENDIG (TX-D3)
        assertEquals(SENDCT, conformance(result, "CT_Version"));
    }


    @Test
    void theCdashLegIsServedFromItsOwnProduct_withCdashctAndSdtmct() throws IOException
    {
        StudyValidationResult result = run("cdash", cdashRules());
        assertFires(result, "EM", "ORDER");
        assertFires(result, "EM", "DATES");
        // X-19: the refusals name the stored product, never "CDASHIG 1-0/cdash"
        assertSkipReason(result, "EM", "REQ", "CDASH for TIG v1.0 states no Req / Exp core");
        assertSkipReason(result, "EM", "MODEL",
                "holds no CDASH Model for CDASH for TIG v1.0 (its model link /mdr/cdash/1-2)");
        assertServed(result);
        // collected data has no Trial Summary: no CT read from TS (TX-D3)
        assertEquals("", conformance(result, "CT_Version"));
    }


    /**
     * The ADaM leg was served before P2 (the {@code isTigAdamRun} path); its kind is now
     * {@code ADAM}, its explicit companion is the TIG SDTM leg (TX-D10), and a REFERENDS dataset is
     * reached through its define's {@code def:Class} (TX-G3: no name heuristic).
     */
    @Test
    void theAdamLegIsServed_withItsDeclaredCompanion_andReferendsThroughTheDefine()
        throws IOException
    {
        List<StandardRef> declared = List.of(
                new StandardRef("tig/1-0/adam", StandardRef.Role.PRIMARY),
                new StandardRef("tig/1-0/sdtm", StandardRef.Role.COMPANION));
        StudyValidationResult result = run("adam", adamRules(), declared, List.of(), DEFINE_ADRF);
        assertFires(result, "ADRF", "REQ");
        assertFires(result, "ADRF", "DATES");
        assertFires(result, "ADRF", "COMPANION");
        assertServed(result);
        assertEquals("adam", conformance(result, "Sub_Standard"));
    }

    /** A Define-XML declaring ADRF as a REFERENCE DATA STRUCTURE dataset. */
    private static final String DEFINE_ADRF = """
            <?xml version="1.0" encoding="UTF-8"?>
            <ODM xmlns:def="http://www.cdisc.org/ns/def/v2.1" ODMVersion="1.3.2" FileType="Snapshot"
                 FileOID="DEF.TIG.ADRF" CreationDateTime="2026-01-01T00:00:00">
              <Study OID="S1">
                <MetaDataVersion OID="MDV.1" Name="TIG ADaM leg" def:DefineVersion="2.1.0">
                  <ItemGroupDef OID="IG.ADRF" Name="ADRF" Repeating="Yes" Purpose="Analysis"
                                SASDatasetName="ADRF" def:Structure="One record per reference">
                    <Description><TranslatedText xml:lang="en">Reference</TranslatedText></Description>
                    <def:Class Name="REFERENCE DATA STRUCTURE"/>
                    <ItemRef ItemOID="IT.ADRF.STUDYID" OrderNumber="1" Mandatory="Yes"/>
                    <ItemRef ItemOID="IT.ADRF.REFCAT" OrderNumber="2" Mandatory="Yes"/>
                  </ItemGroupDef>
                  <ItemDef OID="IT.ADRF.STUDYID" Name="STUDYID" DataType="text" Length="20">
                    <Description><TranslatedText xml:lang="en">Study</TranslatedText></Description>
                  </ItemDef>
                  <ItemDef OID="IT.ADRF.REFCAT" Name="REFCAT" DataType="text" Length="20">
                    <Description><TranslatedText xml:lang="en">Category</TranslatedText></Description>
                  </ItemDef>
                </MetaDataVersion>
              </Study>
            </ODM>
            """;

    // ------------------------------------------------------------------
    // TX-D1 — the run's leg
    // ------------------------------------------------------------------

    @Test
    void twoLegsTheUserNamed_abort_namingMetadataProducts() throws IOException
    {
        // red before P2: the guard returned as soon as any user token named a leg, so the run
        // silently took the first one (send)
        StudyValidationException e = assertThrows(StudyValidationException.class,
                () -> run("sdtm", sdtmRules(), primary("sdtm"), List.of(SEND_LEG, SDTM_LEG), null));
        assertTrue(e.getMessage().contains("Metadata Products"), e.getMessage());
        assertTrue(e.getMessage().contains("[send, sdtm]"), e.getMessage());
    }


    @Test
    void twoLegPrimariesWithoutAUserLeg_abort() throws IOException
    {
        List<StandardRef> both = List.of(new StandardRef("tig/1-0/sdtm", StandardRef.Role.PRIMARY),
                new StandardRef("tig/1-0/send", StandardRef.Role.PRIMARY));
        StudyValidationException e = assertThrows(StudyValidationException.class,
                () -> run("sdtm", sdtmRules(), both, List.of(), null));
        assertTrue(e.getMessage().contains("[sdtm, send]"), e.getMessage());
    }


    @Test
    void aUserSdtmLegAfterTheAdamLeg_isItsCompanion_notASecondLeg() throws IOException
    {
        StudyValidationResult result = run("adam", adamRules(), primary("adam"),
                List.of(ADAM_LEG, SDTM_LEG), DEFINE_ADRF);
        assertFires(result, "ADRF", "REQ");
        assertFires(result, "ADRF", "COMPANION");
        assertEquals("adam", conformance(result, "Sub_Standard"));
    }


    @Test
    void theUsersLegGoverns_overTheDeclaredPrimary() throws IOException
    {
        // a TIG-SDTM package run on the SEND leg the user named: the SEND product answers
        StudyValidationResult result = run("sdtm", sendRules(), primary("sdtm"), List.of(SEND_LEG),
                null);
        assertFires(result, "GT", "REQ");
        assertEquals("send", conformance(result, "Sub_Standard"));
        assertEquals(SENDCT, conformance(result, "CT_Version"));
    }
}
