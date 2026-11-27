package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import net.cumba.cdisc.define.DefineXmlParser;
import net.cumba.cdisc.define.ODM;
import net.cumba.corej.core.RulePackageLoader;
import net.cumba.corej.core.metadata.DefineXmlMetadataProvider;
import net.cumba.corej.core.metadata.OdmDefineXMLProvider;
import net.cumba.corej.core.metadata.VlmResolver;
import net.cumba.corej.core.model.Rule;
import net.cumba.corej.core.model.RulePackage;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.testkit.MockTable;
import net.cumba.datatable.values.MissingValue;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * End-to-end tests for the {@code Value Check against Define XML VLM} rule type (Tier-1 rules
 * SD1231 / SD0037 / SD1228 / SD1229), driven against the real {@code define-vlm-e2e.xml} overlay
 * (LB: {@code LBSTRESC} has a ValueListDef with a simple condition {@code LBTESTCD = GLUC} ⇒
 * float/length-3, and a compound condition {@code LBTESTCD = PH AND LBSPEC = URINE} ⇒ text/length-7
 * bound to the pH codelist). Each rule fires on a genuine value-level violation, does not fire when
 * the value honours its value-level metadata (or when its compound condition does not match — the
 * AND parity guard), and is SKIPPED with no Define-XML supplied.
 */
class DefineVlmE2ETest
{

    private static MetadataProvider define;

    private static VlmResolver vlm;

    @BeforeAll
    static void load() throws IOException
    {
        ODM odm;
        try (InputStream in = DefineVlmE2ETest.class
                .getResourceAsStream("/define/define-vlm-e2e.xml"))
        {
            odm = new DefineXmlParser().parse(in);
        }
        OdmDefineXMLProvider provider = new OdmDefineXMLProvider(odm);
        define = new DefineXmlMetadataProvider(provider, null);
        vlm = VlmResolver.from(provider.metaDataVersion());
        org.junit.jupiter.api.Assertions.assertNotNull(vlm,
                "the fixture must carry value-level metadata (ValueListDef/WhereClauseDef)");
    }


    private static Rule rule(String id, String checkJson, String outputVars) throws IOException
    {
        String json = "{\"Core\":{\"Id\":\"" + id + "\"}," + "\"Sensitivity\":\"Record\",\"Check\":"
                + checkJson + "," + "\"Outcome\":{\"Message\":\"m\",\"Output_Variables\":["
                + outputVars + "]}}";
        RulePackage pkg = RulePackageLoader
                .loadFromString("{\"rules\":{\"" + id + "\":" + json + "}}");
        Rule r = pkg.getRules().get(id);
        assertEquals(null, r.getLoadError(), "rule must load without error");
        org.junit.jupiter.api.Assertions.assertNotNull(r.getCheckExpr(),
                "VLM rule must compile to a native checkExpr");
        return r;
    }


    private static RuleExecutionResult run(Rule rule, IDataTable lb, MetadataProvider def,
            VlmResolver resolver)
    {
        return RuleRunnerCalls.execute(rule, lb, _ -> null, "LB", null, null, def, resolver);
    }

    // ---- SD1231: value length within the value-level @Length --------------------------------


    @Test
    void lengthCheck_firesOnOverlongMatchedValues_respectsCompoundCondition()
    {
        Rule sd1231 = ruleSd1231();
        // r0 GLUC len 4 > 3 fire; r1 GLUC len 2 ok; r2 PH+URINE len 8 > 7 fire; r3 PH+BLOOD len 8
        // but compound condition not matched (LBSPEC != URINE) -> no fire; r4 HGB unmatched.
        IDataTable lb = MockTable.of().name("LB").col("LBTESTCD", "GLUC", "GLUC", "PH", "PH", "HGB")
                .col("LBSPEC", "", "", "URINE", "BLOOD", "")
                .col("LBSTRESC", "1234", "12", "ABCDEFGH", "ABCDEFGH", "999999999").build();
        RuleExecutionResult r = run(sd1231, lb, define, vlm);
        assertEquals(2, r.getViolationCount(),
                "only the two matched, overlong values fire (r0 GLUC, r2 PH+URINE)");
    }


    @Test
    void lengthCheck_skippedWhenNoDefine()
    {
        IDataTable lb = MockTable.of().name("LB").col("LBTESTCD", "GLUC").col("LBSPEC", "")
                .col("LBSTRESC", "1234").build();
        RuleExecutionResult r = run(ruleSd1231(), lb, null, null);
        assertTrue(r.isSkipped(), "no Define-XML -> VLM rule SKIPPED");
        assertFalse(r.hasViolations());
    }


