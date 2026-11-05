package net.cumba.corej.authoring;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import net.cumba.cdisc.metadata.store.MetadataStore;
import net.cumba.cdisc.metadata.store.Presence;
import net.cumba.cdisc.metadata.store.StoreManifest;
import net.cumba.cdisc.metadata.store.StoredClass;
import net.cumba.cdisc.metadata.store.StoredCtPackage;
import net.cumba.cdisc.metadata.store.StoredDataStructure;
import net.cumba.cdisc.metadata.store.StoredDataset;
import net.cumba.cdisc.metadata.store.StoredProduct;
import net.cumba.cdisc.metadata.store.StoredVariable;
import net.cumba.cdisc.metadata.store.StoredVariableSet;
import net.cumba.corej.authoring.RuleInsight.ScopeEntry;
import net.cumba.corej.authoring.RuleInsight.ScopeUniverse;
import net.cumba.corej.authoring.RuleInsight.VariableRef;
import net.cumba.corej.core.expr.OperandKind;
import net.cumba.corej.core.expr.ast.Expr;
import net.cumba.corej.core.expr.eval.Domain;
import net.cumba.corej.core.model.Requirements;
import net.cumba.corej.core.model.Rule;
import net.cumba.corej.core.model.StandardRef;
import net.cumba.corej.core.model.VariableRequirement;
import net.cumba.datatable.report.Severity;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/**
 * {@link RuleInsight}'s walks beyond {@code RuleInsightTest}: the evaluation domain's names, the
 * reference walk over every expression shape and surface, and the scope universe over a store that
 * exercises every way a dataset gets its class, structure and variables.
 */
class RuleInsightEdgesTest
{

    @Test
    void everyEvaluationDomainHasItsName()
    {
        assertNull(RuleInsight.domainName(null));
        assertEquals("CELL", RuleInsight.domainName(Domain.CELL));
        assertEquals("ROW", RuleInsight.domainName(Domain.ROW));
        assertEquals("VARIABLE", RuleInsight.domainName(Domain.VARIABLE));
        assertEquals("DATASET", RuleInsight.domainName(Domain.DATASET));
    }

    // ---- referenced variables -------------------------------------------------------------


    private static Expr col(String aName)
    {
        return new Expr.Ref(aName, OperandKind.COLUMN);
    }


    private static Expr str(String aValue)
    {
        return new Expr.Lit(Expr.LitKind.STRING, aValue);
    }


    private static Expr call(String aName, Expr... aArgs)
    {
        return new Expr.Call(aName, List.of(aArgs), Map.of());
    }


    /**
     * Every expression shape the walk descends, on a hand-built rule: both sides of a binary, the
     * parts of an {@code or}, a keyword argument, and which string literals name a column.
     *
     * <p>
     * ⚠ The column-argument cases read core's {@code FunctionRegistry} descriptors as they are at
     * the base commit: {@code has_mixed_emptiness_within_group}'s parameter 0 typed
     * {@code COLUMN_REFERENCE}, {@code is_last_in_group}'s parameter 0 a
     * {@code list<column-reference>}, {@code has_same_values}' single untyped parameter, and no
     * {@code no_such_function}. A signature change to one of those moves this test, not
     * {@code RuleInsight}.
     * </p>
     */
    @Test
    void theWalkDescendsEveryShapeAndNamesOnlyColumnArguments()
    {
        Rule rule = new Rule();
        rule.setCheckExpr(new Expr.And(List.of(
                new Expr.Binary(Expr.BinOp.LT, new Expr.Lit(Expr.LitKind.NUMBER, 1.0),
                        col("AESEQ")),
                new Expr.Or(List.of(col("AETERM"),
                        new Expr.Not(new Expr.Ref("--DTC", OperandKind.WILDCARD_COLUMN)))),
                new Expr.Call("record_count", List.of(),
                        Map.of("filter", new Expr.Ref("DM.ARM", OperandKind.DOTTED_REF))),
                new Expr.Ref("$x", OperandKind.OPERATION_REF),
                // parameter 0 is typed column-reference: its string literal names a column
                call("has_mixed_emptiness_within_group", str("AEDECOD")),
                // a list<column-reference> parameter is not a column-reference one
                call("is_last_in_group", str("AESTDTC")),
                // an untyped parameter, then an argument past the declared parameters
                call("has_same_values", str("A1"), str("A2")),
                // no descriptor at all
                call("no_such_function", str("Q")))));
        assertEquals(List.of(new VariableRef("AESEQ", "Check", false),
                new VariableRef("AETERM", "Check", false), new VariableRef("--DTC", "Check", false),
                new VariableRef("DM.ARM", "Check", false),
                new VariableRef("AEDECOD", "Check", true)), RuleInsight.referencedVariables(rule));
    }


