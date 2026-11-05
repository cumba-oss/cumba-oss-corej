package net.cumba.corej.core.exec;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import net.cumba.corej.core.exec.CdashScenarioRoster.DomainScenarios;
import net.cumba.corej.core.exec.CdashScenarioRoster.FieldMatch;
import net.cumba.corej.core.exec.CdashScenarioRoster.Scenario;
import net.cumba.datatable.DataTableMeta;
import net.cumba.datatable.IDataTable;
import org.jspecify.annotations.Nullable;

/**
 * Where one dataset sits among its domain's CDASHIG scenarios ({@code PLAN-corej-engine-cdash-
 * scenarios} DS-Q2 (c), DS-D14): <b>declared first</b> — the table's
 * {@value #DECLARED_SCENARIO_KEY} metadata entry, which {@code --cdash-scenario} and a {@code .cdt}
 * {@code cdash_scenario=} attribute set — else <b>inferred</b> from its columns against the bound
 * roster's distinguishing sets ({@link CdashScenarioRoster}). Membership is three-state:
 * <ul>
 * <li>{@link Membership#IN} — declared in the scenario, or carrying every field of its non-empty
 * distinguishing set;</li>
 * <li>{@link Membership#NOT_IN} — declared in another scenario;</li>
 * <li>{@link Membership#UNKNOWN} — undeclared and not inferable (an empty distinguishing set, a
 * sparse export missing an optional distinguishing field, or no CDASH IG bound): a rule scoped to
 * the scenario SKIPs, it never runs on a guess.</li>
 * </ul>
 *
 * <p>
 * A placement is a pure function of the table and the run's roster, so a reader holding a
 * <em>different</em> table than the rule's own (a {@code Match_Datasets} filter, an aggregate over
 * another dataset) places that table, never the outer one; it is computed once per dataset by the
 * scope gate and once per library read that needs it, from immutable sets.
 * </p>
 */
public final class CdashPlacement
{

    /** The table-metadata key a declared scenario rides on: its exact name. */
    public static final String DECLARED_SCENARIO_KEY = "cdash_scenario";

    /** A dataset's membership in one scenario. */
    public enum Membership
    {
        /** Declared in it, or carrying its whole non-empty distinguishing set. */
        IN,
        /** Declared in another scenario. */
        NOT_IN,
        /** Neither declared nor inferable. */
        UNKNOWN
    }

    private final String domain;

    private final CdashScenarioRoster roster;

    private final @Nullable String declared;

    private final Set<String> upperColumns;

    private final List<Scenario> placed;

    private CdashPlacement(String aDomain, CdashScenarioRoster aRoster, @Nullable String aDeclared,
            Set<String> aUpperColumns)
    {
        domain = aDomain;
        roster = aRoster;
        declared = aDeclared;
        upperColumns = aUpperColumns;
        List<Scenario> in = new ArrayList<>();
        Optional<DomainScenarios> d = aRoster.domain(aDomain);
        if (d.isPresent())
        {
            for (Scenario s : d.get().scenarios())
            {
                if (membershipOf(s) == Membership.IN)
                {
                    in.add(s);
                }
            }
        }
        placed = List.copyOf(in);
    }


    /**
     * The placement of {@code aTable} in domain {@code aDomain}'s scenarios.
     *
     * @param aTable
     *            the dataset
     * @param aDomain
     *            its resolved CDISC domain code
     * @param aRoster
     *            the run's roster; {@link CdashScenarioRoster#NONE} when no CDASH IG is bound
     * @return the placement
     */
    public static CdashPlacement of(IDataTable aTable, String aDomain, CdashScenarioRoster aRoster)
    {
        DataTableMeta meta = aTable.getMetaData();
        Set<String> columns = HashSet.newHashSet(meta.getColumnCount());
        for (int i = 0; i < meta.getColumnCount(); i++)
        {
            columns.add(meta.getColumn(i).getName().toUpperCase(Locale.ROOT));
        }
        return new CdashPlacement(aDomain.strip().toUpperCase(Locale.ROOT), aRoster,
                declaredScenarioOf(aTable), Set.copyOf(columns));
    }


