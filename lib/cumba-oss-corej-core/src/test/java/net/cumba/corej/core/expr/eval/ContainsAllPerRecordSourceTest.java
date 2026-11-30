package net.cumba.corej.core.expr.eval;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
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
import net.cumba.corej.core.RulePackageLoader;
import net.cumba.corej.core.exec.EvaluationContext;
import net.cumba.corej.core.expr.CheckExpressionParser;
import net.cumba.corej.core.metadata.VlmResolver;
import net.cumba.corej.core.model.Rule;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.testkit.MockTable;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * {@code PLAN-engine-gap-per-record-list-membership} (engine gap G-630, PRL-Q1 / PRL-Q2 / PRL-Q3
 * (a), owner 2026-11-27): {@code contains_all} reads a value-level codelist accessor
 * ({@code vlm_codelist_coded_values} / {@code vlm_codelist_coded_codes}) written in place as its
 * source <b>per record</b> — the codelist of the value-level definition the record meets — so
 * "every part of a semicolon-delimited value is a declared coded value" can be written
 * ({@code COREJ-SEND-4501}). Before, the shape was the {@code OPERATION_READS_CURSOR_BINDING} load
 * error, and evaluated directly it read the per-row accessor as one dataset-level value.
 *
 * <p>
 * Row semantics (PRL-Q3 (a)): a record whose value-level list is absent (no definition matched),
 * missing or empty (a definition without coded values) decides nothing — neither
 * {@code contains_all} nor {@code not contains_all} is true there, as {@code in} / {@code not in}
 * against the same accessor decide; so does a record whose required token list is missing. Every
 * other per-row source stays the level refusal (PRL-Q2 (a), a named gap): a wrapped accessor, a
 * {@code $}-binding holding it, any other per-row list, and the accessor at
 * {@code is_ordered_subset_of}'s slots.
 * </p>
 */
class ContainsAllPerRecordSourceTest
{

    /** The rows of {@link #table}: QNAM, QVAL and what the exact Check answers. */
    private static final String[] QNAM =
    {
            "MIRESMOD", "MIRESMOD", "MIRESMOD", "MIGRADE", "MIEMPTY", "MIRESMOD", "MIRESMOD",
            "MIRESMOD", "MIDIST"
    };

    private static final String[] QVAL =
    {
            "ENDOMETRIAL;CYSTIC", "CYSTIC;FOCAL", "FOCAL;ACUTE", "FOCAL;ACUTE", "FOCAL;ACUTE", null,
            "cystic;ENDOMETRIAL", "CYSTIC;;ENDOMETRIAL", "FOCAL"
    };

    private static final String NOT_EVERY_PART = "not contains_all(vlm_codelist_coded_values(varname()),"
            + " split_by(value(), \";\"))";

    private static final String EVERY_PART = "contains_all(vlm_codelist_coded_values(varname()),"
            + " split_by(value(), \";\"))";

    private static CheckValue cv(String value)
    {
        CheckValue c = new CheckValue();
        c.setValue(value);
        return c;
    }


    private static CodeListItem item(String coded, String code)
    {
        return CodeListItem.builder().codedValue(coded)
                .aliases(List.of(Alias.builder().context("nci:ExtCodeID").name(code).build()))
                .build();
    }


