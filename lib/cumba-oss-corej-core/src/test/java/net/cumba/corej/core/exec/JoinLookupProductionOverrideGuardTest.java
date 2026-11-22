package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import net.cumba.corej.core.expr.eval.TypedValue;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.testkit.MockTable;
import net.cumba.datatable.values.IDataValue;
import net.cumba.datatable.values.MissingValue;
import org.junit.jupiter.api.Test;

/**
 * ⭐⭐ Makes {@link JoinLookup#lookupValue(IDataTable, long, String, boolean)}'s dotted-parity
 * contract ENFORCEABLE for every production implementation: for a column absent from the joined
 * dataset, {@code numericExpected = true} must answer {@code MissingValue.MIS} and {@code false}
 * the present constant {@code ""} (§9c / D72 / D76 / §1b).
 *
 * <p>
 * ⚑ <b>Re-derived twice.</b> {@code PLAN-retire-dead-multi-match-lookup} U14 (2026-09-25) retired
 * the three-argument {@code lookupValue} and its wrong-arity control; CJ-2 C106 retired the
 * {@code String} channel and with it the interface default, so {@code lookupValue} is abstract, the
 * compiler enforces its declaration, and the "{@code String} channel only" control and the
 * declaration detector went with it (that shape can no longer be written).
 * </p>
 *
 * <p>
 * ⛔⛔ <b>A DECLARATION IS NOT A BEHAVIOUR.</b> An override that accepts {@code numericExpected} and
 * throws it away compiles, so every discovered implementation is PROBED:
 * {@code lookupValue(table, row, <a column absent from the joined dataset>, true)} must answer a
 * {@link MissingValue} and the same read with {@code false} must answer the present constant
 * {@code ""}. {@link FlagIgnoringLookup} is the permanent control for that shape: it must FAIL the
 * behavioural check.
 * </p>
 *
 * <p>
 * ⛔ <b>What this guard would report if the population MOVED — stated, because a scan whose
 * population is a convention has not checked the population.</b> The enumeration is
 * {@link ProductionClasses#ofModule}, a walk of this module's compiled classes, so it is immune to
 * a package rename or a move between packages and it DOES see nested and anonymous implementations.
 * It is blind to an implementation compiled into a different module of this repo, into another repo
 * (the OSS twin {@code cumba-oss-corej} included), or generated at run time. ⇒ Which is why the
 * probe roster is asserted as an EXACT SET and not as a floor: an implementation that leaves this
 * module reds HERE, with a message saying it left, instead of quietly dropping out of a population
 * nobody counts. A new one that lands OUTSIDE the module still escapes, and closing that needs a
 * guard in that module — the same per-repo limitation
 * {@code MetadataProviderDecoratorDelegationGuardTest} records for the client repos.
 * </p>
 */
class JoinLookupProductionOverrideGuardTest
{

    /**
     * A column name no fixture below declares, so every probe lands in the absent-column arm —
     * {@code MergedViewLookup.lookupValue}'s first branch — which is the one arm that reads
     * {@code numericExpected}.
     */
    private static final String ABSENT_COLUMN = "ZZNOSUCHCOLUMN";

    /**
     * The present joined column whose probed cell is the SAS special missing {@code .A} — the
     * identity arm ({@code PLAN-feature-null-free-value-channel-target} E12, R7): a present cell's
     * own missing identity must come back, never a minted {@code MIS} nor a {@code null}.
     */
    private static final String MISSING_A_COLUMN = "AVAL";

    /**
     * One built implementation plus the primary table and row to probe it at, and whether it serves
     * VALUES of its present columns — {@code false} only for a presence-only part
     * ({@link CensusJoins}), which must refuse such a read loudly instead (the identity arm).
     */
    private record Probe(JoinLookup lookup, IDataTable primary, long row, boolean servesValues)
    {
    }