    /**
     * A placement with no columns and no declaration — every membership {@link Membership#UNKNOWN}
     * (the authoring universe, DS-D15, which judges standard datasets, not data).
     *
     * @param aDomain
     *            the domain code
     * @return the placement
     */
    public static CdashPlacement undeclared(String aDomain)
    {
        return new CdashPlacement(aDomain.strip().toUpperCase(Locale.ROOT),
                CdashScenarioRoster.NONE, null, Set.of());
    }


    /**
     * The scenario a table declares ({@value #DECLARED_SCENARIO_KEY}), stripped.
     *
     * @param aTable
     *            the dataset
     * @return the declared name, or {@code null} when none is declared
     */
    public static @Nullable String declaredScenarioOf(IDataTable aTable)
    {
        Object v = aTable.getMetaData().getMetaData(DECLARED_SCENARIO_KEY);
        if (v == null)
        {
            return null;
        }
        String s = v.toString().strip();
        return s.isEmpty() ? null : s;
    }


    /** The dataset's domain code, upper-cased. */
    public String domain()
    {
        return domain;
    }


    /** The roster the placement was judged against. */
    public CdashScenarioRoster roster()
    {
        return roster;
    }


    /** The declared scenario name, or {@code null} when the placement is inferred. */
    public @Nullable String declared()
    {
        return declared;
    }


    /**
     * The scenarios the dataset is {@link Membership#IN}, in roster order: one for a declaration
     * the roster has, any number for an inference (a DM carrying both birth-date forms is in both).
     *
     * @return the placed scenarios
     */
    public List<Scenario> placed()
    {
        return placed;
    }


    /**
     * The dataset's membership in {@code aScenario}.
     *
     * @param aScenario
     *            a scenario of the roster
     * @return the membership
     */
    public Membership membership(Scenario aScenario)
    {
        Objects.requireNonNull(aScenario, "scenario");
        return membershipOf(aScenario);
    }


    private Membership membershipOf(Scenario aScenario)
    {
        if (!roster.isBound() || !aScenario.domain().equals(domain))
        {
            return Membership.UNKNOWN;
        }
        if (declared != null)
        {
            return declared.equals(aScenario.name()) ? Membership.IN : Membership.NOT_IN;
        }
        if (aScenario.distinguishing().isEmpty())
        {
            return Membership.UNKNOWN;
        }
        for (FieldMatch f : aScenario.distinguishing())
        {
            if (!f.carriedBy(upperColumns))
            {
                return Membership.UNKNOWN;
            }
        }
        return Membership.IN;
    }


    /**
     * Why the dataset's membership in {@code aScenario} is {@link Membership#UNKNOWN}, for a SKIP
     * reason.
     *
     * @param aScenario
     *            a scenario whose membership is unknown
     * @return the reason
     */
    public String unknownReason(Scenario aScenario)
    {
        if (!roster.isBound())
        {
            return "the run binds no CDASHIG, so no scenario can be placed";
        }
        if (aScenario.distinguishing().isEmpty())
        {
            return "no column tells \"" + aScenario.name() + "\" apart from the other " + domain
                    + " scenarios of " + roster.igName() + ", so only a declared scenario"
                    + " (--cdash-scenario / cdash_scenario=) places a dataset in it";
        }
        List<String> missing = new ArrayList<>();
        for (FieldMatch f : aScenario.distinguishing())
        {
            if (!f.carriedBy(upperColumns))
            {
                missing.add(f.field());
            }
        }
        return "scenario not inferable: the dataset does not carry every field that tells \""
                + aScenario.name() + "\" apart (missing " + missing + "); declare it"
                + " (--cdash-scenario / cdash_scenario=)";
    }
}