    /**
     * SUPPMI define: QVAL carries three value-level definitions — {@code QNAM EQ MIRESMOD} bound to
     * {ENDOMETRIAL (C1), CYSTIC (C2)}, {@code QNAM EQ MIDIST} bound to {FOCAL (C4), DIFFUSE (C3)},
     * {@code QNAM EQ MIEMPTY} bound to a codelist without items, {@code QNAM EQ MIUNIT} bound to
     * {mg/dL (C5)} (a coded value not in upper case, {@link #caseInsensitiveFoldsTheRecordsList});
     * {@code MIGRADE} meets none.
     */
    private static VlmResolver resolver()
    {
        ItemDef qnam = ItemDef.builder().oid("IT.QNAM").name("QNAM").dataType("text").build();
        ItemDef qval = ItemDef.builder().oid("IT.QVAL").name("QVAL").dataType("text")
                .valueListRef(ValueListRef.builder().valueListOID("VL.QVAL").build()).build();
        CodeList resmod = CodeList.builder().oid("CL.RESMOD")
                .codeListItems(List.of(item("ENDOMETRIAL", "C1"), item("CYSTIC", "C2"))).build();
        CodeList dist = CodeList.builder().oid("CL.DIST")
                .codeListItems(List.of(item("DIFFUSE", "C3"), item("FOCAL", "C4"))).build();
        CodeList empty = CodeList.builder().oid("CL.EMPTY").codeListItems(List.of()).build();
        CodeList unit = CodeList.builder().oid("CL.UNIT")
                .codeListItems(List.of(item("mg/dL", "C5"))).build();
        List<String> conditions = List.of("MIRESMOD", "MIDIST", "MIEMPTY", "MIUNIT");
        List<String> codelists = List.of("CL.RESMOD", "CL.DIST", "CL.EMPTY", "CL.UNIT");
        List<ItemDef> itemDefs = new java.util.ArrayList<>(List.of(qnam, qval));
        List<WhereClauseDef> clauses = new java.util.ArrayList<>();
        List<ItemRef> refs = new java.util.ArrayList<>();
        for (int i = 0; i < conditions.size(); i++)
        {
            String qnamValue = conditions.get(i);
            itemDefs.add(ItemDef.builder().oid("IT.QVAL." + qnamValue).name("QVAL." + qnamValue)
                    .dataType("text")
                    .codeListRef(CodeListRef.builder().codeListOID(codelists.get(i)).build())
                    .build());
            clauses.add(WhereClauseDef.builder().oid("WC." + qnamValue)
                    .rangeChecks(List.of(RangeCheck.builder().comparator("EQ").itemOID("IT.QNAM")
                            .checkValues(List.of(cv(qnamValue))).build()))
                    .build());
            refs.add(ItemRef.builder().itemOID("IT.QVAL." + qnamValue).orderNumber(i + 1)
                    .mandatory("No")
                    .whereClauseRefs(List
                            .of(WhereClauseRef.builder().whereClauseOID("WC." + qnamValue).build()))
                    .build());
        }
        ItemGroupDef suppmi = ItemGroupDef.builder().oid("IG.SUPPMI").name("SUPPMI").domain("MI")
                .itemRefs(List.of(ItemRef.builder().itemOID("IT.QNAM").build(),
                        ItemRef.builder().itemOID("IT.QVAL").build()))
                .build();
        MetaDataVersion mdv = MetaDataVersion.builder().itemGroupDefs(List.of(suppmi))
                .itemDefs(itemDefs)
                .valueListDefs(
                        List.of(ValueListDef.builder().oid("VL.QVAL").itemRefs(refs).build()))
                .whereClauseDefs(clauses).codeLists(List.of(resmod, dist, empty, unit)).build();
        return java.util.Objects.requireNonNull(VlmResolver.from(mdv));
    }


    private static IDataTable table()
    {
        return MockTable.of().name("SUPPMI").col("QNAM", QNAM).col("QVAL", QVAL).build();
    }


    /** The rows {@code check} fires on, QVAL the current variable. */
    private static BitSet fired(String check)
    {
        return fired(check, table());
    }


    /** The rows {@code check} fires on over {@code table}, QVAL the current variable. */
    private static BitSet fired(String check, IDataTable table)
    {
        EvaluationContext ctx = EvaluationContext.builder().table(table).datasetResolver(_ -> null)
                .domainName("SUPPMI").vlmResolver(resolver())
                .variables(Map.of("variable_name", "QVAL")).build();
        return NativeExprEvaluator.evaluate(CheckExpressionParser.parse(check), ctx);
    }


    private static BitSet rows(int... rows)
    {
        BitSet out = new BitSet();
        for (int r : rows)
        {
            out.set(r);
        }
        return out;
    }


    @Test
    @DisplayName("not contains_all over the per-record list fires when a part is undeclared, never on an undecided row")
    void everyPartIsTestedAgainstTheRecordsOwnList()
    {
        // r0 every part declared · r1 one part undeclared (the G-630 under-report) · r2 no part
        // declared · r3 no definition matched · r4 a definition without coded values · r5 a
        // missing value · r6 a part in another case · r7 an empty part ("" is no coded value) ·
        // r8 MIDIST's own list holds FOCAL (the list is the RECORD's, not MIRESMOD's)
        assertEquals(rows(1, 2, 6, 7), fired(NOT_EVERY_PART));
    }