    /**
     * Runbook W2 VL ({@code FINDINGS-unowned-residuals} I7, D85c): {@code vlm_value_length} reads
     * the target cell, so a MISSING target hands that cell through, identity and all ({@code .A}
     * stays {@code .A}), while a row no value-level entry matches answers the computed {@code MIS}
     * — both used to be the same plain {@code null}. {@code LBSTRESC} is a numeric column here so
     * it can carry a SAS special missing; {@code M} states the identity each row expects.
     */
    @Test
    void valueLength_aMissingTargetKeepsItsOwnCell_noMatchIsTheComputedMissing() throws IOException
    {
        // r0 GLUC (matched) .A vs .A -> equal; r1 GLUC (matched) .A vs .B -> not equal; r2 HGB
        // (no value-level match) .A vs .A -> the computed MIS, which is not .A
        IDataTable lb = RealTables.of("LB").str("LBTESTCD", "GLUC", "GLUC", "HGB")
                .str("LBSPEC", "", "", "")
                .dbl("LBSTRESC", MissingValue.MIS_A.asDouble(), MissingValue.MIS_A.asDouble(),
                        MissingValue.MIS_A.asDouble())
                .dbl("M", MissingValue.MIS_A.asDouble(), MissingValue.MIS_B.asDouble(),
                        MissingValue.MIS_A.asDouble())
                .build();
        assertEquals(List.of(1L), firedRows(lb, "vlm_value_length(\"LBSTRESC\") == M"),
                "a matched entry over a missing target answers that cell: .A == .A, .A != .B, and"
                        + " the unmatched row's computed MIS is not .A");
        assertEquals(List.of(1L, 2L, 3L),
                firedRows(lb, "is_missing(vlm_value_length(\"LBSTRESC\"))"),
                "every row is missing: the two carried .A cells and the computed MIS");
        // Runbook W2 fold (R5 PB-L5) - which assertion pins what: row 1 above pins the CARRIED
        // identity (a matched entry over .A answers .A); the is_missing line pins nothing that
        // tells the two arms apart (every arm answers a missing). The no-match arm is pinned here:
        // the unmatched HGB row compared with the plain MIS fires only when no match answers the
        // computed MIS - a no-match handing the target's own .A through would not fire it
        IDataTable plain = RealTables.of("LB").str("LBTESTCD", "GLUC", "HGB").str("LBSPEC", "", "")
                .dbl("LBSTRESC", MissingValue.MIS_A.asDouble(), MissingValue.MIS_A.asDouble())
                .dbl("M", MissingValue.MIS.asDouble(), MissingValue.MIS.asDouble()).build();
        assertEquals(List.of(2L), firedRows(plain, "vlm_value_length(\"LBSTRESC\") == M"),
                "the matched .A is not MIS; the unmatched row's computed MIS is");
    }


    /**
     * CJ-2 W2 (SCAN), C18 (RULED 2026-10-23, the Define-XML 2.1 reading) — SD1231's measured length
     * of a {@code float} value (GLUC): Define-XML 2.1 (the data-type mapping table) defines a
     * float's Length as its widest whole-number part plus its most decimal digits — the whole
     * number's width (leading zeros stripped, a zero whole part one digit wide) plus the decimal
     * digits, the point not counted, a minus sign counted (the integer note). {@code 0.50} is 3,
     * {@code 0} is 1.
     */
    @ParameterizedTest
    @CsvSource(
    {
            "007, 1", "100, 3", "1.0, 2", "12.5, 3", "10.05, 4", "0.50, 3", "00.0, 2", "0, 1",
            "000, 1", "-1.5, 3", "-0.25, 4"
    })
    void valueLength_aFloatStripsItsLeadingZerosAndItsPoint(String value, long length)
        throws IOException
    {
        IDataTable lb = RealTables.of("LB").str("LBTESTCD", "GLUC").str("LBSPEC", "")
                .str("LBSTRESC", value).dbl("N", (double) length).build();
        assertEquals(List.of(1L), firedRows(lb, "vlm_value_length(\"LBSTRESC\") == N"), value);
        assertEquals(List.of(), firedRows(lb, "vlm_value_length(\"LBSTRESC\") != N"), value);
    }


