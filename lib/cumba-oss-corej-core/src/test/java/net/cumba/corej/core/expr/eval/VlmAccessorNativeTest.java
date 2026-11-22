package net.cumba.corej.core.expr.eval;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.BitSet;
import java.util.List;
import java.util.Map;
import net.cumba.cdisc.define.Alias;
import net.cumba.cdisc.define.CheckValue;
import net.cumba.cdisc.define.CodeList;
import net.cumba.cdisc.define.CodeListItem;
import net.cumba.cdisc.define.CodeListRef;
import net.cumba.cdisc.define.ItemDef;
import net.cumba.cdisc.define.ItemGroupDef;
import net.cumba.cdisc.define.ItemRef;
import net.cumba.cdisc.define.MetaDataVersion;
import net.cumba.cdisc.define.RangeCheck;
import net.cumba.cdisc.define.ValueListDef;
import net.cumba.cdisc.define.ValueListRef;
import net.cumba.cdisc.define.WhereClauseDef;
import net.cumba.cdisc.define.WhereClauseRef;
import net.cumba.corej.core.exec.EvaluationContext;
import net.cumba.corej.core.expr.CheckExpressionParser;
import net.cumba.corej.core.expr.ast.Expr;
import net.cumba.corej.core.metadata.VlmResolver;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.testkit.MockTable;
import org.junit.jupiter.api.Test;

/**
 * Native-compiler tests for the per-record {@code vlm_*} value-level metadata accessors (the
 * {@code Value Check against Define XML VLM} rule type). Exercises the native form of the Tier-1
 * rules — SD1231 (length), SD1229 (mandatory-null), SD0037/SD1228 (value-level codelist membership)
 * — plus the DEFINE provider-level scan that drives the SKIP-when-no-Define gate.
 */
class VlmAccessorNativeTest
{

    private static Expr parse(String source)
    {
        return CheckExpressionParser.parse(source);
    }


    private static CheckValue cv(String value)
    {
        CheckValue c = new CheckValue();
        c.setValue(value);
        return c;
    }


    /**
     * LB define where LBSTRESC has one value-level condition: {@code LBTESTCD EQ GLUC} ⇒ float,
     * length 3, codelist {mg/dL, mmol/L}.
     */
    private static VlmResolver resolver()
    {
        ItemDef lbtestcd = ItemDef.builder().oid("IT.LBTESTCD").name("LBTESTCD").dataType("text")
                .build();
        ItemDef lbstresc = ItemDef.builder().oid("IT.LBSTRESC").name("LBSTRESC").dataType("text")
                .valueListRef(ValueListRef.builder().valueListOID("VL.LBSTRESC").build()).build();
        CodeList cl = CodeList.builder().oid("CL.U")
                .codeListItems(List.of(CodeListItem.builder().codedValue("mg/dL").build(),
                        CodeListItem.builder().codedValue("mmol/L").build()))
                .aliases(List.of(Alias.builder().context("nci:ExtCodeID").name("C_GLUC").build()))
                .build();
        ItemDef vlGluc = ItemDef.builder().oid("IT.LBSTRESC.GLUC").name("SET_GLUC")
                .dataType("float").length(3)
                .codeListRef(CodeListRef.builder().codeListOID("CL.U").build()).build();
        WhereClauseDef wc = WhereClauseDef.builder().oid("WC.GLUC")
                .rangeChecks(List.of(RangeCheck.builder().comparator("EQ").itemOID("IT.LBTESTCD")
                        .checkValues(List.of(cv("GLUC"))).build()))
                .build();
        ValueListDef vl = ValueListDef.builder().oid("VL.LBSTRESC")
                .itemRefs(List.of(ItemRef.builder().itemOID("IT.LBSTRESC.GLUC").orderNumber(1)
                        .mandatory("Yes")
                        .whereClauseRefs(
                                List.of(WhereClauseRef.builder().whereClauseOID("WC.GLUC").build()))
                        .build()))
                .build();
        ItemGroupDef lb = ItemGroupDef.builder().oid("IG.LB").name("LB").domain("LB")
                .itemRefs(List.of(ItemRef.builder().itemOID("IT.LBSTRESC").build(),
                        ItemRef.builder().itemOID("IT.LBTESTCD").build()))
                .build();
        MetaDataVersion mdv = MetaDataVersion.builder().itemGroupDefs(List.of(lb))
                .itemDefs(List.of(lbstresc, lbtestcd, vlGluc)).valueListDefs(List.of(vl))
                .whereClauseDefs(List.of(wc)).codeLists(List.of(cl)).build();
        VlmResolver r = VlmResolver.from(mdv);
        return java.util.Objects.requireNonNull(r);
    }


