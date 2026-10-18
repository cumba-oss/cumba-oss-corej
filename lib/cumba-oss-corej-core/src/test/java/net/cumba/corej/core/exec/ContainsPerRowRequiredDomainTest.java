package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import net.cumba.corej.core.RulePackageLoader;
import net.cumba.corej.core.model.Rule;
import net.cumba.corej.core.model.Sensitivity;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.testkit.MockTable;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * {@code PLAN-set-operator-computed-operand} unit SO-X1 (review L4, traced
 * {@code reports/cjl-l4-trace.md}): the whole-column-verdict fold dropped the ROW demand of a
 * contains-family required operand that reads the row ({@code split_by(COL, ";")},
 * {@code split_by(value(), ";")}), although the per-row-tokens branch answers <b>per row</b> (the
 * T9 contract, {@code Primitives.notContainsAllTokens}; SEND49 / 56 / 57 / 282 are record-level
 * checks). Three effects, each a red-first row here: (A) an unguarded rule collapsed its record
 * findings into ONE dataset finding at row 0 and derived {@code Sensitivity} DATASET; (B) the
 * guide's own {@code split_by(value(), ";")} example evaluated row 0 only and missed later rows;
 * (C) the bound form of a SEND-0057-shaped condition handed over row 0's boolean, so bound and
 * inline disagreed (G1 / D3 / D16). No shipped rule is affected (every carrier conjoins a row or
 * cell guard), so the corpus findings snapshot cannot see it.
 */
class ContainsPerRowRequiredDomainTest
{