    @Test
    void checkLevelsPreconditionAndNoneAreSurfacesOfTheirOwn()
    {
        Rule rule = new Rule();
        Map<Severity, Expr> levels = new LinkedHashMap<>();
        levels.put(Severity.ERROR, col("AESER"));
        levels.put(Severity.WARNING, col("AESEV"));
        rule.setCheckLevelExprs(levels);
        rule.setPreconditionExpr(col("AEOUT"));
        VariableRequirement variables = new VariableRequirement();
        variables.setNone(List.of("AEREL", " ", "AEACN "));
        Requirements requirements = new Requirements();
        requirements.setVariables(variables);
        rule.setRequirements(requirements);
        assertEquals(
                List.of(new VariableRef("AESER", "Check[ERROR]", false),
                        new VariableRef("AESEV", "Check[WARNING]", false),
                        new VariableRef("AEOUT", "Precondition", false),
                        new VariableRef("AEREL", "Requirements.Variables.None", false),
                        new VariableRef("AEACN", "Requirements.Variables.None", false)),
                RuleInsight.referencedVariables(rule));
    }

    // ---- scope universe -------------------------------------------------------------------


    private static Rule rule(String aScope)
    {
        AssembledRule r = AuthoredRuleAssembler.assemble("""
                Core:
                  Id: "CDISC-XX0003"
                  Status: "Published"
                  Version: "1"
                Description: "scope universe edges"
                Executability: "Fully Executable"
                Scope:
                %s
                Check:
                  expression: 'not empty(AETERM)'
                Outcome:
                  Message: "AETERM is empty"
                """.formatted(aScope.indent(2).stripTrailing()), null,
                List.of(new StandardRef("sdtmig-3-4", StandardRef.Role.PRIMARY)));
        assertNotNull(r.rule(), r.diagnostics().toString());
        return r.rule();
    }

    private static final String ALL_DOMAINS = """
            Domains:
              Include:
              - "ALL"
            """;

    private static StoredVariable var(String aName)
    {
        return StoredVariable.builder().name(aName).build();
    }


    private static List<StoredVariable> vars(String... aNames)
    {
        List<StoredVariable> out = new ArrayList<>();
        for (String n : aNames)
        {
            out.add(var(n));
        }
        return out;
    }


    private static StoredDataset ds(@Nullable String aName, @Nullable String aStructure,
            String... aVars)
    {
        return new StoredDataset(aName, aName, null, aStructure, vars(aVars), null, null);
    }


    private static StoredClass klass(@Nullable String aName, List<StoredVariable> aClassVars,
            StoredDataset... aDatasets)
    {
        return new StoredClass(aName, aName, null, aClassVars, List.of(aDatasets), null, List.of(),
                List.of(), List.of());
    }


    private static StoredDataStructure structure(@Nullable String aName, @Nullable String aClass,
            @Nullable String aSubClass, String... aVars)
    {
        return new StoredDataStructure(aName, aName, null, aClass, aSubClass,
                List.of(new StoredVariableSet("set", "set", null, vars(aVars), null)), null);
    }


    private static StoredProduct product(String aKey, @Nullable String aModelHref,
            List<StoredClass> aClasses, List<StoredDataset> aDatasets,
            List<StoredDataStructure> aStructures)
    {
        return StoredProduct.builder().key(aKey).name(aKey).version("1").modelHref(aModelHref)
                .classes(aClasses).datasets(aDatasets).dataStructures(aStructures).build();
    }


    /**
     * An IG over a model: a product-level dataset filed under a data structure only (its class and
     * variable sets come from the structure, matched ignoring case), nameless product datasets, a
     * general-observation class, a nameless class and a special-purpose class.
     */
    private static StoredProduct ig(String aKey, @Nullable String aModelHref)
    {
        return product(aKey, aModelHref,
                List.of(klass("EVENTS", vars("--TERM"), ds("AE", null, "AETERM")),
                        klass(null, vars("ZZCLS"), ds("ZZ", null, "ZZVAR")),
                        klass("SPECIAL PURPOSE", vars(), ds("DM", null, "RFSTDTC"))),
                List.of(ds(null, null, "NONAME"), ds(" ", null, "BLANK"), ds("XX", "bds", "XXVAR")),
                List.of(structure("OTHER", "OTHER CLASS", null, "OTHERVAR"),
                        structure("BDS", "BASIC DATA STRUCTURE", null, "PARAMCD")));
    }