    /** Context bound to LBSTRESC as the current variable, with the VLM resolver attached. */
    private static EvaluationContext ctx(IDataTable t, VlmResolver vlm)
    {
        return EvaluationContext.builder().table(t).datasetResolver(_ -> null).domainName("LB")
                .vlmResolver(vlm).variables(Map.of("variable_name", "LBSTRESC")).build();
    }


    /** As {@link #ctx} plus a CDISC CT library provider for the extensibility accessor. */
    private static EvaluationContext ctxLib(IDataTable t, VlmResolver vlm,
            net.cumba.corej.core.exec.MetadataProvider library)
    {
        return EvaluationContext.builder().table(t).datasetResolver(_ -> null).domainName("LB")
                .vlmResolver(vlm).libraryProvider(library)
                .variables(Map.of("variable_name", "LBSTRESC")).build();
    }


    @Test
    void lengthCheckFiresOnlyOnMatchedOverlongValue()
    {
        // r0 GLUC len 4 > 3 -> fire; r1 GLUC len 2 -> no fire; r2 HGB (unmatched) -> the SHIPPED
        // rule does not fire, because it guards the accessor.
        IDataTable t = MockTable.of().col("LBTESTCD", "GLUC", "GLUC", "HGB")
                .col("LBSTRESC", "1234", "12", "999999").build();
        BitSet bits = NativeExprEvaluator.evaluate(parse("len(value()) > vlm_length(varname())"),
                ctx(t, resolver()));
        assertTrue(bits.get(0), "GLUC row with length 4 > declared 3 fires (SD1231)");
        assertFalse(bits.get(1), "GLUC row within length 3 does not fire");
        // ⭐ Phase 6c (D117/D34 #5): an unmatched row's vlm_length is a genuine MissingValue, and
        // a missing sorts BELOW every non-missing value — so the UNGUARDED spelling now fires on
        // it. FDA-SD1231 / PMDA-SD1231 are two of Review 1's nine guard sites precisely because of
        // this, and phase 3c shipped the guard; both spellings are pinned here so the pair cannot
        // drift apart.
        assertTrue(bits.get(2), "unguarded: unmatched (HGB) row has a missing VLM length, and "
                + "a missing is low, so `>` fires (D34 #5)");
        BitSet guarded = NativeExprEvaluator.evaluate(
                parse("not empty(vlm_length(varname())) and len(value()) > vlm_length(varname())"),
                ctx(t, resolver()));
        assertTrue(guarded.get(0), "guarded: the overlong GLUC row still fires");
        assertFalse(guarded.get(2), "guarded (the shipped SD1231 spelling): unmatched -> no fire");
    }


    @Test
    void mandatoryNullCheck()
    {
        // GLUC is Mandatory=Yes: an empty LBSTRESC under GLUC fires (SD1229); non-empty / unmatched
        // does not.
        IDataTable t = MockTable.of().col("LBTESTCD", "GLUC", "GLUC", "HGB")
                .col("LBSTRESC", "", "5", "").build();
        BitSet bits = NativeExprEvaluator.evaluate(
                parse("vlm_mandatory(varname()) == \"Yes\" and empty(value())"),
                ctx(t, resolver()));
        assertTrue(bits.get(0), "empty value under a Mandatory=Yes condition fires");
        assertFalse(bits.get(1), "populated value does not fire");
        assertFalse(bits.get(2), "unmatched row (no vlm_mandatory) does not fire");
    }