    /**
     * G-605 (PLAN-engine-gap-vlm-value-length-nonconforming EVL-T2), through the parsed
     * {@code define-vlm-length-types.xml}: one record set, one reporter per defect. 120 under
     * {@code integer} Length 2 is too long and a whole number: the length compare reports it, the
     * data type test does not. 72.5 under {@code integer} Length 3 and {@code <5} under
     * {@code float} Length 1 break their types: the data type test reports them and the length
     * compare does not (they are not measured; 72.5 used to count 4 &gt; 3 and {@code <5} 2 &gt;
     * 1). 72 conforms and fits.
     */
    @Test
    void valueLength_aValueThatBreaksItsTypeIsReportedByTheDataTypeTestOnly() throws IOException
    {
        ODM odm;
        try (InputStream in = DefineVlmE2ETest.class
                .getResourceAsStream("/define/define-vlm-length-types.xml"))
        {
            odm = new DefineXmlParser().parse(in);
        }
        OdmDefineXMLProvider provider = new OdmDefineXMLProvider(odm);
        MetadataProvider types = new DefineXmlMetadataProvider(provider, null);
        VlmResolver typesVlm = VlmResolver.from(provider.metaDataVersion());
        org.junit.jupiter.api.Assertions.assertNotNull(typesVlm, "value-level metadata");
        IDataTable lb = RealTables.of("LB").str("LBTESTCD", "INT2", "INT3", "INT3", "FLT1")
                .str("LBSTRESC", "120", "72.5", "72", "<5").build();
        assertEquals(List.of(1L), firedRows(lb,
                "vlm_value_length(\"LBSTRESC\") > vlm_length(\"LBSTRESC\")", types, typesVlm),
                "only the whole number that is too long is a length finding");
        assertEquals(List.of(2L, 4L),
                firedRows(lb, "vlm_type_conforms(\"LBSTRESC\") == false", types, typesVlm),
                "the values that break their type are the data type test's findings");
    }


    private static List<Long> firedRows(IDataTable lb, String check) throws IOException
    {
        return firedRows(lb, check, define, vlm);
    }


    private static List<Long> firedRows(IDataTable lb, String check, MetadataProvider def,
            VlmResolver resolver)
        throws IOException
    {
        Rule r = rule("VL-" + Integer.toHexString(check.hashCode()),
                "{\"expression\": \"" + check.replace("\"", "\\\"") + "\"}", "\"LBTESTCD\"");
        // the accessor rule answers once per variable of the record, so a row is listed once
        List<Long> rows = new ArrayList<>();
        run(r, lb, def, resolver).getViolations().forEach(v -> rows.add(v.getRowNumber()));
        return rows.stream().distinct().sorted().toList();
    }


    private static Rule ruleSd1231()
    {
        try
        {
            return rule("FDA-SD1231", "{\"all\":[{\"expression\": \"not empty(value())\"},"
                    + "{\"expression\": \"vlm_value_length(varname()) > vlm_length(varname())\"}]}",
                    "\"variable_name\",\"variable_value\"");
        }
        catch (IOException e)
        {
            throw new AssertionError(e);
        }
    }

    // ---- SD0037 / SD1228: value in the value-level codelist ---------------------------------


    @Test
    void codelistMembership_firesOnlyForMatchedValuesOutsideTheValueLevelCodelist()
        throws IOException
    {
        Rule sd0037 = rule("FDA-SD0037", "{\"all\":[{\"expression\": \"not empty(value())\"},"
                + "{\"expression\": \"vlm_has_codelist(varname()) == true\"},"
                + "{\"expression\": \"value() not in vlm_codelist_coded_values(varname())\"}]}",
                "\"variable_name\",\"variable_value\"");
        // r0 PH+URINE ACIDIC in codelist -> no; r1 PH+URINE PURPLE not in codelist -> fire; r2
        // PH+BLOOD PURPLE compound not matched -> no; r3 GLUC has no value-level codelist -> no.
        IDataTable lb = MockTable.of().name("LB").col("LBTESTCD", "PH", "PH", "PH", "GLUC")
                .col("LBSPEC", "URINE", "URINE", "BLOOD", "")
                .col("LBSTRESC", "ACIDIC", "PURPLE", "PURPLE", "PURPLE").build();
        RuleExecutionResult r = run(sd0037, lb, define, vlm);
        assertEquals(1, r.getViolationCount(),
                "only the matched value outside its value-level codelist fires (r1)");
    }

    // ---- SD1230: value conforms to the value-level data type --------------------------------


