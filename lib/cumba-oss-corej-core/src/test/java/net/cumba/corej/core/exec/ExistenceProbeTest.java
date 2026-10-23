package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.BitSet;
import java.util.LinkedHashMap;
import java.util.Map;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.testkit.MockTable;
import org.junit.jupiter.api.Test;

/**
 * Covers the name-existence and metadata probes that survived the removal of the legacy operator
 * engine — the exact entry points {@code ExprCompiler} calls when it compiles {@code var_exists} /
 * {@code ds_exists} / {@code var_is_empty} / {@code max_value_length} plans, plus the two helpers
 * shared with {@link ScopeVariableSource} (a third sharer, {@code CohortRunner}, is retired —
 * {@code PLAN-retire-cohort-runner.md}).
 *
 * <p>
 * These were previously exercised indirectly through the legacy operator leaves; with those gone
 * the probes need direct coverage, including the dotted {@code DOMAIN.KEY=VALUE} filter form and
 * the dataset-level {@code ${...}} substitution fallback.
 * </p>
 */
class ExistenceProbeTest
{

    private static IDataTable primary()
    {
        return MockTable.of().name("AE").col("USUBJID", "S1", "S2").col("AETERM", "X", "Y").build();
    }


    private static DatasetResolver resolverOf(Map<String, IDataTable> byName)
    {
        return name -> name == null ? null : byName.get(name);
    }