    @Test
    void valueLevelCodelistMembership()
    {
        // SD0037/SD1228: a matched value not in the value-level codelist fires; an in-list value or
        // an unmatched row does not.
        IDataTable t = MockTable.of().col("LBTESTCD", "GLUC", "GLUC", "HGB")
                .col("LBSTRESC", "pH", "mg/dL", "anything").build();
        BitSet bits = NativeExprEvaluator.evaluate(
                parse("value() not in vlm_codelist_coded_values(varname())"), ctx(t, resolver()));
        assertTrue(bits.get(0), "\"pH\" is not in {mg/dL, mmol/L} under GLUC -> fire");
        assertFalse(bits.get(1), "\"mg/dL\" is in the value-level codelist -> no fire");
        assertFalse(bits.get(2), "unmatched (HGB) row has no value-level codelist -> no fire");
    }


    @Test
    void aListValuedProbeAgainstTheVlmCodelistDecidesNothingOnAnUnmatchedRow() throws Exception
    {
        // P3 review LOW-2: once vlm_codelist_coded_values is typed list<string> (P3), a
        // list-valued left side used to skip the VLM branch and reach boundMembership, where a
        // row with no value-level codelist read an EMPTY set — and `not in` fired on it. The VLM
        // branch now claims the right-hand side whatever the left side is: a row whose accessor
        // yields no codelist decides nothing; a list probe is a member when ANY element is (D81d).
        IDataTable t = MockTable.of().col("LBTESTCD", "GLUC", "GLUC", "HGB")
                .col("LBORRES", "x", "x", "x").col("LBSTRESC", "mg/dL", "y", "zzz").build();
        String notIn = "colref([\"LBORRES\", \"LBSTRESC\"]) not in vlm_codelist_coded_values(varname())";
        BitSet fired = NativeExprEvaluator.evaluate(parse(notIn), ctx(t, resolver()));
        assertFalse(fired.get(0), "an element (mg/dL) is in the value-level codelist -> no fire");
        assertTrue(fired.get(1), "no element is in {mg/dL, mmol/L} under GLUC -> fire");
        assertFalse(fired.get(2), "unmatched (HGB) row has no value-level codelist -> no fire");
        BitSet in = NativeExprEvaluator.evaluate(parse(
                "colref([\"LBORRES\", \"LBSTRESC\"]) in vlm_codelist_coded_values(varname())"),
                ctx(t, resolver()));
        assertTrue(in.get(0), "the positive form is the complement on a decided row");
        assertFalse(in.get(1));
        assertFalse(in.get(2), "and decides nothing on the unmatched row either");

        // Stage A admits the shape (list<unknown> in list<string>, D81d's element check), so the
        // compile branch is reachable from a loaded rule.
        net.cumba.corej.core.model.Rule rule = net.cumba.corej.core.RulePackageLoader
                .loadFromString("""
                        {"rules":{"R1":{"Core":{"Id":"R1"},"Sensitivity":"Record",
                         "Check":{"expression": "%s"},
                         "Outcome":{"Message":"m"}}}}""".formatted(notIn.replace("\"", "\\\"")))
                .getRules().get("R1");
        org.junit.jupiter.api.Assertions.assertNotNull(rule);
        org.junit.jupiter.api.Assertions.assertNull(rule.getLoadError(), rule.getLoadError());
    }


