package net.cumba.corej.core.gen;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.cumba.corej.core.expr.CheckExpressionParser;
import net.cumba.corej.core.expr.ExpressionPrinter;
import net.cumba.corej.core.model.CompiledBinding;
import net.cumba.corej.core.model.GroupingSpec;
import net.cumba.corej.core.model.MatchDataset;
import net.cumba.corej.core.model.Outcome;
import net.cumba.corej.core.model.Requirements;
import net.cumba.corej.core.model.Rule;
import net.cumba.corej.core.model.RuleCore;
import net.cumba.corej.core.model.Sensitivity;
import net.cumba.corej.core.model.TestGrouping;
import net.cumba.corej.core.model.VariableRequirement;
import net.cumba.corej.core.model.VariableUniverse;
import net.cumba.datatable.DataTableMeta;
import net.cumba.datatable.testkit.MockTable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * {@code WildcardExpander.expandRule} builds every concrete expansion <b>field by field</b> from a
 * fresh {@code new Rule()}. A field the rebuild forgets is <b>silently dropped</b> from every
 * expanded child, and the drop is invisible to the loader, to both schemas and to the writer,
 * because the TEMPLATE still carries it. Plan C measured that exact shape costing 944 finding rows
 * on {@code Severity}.
 *
 * <p>
 * This test pins the carried fields whose loss changes what the engine <em>runs</em> rather than
 * how it reports: the identity ({@code Id}, {@code Status}, {@code Version}), the evaluation
 * universe ({@code Variable_Universe}), the authored {@code Sensitivity} and its derivation, the
 * join keys ({@code Match_Datasets}), the grouping keys, the binding column names (Fix #152) and
 * the requirement gate. Each assertion is an exact value; a "not null" would pass on a rule the
 * expander silently emptied.
 * </p>
 */
class WildcardExpansionRuleFieldsTest
{

    private static net.cumba.corej.core.model.CheckConditionExpression expr(String source)
    {
        return new net.cumba.corej.core.model.CheckConditionExpression(
                CheckExpressionParser.parse(source), source);
    }

    private static final String TEMPLATE_ID = "WCF-1";

    private static final String EXPANDED_ID = "WCF-1-TRT01P";

    /** ADSL-shaped columns: one treatment period, so exactly one expansion tuple (xx=01). */
    private static DataTableMeta oneTreatmentPeriod()
    {
        return MockTable.of().name("ADAE").col("TRT01P", "A").col("TRT01PN", "1").build()
                .getMetaData();
    }


    private static MatchDataset adslOnUsubjid()
    {
        MatchDataset md = new MatchDataset();
        md.setName("ADSL");
        md.setKeys(List.of("USUBJID"));
        md.setJoinType("left");
        return md;
    }


    private static CompiledBinding maxOverTheSiblingColumn()
    {
        // Fix #152 shape: the binding names a DIFFERENT wildcard template from the Check
        // (`TRTxxPN` vs `TRTxxP`), which is exactly how five shipped rules came to read a column
        // named literally "AyIND" (then through an operation, retired in runbook W8).
        return new CompiledBinding("$peak",
                CheckExpressionParser.parse("max(TRTxxPN, group=[USUBJID])"), List.of(), null);
    }


    /**
     * The authored-{@code Sensitivity} template: everything is declared, so nothing may be derived
     * and nothing may be dropped.
     */
    private static Rule authoredTemplate()
    {
        Rule rule = new Rule();
        RuleCore core = new RuleCore();
        core.setId(TEMPLATE_ID);
        core.setStatus("Published");
        core.setVersion("7");
        rule.setCore(core);
        rule.setCheck(expr("not empty(TRTxxP)"));
        rule.setDescription("TRTxxP must agree with TRTxxPN");
        rule.setSensitivity(Sensitivity.DATASET);
        rule.setVariableUniverse(VariableUniverse.DATA);
        rule.setMatchDatasets(List.of(adslOnUsubjid()));
        rule.setGrouping(TestGrouping.of(List.of("USUBJID")));
        rule.setCompiledBindings(List.of(maxOverTheSiblingColumn()));

        VariableRequirement vars = new VariableRequirement();
        vars.setAll(List.of("ADSL.TRTxxPN"));
        Requirements req = new Requirements();
        req.setVariables(vars);
        rule.setRequirements(req);

        Outcome outcome = new Outcome();
        outcome.setMessage("TRTxxP is empty");
        outcome.setOutputVariables(List.of("TRTxxP"));
        outcome.setMessageFolded("TRTxxP is empty on every record");
        outcome.setKeepRowFindings(List.of("TRTxxP"));
        rule.setOutcome(outcome);
        return rule;
    }


    /**
     * PACK 4 review HIGH-1 (PLAN-present-empty-column-fold): the expansion rebuilds {@code Outcome}
     * field by field too, so a key the rebuild forgets is dropped from every child — measured for
     * {@code Message_Folded} / {@code Keep_Row_Findings} on the 72 opted-in y / zz templates.
     * Reflective over the bean's Jackson view, so the NEXT Outcome key cannot drop silently: every
     * property of the template's Outcome must appear on the child with the wildcard substituted in
     * its text leaves ({@code xx} → {@code 01}).
     */
    @Test
    void everyOutcomePropertySurvivesTheExpansionWithTheWildcardSubstituted()
    {
        Rule concrete = expandOnce(authoredTemplate());
        com.fasterxml.jackson.databind.ObjectMapper mapper = new com.fasterxml.jackson.databind.ObjectMapper();
        com.fasterxml.jackson.databind.JsonNode templateView = mapper
                .valueToTree(authoredTemplate().getOutcome());
        com.fasterxml.jackson.databind.JsonNode concreteView = mapper
                .valueToTree(concrete.getOutcome());
        assertTrue(templateView.size() >= 4,
                "the fixture must set every Outcome key: " + templateView);
        java.util.Iterator<String> names = templateView.fieldNames();
        while (names.hasNext())
        {
            String field = names.next();
            // ⚠ The fixture sets every Outcome key: a null template value would compare equal to
            // a null the expander dropped and pass vacuously (confirmation look L2).
            assertFalse(templateView.get(field).isNull(),
                    "the fixture must set Outcome." + field + ": " + templateView);
            String expected = templateView.get(field).toString().replace("xx", "01");
            assertEquals(expected, String.valueOf(concreteView.get(field)),
                    "Outcome." + field + " must survive the expansion, substituted");
        }
    }


    private static Rule expandOnce(Rule template)
    {
        List<Rule> expanded = WildcardExpander.expand(template, oneTreatmentPeriod());
        assertEquals(1, expanded.size(),
                "one treatment period ⇒ exactly one expansion: " + expanded);
        Rule concrete = expanded.get(0);
        // ⛔ A load-errored expansion short-circuits deriveOmittedFields / deriveOutputVariables,
        // which would make several assertions below vacuously green. The fixture must be clean.
        assertNull(concrete.getLoadError(), concrete.getLoadError());
        return concrete;
    }


    /**
     * The generated rule's identity. {@code Id} is the deterministic UUID of the expanded Core id —
     * two runs over the same dataset must produce byte-identical rule ids, or every downstream
     * report keyed by rule id churns. {@code Status}/{@code Version} mark the rule as generated
     * rather than as the authored template it came from.
     */
    @Test
    @DisplayName("expansion identity: deterministic UUID, Status=Generated, Version=1")
    void expansionCarriesItsGeneratedIdentity()
    {
        Rule expanded = expandOnce(authoredTemplate());

        assertEquals(EXPANDED_ID, expanded.effectiveId());
        assertEquals(
                UUID.nameUUIDFromBytes(EXPANDED_ID.getBytes(StandardCharsets.UTF_8)).toString(),
                expanded.getId(),
                "the rule Id must be the deterministic UUID of the expanded Core id — a null or "
                        + "empty Id makes every expansion indistinguishable downstream");
        assertNotNull(expanded.getCore());
        assertEquals("Generated", expanded.getCore().getStatus(),
                "the expansion is generated, not the template's authored Published");
        assertEquals("1", expanded.getCore().getVersion(),
                "the expansion carries its own version, not the template's 7");
    }


    /**
     * {@code Description}: the authored text with the wildcard substituted, and the expanded Core
     * id where the template has none.
     */
    @Test
    void theDescriptionIsSubstitutedOrDefaultsToTheExpandedId()
    {
        assertEquals("TRT01P must agree with TRT01PN",
                expandOnce(authoredTemplate()).getDescription());
        Rule undescribed = authoredTemplate();
        undescribed.setDescription(null);
        assertEquals(EXPANDED_ID, expandOnce(undescribed).getDescription());
    }


    /**
     * The fields whose loss changes evaluation. {@code Variable_Universe} decides whether the rule
     * reads data columns or Define ItemDefs; {@code Match_Datasets} is the join without which a
     * cross-dataset Check sees nothing; the grouping keys decide the verdict granularity.
     */
    @Test
    @DisplayName("expansion carries Variable_Universe, Match_Datasets and the grouping keys")
    void expansionCarriesTheEvaluationShape()
    {
        Rule expanded = expandOnce(authoredTemplate());

        assertEquals(VariableUniverse.DATA, expanded.getVariableUniverse(),
                "dropping Variable_Universe silently flips the rule from Define metadata onto "
                        + "data columns");
        List<MatchDataset> joins = expanded.getMatchDatasets();
        assertNotNull(joins, "an expansion with no Match_Datasets cannot see the joined dataset");
        assertEquals(1, joins.size());
        assertEquals("ADSL", joins.get(0).getName());
        assertEquals(List.of("USUBJID"), joins.get(0).getKeys());
        assertEquals(List.of("USUBJID"), expanded.effectiveGroupingVariables(),
                "the grouping keys decide the verdict granularity; losing them silently makes a "
                        + "grouped rule record-scoped");
    }


    /**
     * An <em>authored</em> {@code Sensitivity} rides onto the child untouched and the derivation
     * must NOT run: a derived value would overwrite the author's explicit choice, and the
     * derivation rationale is the observable proof that it stayed out of the way.
     */
    @Test
    @DisplayName("an authored Sensitivity survives and is not re-derived")
    void authoredSensitivityIsCarriedNotDerived()
    {
        Rule expanded = expandOnce(authoredTemplate());

        assertEquals(Sensitivity.DATASET, expanded.getSensitivity(),
                "the template authored Dataset; a dropped Sensitivity is re-derived to something "
                        + "else and the rule's verdict granularity silently changes");
        Map<String, String> rationale = expanded.getDerivationRationale();
        assertNull(rationale == null ? null : rationale.get("Sensitivity"),
                "nothing was omitted, so nothing may be derived — a Sensitivity rationale here "
                        + "means the authored value was lost and replaced: " + rationale);
    }


    /**
     * The mirror case: a template that omits {@code Sensitivity} must have it <b>derived</b> on the
     * expansion, because the expansion bypasses {@code RulePackageLoader} entirely and would
     * otherwise run with no sensitivity at all. The {@code Grouping:} block rides across at the
     * same time — the flat list is renamed a few lines up, so a template that migrated to the block
     * would lose its grouping entirely if this field were forgotten.
     */
    @Test
    @DisplayName("an omitted Sensitivity is derived on the expansion, and Grouping rides across")
    void omittedSensitivityIsDerivedAndGroupingRidesAcross()
    {
        Rule template = authoredTemplate();
        template.setSensitivity(null);
        template.setGrouping(null);
        GroupingSpec grouping = new GroupingSpec();
        grouping.setVariables(List.of("USUBJID"));
        grouping.setKeepMissings(Boolean.TRUE);
        template.setGrouping(grouping);

        Rule expanded = expandOnce(template);

        assertNotNull(expanded.getSensitivity(),
                "the expansion bypasses the loader, so the generator must derive what the "
                        + "template omitted — a null Sensitivity here is a rule with no "
                        + "granularity");
        assertNotNull(expanded.getDerivationRationale(),
                "the derivation must actually have run; the rationale is its receipt");
        assertNotNull(expanded.getDerivationRationale().get("Sensitivity"),
                "…and it must be the Sensitivity derivation specifically: "
                        + expanded.getDerivationRationale());
        GroupingSpec expandedGrouping = expanded.getGrouping();
        assertNotNull(expandedGrouping, "the Grouping: block must ride onto the expansion");
        assertEquals(List.of("USUBJID"), expandedGrouping.getVariables());
        assertEquals(true, expandedGrouping.getKeepMissings());
    }


    /**
     * Fix #152 — a binding naming a column template the Check does NOT name is still bound from
     * this expansion's tuple. Handing the template's bindings across verbatim is how five shipped
     * rules (then through {@code Operations[]} entries) came to read a column named literally
     * {@code AyIND}: absent column ⇒ {@code max} yields nothing ⇒ the comparison fired on every
     * populated row.
     */
    @Test
    @DisplayName("a binding naming a different wildcard template is bound from the same tuple")
    void bindingColumnNamesAreBoundFromTheTuple()
    {
        Rule expanded = expandOnce(authoredTemplate());

        List<CompiledBinding> bindings = expanded.getCompiledBindings();
        assertNotNull(bindings, "the bindings must ride onto the expansion");
        assertEquals(1, bindings.size(),
                "the expansion must keep its binding — without it the $peak reference resolves "
                        + "to nothing");
        assertEquals("max(TRT01PN, group=[USUBJID])",
                ExpressionPrinter.print(bindings.get(0).expression()),
                "the binding's column is bound from THIS tuple (xx=01), not left as the "
                        + "template token; the call and its group= key are copied verbatim");
        assertEquals("$peak", bindings.get(0).name(), "the binding name is copied verbatim");
    }


    /**
     * The requirement gate runs BEFORE expansion, so it matches its entries literally: an entry
     * left as a template token skips the expanded rule on every dataset. The {@code Any} / {@code
     * None} facets the template did not author must stay <b>absent</b> rather than becoming empty
     * lists — an authored-but-empty facet is a different statement from an unauthored one.
     */
    @Test
    @DisplayName("Requirements.Variables is bound per tuple, and unauthored facets stay absent")
    void requirementVariablesAreBoundAndUnauthoredFacetsStayAbsent()
    {
        Rule expanded = expandOnce(authoredTemplate());

        Requirements req = expanded.getRequirements();
        assertNotNull(req);
        VariableRequirement vars = req.getVariables();
        assertNotNull(vars);
        assertEquals(List.of("ADSL.TRT01PN"), vars.getAll(),
                "the qualified entry binds the SAME xx the Check got");
        assertNull(vars.getAnyGroups(),
                "the template authored no Any facet; an empty list is an authored statement and "
                        + "would change what the gate asserts");
        assertNull(vars.getNone(), "…and likewise for None");
    }


    /**
     * EC-37 — an expansion gets the same effective-{@code Output_Variables} derivation a
     * loader-loaded rule gets, computed on the post-expansion concrete Check. Without it the
     * expansion runs with the derivation never having happened, so the finding rows carry a
     * different variable set from the identical hand-authored rule.
     */
    @Test
    @DisplayName("the effective Output_Variables derivation runs on the expansion")
    void effectiveOutputVariablesAreDerivedOnTheExpansion()
    {
        Rule expanded = expandOnce(authoredTemplate());

        assertEquals(List.of("TRT01P"), expanded.getOutcome().getOutputVariables(),
                "the authored token is resolved to this tuple's column");
        assertNotNull(expanded.getEffectiveOutputVariables(),
                "the EC-37 derivation must have run on the expansion — a null here means the "
                        + "expansion reports a different variable set from the same rule loaded "
                        + "concretely");
        assertEquals(List.of("TRT01P", "$peak", "TRT01PN"), expanded.getEffectiveOutputVariables(),
                "the derivation reads the POST-expansion Check and bindings, so the binding "
                        + "result and its bound column join the authored column");
    }

}