    /**
     * The production {@link JoinLookup} implementations of this module — since W6 of
     * {@code PLAN-merged-evaluation-table} the merged view's (the key-join and the expanded lookups
     * retired with the legacy pipeline), and since EG-CG-W5R-2 the fold census's presence-only part
     * ({@link CensusJoins}) — each paired with a BUILT INSTANCE the behavioural probe can call. ⛔
     * Exact equality against the discovered set in both directions: a new one must be READ (does it
     * honour the expectation?) <em>and</em> a probe must be built for it, and a departed one must
     * be accounted for. ⚑ Requiring an instance rather than a name is deliberate — it is what makes
     * the roster impossible to satisfy without exercising the behaviour.
     */
    private static Map<String, Probe> probes()
    {
        Map<String, Probe> out = new TreeMap<>();
        // W3a: the merged-view lookup reads a built view (real tables: the view copies column
        // metadata), its keyed part DM left-joined on USUBJID.
        IDataTable viewPrimary = RealTables.of("AE").str("USUBJID", "S1").build();
        IDataTable viewChild = RealTables.of("DM").str("USUBJID", "S1").str("ARM", "A")
                .dbl(MISSING_A_COLUMN, MissingValue.MIS_A.asDouble()).build();
        net.cumba.datatable.merge.MergedTable view = net.cumba.datatable.merge.MergedTables
                .build(net.cumba.datatable.merge.MergeRequest.builder().primary(viewPrimary)
                        .keyed(net.cumba.datatable.merge.KeyedMergeSpec.builder().qualifier("DM")
                                .dataset("DM")
                                .key(net.cumba.datatable.merge.KeyColumn.of("USUBJID"))
                                .joinType(net.cumba.datatable.merge.JoinType.LEFT).build())
                        .resolver(n -> "DM".equalsIgnoreCase(n) ? viewChild : null)
                        .matchedFlags(true).build());
        net.cumba.datatable.merge.MergedPart keyedPart = view.parts().stream()
                .filter(p -> p.kind() == net.cumba.datatable.merge.MergeKind.KEYED).findFirst()
                .orElseThrow();
        // ⭐ keyed by the FULL class name (E12, R7): a simple-name key let two implementations of
        // one simple name share one probe — the second was never probed at all
        out.put(MergedViewLookup.class.getName(), new Probe(new MergedViewLookup(view, keyedPart,
                view::partOf, false, Map.of(), null, viewChild), viewPrimary, 0, true));
        // EG-CG-W5R-2: the fold census's presence-only part, carrying the probed present column
        // (it has no cells: its present-column read must THROW, never mint a value)
        out.put(CensusJoins.PresenceLookup.class.getName(),
                new Probe(new CensusJoins.PresenceLookup("DM", List.of(MISSING_A_COLUMN)),
                        viewPrimary, 0, false));
        return out;
    }


    /**
     * The roster's discrepancy for {@code impls}: the implementations with no probe of their own
     * and the probes with no implementation, by full class name — empty when every implementation
     * is probed exactly once.
     */
    private static List<String> rosterMismatch(List<Class<?>> impls, Map<String, Probe> probes)
    {
        TreeSet<String> names = new TreeSet<>(impls.stream().map(Class::getName).toList());
        List<String> out = new ArrayList<>();
        for (String n : names)
        {
            if (!probes.containsKey(n))
            {
                out.add("no probe: " + n);
            }
        }
        for (String n : probes.keySet())
        {
            if (!names.contains(n))
            {
                out.add("no implementation: " + n);
            }
        }
        return out;
    }


    @Test
    void everyProductionJoinLookupHonoursTheRuleExpectationOnAnAbsentColumn()
    {
        List<Class<?>> impls = new ArrayList<>();
        for (Class<?> c : ProductionClasses.ofModule(JoinLookup.class))
        {
            if (JoinLookup.class.isAssignableFrom(c) && !c.isInterface()
                    && !Modifier.isAbstract(c.getModifiers()))
            {
                impls.add(c);
            }
        }

        Map<String, Probe> probes = probes();
        assertEquals(List.of(), rosterMismatch(impls, probes),
                "the set of PRODUCTION JoinLookup implementations in this module changed. Read the"
                        + " new one against the dotted-parity invariant on"
                        + " JoinLookup.lookupValue(…, boolean) and BUILD A PROBE for it in probes()"
                        + " before bumping this roster — and if one LEFT the module, note that this"
                        + " guard can no longer see it");

        List<String> ignoresTheExpectation = new ArrayList<>();
        for (Class<?> c : impls)
        {
            Probe probe = probes.get(c.getName());
            if (!honoursTheRuleExpectation(probe))
            {
                ignoresTheExpectation.add(c.getSimpleName());
            }
            // E12 (R7): the present-but-missing identity arm, roster-wide — .A stays .A, the
            // value channel never mints MIS for it nor answers null (NF §1); a presence-only
            // part (EG-CG-W5R-2) holds no cell, so it must refuse the read loudly instead
            if (!probe.servesValues())
            {
                assertThrows(UnsupportedOperationException.class,
                        () -> probe.lookup().lookupValue(probe.primary(), probe.row(),
                                MISSING_A_COLUMN, true),
                        c.getName() + ": a presence-only part never mints a present column's"
                                + " value");
                continue;
            }
            IDataValue missingA = probe.lookup().lookupValue(probe.primary(), probe.row(),
                    MISSING_A_COLUMN, true);
            assertEquals(MissingValue.MIS_A, TypedValue.missingIdentityOf(missingA), c.getName()
                    + ": a present column's .A cell keeps its identity through the" + " lookup");
        }
        assertTrue(ignoresTheExpectation.isEmpty(),
                "⛔⛔ these production JoinLookup implementations do not HONOUR the expectation-aware"
                        + " lookupValue: for a column absent from the joined dataset,"
                        + " numericExpected=true must answer MissingValue.MIS and"
                        + " numericExpected=false the present constant \"\" (dotted parity, §9c /"
                        + " D72 / D76 / §1b). Answering the same thing for both discards the"
                        + " expectation — see FlagIgnoringLookup: " + ignoresTheExpectation);
    }