    @Test
    void datatypeConformance()
    {
        // GLUC value-level type is float: "abc" does not conform (fire), "12.5" conforms, HGB
        // unmatched -> no fire. The rule carries a non_empty(value()) guard (SD1230).
        IDataTable t = MockTable.of().col("LBTESTCD", "GLUC", "GLUC", "HGB")
                .col("LBSTRESC", "abc", "12.5", "xyz").build();
        BitSet bits = NativeExprEvaluator.evaluate(
                parse("not empty(value()) and vlm_type_conforms(varname()) == false"),
                ctx(t, resolver()));
        assertTrue(bits.get(0), "non-numeric value under a float value-level type fires");
        assertFalse(bits.get(1), "numeric value conforms -> no fire");
        assertFalse(bits.get(2), "unmatched row -> no fire");
    }


    @Test
    void codelistExtensibility_ct2004_nonExtensible_fires()
    {
        // CT2004: value not in a NON-extensible value-level codelist fires. GLUC codelist C_GLUC is
        // marked non-extensible in the library; "pH" is not in {mg/dL, mmol/L}.
        net.cumba.corej.core.exec.StubMetadataProvider lib = new net.cumba.corej.core.exec.StubMetadataProvider()
                .extensible("C_GLUC", false);
        IDataTable t = MockTable.of().col("LBTESTCD", "GLUC", "GLUC").col("LBSTRESC", "pH", "mg/dL")
                .build();
        BitSet bits = NativeExprEvaluator.evaluate(
                parse("not empty(value()) and vlm_codelist_extensible(varname()) == false "
                        + "and value() not in vlm_codelist_coded_values(varname())"),
                ctxLib(t, resolver(), lib));
        assertTrue(bits.get(0),
                "value outside a non-extensible value-level codelist fires (CT2004)");
        assertFalse(bits.get(1), "in-list value does not fire");
    }


    @Test
    void codelistExtensibility_ct2004_extensible_doesNotFire()
    {
        // The same value under an EXTENSIBLE codelist does NOT fire CT2004 (it is CT2005's
        // concern).
        net.cumba.corej.core.exec.StubMetadataProvider lib = new net.cumba.corej.core.exec.StubMetadataProvider()
                .extensible("C_GLUC", true);
        IDataTable t = MockTable.of().col("LBTESTCD", "GLUC").col("LBSTRESC", "pH").build();
        BitSet bits = NativeExprEvaluator.evaluate(
                parse("not empty(value()) and vlm_codelist_extensible(varname()) == false "
                        + "and value() not in vlm_codelist_coded_values(varname())"),
                ctxLib(t, resolver(), lib));
        assertFalse(bits.get(0), "an extensible codelist does not fire the non-extensible check");
    }


    @Test
    void codeDecodePairing_ct2006()
    {
        // QSTESTCD has a value-level codelist (under QSCAT=X) mapping CODE1 -> "Decode One". The
        // paired decode variable QSTEST (drop trailing "CD") must carry the matching decode.
        VlmResolver r = decodeResolver();
        IDataTable t = MockTable.of().col("QSCAT", "X", "X", "Y")
                .col("QSTESTCD", "CODE1", "CODE1", "CODE1")
                .col("QSTEST", "Decode One", "Wrong", "Decode One").build();
        EvaluationContext ctx = EvaluationContext.builder().table(t).datasetResolver(_ -> null)
                .domainName("QS").vlmResolver(r).variables(Map.of("variable_name", "QSTESTCD"))
                .build();
        BitSet bits = NativeExprEvaluator.evaluate(
                parse("not empty(value()) and vlm_decode_matches(varname()) == false"), ctx);
        assertFalse(bits.get(0), "matching decode -> no fire");
        assertTrue(bits.get(1), "wrong decode -> fire (CT2006)");
        assertFalse(bits.get(2), "value-level condition not matched -> no fire");
    }


