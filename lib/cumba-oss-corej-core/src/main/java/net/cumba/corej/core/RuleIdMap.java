package net.cumba.corej.core;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import net.cumba.corej.core.model.Rule;
import net.cumba.corej.core.model.RuleIdMapRow;
import net.cumba.corej.core.model.Scope;
import org.jspecify.annotations.Nullable;

/**
 * The run's rule-id map: every removed rule id → the id it was merged into
 * ({@code PLAN-bugfix-corej-rule-per-domain-copies} 3.9, owner ruling R4: <i>"map them to the
 * surviving id"</i>). A selection naming a removed id is mapped to its survivor, never failed and
 * never silently ignored (MD-6, MD-7).
 *
 * <p>
 * <b>Where it comes from.</b> The corpus writes the map twice from one register: a
 * {@code ruleIdMap} key in every package with the rows whose survivor the package carries, and the
 * whole map in {@code packages.json}. {@link #forRun} takes the manifest's whole map when it has
 * one — a package row that is not exactly the manifest's row for its id fails the run — and the
 * union of the loaded packages' rows otherwise (a directory of loose packages), where two packages
 * disagreeing on one id fail the run.
 * </p>
 *
 * <p>
 * <b>Resolution is transitive</b>: a row is permanent, so a survivor merged again later chains
 * ({@code A → B}, {@code B → C} resolves {@code A} to {@code C}). A cycle fails the run: every id
 * on it would resolve to nothing.
 * </p>
 */
public final class RuleIdMap
{

    /** The map classes a row may carry — the register's {@code class} column. */
    public static final Set<String> MAP_CLASSES = Set.of("UNION", "GENERALISED", "ALIGN", "REWRITE",
            "VERSION-WIDENED");

    /** The map class of a merge that keeps the check as it was ({@link #chainClassOf}). */
    public static final String UNION = "UNION";

    /** The map of a run that loads no map row. */
    public static final RuleIdMap EMPTY = new RuleIdMap(Map.of());

    private final Map<String, RuleIdMapRow> rows;

    /** Removed id → its terminal survivor. */
    private final Map<String, String> terminal;

    /** Terminal survivor → every id that resolves to it, in id order. */
    private final Map<String, List<String>> formers;

    private RuleIdMap(Map<String, RuleIdMapRow> aRows)
    {
        // ordered by id: the manifest's copy iterates in no fixed order, and the announcements and
        // errors must not depend on the JVM
        rows = Collections.unmodifiableMap(new java.util.TreeMap<>(aRows));
        Map<String, String> term = new LinkedHashMap<>();
        Map<String, List<String>> back = new LinkedHashMap<>();
        for (String old : rows.keySet())
        {
            String end = follow(old);
            term.put(old, end);
            back.computeIfAbsent(end, _ -> new ArrayList<>()).add(old);
        }
        terminal = Collections.unmodifiableMap(term);
        Map<String, List<String>> frozen = new LinkedHashMap<>();
        back.forEach((k, v) -> frozen.put(k, List.copyOf(v)));
        formers = Collections.unmodifiableMap(frozen);
    }


    /**
     * A map over {@code aRows}, checked: every row well formed ({@link #rowProblem}) and no chain a
     * cycle.
     *
     * @param aRows
     *            removed id → its row
     * @return the map
     * @throws IOException
     *             naming the first malformed row or a cycle
     */
    public static RuleIdMap of(Map<String, RuleIdMapRow> aRows) throws IOException
    {
        if (aRows.isEmpty())
        {
            return EMPTY;
        }
        for (Map.Entry<String, RuleIdMapRow> e : new java.util.TreeMap<>(aRows).entrySet())
        {
            String problem = rowProblem(e.getKey(), e.getValue());
            if (problem != null)
            {
                throw new IOException("malformed ruleIdMap row: " + problem);
            }
        }
        for (String start : new java.util.TreeSet<>(aRows.keySet()))
        {
            Set<String> seen = new LinkedHashSet<>();
            String at = start;
            while (at != null && aRows.containsKey(at))
            {
                if (!seen.add(at))
                {
                    throw new IOException("the ruleIdMap chains " + String.join(" -> ", seen)
                            + " -> " + at + " — a cycle maps every id on it to no rule");
                }
                at = Objects.requireNonNull(aRows.get(at)).getSurvivor();
            }
        }
        return new RuleIdMap(aRows);
    }