    @Test
    @DisplayName("the positive form is true on a decided row only (PRL-Q3: neither form decides an undecided row)")
    void thePositiveFormDecidesNothingOnAnUndecidedRow()
    {
        assertEquals(rows(0, 8), fired(EVERY_PART));
        // ... and `not` over it is the negative plan, not a [0, rowCount) flip of the positive
        assertEquals(fired(NOT_EVERY_PART), fired("not (" + EVERY_PART + ")"));
    }


    @Test
    @DisplayName("case_sensitive=false folds the record's list and every part")
    void caseInsensitive()
    {
        assertEquals(rows(1, 2, 7), fired("not contains_all(vlm_codelist_coded_values(varname()),"
                + " split_by(value(), \";\"), case_sensitive=false)"));
        assertEquals(rows(0, 6, 8), fired("contains_all(vlm_codelist_coded_values(varname()),"
                + " split_by(value(), \";\"), case_sensitive=false)"));
    }


    @Test
    @DisplayName("case_sensitive=false folds the record's list itself, not only the parts")
    void caseInsensitiveFoldsTheRecordsList()
    {
        // MIUNIT's list is {mg/dL}: MG/DL is no coded value as written, and is one under the fold
        // of BOTH sides (the list folded too, not only the part)
        IDataTable unitRow = MockTable.of().name("SUPPMI").col("QNAM", "MIUNIT")
                .col("QVAL", "MG/DL").build();
        assertEquals(rows(0), fired(NOT_EVERY_PART, unitRow));
        assertEquals(rows(), fired("not contains_all(vlm_codelist_coded_values(varname()),"
                + " split_by(value(), \";\"), case_sensitive=false)", unitRow));
        assertEquals(rows(0), fired("contains_all(vlm_codelist_coded_values(varname()),"
                + " [\"MG/DL\"], case_sensitive=false)", unitRow));
    }


    @Test
    @DisplayName("a dataset-level required operand is tested against each record's list")
    void aDatasetLevelRequiredOperand()
    {
        // every MIRESMOD record's list holds CYSTIC (r5 included: the required list is the
        // literal, not the missing value); MIDIST's does not; r3 / r4 decide nothing
        assertEquals(rows(8),
                fired("not contains_all(vlm_codelist_coded_values(varname()), [\"CYSTIC\"])"));
        assertEquals(rows(0, 1, 2, 5, 6, 7),
                fired("contains_all(vlm_codelist_coded_values(varname()), [\"CYSTIC\"])"));
        // the same list computed in place (the COMPUTED required kind, read once per run)
        assertEquals(rows(8), fired(
                "not contains_all(vlm_codelist_coded_values(varname()), upper([\"cystic\"]))"));
        assertEquals(rows(0, 1, 2, 5, 6, 7),
                fired("contains_all(vlm_codelist_coded_values(varname()), upper([\"cystic\"]))"));
        // an empty required list is contained in every record's list: the positive form is true
        // on every DECIDED row, the negative on none (r3 / r4 still decide nothing)
        assertEquals(rows(0, 1, 2, 5, 6, 7, 8),
                fired("contains_all(vlm_codelist_coded_values(varname()), [])"));
        assertEquals(rows(), fired("not contains_all(vlm_codelist_coded_values(varname()), [])"));
        // case_sensitive=false folds a literal required list too
        assertEquals(rows(8), fired("not contains_all(vlm_codelist_coded_values(varname()),"
                + " [\"cystic\"], case_sensitive=false)"));
        // ... and a computed one: compared as written unless the flag asks for the fold
        assertEquals(rows(0, 1, 2, 5, 6, 7, 8), fired(
                "not contains_all(vlm_codelist_coded_values(varname()), lower([\"CYSTIC\"]))"));
        assertEquals(rows(8), fired("not contains_all(vlm_codelist_coded_values(varname()),"
                + " lower([\"CYSTIC\"]), case_sensitive=false)"));
    }