    /**
     * P41 (G-604) — a define whose {@code codeVar} carries, where {@code whereVar} EQ
     * {@code whereValue}, a value-level codelist with the given {@code coded → decode} items, over
     * a dataset of the three variables plus {@code decodeVar} (which binds no codelist).
     */
    private static VlmResolver pairResolver(String domain, String whereVar, String whereValue,
            String codeVar, String decodeVar, Map<String, String> codeDecode)
    {
        ItemDef where = ItemDef.builder().oid("IT." + whereVar).name(whereVar).dataType("text")
                .build();
        ItemDef decodeDef = ItemDef.builder().oid("IT." + decodeVar).name(decodeVar)
                .dataType("text").build();
        ItemDef code = ItemDef.builder().oid("IT." + codeVar).name(codeVar).dataType("text")
                .valueListRef(ValueListRef.builder().valueListOID("VL." + codeVar).build()).build();
        CodeList cl = CodeList.builder().oid("CL.P")
                .codeListItems(codeDecode.entrySet().stream().map(e -> CodeListItem.builder()
                        .codedValue(e.getKey()).decode(decode(e.getValue())).build()).toList())
                .build();
        ItemDef vlItem = ItemDef.builder().oid("IT." + codeVar + ".V").name(codeVar + "_V")
                .dataType("text").codeListRef(CodeListRef.builder().codeListOID("CL.P").build())
                .build();
        WhereClauseDef wc = WhereClauseDef
                .builder().oid("WC.V").rangeChecks(List.of(RangeCheck.builder().comparator("EQ")
                        .itemOID("IT." + whereVar).checkValues(List.of(cv(whereValue))).build()))
                .build();
        ValueListDef vl = ValueListDef.builder().oid("VL." + codeVar)
                .itemRefs(List.of(ItemRef.builder().itemOID("IT." + codeVar + ".V").orderNumber(1)
                        .whereClauseRefs(
                                List.of(WhereClauseRef.builder().whereClauseOID("WC.V").build()))
                        .build()))
                .build();
        ItemGroupDef ig = ItemGroupDef.builder().oid("IG." + domain).name(domain).domain(domain)
                .itemRefs(List.of(ItemRef.builder().itemOID("IT." + whereVar).build(),
                        ItemRef.builder().itemOID("IT." + codeVar).build(),
                        ItemRef.builder().itemOID("IT." + decodeVar).build()))
                .build();
        MetaDataVersion mdv = MetaDataVersion.builder().itemGroupDefs(List.of(ig))
                .itemDefs(List.of(where, code, decodeDef, vlItem)).valueListDefs(List.of(vl))
                .whereClauseDefs(List.of(wc)).codeLists(List.of(cl)).build();
        return java.util.Objects.requireNonNull(VlmResolver.from(mdv));
    }


    /** Evaluates the CT2006 / 1187 / 4802 / 4502 Check with {@code codeVar} as the cursor. */
    private static BitSet decodeCheck(IDataTable t, String domain, VlmResolver r, String codeVar)
    {
        EvaluationContext ctx = EvaluationContext.builder().table(t).datasetResolver(_ -> null)
                .domainName(domain).vlmResolver(r).variables(Map.of("variable_name", codeVar))
                .build();
        return NativeExprEvaluator.evaluate(
                parse("not empty(value()) and vlm_decode_matches(varname()) == false"), ctx);
    }


    /**
     * EDP-T3 — {@code AVAL} is paired with {@code AVALC} (ADaMIG §3.1.1 item 6, the conventions
     * step): a wrong decode fires, the right one does not, and a blank {@code AVALC} — permitted
     * beside a populated {@code AVAL} (ADaMIG 1.3 p. 39:18–19) — is no verdict (EDP-D6). Red first:
     * no suffix pairs {@code AVAL}, so nothing fired.
     */
    @Test
    void avalIsPairedWithAvalcAndABlankAvalcIsNoVerdict()
    {
        VlmResolver r = pairResolver("ADLB", "PARAMCD", "SEV", "AVAL", "AVALC",
                Map.of("1", "MILD", "2", "MODERATE"));
        IDataTable t = MockTable.of().name("ADLB").col("PARAMCD", "SEV", "SEV", "SEV", "OTHER")
                .col("AVAL", "1", "2", "2", "2").col("AVALC", "MILD", "MILD", "", "MILD").build();
        BitSet bits = decodeCheck(t, "ADLB", r, "AVAL");
        assertFalse(bits.get(0), "1 with MILD is the codelist's item -> no fire");
        assertTrue(bits.get(1), "2 with MILD is not the item 2 = MODERATE -> fire");
        assertFalse(bits.get(2), "a blank AVALC is no verdict (EDP-D6)");
        assertFalse(bits.get(3), "no value-level condition met -> no fire");
        assertEquals(1, bits.cardinality());
    }