    @Test
    void datatypeConformance_firesOnNonConformingMatchedValues() throws IOException
    {
        Rule sd1230 = rule("FDA-SD1230",
                "{\"all\":[{\"expression\": \"not empty(value())\"},"
                        + "{\"expression\": \"vlm_type_conforms(varname()) == false\"}]}",
                "\"variable_name\",\"variable_value\"");
        // GLUC value-level type is float. r0 "12.5" conforms; r1 "abc" not numeric -> fire; r2
        // PH+URINE "ACIDIC" is text -> conforms; r3 GLUC empty -> non_empty guard excludes; r4 HGB
        // unmatched -> no fire.
        IDataTable lb = MockTable.of().name("LB")
                .col("LBTESTCD", "GLUC", "GLUC", "PH", "GLUC", "HGB")
                .col("LBSPEC", "", "", "URINE", "", "")
                .col("LBSTRESC", "12.5", "abc", "ACIDIC", "", "xyz").build();
        RuleExecutionResult r = run(sd1230, lb, define, vlm);
        assertEquals(1, r.getViolationCount(),
                "only the non-numeric value under the float value-level type fires (r1)");
    }

    // ---- CT2004 / CT2005: value-level codelist extensibility --------------------------------


    @Test
    void nonExtensibleValueLevelCodelist_ct2004_fires() throws IOException
    {
        Rule ct2004 = rule("FDA-CT2004", "{\"all\":[{\"expression\": \"not empty(value())\"},"
                + "{\"expression\": \"vlm_codelist_extensible(varname()) == false\"},"
                + "{\"expression\": \"vlm_has_codelist(varname()) == true\"},"
                + "{\"expression\": \"value() not in vlm_codelist_coded_values(varname())\"}]}",
                "\"variable_name\",\"variable_value\"");
        // The fixture's PH value-level codelist (C99999) is marked non-extensible in the library.
        // r0 PH+URINE PURPLE not in {ACIDIC,NEUTRAL,BASIC} -> fire; r1 ACIDIC in list -> no; r2
        // PH+BLOOD compound not matched -> no; r3 GLUC has no value-level codelist -> no.
        StubMetadataProvider library = new StubMetadataProvider().extensible("C99999", false);
        IDataTable lb = MockTable.of().name("LB").col("LBTESTCD", "PH", "PH", "PH", "GLUC")
                .col("LBSPEC", "URINE", "URINE", "BLOOD", "")
                .col("LBSTRESC", "PURPLE", "ACIDIC", "PURPLE", "PURPLE").build();
        RuleExecutionResult r = RuleRunnerCalls.execute(ct2004, lb, _ -> null, "LB", library, null,
                define, vlm);
        assertEquals(1, r.getViolationCount(),
                "only the matched value outside its non-extensible value-level codelist fires");
    }


    @Test
    void extensibleValueLevelCodelist_ct2004_doesNotFire() throws IOException
    {
        Rule ct2004 = rule("FDA-CT2004", "{\"all\":[{\"expression\": \"not empty(value())\"},"
                + "{\"expression\": \"vlm_codelist_extensible(varname()) == false\"},"
                + "{\"expression\": \"vlm_has_codelist(varname()) == true\"},"
                + "{\"expression\": \"value() not in vlm_codelist_coded_values(varname())\"}]}",
                "\"variable_name\",\"variable_value\"");
        // When the same codelist is EXTENSIBLE, CT2004 (the non-extensible check) does not fire.
        StubMetadataProvider library = new StubMetadataProvider().extensible("C99999", true);
        IDataTable lb = MockTable.of().name("LB").col("LBTESTCD", "PH").col("LBSPEC", "URINE")
                .col("LBSTRESC", "PURPLE").build();
        RuleExecutionResult r = RuleRunnerCalls.execute(ct2004, lb, _ -> null, "LB", library, null,
                define, vlm);
        assertEquals(0, r.getViolationCount(), "an extensible codelist does not fire CT2004");
    }

    // ---- CT2006: code/decode pairing under the value-level condition ------------------------


    @Test
    void codeDecodePairing_ct2006() throws IOException
    {
        Rule ct2006 = rule("FDA-CT2006",
                "{\"all\":[{\"expression\": \"not empty(value())\"},"
                        + "{\"expression\": \"vlm_decode_matches(varname()) == false\"}]}",
                "\"variable_name\",\"variable_value\"");
        // QSTESTCD has a value-level codelist (under QSCAT=FUNC) mapping WALK -> "Walk Test". Its
        // paired decode QSTEST must carry the matching decode. r0 match -> no fire; r1 wrong decode
        // -> fire; r2 QSCAT!=FUNC (condition not matched) -> no fire; r3 code not in codelist ->
        // no.
        IDataTable qs = MockTable.of().name("QS").col("QSCAT", "FUNC", "FUNC", "OTHER", "FUNC")
                .col("QSTESTCD", "WALK", "WALK", "WALK", "XYZ")
                .col("QSTEST", "Walk Test", "Wrong", "Wrong", "x").build();
        RuleExecutionResult r = RuleRunnerCalls.execute(ct2006, qs, _ -> null, "QS", null, null,
                define, vlm);
        assertEquals(1, r.getViolationCount(),
                "only the matched code with a wrong paired decode fires (CT2006)");
    }