    @Test
    @DisplayName("vlm_codelist_coded_codes is the other per-record source")
    void theCodedCodesAccessor()
    {
        assertEquals(rows(8),
                fired("not contains_all(vlm_codelist_coded_codes(varname()), [\"C1\", \"C2\"])"));
        assertEquals(rows(0, 1, 2, 5, 6, 7),
                fired("contains_all(source=vlm_codelist_coded_codes(varname()),"
                        + " required=[\"C2\"])"));
    }

    // ------------------------------------------------------------------
    // the load gate: admitted by name only (PRL-Q2 (a))
    // ------------------------------------------------------------------


    private static Rule load(String check)
    {
        String body = "{\"Core\":{\"Id\":\"PRL-1\"},\"Scope\":{\"Domains\":{\"Include\":[\"ALL\"]}},"
                + "\"Bindings\":[{\"name\":\"$v\",\"expression\":"
                + "\"vlm_codelist_coded_values(varname())\"},"
                + "{\"name\":\"$y\",\"expression\":\"[\\\"A\\\"]\"}],"
                + "\"Check\":{\"expression\":\"" + check.replace("\"", "\\\"")
                + "\"},\"Outcome\":{\"Message\":\"m\"}}";
        try
        {
            return RulePackageLoader.loadFromString("{\"rules\":{\"PRL-1\":" + body + "}}")
                    .getRules().get("PRL-1");
        }
        catch (java.io.IOException e)
        {
            throw new IllegalStateException(e);
        }
    }


    private static String loadError(String check)
    {
        @Nullable
        String error = load(check).getLoadError();
        assertNotNull(error, check + " must fail to load");
        return error;
    }


    @Test
    @DisplayName("the value-level codelist accessor loads as the contains_all source, in every spelling")
    void thePerRecordSourceLoads()
    {
        for (String check : List.of(NOT_EVERY_PART, EVERY_PART,
                "not contains_all(source=vlm_codelist_coded_values(varname()),"
                        + " required=split_by(value(), \";\"))",
                "not contains_all(vlm_codelist_coded_codes(varname()), $y)",
                "contains_all(vlm_codelist_coded_values(varname()), [\"A\"],"
                        + " case_sensitive=false)",
                // COREJ-SEND-4501's exact form
                "not empty(value()) and vlm_has_codelist(varname()) == true and value() not in"
                        + " vlm_codelist_coded_values(varname()) and not (contains(value(), \";\")"
                        + " and " + EVERY_PART + ")"))
        {
            Rule r = load(check);
            assertNull(r.getLoadError(), check + ": " + r.getLoadError());
            assertNotNull(r.getCheckExpr(), check + " must install a checkExpr");
        }
    }


    @Test
    @DisplayName("every other per-row source stays the level refusal, which names the admitted exception")
    void everyOtherPerRowSourceStaysRefused()
    {
        for (String check : List.of("not contains_all(split_by(value(), \";\"), $y)",
                // wrapped: not the accessor written in place (PRL-Q2 (a), a named gap)
                "not contains_all(upper(vlm_codelist_coded_values(varname())), $y)",
                // a $-binding holding the accessor (a named gap: bound and inline differ here)
                "not contains_all($v, $y)", "not contains_all(source=$v, required=$y)"))
        {
            String error = loadError(check);
            assertTrue(error.contains("OPERATION_READS_CURSOR_BINDING"), check + ": " + error);
            assertTrue(error.contains("cannot read the per-row source operand"),
                    check + ": " + error);
            assertTrue(error.contains("except a value-level codelist accessor written in place"),
                    check + ": " + error);
        }
        // the ordered-subset slots admit no per-record list, and their refusal names no exception
        for (String check : List.of(
                "is_ordered_subset_of(vlm_codelist_coded_values(varname()), $y)",
                "is_ordered_subset_of($y, vlm_codelist_coded_values(varname()))"))
        {
            String error = loadError(check);
            assertTrue(error.contains("OPERATION_READS_CURSOR_BINDING"), check + ": " + error);
            assertTrue(!error.contains("except a value-level codelist accessor"),
                    check + ": " + error);
        }
    }
}