    /** EDP-T3 — a BDS shortened numeric name pairs with its partner, the index carried. */
    @Test
    void aShortenedBdsNameIsPairedWithItsIndexCarried()
    {
        VlmResolver r = pairResolver("ADVS", "PARAMCD", "SYSBP", "AVALCA3N", "AVALCAT3",
                Map.of("1", "<120", "2", ">=120"));
        IDataTable t = MockTable.of().name("ADVS").col("PARAMCD", "SYSBP", "SYSBP")
                .col("AVALCA3N", "1", "2").col("AVALCAT1", ">=120", "<120")
                .col("AVALCAT3", "<120", "<120").build();
        BitSet bits = decodeCheck(t, "ADVS", r, "AVALCA3N");
        assertFalse(bits.get(0), "1 with <120 matches; AVALCAT1 is not the partner of AVALCA3N");
        assertTrue(bits.get(1), "2 with <120 -> fire");
    }


    /** EDP-T3 — the tabulation pairs no suffix tells: ETCD / ELEMENT (SE), QNAM / QLABEL. */
    @Test
    void etcdIsPairedWithElementAndQnamWithQlabel()
    {
        VlmResolver se = pairResolver("SE", "DOMAIN", "SE", "ETCD", "ELEMENT",
                Map.of("SCRN", "Screening", "UNPLAN", "Unplanned Element"));
        IDataTable seT = MockTable.of().name("SE").col("DOMAIN", "SE", "SE", "SE")
                .col("ETCD", "SCRN", "SCRN", "UNPLAN").col("ELEMENT", "Screening", "Screen", "")
                .build();
        BitSet seBits = decodeCheck(seT, "SE", se, "ETCD");
        assertFalse(seBits.get(0), "the item's decode -> no fire");
        assertTrue(seBits.get(1), "Screen is not the decode Screening -> fire");
        assertFalse(seBits.get(2), "UNPLAN with ELEMENT null (SDTMIG 3.4 p. 80:19) -> no verdict");
        VlmResolver supp = pairResolver("SUPPAE", "RDOMAIN", "AE", "QNAM", "QLABEL",
                Map.of("AESOSP", "Other Medically Important SAE"));
        IDataTable suppT = MockTable.of().name("SUPPAE").col("RDOMAIN", "AE", "AE")
                .col("QNAM", "AESOSP", "AESOSP")
                .col("QLABEL", "Other Medically Important SAE", "Specify").build();
        BitSet suppBits = decodeCheck(suppT, "SUPPAE", supp, "QNAM");
        assertFalse(suppBits.get(0));
        assertTrue(suppBits.get(1), "QLABEL Specify is not the decode -> fire");
    }


    /**
     * EDP-T3 / EDP-D3 (RV-EG7 HIGH-1) — the numeric flag is NOT paired with its character flag: a
     * define may decode {@code CRIT1FN} as {@code 1 = Yes}, while {@code CRIT1FL} holds {@code Y}
     * (ADaMIG item 8), so pairing by name would fire on conforming data.
     */
    @Test
    void aNumericFlagIsNotPairedWithItsCharacterFlag()
    {
        VlmResolver r = pairResolver("ADVS", "PARAMCD", "SYSBP", "CRIT1FN", "CRIT1FL",
                Map.of("1", "Yes", "0", "No"));
        IDataTable t = MockTable.of().name("ADVS").col("PARAMCD", "SYSBP", "SYSBP")
                .col("CRIT1FN", "1", "0").col("CRIT1FL", "Y", "N").build();
        assertTrue(decodeCheck(t, "ADVS", r, "CRIT1FN").isEmpty(),
                "xFN / xFL is not judged by name");
    }