    /**
     * EDP-T4 ({@code PLAN-engine-gap-vlm-decode-partner-pairs}) —
     * {@code define_variable_decode_matches} over the dedicated
     * {@code define-decode-partner-e2e.xml}: the conventions step pairs {@code ETCD} with
     * {@code ELEMENT} although {@code ELEMENT} binds no codelist (an {@code UNKNOWN} verdict, which
     * the fallback alone would not accept); a blank decode variable is no verdict on a convention
     * pair ({@code UNPLAN} with {@code ELEMENT} null, SDTMIG 3.4 SE p. 80:19) and on a suffix pair
     * (EDP-D6; red first: it fired); the unique-match fallback still reaches the pair no name tells
     * ({@code AEPTCD} / {@code AEDECOD}).
     */
    @Test
    void defineDecodePartner_conventionsStep_blankDecode_fallback() throws IOException
    {
        MetadataProvider partnerDefine;
        try (InputStream in = DefineVlmE2ETest.class
                .getResourceAsStream("/define/define-decode-partner-e2e.xml"))
        {
            partnerDefine = new DefineXmlMetadataProvider(
                    new OdmDefineXMLProvider(new DefineXmlParser().parse(in)), null);
        }
        Rule draft = rule("DRAFT-900025", "{\"all\":[{\"expression\": \"not empty(value())\"},"
                + "{\"expression\": \"define_variable_decode_matches(varname()) == false\"}]}",
                "\"variable_name\",\"variable_value\"");
        IDataTable se = MockTable.of().name("SE").col("ETCD", "SCRN", "SCRN", "UNPLAN")
                .col("ELEMENT", "Screening", "Screen", "").build();
        RuleExecutionResult seR = RuleRunnerCalls.execute(draft, se, _ -> null, "SE", null, null,
                partnerDefine, null);
        assertEquals(1, seR.getViolationCount(),
                "SCRN with Screen fires; Screening matches; UNPLAN with ELEMENT null is no verdict");
        assertEquals("SCRN", seR.getViolations().get(0).getValues().get("variable_value"));
        IDataTable qs = MockTable.of().name("QS").col("QSTESTCD", "WALK", "WALK")
                .col("QSTEST", "", "Walk").build();
        assertEquals(1,
                RuleRunnerCalls.execute(draft, qs, _ -> null, "QS", null, null, partnerDefine, null)
                        .getViolationCount(),
                "a blank QSTEST is no verdict; Walk is not the decode Walk Test");
        IDataTable ae = MockTable.of().name("AE").col("AETERM", "HA", "SICK")
                .col("AEPTCD", "10019211", "10028813").col("AEDECOD", "Headache", "Headache")
                .build();
        assertEquals(1,
                RuleRunnerCalls.execute(draft, ae, _ -> null, "AE", null, null, partnerDefine, null)
                        .getViolationCount(),
                "the unique-match fallback pairs AEPTCD with AEDECOD: 10028813 is Nausea");
    }


    /**
     * EDP-T4 / RV-P41 LOW-1 — {@code define_variable_decode_matches} with a MISSING decode cell
     * (the Dataset-JSON / Parquet shape of an empty ELEMENT on an UNPLAN record) is no verdict, as
     * the empty string is; a populated wrong decode on the next row still fires.
     */
    @Test
    void defineDecodePartner_missingDecodeCellIsNoVerdict() throws IOException
    {
        MetadataProvider partnerDefine;
        try (InputStream in = DefineVlmE2ETest.class
                .getResourceAsStream("/define/define-decode-partner-e2e.xml"))
        {
            partnerDefine = new DefineXmlMetadataProvider(
                    new OdmDefineXMLProvider(new DefineXmlParser().parse(in)), null);
        }
        Rule draft = rule("DRAFT-900025", "{\"all\":[{\"expression\": \"not empty(value())\"},"
                + "{\"expression\": \"define_variable_decode_matches(varname()) == false\"}]}",
                "\"variable_name\",\"variable_value\"");
        IDataTable se = MockTable.of().name("SE").col("ETCD", "UNPLAN", "SCRN", "UNPLAN")
                .col("ELEMENT", null, "Screen", null).build();
        RuleExecutionResult r = RuleRunnerCalls.execute(draft, se, _ -> null, "SE", null, null,
                partnerDefine, null);
        assertEquals(1, r.getViolationCount(),
                "a missing ELEMENT is no verdict; SCRN/Screen fires");
        assertEquals("SCRN", r.getViolations().get(0).getValues().get("variable_value"));
    }