    /**
     * The run's map ({@code PLAN-bugfix-corej-rule-per-domain-copies} 5.5): the manifest's whole
     * map when it carries one, else the union of the packages' rows.
     *
     * @param aManifestRows
     *            the {@code packages.json} map, empty when the manifest carries none or there is no
     *            manifest
     * @param aPackageRows
     *            each loaded package's rows, by package (a name for the message → its rows), in
     *            load order
     * @return the map
     * @throws IOException
     *             when a package row disagrees with the manifest (or, without a manifest map, with
     *             another package), when a row is malformed, or on a cycle
     */
    public static RuleIdMap forRun(Map<String, RuleIdMapRow> aManifestRows,
            Map<String, Map<String, RuleIdMapRow>> aPackageRows)
        throws IOException
    {
        Map<String, RuleIdMapRow> whole = new LinkedHashMap<>(
                new java.util.TreeMap<>(aManifestRows));
        Map<String, String> sourceOf = new LinkedHashMap<>();
        aManifestRows.keySet().forEach(k -> sourceOf.put(k, RulePackageManifest.FILE_NAME));
        boolean manifestIsWhole = !aManifestRows.isEmpty();
        for (Map.Entry<String, Map<String, RuleIdMapRow>> pkg : aPackageRows.entrySet())
        {
            for (Map.Entry<String, RuleIdMapRow> row : pkg.getValue().entrySet())
            {
                RuleIdMapRow known = whole.get(row.getKey());
                if (known == null && manifestIsWhole)
                {
                    throw new IOException(
                            "the ruleIdMap of " + pkg.getKey() + " maps " + row.getKey()
                                    + ", which the ruleIdMap of " + RulePackageManifest.FILE_NAME
                                    + " does not — the package and the corpus manifest disagree");
                }
                if (known != null && !known.equals(row.getValue()))
                {
                    throw new IOException("the ruleIdMap of " + pkg.getKey() + " maps "
                            + row.getKey() + " otherwise than " + sourceOf.get(row.getKey())
                            + " does (" + describe(row.getValue()) + " vs " + describe(known)
                            + ") — one corpus maps an id one way");
                }
                if (known == null)
                {
                    whole.put(row.getKey(), row.getValue());
                    sourceOf.put(row.getKey(), pkg.getKey());
                }
            }
        }
        return of(whole);
    }


    /**
     * Why a row is malformed, or {@code null} when it is well formed: a {@code survivor} that is a
     * non-blank id other than the row's own, a {@code class} of {@link #MAP_CLASSES}, a
     * {@code scope}, and no key at any level that binds to nothing.
     *
     * @param aOldId
     *            the removed id the row is keyed by
     * @param aRow
     *            the row, {@code null} for a JSON null
     * @return the problem, naming the row, or {@code null}
     */
    public static @Nullable String rowProblem(String aOldId, @Nullable RuleIdMapRow aRow)
    {
        String at = "'" + aOldId + "'";
        if (aOldId.isBlank())
        {
            return "a row is keyed by a blank id";
        }
        if (aRow == null)
        {
            return at + " maps to null — a row is an object {survivor, class, scope}";
        }
        if (!aRow.getUnknownKeys().isEmpty())
        {
            return at + " carries the unknown key(s) " + aRow.getUnknownKeys()
                    + " — a row carries only "
                    + new java.util.TreeSet<>(BoundRuleKeys.RULE_ID_MAP_ROW);
        }
        String survivor = aRow.getSurvivor();
        if (survivor == null || survivor.isBlank())
        {
            return at + " names no survivor";
        }
        if (survivor.equals(aOldId))
        {
            return at + " maps to itself";
        }
        if (aRow.getMapClass() == null || !MAP_CLASSES.contains(aRow.getMapClass()))
        {
            return at + " has the class " + aRow.getMapClass() + ", not one of "
                    + new java.util.TreeSet<>(MAP_CLASSES);
        }
        Scope scope = aRow.getScope();
        if (scope == null)
        {
            return at + " carries no scope — the removed rule's own Scope";
        }
        // the rule loader's own unknown-key walker over a carrier holding only the Scope: every
        // Scope level, with the loader's wording
        Rule carrier = new Rule();
        carrier.setLoadKey(aOldId);
        carrier.setScope(scope);
        List<String> errors = RulePackageLoader.unknownKeyErrors(carrier);
        if (!errors.isEmpty())
        {
            return at + " scope: " + String.join("; ", errors);
        }
        return null;
    }


