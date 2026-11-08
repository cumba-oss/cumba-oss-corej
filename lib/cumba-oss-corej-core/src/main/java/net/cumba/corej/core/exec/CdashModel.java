package net.cumba.corej.core.exec;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/**
 * G-513 ({@code PLAN-corej-engine-pack-l-gaps} P3, EP-D1 / EP-D2) — the CDASH Model a CDASHIG run
 * binds: per Model class ({@code Findings}, {@code Timing}, …) its field names in the Model's
 * order, as the metadata store holds them ({@code StoredClass.cdashModelFields}). The Model is the
 * one the bound IG product's {@code modelHref} names (CDASHIG 2.3 → CDASH Model 1.3), resolved by
 * the store's own IG → model link, never a table of versions and never a run option.
 *
 * <p>
 * Immutable, shared by every dataset of the run. {@link #NONE} is the answer of every provider that
 * binds no CDASH Model — every run that is not a CDASHIG run, and a CDASHIG run whose store lacks
 * the Model its IG names — and carries the reason the reads SKIP with.
 * </p>
 */
public final class CdashModel
{

    /** The answer of a provider that binds no CDASH IG at all. */
    public static final CdashModel NONE = new CdashModel(null, Map.of(),
            "the run binds no CDASH Model (only a CDASHIG run does)");

    private final @Nullable String name;

    /** Upper-cased class name → the class's field names, in the Model's order. */
    private final Map<String, List<String>> fieldsByClass;

    private final @Nullable String unavailableReason;

    private CdashModel(@Nullable String aName, Map<String, List<String>> aFieldsByClass,
            @Nullable String aUnavailableReason)
    {
        name = aName;
        fieldsByClass = aFieldsByClass;
        unavailableReason = aUnavailableReason;
    }


    /**
     * A bound Model.
     *
     * @param aName
     *            the Model as a reason names it ({@code CDASH Model 1-3})
     * @param aFieldsByClass
     *            class name → field names, in the Model's order (class names as stored)
     * @return the Model
     */
    public static CdashModel of(String aName, Map<String, List<String>> aFieldsByClass)
    {
        Map<String, List<String>> out = new LinkedHashMap<>();
        aFieldsByClass.forEach((k, v) -> out.put(k.strip().toUpperCase(Locale.ROOT),
                List.copyOf(new LinkedHashSet<>(v.stream().filter(Objects::nonNull)
                        .map(String::strip).filter(s -> !s.isEmpty()).toList()))));
        return new CdashModel(Objects.requireNonNull(aName, "name"), Map.copyOf(out), null);
    }


    /**
     * A CDASHIG run whose store does not serve the Model its IG names.
     *
     * @param aReason
     *            why, as the SKIP reason states it
     * @return the unbound Model
     */
    public static CdashModel unavailable(String aReason)
    {
        return new CdashModel(null, Map.of(), Objects.requireNonNull(aReason, "reason"));
    }


    /** Whether a Model is bound. */
    public boolean isBound()
    {
        return unavailableReason == null;
    }


    /**
     * Why no Model is bound.
     *
     * @return the reason; {@code null} for a bound Model
     */
    public @Nullable String unavailableReason()
    {
        return unavailableReason;
    }


    /** The bound Model as a reason names it; {@code "no CDASH Model"} when none. */
    public String name()
    {
        return name == null ? "no CDASH Model" : name;
    }


    /** Whether the Model holds the class (case-insensitive), with or without fields. */
    public boolean holdsClass(String aClass)
    {
        return fieldsByClass.containsKey(aClass.strip().toUpperCase(Locale.ROOT));
    }


    /**
     * The class's root variables: its fields named with the two-dash domain placeholder
     * ({@code --ORRES}), the dashes removed ({@code ORRES}), in the Model's order. A field named
     * without the placeholder ({@code STUDYID}, {@code VISDAT}) is no root.
     *
     * @param aClass
     *            the Model class
     * @return the roots; empty for a class with none or one the Model does not hold
     */
    public List<String> roots(String aClass)
    {
        List<String> out = new ArrayList<>();
        for (String f : fields(aClass))
        {
            if (f.startsWith("--") && f.length() > 2)
            {
                out.add(f.substring(2));
            }
        }
        return List.copyOf(out);
    }


    /**
     * The class's fields with the two-dash placeholder replaced by {@code aDomain} ({@code --STDAT}
     * → {@code AESTDAT}); fields named without it are kept as they are.
     *
     * @param aClass
     *            the Model class
     * @param aDomain
     *            the dataset's domain code
     * @return the fields; empty for a class with none or one the Model does not hold
     */
    public List<String> fieldsFor(String aClass, String aDomain)
    {
        Set<String> out = new LinkedHashSet<>();
        for (String f : fields(aClass))
        {
            out.add(f.startsWith("--") ? aDomain + f.substring(2) : f);
        }
        return List.copyOf(out);
    }


    private List<String> fields(String aClass)
    {
        return fieldsByClass.getOrDefault(aClass.strip().toUpperCase(Locale.ROOT), List.of());
    }
}