    private static Map<String, IDataTable> map(Object... pairs)
    {
        Map<String, IDataTable> m = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2)
        {
            m.put((String) pairs[i], (IDataTable) pairs[i + 1]);
        }
        return m;
    }


    private static EvaluationContext ctx(IDataTable table, Map<String, IDataTable> datasets)
    {
        // A null-tolerant map: RuleRunner always supplies a LinkedHashMap, and probes legitimately
        // ask for a null name (an unresolved cursor). Map.of() would throw on get(null).
        return EvaluationContext.builder().table(table).datasetResolver(resolverOf(datasets))
                .variables(new LinkedHashMap<>()).build();
    }

    // ---- exists / existsAsDataset / existsAsVariable ----


    @Test
    void existsAsVariableResolvesColumnsNeverDatasets()
    {
        IDataTable dm = MockTable.of().name("DM").col("USUBJID", "S1").build();
        EvaluationContext c = ctx(primary(), map("DM", dm));
        assertTrue(OperatorRegistry.existsAsVariable(c, "AETERM"), "present column exists");
        assertFalse(OperatorRegistry.existsAsVariable(c, "NOPE"), "absent column");
        assertFalse(OperatorRegistry.existsAsVariable(c, "DM"),
                "a dataset name is not a column of the dataset under evaluation");
        assertTrue(OperatorRegistry.existsAsDataset(c, "DM"), "dataset presence");
        assertFalse(OperatorRegistry.existsAsDataset(c, "EX"), "absent dataset");
    }


    @Test
    void existsAsDatasetHonoursBooleanVariables()
    {
        IDataTable dm = MockTable.of().name("DM").col("ARM", "A").build();
        EvaluationContext c = ctx(primary(), map("DM", dm));
        assertTrue(OperatorRegistry.existsAsDataset(c, "DM"));
        assertFalse(OperatorRegistry.existsAsDataset(c, "EX"));
        assertFalse(OperatorRegistry.existsAsDataset(c, null), "a null name is never a dataset");

        EvaluationContext preInjected = EvaluationContext.builder().table(primary())
                .datasetResolver(resolverOf(map()))
                .variables(new LinkedHashMap<>(Map.of("EX", Boolean.TRUE))).build();
        assertTrue(OperatorRegistry.existsAsDataset(preInjected, "EX"),
                "a pre-injected boolean variable wins over the resolver");
    }


    @Test
    void existsAsVariableIsAlwaysTheColumnForm()
    {
        IDataTable dm = MockTable.of().name("DM").col("ARM", "A").build();
        // Even on a Domain Presence Check the answer is the column form, never dataset presence.
        EvaluationContext c = ctx(primary(), map("DM", dm));
        assertTrue(OperatorRegistry.existsAsVariable(c, "AETERM"));
        assertFalse(OperatorRegistry.existsAsVariable(c, "DM"), "a dataset name is not a column");
        assertFalse(OperatorRegistry.existsAsVariable(c, null), "a nameless leaf matches nothing");
    }


    @Test
    void probesTolerateANullNameOnADefaultVariablesMap()
    {
        // Regression: EvaluationContext.variables defaults to Map.of(), and the immutable maps
        // throw NullPointerException on get(null) instead of returning null. Every probe that
        // documents a null name as "an unresolved cursor" must therefore survive one on a context
        // built WITHOUT an explicit .variables(...) call.
        EvaluationContext bare = EvaluationContext.builder().table(primary())
                .datasetResolver(resolverOf(map())).build();
        assertFalse(OperatorRegistry.existsAsDataset(bare, null), "null name is not a dataset");
        assertFalse(OperatorRegistry.existsAsVariable(bare, null), "null name is not a column");
        assertTrue(OperatorRegistry.variableIsEmpty(bare, null), "null name reads as all-null");
        assertEquals(0L, OperatorRegistry.maxValueLength(bare, null), "null name reads as 0");
        assertNull(bare.resolveVariable(null), "a null id resolves to no variable");
    }

    // ---- dotted forms ----


    @Test
    void dottedDatasetColumnResolvesAgainstTheForeignSchema()
    {
        IDataTable dm = MockTable.of().name("DM").col("ARM", "A").build();
        EvaluationContext c = ctx(primary(), map("DM", dm));
        assertTrue(OperatorRegistry.existsAsVariable(c, "DM.ARM"));
        assertFalse(OperatorRegistry.existsAsVariable(c, "DM.NOPE"), "absent foreign column");
        assertFalse(OperatorRegistry.existsAsVariable(c, "EX.ARM"), "absent foreign dataset");
    }


    @Test
    void dottedDatasetColumnFallsBackToTheSuppQnamPivot()
    {
        // real tables: the merged schema's QNAM set is derived by the datatable's matching
        IDataTable ae = RealTables.of("AE").str("USUBJID", "S1").build();
        IDataTable suppae = RealTables.of("SUPPAE").str("QNAM", "AETRTEM", "").str("QVAL", "Y", "")
                .build();
        EvaluationContext c = ctx(primary(), map("AE", ae, "SUPPAE", suppae));
        assertTrue(OperatorRegistry.existsAsVariable(c, "AE.AETRTEM"),
                "the qualifier surfaces via SUPPAE.QNAM");
        assertFalse(OperatorRegistry.existsAsVariable(c, "AE.NOSUCH"),
                "no literal column and no qualifier");
    }


    /**
     * CJ-2 W6 (NULL, {@code existsAsDottedDatasetColumn}): the SUPP pivot of a split member
     * ({@code LBCH}, its {@code DOMAIN} {@code LB}) reads the domain-level {@code SUPPLB} too — the
     * family is chosen by the member's domain code, never by its member name.
     */
    @Test
    void aSplitMembersSuppPivotReadsTheDomainLevelSupp()
    {
        IDataTable lbch = RealTables.of("LBCH").str("DOMAIN", "LB").str("USUBJID", "S1").build();
        IDataTable supplb = RealTables.of("SUPPLB").str("RDOMAIN", "LB").str("QNAM", "LBX")
                .str("QVAL", "Y").build();
        EvaluationContext c = ctx(primary(), map("LBCH", lbch, "SUPPLB", supplb));
        assertTrue(OperatorRegistry.existsAsVariable(c, "LBCH.LBX"),
                "SUPPLB qualifies LBCH's records through the LB family");
        assertFalse(OperatorRegistry.existsAsVariable(c, "LBCH.NOSUCH"));
    }


    @Test
    void aSuppDomainIsNotScannedAgainstItself()
    {
        // The !domain.startsWith("SUPP") guard: for SUPPAE.<col> the pivot must NOT be attempted,
        // i.e. we must not go looking for a SUPPSUPPAE partner. The fixture PROVIDES one carrying
        // the qualifier, so dropping the guard flips this assertion.
        IDataTable suppae = MockTable.of().name("SUPPAE").col("QNAM", "OTHER").build();
        IDataTable suppsuppae = MockTable.of().name("SUPPSUPPAE").col("QNAM", "AETRTEM").build();
        EvaluationContext c = ctx(primary(), map("SUPPAE", suppae, "SUPPSUPPAE", suppsuppae));
        assertTrue(OperatorRegistry.existsAsVariable(c, "SUPPAE.QNAM"),
                "a literal column still resolves");
        assertFalse(OperatorRegistry.existsAsVariable(c, "SUPPAE.AETRTEM"),
                "a SUPP domain must not be pivoted through a SUPP<SUPP...> partner");
    }


    @Test
    void dottedFilterFormMatchesARowValue()
    {
        IDataTable suppae = MockTable.of().name("SUPPAE").col("QNAM", "AETRTEM", "OTHER").build();
        EvaluationContext c = ctx(primary(), map("SUPPAE", suppae));
        assertTrue(OperatorRegistry.existsAsVariable(c, "SUPPAE.QNAM=AETRTEM"),
                "a row carries the value");
        assertFalse(OperatorRegistry.existsAsVariable(c, "SUPPAE.QNAM=MISSING"),
                "no row carries it");
        assertFalse(OperatorRegistry.existsAsVariable(c, "SUPPAE.NOCOL=AETRTEM"),
                "the key column is absent");
        assertFalse(OperatorRegistry.existsAsVariable(c, "NOPE.QNAM=AETRTEM"),
                "the dataset is absent");
    }


    @Test
    void dottedFilterSkipsMissingCells()
    {
        IDataTable supp = MockTable.of().name("SUPPAE").col("QNAM", null, "AETRTEM").build();
        EvaluationContext c = ctx(primary(), map("SUPPAE", supp));
        assertTrue(OperatorRegistry.existsAsVariable(c, "SUPPAE.QNAM=AETRTEM"),
                "a missing cell is skipped, the populated one still matches");
    }


    @Test
    void nonDottedAndUnmatchedDottedNamesFallThrough()
    {
        EvaluationContext c = ctx(primary(), map());
        // A leading dot matches neither dotted pattern, so the probe falls back to the plain
        // column lookup (and finds nothing); a lower-case dotted name IS the dotted question since
        // W3d (P-19) — no DM is declared or in the study here, so it answers false too.
        assertFalse(OperatorRegistry.existsAsVariable(c, ".AETERM"));
        assertFalse(OperatorRegistry.existsAsVariable(c, "dm.arm"));
    }

    // ---- SuppQualifiers (the merged schema's QNAM set, shared with ScopeVariableSource) ----


    @Test
    void suppQualifiersHandleAbsentColumnAndBlankCells()
    {
        IDataTable ae = RealTables.of("AE").str("USUBJID", "01").build();
        IDataTable noQnam = RealTables.of("SUPPAE").str("QVAL", "x").build();
        assertEquals(java.util.Set.of(), SuppQualifiers.ofSupp(ae, "AE", noQnam, null),
                "no QNAM column");
        IDataTable withBlanks = RealTables.of("SUPPAE").str("QNAM", "", null, "AETRTEM")
                .str("QVAL", "a", "b", "c").build();
        assertEquals(java.util.Set.of("AETRTEM"), SuppQualifiers.ofSupp(ae, "AE", withBlanks, null),
                "blank and missing cells are skipped, the populated one is a qualifier");
    }


    /**
     * W3d: the existence probe reads the merged schema's QNAM set — one build per SUPP table per
     * run through the shared index cache, for every probe. And existence is the QNAM set, even for
     * a QNAM whose rows can qualify no record (here: no IDVAR, no subject key).
     */
    @Test
    void suppQualifiersAreBuiltOncePerRun()
    {
        IDataTable ae = RealTables.of("AE").str("USUBJID", "01").build();
        IDataTable supp = RealTables.of("SUPPAE").str("QNAM", "AETRTEM", "AESOSP")
                .str("QVAL", "Y", "x").build();
        JoinCache.SharedIndexCache cache = new JoinCache.SharedIndexCache();
        assertTrue(SuppQualifiers.ofSupp(ae, "AE", supp, cache).contains("AETRTEM"));
        assertTrue(SuppQualifiers.ofSupp(ae, "AE", supp, cache).contains("AESOSP"));
        assertFalse(SuppQualifiers.ofSupp(ae, "AE", supp, cache).contains("NOSUCH"));
        assertEquals(1, cache.suppQnamsBuildCount(), "one build for three probes");
    }

    // ---- variableIsEmpty / maxValueLength ----


    @Test
    void variableIsEmptyCoversNullAbsentEmptyAndPopulated()
    {
        IDataTable t = MockTable.of().col("ALLEMPTY", "", "").col("SOMEVAL", "", "x").build();
        EvaluationContext c = ctx(t, map());
        assertTrue(OperatorRegistry.variableIsEmpty(c, null), "an unresolved cursor reads as null");
        assertTrue(OperatorRegistry.variableIsEmpty(c, "NOSUCH"), "an absent column reads as null");
        assertTrue(OperatorRegistry.variableIsEmpty(c, "ALLEMPTY"), "every value empty");
        assertFalse(OperatorRegistry.variableIsEmpty(c, "SOMEVAL"),
                "one populated value is enough");
    }


    @Test
    void maxValueLengthCountsCodepointsAndSkipsMissing()
    {
        IDataTable t = MockTable.of().col("AECOD", "AB", "ABCDE", "").col("EMPTY", null, null, null)
                .build();
        EvaluationContext c = ctx(t, map());
        assertEquals(5L, OperatorRegistry.maxValueLength(c, "AECOD"));
        assertEquals(0L, OperatorRegistry.maxValueLength(c, "EMPTY"), "all missing reads as 0");
        assertEquals(0L, OperatorRegistry.maxValueLength(c, "NOSUCH"), "absent column reads as 0");
        assertEquals(0L, OperatorRegistry.maxValueLength(c, null), "a null name reads as 0");
    }


    @Test
    void maxValueLengthCountsSupplementaryPlaneCharactersOnce()
    {
        // U+1F600 is one codepoint but two UTF-16 chars — pandas counts it once.
        IDataTable t = MockTable.of().col("V", "😀").build();
        EvaluationContext c = ctx(t, map());
        assertEquals(1L, OperatorRegistry.maxValueLength(c, "V"));
    }

    // ---- ${...} substitution: per-row and the dataset-level fallback ----


    @Test
    void existsPerRowBitsResolvesADriverPerRow()
    {
        IDataTable t = MockTable.of().col("APERIOD", "1", "2").col("AP1SDT", "2024-01-01", "x")
                .build();
        EvaluationContext c = ctx(t, map());
        BitSet on = OperatorRegistry.existsPerRowBits(c, "AP${APERIOD}SDT", true);
        assertEquals(1, on.cardinality(), "only row 0 resolves AP1SDT");
        assertTrue(on.get(0));

        BitSet off = OperatorRegistry.existsPerRowBits(c, "AP${APERIOD}SDT", false);
        assertEquals(1, off.cardinality(), "only row 1 resolves the absent AP2SDT");
        assertTrue(off.get(1));
    }


    @Test
    void existsPerRowBitsRaisesOnAnAbsentDriverColumnButSkipsAMissingDriverValue()
    {
        IDataTable noDriver = MockTable.of().col("AP1SDT", "x").build();
        EvaluationContext c1 = ctx(noDriver, map());
        assertThrows(OperandSubstitutor.SubstitutionException.class,
                () -> OperatorRegistry.existsPerRowBits(c1, "AP${APERIOD}SDT", true),
                "an absent driver column is a rule-authoring error and must surface");

        // The driver VALUE must be genuinely missing (null) — an empty string is a PRESENT value
        // that substitutes to the concrete name "APSDT" and never raises SubstitutionException.
        IDataTable blankDriver = MockTable.of().col("APERIOD", "1", null).col("AP1SDT", "x", "x")
                .build();
        EvaluationContext c2 = ctx(blankDriver, map());
        BitSet exists = OperatorRegistry.existsPerRowBits(c2, "AP${APERIOD}SDT", true);
        assertTrue(exists.get(0), "row 0 resolves AP1SDT");
        assertFalse(exists.get(1), "a missing driver VALUE leaves the row unset (exists polarity)");
        // The unset-on-both-polarities contract is the load-bearing half: a missing driver is a
        // data state, not a violation, so the not_exists polarity must NOT fire either.
        BitSet notExists = OperatorRegistry.existsPerRowBits(c2, "AP${APERIOD}SDT", false);
        assertFalse(notExists.get(1),
                "a missing driver VALUE must not fire the not_exists polarity either");
    }


    @Test
    void existsPerRowBitsSupportsTheWildcardForm()
    {
        IDataTable t = MockTable.of().col("USUBJID", "S1").col("TRT01PN", "1").build();
        EvaluationContext c = ctx(t, map());
        assertTrue(OperatorRegistry.existsPerRowBits(c, "TRT${*}PN", true).get(0),
                "at least one column matches the wildcard");
        assertTrue(OperatorRegistry.existsPerRowBits(c, "ZZZ${*}QQ", false).get(0),
                "no column matches, so the not_exists polarity fires");
    }


    @Test
    void substitutedNamesResolveOnTheDatasetLevelFallback()
    {
        // Reached through var_exists(...) — a placeholder name on a non-per-row path evaluates
        // conservatively against row 0.
        IDataTable t = MockTable.of().col("APERIOD", "1", "2").col("AP1SDT", "x", "y").build();
        EvaluationContext c = ctx(t, map());
        assertTrue(OperatorRegistry.existsAsVariable(c, "AP${APERIOD}SDT"),
                "row 0 resolves AP1SDT");

        IDataTable other = MockTable.of().col("APERIOD", "2").col("AP1SDT", "x").build();
        assertFalse(OperatorRegistry.existsAsVariable(ctx(other, map()), "AP${APERIOD}SDT"),
                "row 0 resolves the absent AP2SDT");
    }


    @Test
    void substitutedWildcardResolvesOnTheDatasetLevelFallback()
    {
        IDataTable t = MockTable.of().col("TRT01PN", "1").build();
        EvaluationContext c = ctx(t, map());
        assertTrue(OperatorRegistry.existsAsVariable(c, "TRT${*}PN"), "a matching local column");
        assertFalse(OperatorRegistry.existsAsVariable(c, "ZZZ${*}QQ"), "no matching column");
    }


    @Test
    void substitutedWildcardAcrossAnAbsentForeignDatasetIsFalse()
    {
        IDataTable t = MockTable.of().col("USUBJID", "S1").build();
        EvaluationContext c = ctx(t, map());
        assertFalse(OperatorRegistry.existsAsVariable(c, "NOPE.TRT${*}PN"),
                "an unresolvable foreign dataset matches no column");
    }


    @Test
    void datasetLevelFallbackOnAnEmptyTableIsFalse()
    {
        IDataTable empty = MockTable.of().col("APERIOD").build();
        EvaluationContext c = ctx(empty, map());
        assertFalse(OperatorRegistry.existsAsVariable(c, "AP${APERIOD}SDT"),
                "no row 0 to substitute against");
    }

    // ---- CJ-2 W5: the decided answers themselves ----


    /**
     * CJ-2 W5 (BOOLRET): a pre-injected boolean decides both probes either way — {@code false} for
     * a dataset or column that is present, {@code true} for one that is absent.
     */
    @Test
    void aPreInjectedBooleanDecidesTheProbeEitherWay()
    {
        IDataTable dm = MockTable.of().name("DM").col("ARM", "A").build();
        Map<String, Object> vars = new LinkedHashMap<>();
        vars.put("DM", false);
        vars.put("AETERM", false);
        vars.put("NOPE", true);
        EvaluationContext c = EvaluationContext.builder().table(primary())
                .datasetResolver(resolverOf(map("DM", dm))).variables(vars).build();
        assertFalse(OperatorRegistry.existsAsDataset(c, "DM"),
                "a pre-injected false wins over the present dataset");
        assertFalse(OperatorRegistry.existsAsVariable(c, "AETERM"),
                "a pre-injected false wins over the present column");
        assertTrue(OperatorRegistry.existsAsVariable(c, "NOPE"),
                "a pre-injected true wins over the absent column");
    }


    /**
     * CJ-2 W5 (BOOLRET): a placeholder name whose substitution fails — its driver column is absent,
     * or missing on row 0 — names no column, so the dataset-level fallback answers {@code false}.
     */
    @Test
    void aFailedSubstitutionOnTheDatasetLevelFallbackIsFalse()
    {
        IDataTable t = RealTables.of("AE").str("APERIOD", null, "2").str("AP2SDT", "x", "y")
                .build();
        EvaluationContext c = ctx(t, map());
        assertFalse(OperatorRegistry.existsAsVariable(c, "AP${NODRIVER}SDT"),
                "an absent driver column");
        assertFalse(OperatorRegistry.existsAsVariable(c, "AP${APERIOD}SDT"),
                "a driver missing on row 0");
    }


    /**
     * CJ-2 W5 (BOOLRET): a dotted name of neither supported shape is no dotted question — the
     * dotted probe answers "undecided" ({@code null}), not "absent".
     */
    @Test
    void aDottedNameOfNeitherShapeIsUndecided()
    {
        EvaluationContext c = ctx(primary(), map());
        assertNull(OperatorRegistry.dottedExists(c, "AE.AESEQ=abc"),
                "a lower-case filter value matches neither dotted pattern");
        assertNull(OperatorRegistry.dottedExists(c, "AETERM"), "no dot at all");
        assertNull(OperatorRegistry.dottedExists(c, null), "no name");
    }


    /**
     * CJ-2 W5 (RETVAL / BOOLRET): a column scanned over no rows has the no-rows status, and the
     * missing test is the scalar one — a missing or empty cell is missing, a value is not.
     */
    @Test
    void noRowsAndTheMissingTest()
    {
        IDataTable t = RealTables.of("AE").str("AETERM", "x", "", null).build();
        assertSame(net.cumba.datatable.ColumnContent.NO_ROWS,
                OperatorRegistry.columnContentOf(t.getColumn(0), 0));
        assertFalse(OperatorRegistry.isMissing(t.getColumn(0).getDataValue(0)), "a value");
        assertTrue(OperatorRegistry.isMissing(t.getColumn(0).getDataValue(1)), "an empty cell");
        assertTrue(OperatorRegistry.isMissing(t.getColumn(0).getDataValue(2)), "a missing cell");
    }

}