    private static Rule load(String domain, @Nullable String sensitivity, String check,
            String... bindings)
        throws Exception
    {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i + 1 < bindings.length; i += 2)
        {
            if (b.length() > 0)
            {
                b.append(',');
            }
            b.append("{\"name\":\"").append(bindings[i]).append("\",\"expression\":\"")
                    .append(bindings[i + 1].replace("\"", "\\\"")).append("\"}");
        }
        String body = "{\"Core\":{\"Id\":\"X1-1\"},\"Scope\":{\"Domains\":{\"Include\":[\"" + domain
                + "\"]}}," + (sensitivity == null ? "" : "\"Sensitivity\":\"" + sensitivity + "\",")
                + "\"Bindings\":[" + b + "],\"Check\":{\"expression\":\""
                + check.replace("\"", "\\\"") + "\"},"
                + "\"Outcome\":{\"Message\":\"m\",\"Output_Variables\":[\"variable_name\"]}}";
        Rule r = RulePackageLoader.loadFromString("{\"rules\":{\"X1-1\":" + body + "}}").getRules()
                .get("X1-1");
        assertNull(r.getLoadError(), check + ": " + r.getLoadError());
        assertNotNull(r.getCheckExpr(), check + " must compile");
        return r;
    }


    private static IDataTable mi(String... milat)
    {
        MockTable t = MockTable.of().name("MI");
        String[] ids = new String[milat.length];
        for (int i = 0; i < ids.length; i++)
        {
            ids[i] = "S" + (i + 1);
        }
        return t.col("USUBJID", ids).col("MILAT", milat).build();
    }


    private static Set<Long> rows(Rule r, IDataTable table, String domain,
            @Nullable MetadataProvider lib)
    {
        RuleExecutionResult result = RuleRunnerCalls.execute(r, table, _ -> null, domain, lib, null,
                null);
        assertEquals(RuleExecutionStatus.EXECUTED, result.getStatus(), result.getStatusMessage());
        Set<Long> rows = new TreeSet<>();
        for (Violation v : result.getViolations())
        {
            rows.add(v.getRowNumber());
        }
        assertEquals(result.getViolationCount(), rows.size(),
                "one finding per fired row: " + result.getViolations());
        return rows;
    }

    private static final String LAT_TERMS = "[\"LEFT\", \"RIGHT\", \"BILATERAL\"]";

    /** (A): the unguarded per-row token check reports every violating record. */
    @Test
    @DisplayName("(A) an unguarded per-row token check reports record findings, Sensitivity derived Record")
    void anUnguardedPerRowTokenCheckReportsRecordFindings() throws Exception
    {
        Rule a = load("MI", null, "not contains_all($lat_terms, split_by(MILAT, \";\"))",
                "$lat_terms", LAT_TERMS);
        assertEquals(Sensitivity.RECORD, RuleClassifier.deriveSensitivity(a).value(),
                RuleClassifier.deriveSensitivity(a).rationale());
        assertEquals(Set.of(1L, 3L), rows(a, mi("LEFT;FOO", "RIGHT", "BAR;LEFT"), "MI", null),
                "records 1 and 3 carry an out-of-set token");
        assertEquals(Set.of(), rows(a, mi("LEFT;RIGHT", "RIGHT", "BILATERAL"), "MI", null),
                "control: all tokens in the set");
        // the same with Sensitivity authored Record
        Rule authored = load("MI", "Record", "not contains_all($lat_terms, split_by(MILAT, \";\"))",
                "$lat_terms", LAT_TERMS);
        assertEquals(Set.of(1L, 3L),
                rows(authored, mi("LEFT;FOO", "RIGHT", "BAR;LEFT"), "MI", null));
    }


    /** (C): SEND-0057's shape with the token test bound answers as the inline form. */
    @Test
    @DisplayName("(C) a bound per-row token condition answers as its inline twin, in both data orders")
    void aBoundPerRowTokenConditionAnswersAsItsInlineTwin() throws Exception
    {
        // ⚑ written as `$bad_combo == true` (the PACK I E6 spelling): a bare `$bad_combo` in
        // condition position is PLAN-binding-substitutability-e6-gaps G3's — the twin joins there
        String inline = "not empty(MILAT) and contains(MILAT, \";\")"
                + " and not contains_all($lat_terms, split_by(MILAT, \";\"))";
        String bound = "not empty(MILAT) and contains(MILAT, \";\") and $bad_combo == true";
        for (IDataTable data : List.of(mi("LEFT;FOO", "LEFT;RIGHT"), mi("LEFT;RIGHT", "LEFT;FOO")))
        {
            Set<Long> inlineRows = rows(load("MI", null, inline, "$lat_terms", LAT_TERMS), data,
                    "MI", null);
            Set<Long> boundRows = rows(
                    load("MI", null, bound, "$lat_terms", LAT_TERMS, "$bad_combo",
                            "not contains_all($lat_terms, split_by(MILAT, \";\"))"),
                    data, "MI", null);
            assertEquals(1, inlineRows.size(), "exactly one record carries FOO: " + inlineRows);
            assertEquals(inlineRows, boundRows, "bound == inline on " + data);
        }
    }


    /** (B): the guide's {@code split_by(value(), ";")} example over a codelist-bound variable. */
    @Test
    @DisplayName("(B) the per-variable value() form evaluates every row, not row 0 only")
    void thePerVariableValueFormEvaluatesEveryRow() throws Exception
    {
        MetadataProvider library = new StubMetadataProvider().variable("VS",
                Map.of("name", "VSPOS", "codelist_coded_values", "[\"LEFT\",\"RIGHT\"]"));
        Rule b = load("VS", null,
                "not contains_all(var_codelist_coded_values(\"LIBRARY\"), split_by(value(), \";\"))");
        IDataTable vs = MockTable.of().name("VS").col("VSPOS", "LEFT;RIGHT", "LEFT;FOO").build();
        RuleExecutionResult result = RuleRunnerCalls.execute(b, vs, _ -> null, "VS", library, null,
                null);
        assertEquals(RuleExecutionStatus.EXECUTED, result.getStatus(), result.getStatusMessage());
        Set<String> fired = new TreeSet<>();
        for (Violation v : result.getViolations())
        {
            fired.add(v.getValues().get("variable_name") + "@" + v.getRowNumber());
        }
        assertEquals(Set.of("VSPOS@2"), fired, "row 2 of VSPOS carries FOO; row 1 is conformant");
    }
}