    /** The model the IG names: its classes' {@code --} variables and the shared ones. */
    private static StoredProduct model(String aKey)
    {
        return product(aKey, null,
                List.of(klass(null, vars("NULLCLS")), klass("EVENTS", vars("--OCCUR")),
                        klass("FINDINGS", vars("--ORRES")),
                        klass("GENERAL OBSERVATIONS", vars("--SEQ")),
                        klass("SPECIAL PURPOSE", vars("SPVAR"))),
                List.of(), List.of());
    }


    /** The universe over the one product of {@code aStore}'s first key. */
    private static ScopeUniverse universe(Rule aRule, StoredProduct... aProducts)
    {
        Map<String, StoredProduct> byKey = new LinkedHashMap<>();
        for (StoredProduct p : aProducts)
        {
            byKey.put(p.key(), p);
        }
        try (MapStore store = new MapStore(byKey))
        {
            return RuleInsight.scopeUniverse(aRule, store, List.of(aProducts[0].key()));
        }
    }


    private static String describe(List<ScopeEntry> aEntries)
    {
        StringBuilder sb = new StringBuilder();
        for (ScopeEntry e : aEntries)
        {
            sb.append(e.dataset()).append('|').append(e.datasetClass()).append('|')
                    .append(e.dataStructure()).append('|').append(e.inScope()).append('|')
                    .append(e.mismatch()).append('\n');
        }
        return sb.toString();
    }


    @Test
    void everyDatasetGetsItsClassStructureAndVariables()
    {
        ScopeUniverse u = universe(rule(ALL_DOMAINS), ig("standards/x/1", "/mdr/sdtm/2-0"),
                model("models/sdtm/2-0"));
        assertEquals("""
                XX|BASIC DATA STRUCTURE|bds|true|null
                AE|EVENTS|null|true|null
                ZZ|null|null|true|null
                DM|SPECIAL PURPOSE|null|true|null
                """, describe(u.entries()));
        // XX: its own, then its structure's variable sets; AE: its own, its IG class's, then the
        // model's EVENTS and GENERAL OBSERVATIONS (not FINDINGS); ZZ: no class name, so no model;
        // DM: the model's SPECIAL PURPOSE (GENERAL OBSERVATIONS already listed)
        assertEquals(List.of("XXVAR", "PARAMCD", "AETERM", "--TERM", "--OCCUR", "--SEQ", "ZZVAR",
                "ZZCLS", "RFSTDTC", "SPVAR"), u.variableNames());
    }


    /**
     * DS-D15 ({@code PLAN-corej-engine-cdash-scenarios}): {@code Scope.Scenarios} is judged with
     * the production matcher. A standard's dataset has no declaration and no data, so its placement
     * is unknown: the scenario's own domain is out with the matcher's reason, another domain out as
     * having no entry — never in because the axis went unjudged.
     */
    @Test
    void aScenarioScopedRuleIsOutOfEveryDatasetsUniverse()
    {
        ScopeUniverse u = universe(rule("""
                Scenarios:
                - Domain: "AE"
                  Scenario: "Central Reading"
                """), ig("standards/x/1", "/mdr/sdtm/2-0"), model("models/sdtm/2-0"));
        assertEquals(List.of(), u.variableNames());
        assertEquals("Scope.Scenarios [AE: \"Central Reading\"] needs a CDASHIG run; this run"
                + " binds no CDASHIG scenario roster", u.entries().get(1).mismatch());
        assertEquals("domain DM has no Scope.Scenarios entry [AE: \"Central Reading\"]",
                u.entries().get(3).mismatch());
    }


    /** Only a general-observation class shares the GENERAL OBSERVATIONS variables. */
    @Test
    void aSpecialPurposeClassGetsNoGeneralObservationsVariables()
    {
        ScopeUniverse u = universe(rule("""
                Domains:
                  Include:
                  - "DM"
                """), ig("standards/x/1", "/mdr/sdtm/2-0"), model("models/sdtm/2-0"));
        assertEquals(List.of("RFSTDTC", "SPVAR"), u.variableNames());
        assertEquals("domain AE not in Scope.Domains.Include [DM]", u.entries().get(1).mismatch());
    }