    /**
     * EDP-T3 / EDP-D6 — a suffix pair with a blank decode variable is no verdict. Red first: the
     * blank QSTEST was compared with the decode and fired.
     */
    @Test
    void aSuffixPairWithABlankDecodeIsNoVerdict()
    {
        IDataTable t = MockTable.of().col("QSCAT", "X", "X").col("QSTESTCD", "CODE1", "CODE1")
                .col("QSTEST", "", "Wrong").build();
        BitSet bits = decodeCheck(t, "QS", decodeResolver(), "QSTESTCD");
        assertFalse(bits.get(0), "blank QSTEST -> no verdict");
        assertTrue(bits.get(1), "a populated wrong decode still fires");
    }


    /**
     * EDP-T3 / RV-P41 LOW-1 — a MISSING decode cell (the shape Dataset-JSON / Parquet deliver for
     * an empty ELEMENT on an UNPLAN record, three such rows in the phuse SE) is no verdict as the
     * empty string is: on a convention pair and on a suffix pair. A {@code null} entry of
     * {@link MockTable} is a missing character cell, read as {@code null} by the accessor.
     */
    @Test
    void aMissingDecodeCellIsNoVerdict()
    {
        VlmResolver se = pairResolver("SE", "DOMAIN", "SE", "ETCD", "ELEMENT",
                Map.of("TRT", "Treatment", "UNPLAN", "Unplanned Element"));
        IDataTable seT = MockTable.of().name("SE").col("DOMAIN", "SE", "SE", "SE")
                .col("ETCD", "UNPLAN", "TRT", "UNPLAN").col("ELEMENT", null, "Screening", null)
                .build();
        BitSet seBits = decodeCheck(seT, "SE", se, "ETCD");
        assertFalse(seBits.get(0), "UNPLAN with a missing ELEMENT -> no verdict");
        assertTrue(seBits.get(1), "control: a populated wrong decode fires");
        assertFalse(seBits.get(2));
        IDataTable qs = MockTable.of().col("QSCAT", "X", "X").col("QSTESTCD", "CODE1", "CODE1")
                .col("QSTEST", null, "Wrong").build();
        BitSet qsBits = decodeCheck(qs, "QS", decodeResolver(), "QSTESTCD");
        assertFalse(qsBits.get(0), "a missing QSTEST -> no verdict");
        assertTrue(qsBits.get(1));
    }


    private static net.cumba.cdisc.define.Decode decode(String text)
    {
        net.cumba.cdisc.define.TranslatedText tt = new net.cumba.cdisc.define.TranslatedText();
        tt.setValue(text);
        net.cumba.cdisc.define.Decode d = new net.cumba.cdisc.define.Decode();
        d.setTranslatedTexts(List.of(tt));
        return d;
    }