    /**
     * E12 (R7) — the roster is keyed by the FULL class name: an implementation sharing a simple
     * name with a probed one is an implementation without a probe, never a second user of the first
     * one's (red while the roster was keyed by {@code getSimpleName()}).
     */
    @Test
    void anImplementationSharingASimpleNameNeedsAProbeOfItsOwn()
    {
        List<Class<?>> population = List.of(MergedViewLookup.class,
                CensusJoins.PresenceLookup.class, Shadow.MergedViewLookup.class);
        assertEquals(List.of("no probe: " + Shadow.MergedViewLookup.class.getName()),
                rosterMismatch(population, probes()),
                "two implementations of one simple name, one probe: the second is unprobed");
        assertEquals(List.of(),
                rosterMismatch(List.of(MergedViewLookup.class, CensusJoins.PresenceLookup.class),
                        probes()),
                "control: the real population is probed exactly once");
    }

    /** A test-scope class sharing the production implementation's simple name (E12 control). */
    private static final class Shadow
    {

        private static final class MergedViewLookup implements JoinLookup
        {

            @Override
            public IDataValue lookupValue(IDataTable primaryTable, long row, String columnName,
                    boolean numericExpected)
            {
                return ScalarSemantics.computedMissing();
            }


            @Override
            public String getDatasetName()
            {
                return "SHADOW";
            }
        }
    }

    /**
     * ⭐ Sensitivity arm, PERMANENT rather than a one-off sabotage: the detector must recognise the
     * real implementation as compliant (a probe built on a column the fixture declares would never
     * enter the arm that reads the flag) and must classify an implementation that ignores the flag
     * as a violation.
     */
    @Test
    void theDetectorRedsOnAnImplementationIgnoringTheExpectation()
    {
        IDataTable primary = MockTable.of().col("USUBJID", "S1").name("AE").build();
        for (Map.Entry<String, Probe> e : probes().entrySet())
        {
            assertTrue(honoursTheRuleExpectation(e.getValue()),
                    "CONTROL FAILED: " + e.getKey() + " is a real production implementation and"
                            + " must be recognised as HONOURING the expectation — if this fails the"
                            + " probe is not reaching the absent-column arm (wrong column name?)"
                            + " and the behavioural check above reports on a branch never taken");
        }
        assertFalse(
                honoursTheRuleExpectation(new Probe(new FlagIgnoringLookup(), primary, 0, true)),
                "CONTROL FAILED: an override that ignores numericExpected must be detected as NOT"
                        + " honouring the expectation. If this passes, the behavioural check is"
                        + " blind and the guard checks nothing.");
    }


    /**
     * The BEHAVIOURAL detector: for a column absent from the joined dataset, does this lookup
     * actually apply the RULE's expected default — {@code MissingValue.MIS} when the rule expects a
     * number, the present constant {@code ""} otherwise?
     *
     * <p>
     * ⚠ Both halves matter and for different reasons. Answering {@code MIS} for the numeric read is
     * dotted parity with an absent primary column; answering a PRESENT {@code ""} for the character
     * read is the D96a absent-vs-blank regression, where a computed {@code MIS} sorts below every
     * value under the D34 #5 order arm. An implementation that answers the same thing for both
     * flags has discarded the expectation, whichever thing it answers.
     * </p>
     */
    private static boolean honoursTheRuleExpectation(Probe p)
    {
        IDataValue numeric = p.lookup().lookupValue(p.primary(), p.row(), ABSENT_COLUMN, true);
        IDataValue character = p.lookup().lookupValue(p.primary(), p.row(), ABSENT_COLUMN, false);
        return numeric.isMissingOrInvalid() && MissingValue.MIS == numeric.getValue()
                && !character.isMissingOrInvalid() && "".equals(character.getValueAsString());
    }

    /**
     * The defect shape: {@code numericExpected} accepted and thrown away — the computed {@code MIS}
     * for both flags, which is what the retired interface default answered for an absent column.
     */
    private static final class FlagIgnoringLookup implements JoinLookup
    {

        @Override
        public IDataValue lookupValue(IDataTable primaryTable, long row, String columnName,
                boolean numericExpected)
        {
            return ScalarSemantics.computedMissing();
        }


        @Override
        public String getDatasetName()
        {
            return "CONTROL";
        }
    }
}
