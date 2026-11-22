package net.cumba.corej.core.expr.eval;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.format.ResolverStyle;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import net.cumba.cdisc.define.CheckValue;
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
 * {@code vlm_type_conforms} under a {@code date} and a {@code datetime} value-level definition
 * (PLAN-engine-gap-define-version-accessor, member review RV-P38 LOW-2): a {@code date} value
 * conforms only as a complete {@code YYYY-MM-DD} that names a real calendar day (Define-XML 2.1
 * §4.3.1, the date row: complete dates), and the date part of a {@code datetime} value likewise.
 * {@code 2020-13-45} and {@code 2020-02-30} have the shape and are no dates. The oracle is
 * {@code LocalDate.parse(…, ResolverStyle.STRICT)}. Every case runs through the accessor on a
 * table, the way a rule reads it (the {@code VlmTypeConformsFloatTest} fixture, its data type
 * varied).
 */
class VlmTypeConformsDateTest
{

    private static final Expr NOT_CONFORMING = CheckExpressionParser
            .parse("vlm_type_conforms(varname()) == false");

    private static VlmResolver resolver(String aDataType)
    {
        ItemDef lbtestcd = ItemDef.builder().oid("IT.LBTESTCD").name("LBTESTCD").dataType("text")
                .build();
        ItemDef lbstresc = ItemDef.builder().oid("IT.LBSTRESC").name("LBSTRESC").dataType("text")
                .valueListRef(ValueListRef.builder().valueListOID("VL.LBSTRESC").build()).build();
        ItemDef vlGluc = ItemDef.builder().oid("IT.LBSTRESC.GLUC").name("SET_GLUC")
                .dataType(aDataType).build();
        CheckValue gluc = new CheckValue();
        gluc.setValue("GLUC");
        WhereClauseDef wc = WhereClauseDef.builder().oid("WC.GLUC")
                .rangeChecks(List.of(RangeCheck.builder().comparator("EQ").itemOID("IT.LBTESTCD")
                        .checkValues(List.of(gluc)).build()))
                .build();
        ValueListDef vl = ValueListDef.builder().oid("VL.LBSTRESC")
                .itemRefs(List.of(ItemRef.builder().itemOID("IT.LBSTRESC.GLUC").orderNumber(1)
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
                .whereClauseDefs(List.of(wc)).build();
        return Objects.requireNonNull(VlmResolver.from(mdv));
    }


    /** The values of {@code aValues} that do not conform to a {@code aDataType} entry. */
    private static List<String> refused(String aDataType, List<String> aValues)
    {
        String[] codes = new String[aValues.size()];
        java.util.Arrays.fill(codes, "GLUC");
        IDataTable table = MockTable.of().col("LBTESTCD", codes)
                .col("LBSTRESC", aValues.toArray(String[]::new)).build();
        EvaluationContext ctx = EvaluationContext.builder().table(table).datasetResolver(_ -> null)
                .domainName("LB").vlmResolver(resolver(aDataType))
                .variables(Map.of("variable_name", "LBSTRESC")).build();
        BitSet bits = NativeExprEvaluator.evaluate(NOT_CONFORMING, ctx);
        List<String> out = new ArrayList<>();
        for (int i = 0; i < aValues.size(); i++)
        {
            if (bits.get(i))
            {
                out.add(aValues.get(i));
            }
        }
        return out;
    }


    /** A real calendar day conforms, 29 February of a leap year (2000, 2024) and year 0000 too. */
    @Test
    void aCalendarDateConforms()
    {
        assertEquals(List.of(), refused("date", List.of("2024-03-15", "2024-02-29", "2000-02-29",
                "2021-12-31", "2021-01-01", "0000-01-01", "2021-04-30")));
    }


    /** The shape alone is no date: a month or day out of range, 29 February of a common year. */
    @Test
    void aCalendarInvalidDateDoesNotConform()
    {
        List<String> invalid = List.of("2020-13-45", "2020-02-30", "2021-02-29", "1900-02-29",
                "2021-00-10", "2021-01-00", "2021-04-31", "2021-06-31", "2021-09-31", "2021-11-31",
                "2021-12-32");
        assertEquals(invalid, refused("date", invalid));
    }


    /** A partial date, a datetime and free text stay refused under {@code date} (EGV-D7). */
    @Test
    void anIncompleteValueDoesNotConform()
    {
        List<String> values = List.of("2024-03", "2024", "2024-03-15T10:00", "UNKNOWN",
                "2024/03/15", " 2024-03-15");
        assertEquals(values, refused("date", values));
    }


    /** The date part of a {@code datetime} is a real calendar day; the time part is shape only. */
    @Test
    void theDatePartOfADatetimeIsACalendarDate()
    {
        assertEquals(List.of(), refused("datetime",
                List.of("2024-02-29T10:00", "2024-03-15T10:00:30", "2024-03-15T10:00:30.5+01:00")));
        List<String> invalid = List.of("2020-13-45T10:00", "2021-02-29T10:00:00",
                "2020-02-30T00:00");
        assertEquals(invalid, refused("datetime", invalid));
    }


    /** The arithmetic agrees with java.time's strict reading over every day of four years. */
    @Test
    void theVerdictMatchesStrictLocalDateParsing()
    {
        DateTimeFormatter strict = DateTimeFormatter.ofPattern("uuuu-MM-dd")
                .withResolverStyle(ResolverStyle.STRICT);
        List<String> values = new ArrayList<>();
        List<String> expected = new ArrayList<>();
        for (int year : new int[]
        {
                1900, 2000, 2023, 2024
        })
        {
            for (int month = 0; month <= 13; month++)
            {
                for (int day = 0; day <= 32; day++)
                {
                    String v = String.format(java.util.Locale.ROOT, "%04d-%02d-%02d", year, month,
                            day);
                    values.add(v);
                    try
                    {
                        LocalDate.parse(v, strict);
                    }
                    catch (DateTimeParseException e)
                    {
                        expected.add(v);
                    }
                }
            }
        }
        assertEquals(expected, refused("date", values));
    }
}