    /**
     * The terminal survivor of a removed id.
     *
     * @param aId
     *            a rule id
     * @return the id it resolves to through every chained row, or {@code null} when the map does
     *         not map it
     */
    public @Nullable String survivorOf(String aId)
    {
        return terminal.get(aId);
    }


    /**
     * Every removed id that resolves to {@code aSurvivor}, in id order.
     *
     * @param aSurvivor
     *            a surviving rule id
     * @return its former ids, empty when nothing was merged into it
     */
    public List<String> formersOf(String aSurvivor)
    {
        return formers.getOrDefault(aSurvivor, List.of());
    }


    /**
     * The map class of a removed id's whole chain to its terminal survivor (RV-P51T2b L3): a chain
     * is {@code UNION} only when every hop is, else the class of its first hop that is not — from
     * the removed id towards the survivor. A rating made under {@code A} for {@code A → B} (UNION)
     * then {@code B → C} (GENERALISED) is judged against the check {@code C} now runs, which is not
     * the check {@code A} ran (MD-10).
     *
     * @param aId
     *            a removed id
     * @return the chain's class, or {@code null} when the map does not map the id
     */
    public @Nullable String chainClassOf(String aId)
    {
        RuleIdMapRow row = rows.get(aId);
        if (row == null)
        {
            return null;
        }
        while (row != null)
        {
            if (!UNION.equals(row.getMapClass()))
            {
                return row.getMapClass();
            }
            row = rows.get(row.getSurvivor());
        }
        return UNION;
    }


    /**
     * The row a removed id is keyed by (its direct survivor, not the terminal one).
     *
     * @param aId
     *            a removed id
     * @return its row, or {@code null}
     */
    public @Nullable RuleIdMapRow rowOf(String aId)
    {
        return rows.get(aId);
    }


    /**
     * Every row, removed id → row, in id order.
     *
     * @return an unmodifiable view
     */
    public Map<String, RuleIdMapRow> rows()
    {
        return rows;
    }


    /**
     * Whether the map has no row.
     *
     * @return {@code true} for a run that loaded no map row
     */
    public boolean isEmpty()
    {
        return rows.isEmpty();
    }


    /**
     * A one-line rendering of what a removed id covered, for the run's announcements:
     * {@code Domains CL}, {@code Classes FINDINGS except Domains TF}.
     *
     * @param aRow
     *            a well-formed row
     * @return its scope, readable
     */
    public static String scopeText(RuleIdMapRow aRow)
    {
        Scope s = aRow.getScope();
        if (s == null)
        {
            return "?";
        }
        List<String> in = new ArrayList<>();
        List<String> out = new ArrayList<>();
        axis("Classes", s.getClasses() == null ? null : s.getClasses().getInclude(),
                s.getClasses() == null ? null : s.getClasses().getExclude(), in, out);
        axis("Domains", s.getDomains() == null ? null : s.getDomains().getInclude(),
                s.getDomains() == null ? null : s.getDomains().getExclude(), in, out);
        axis("Datasets", s.getDatasets() == null ? null : s.getDatasets().getInclude(),
                s.getDatasets() == null ? null : s.getDatasets().getExclude(), in, out);
        axis("Data_Structures",
                s.getDataStructures() == null ? null : s.getDataStructures().getInclude(),
                s.getDataStructures() == null ? null : s.getDataStructures().getExclude(), in, out);
        axis("Subclasses", s.getSubclasses() == null ? null : s.getSubclasses().getInclude(),
                s.getSubclasses() == null ? null : s.getSubclasses().getExclude(), in, out);
        String text = in.isEmpty() ? "every dataset" : String.join("; ", in);
        return out.isEmpty() ? text : text + " except " + String.join("; ", out);
    }


    private static void axis(String aName, @Nullable List<String> aInclude,
            @Nullable List<String> aExclude, List<String> aIn, List<String> aOut)
    {
        if (aInclude != null && !aInclude.isEmpty())
        {
            aIn.add(aName + " " + String.join(", ", aInclude));
        }
        if (aExclude != null && !aExclude.isEmpty())
        {
            aOut.add(aName + " " + String.join(", ", aExclude));
        }
    }


    private String follow(String aOld)
    {
        String at = aOld;
        while (rows.containsKey(at))
        {
            at = Objects.requireNonNull(Objects.requireNonNull(rows.get(at)).getSurvivor());
        }
        return at;
    }


    private static String describe(RuleIdMapRow aRow)
    {
        return aRow.getSurvivor() + " / " + aRow.getMapClass() + " / " + scopeText(aRow);
    }
}