    private static VlmResolver decodeResolver()
    {
        ItemDef qscat = ItemDef.builder().oid("IT.QSCAT").name("QSCAT").dataType("text").build();
        ItemDef qstest = ItemDef.builder().oid("IT.QSTEST").name("QSTEST").dataType("text").build();
        ItemDef qstestcd = ItemDef.builder().oid("IT.QSTESTCD").name("QSTESTCD").dataType("text")
                .valueListRef(ValueListRef.builder().valueListOID("VL.QSTESTCD").build()).build();
        CodeList cl = CodeList.builder().oid("CL.QS").codeListItems(List.of(
                CodeListItem.builder().codedValue("CODE1").decode(decode("Decode One")).build()))
                .build();
        ItemDef vlItem = ItemDef.builder().oid("IT.QSTESTCD.X").name("QSTESTCD_X").dataType("text")
                .codeListRef(CodeListRef.builder().codeListOID("CL.QS").build()).build();
        WhereClauseDef wc = WhereClauseDef.builder().oid("WC.X")
                .rangeChecks(List.of(RangeCheck.builder().comparator("EQ").itemOID("IT.QSCAT")
                        .checkValues(List.of(cv("X"))).build()))
                .build();
        ValueListDef vl = ValueListDef.builder().oid("VL.QSTESTCD")
                .itemRefs(List.of(ItemRef.builder().itemOID("IT.QSTESTCD.X").orderNumber(1)
                        .whereClauseRefs(
                                List.of(WhereClauseRef.builder().whereClauseOID("WC.X").build()))
                        .build()))
                .build();
        ItemGroupDef qs = ItemGroupDef.builder().oid("IG.QS").name("QS").domain("QS")
                .itemRefs(List.of(ItemRef.builder().itemOID("IT.QSTESTCD").build(),
                        ItemRef.builder().itemOID("IT.QSCAT").build(),
                        ItemRef.builder().itemOID("IT.QSTEST").build()))
                .build();
        MetaDataVersion mdv = MetaDataVersion.builder().itemGroupDefs(List.of(qs))
                .itemDefs(List.of(qstestcd, qscat, qstest, vlItem)).valueListDefs(List.of(vl))
                .whereClauseDefs(List.of(wc)).codeLists(List.of(cl)).build();
        return java.util.Objects.requireNonNull(VlmResolver.from(mdv));
    }


    @Test
    void nullResolverProducesNoFire()
    {
        // With no VLM resolver (no Define-XML), the accessor is null for every row -> nothing
        // fires.
        // The rule-level SKIPPED status is asserted in the end-to-end test; here we confirm the
        // accessor null-propagates.
        IDataTable t = MockTable.of().col("LBTESTCD", "GLUC").col("LBSTRESC", "123456").build();
        EvaluationContext noVlm = EvaluationContext.builder().table(t).datasetResolver(_ -> null)
                .domainName("LB").variables(Map.of("variable_name", "LBSTRESC")).build();
        // ⭐ Phase 6c (D117/D34 #5): with no resolver the accessor is a genuine MissingValue on
        // every row, which is LOW — so the unguarded `>` fires everywhere. What null-propagates
        // is the ACCESSOR, and the guard is what turns that into silence; the rule-level SKIPPED
        // status (asserted end to end) is the real protection when no Define-XML is supplied.
        assertEquals(1,
                NativeExprEvaluator.evaluate(parse("len(value()) > vlm_length(varname())"), noVlm)
                        .cardinality(),
                "no resolver -> vlm_length missing -> the UNGUARDED order comparison fires");
        assertTrue(NativeExprEvaluator.evaluate(
                parse("not empty(vlm_length(varname())) and len(value()) > vlm_length(varname())"),
                noVlm).isEmpty(), "no resolver -> the shipped guarded spelling stays silent");
    }


    @Test
    void vlmAccessorRequiresDefineLevel()
    {
        // The provider-level scan must report DEFINE for any vlm_* usage so RuleRunner SKIPs the
        // rule
        // when no Define-XML is supplied.
        assertTrue(
                MetadataExprScan.providerLevelsUsed(parse("vlm_length(varname()) > 0"))
                        .contains(MetadataLevel.DEFINE),
                "vlm_* accessors require the DEFINE provider (SKIP-when-no-Define gate)");
        assertEquals(1,
                MetadataExprScan
                        .providerLevelsUsed(
                                parse("variable_value not in vlm_codelist_coded_values(varname())"))
                        .size(),
                "the only provider level required is DEFINE");
    }

}