    // ---- SD1229: mandatory value-level variable null ----------------------------------------


    @Test
    void mandatoryNull_firesOnEmptyValueUnderMandatoryCondition() throws IOException
    {
        Rule sd1229 = rule("FDA-SD1229",
                "{\"all\":[{\"expression\": \"vlm_mandatory(varname()) == \\\"Yes\\\"\"},"
                        + "{\"expression\": \"empty(value())\"}]}",
                "\"variable_name\"");
        // r0 GLUC (Mandatory=Yes) empty -> fire; r1 GLUC populated -> no; r2 PH+URINE
        // (Mandatory=No)
        // empty -> no; r3 HGB unmatched empty -> no.
        IDataTable lb = MockTable.of().name("LB").col("LBTESTCD", "GLUC", "GLUC", "PH", "HGB")
                .col("LBSPEC", "", "", "URINE", "").col("LBSTRESC", "", "5", "", "").build();
        RuleExecutionResult r = run(sd1229, lb, define, vlm);
        assertEquals(1, r.getViolationCount(),
                "only the empty value under a Mandatory=Yes value-level condition fires (r0)");
    }

    // ---- contains_all over the per-record value-level list (G-630) ---------------------------


    /**
     * {@code PLAN-engine-gap-per-record-list-membership} T2 review HIGH-1: with a value-level
     * codelist accessor as the {@code contains_all} source, the call answers per record whatever
     * the required operand is — the rule is classified and run per row. Before the fold, a
     * dataset-level required operand (a list literal) left only the source's VAR cursor in the
     * call's level, so the rule ran without a per-row context and the bound form handed row 0's
     * answer to every row. r0 GLUC (a definition without a codelist) and r2 PH+BLOOD (no definition
     * matched) decide nothing; r1 / r3 PH+URINE read {ACIDIC, NEUTRAL, BASIC}.
     */
    @Test
    void containsAll_perRecordSource_withADatasetLevelRequiredOperand_isJudgedPerRecord()
        throws IOException
    {
        IDataTable lb = MockTable.of().name("LB").col("LBTESTCD", "GLUC", "PH", "PH", "PH")
                .col("LBSPEC", "", "URINE", "BLOOD", "URINE")
                .col("LBSTRESC", "5", "ACIDIC", "PURPLE", "BASIC").build();
        assertEquals(List.of(2L, 4L),
                firedRows(lb, "contains_all(vlm_codelist_coded_values(varname()), [\"ACIDIC\"])"));
        assertEquals(List.of(2L, 4L), firedRows(lb,
                "not contains_all(vlm_codelist_coded_values(varname()), [\"ACIDIC\", \"PURPLE\"])"));
        assertEquals(List.of(), firedRows(lb,
                "not contains_all(vlm_codelist_coded_values(varname()), [\"ACIDIC\"])"));
        // the bound form: the binding holding the whole call is per row too, never row 0's answer
        String json = "{\"Core\":{\"Id\":\"VL-PRL-B\"},\"Sensitivity\":\"Record\","
                + "\"Bindings\":[{\"name\":\"$ok\",\"expression\":"
                + "\"contains_all(vlm_codelist_coded_values(varname()), [\\\"ACIDIC\\\"])\"}],"
                + "\"Check\":{\"expression\":\"$ok == true\"},"
                + "\"Outcome\":{\"Message\":\"m\",\"Output_Variables\":[\"LBTESTCD\"]}}";
        Rule bound = RulePackageLoader.loadFromString("{\"rules\":{\"VL-PRL-B\":" + json + "}}")
                .getRules().get("VL-PRL-B");
        assertEquals(null, bound.getLoadError(), "the bound form must load");
        List<Long> rows = new ArrayList<>();
        run(bound, lb, define, vlm).getViolations().forEach(v -> rows.add(v.getRowNumber()));
        assertEquals(List.of(2L, 4L), rows.stream().distinct().sorted().toList());
    }

}