    /**
     * The model is read through the store's one IG → model link
     * ({@code MetadataProductKeys.modelKeyOf}, the rule run's): a version spelled with its standard
     * or dotted reads the same model; a link that is no {@code /mdr/<std>/<ver>} path (a bare store
     * key) and a blank or absent one name no model (PLAN-metadata-store-split P4b — the editor's
     * own reading of a bare key as the store key itself is gone with its copy of the lookup).
     */
    @Test
    void theModelHrefIsReadAsTheStoreReadsIt()
    {
        Rule rule = rule(ALL_DOMAINS);
        List<String> withModel = List.of("XXVAR", "PARAMCD", "AETERM", "--TERM", "--OCCUR", "--SEQ",
                "ZZVAR", "ZZCLS", "RFSTDTC", "SPVAR");
        assertEquals(withModel,
                universe(rule, ig("standards/x/1", "/mdr/sdtm/sdtm-2-0"), model("models/sdtm/2-0"))
                        .variableNames());
        assertEquals(withModel,
                universe(rule, ig("standards/x/1", "/mdr/sdtm/2.0"), model("models/sdtm/2-0"))
                        .variableNames());
        List<String> noModel = List.of("XXVAR", "PARAMCD", "AETERM", "--TERM", "ZZVAR", "ZZCLS",
                "RFSTDTC");
        assertEquals(noModel,
                universe(rule, ig("standards/x/1", "models/sdtm/2-0"), model("models/sdtm/2-0"))
                        .variableNames());
        assertEquals(noModel, universe(rule, ig("standards/x/1", "  "), model("models/sdtm/2-0"))
                .variableNames());
        assertEquals(noModel, universe(rule, ig("standards/x/1", null), model("models/sdtm/2-0"))
                .variableNames());
    }


    @Test
    void aDatasetsAxisMismatchIsReported()
    {
        ScopeUniverse u = universe(rule("""
                Datasets:
                  Include:
                  - "DM"
                """), ig("standards/x/1", null));
        assertEquals("""
                XX|BASIC DATA STRUCTURE|bds|false|dataset XX not in Scope.Datasets.Include [DM]
                AE|EVENTS|null|false|dataset AE not in Scope.Datasets.Include [DM]
                ZZ|null|null|false|dataset ZZ not in Scope.Datasets.Include [DM]
                DM|SPECIAL PURPOSE|null|true|null
                """, describe(u.entries()));
        assertEquals(List.of("RFSTDTC"), u.variableNames());
    }


    /**
     * An ADaM IG names structures only: nameless ones are skipped, the others judged on the
     * structure axes, and only an admitted structure's variable sets are offered.
     */
    @Test
    void adamStructuresContributeOnlyWhenAdmitted()
    {
        StoredProduct adam = product("standards/adam/x-1", null, List.of(), List.of(),
                List.of(structure(null, "BASIC DATA STRUCTURE", null, "NONAME"),
                        structure(" ", "BASIC DATA STRUCTURE", null, "BLANK"),
                        structure("ADSL", "SUBJECT LEVEL ANALYSIS DATASET", null, "TRT01P"),
                        structure("BDS", "BASIC DATA STRUCTURE", null, "PARAMCD")));
        ScopeUniverse u = universe(rule("""
                Data_Structures:
                  Include:
                  - "BASIC DATA STRUCTURE"
                """), adam);
        assertEquals(2, u.entries().size(), describe(u.entries()));
        assertEquals("ADSL", u.entries().get(0).dataset());
        assertEquals(
                "data structure SUBJECT LEVEL ANALYSIS DATASET not in"
                        + " Scope.Data_Structures.Include [BASIC DATA STRUCTURE]",
                u.entries().get(0).mismatch());
        assertEquals("BDS", u.entries().get(1).dataset());
        assertNull(u.entries().get(1).mismatch());
        assertEquals(List.of("PARAMCD"), u.variableNames());
    }

    /** A store over a map of products. */
    private static final class MapStore implements MetadataStore
    {

        private final Map<String, StoredProduct> products;

        MapStore(Map<String, StoredProduct> aProducts)
        {
            products = aProducts;
        }


        @Override
        public Optional<StoredProduct> product(String aKey)
        {
            return Optional.ofNullable(products.get(aKey));
        }


        @Override
        public Optional<StoredCtPackage> ctPackage(String aId)
        {
            return Optional.empty();
        }


        @Override
        public List<String> publishedCtPackages()
        {
            return List.of();
        }


        @Override
        public Presence presence(String aCtPackageId)
        {
            return Presence.ABSENT;
        }


        @Override
        public List<String> productCatalogue()
        {
            return List.copyOf(products.keySet());
        }


        @Override
        public StoreManifest manifest()
        {
            throw new UnsupportedOperationException("no manifest in the fake");
        }


        @Override
        public void close()
        {
            // nothing to release
        }
    }
}
