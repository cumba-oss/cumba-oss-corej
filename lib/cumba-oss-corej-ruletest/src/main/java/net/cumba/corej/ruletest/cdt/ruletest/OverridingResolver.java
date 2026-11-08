package net.cumba.corej.ruletest.cdt.ruletest;

import java.util.AbstractSet;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import net.cumba.corej.core.exec.DatasetResolver;
import net.cumba.datatable.IDataTable;
import org.jspecify.annotations.Nullable;

/**
 * A {@link DatasetResolver.WithInventory} that layers a set of overrides plus a set of "dropped"
 * domain names on top of an underlying resolver. Used by {@code AbstractSdtmRuleTest} /
 * {@code AbstractAdamRuleTest} as the concrete return type of {@code resolverWith(...)} /
 * {@code resolverWithout(...)}.
 *
 * <p>
 * Unlike an anonymous lambda, this class exposes the overrides and dropped set so
 * {@link ScenarioCapture} can reconstruct the resolver state inside a captured scenario file.
 * </p>
 *
 * <p>
 * Lookup order:
 * </p>
 * <ol>
 * <li>If the domain name is in the dropped set → return {@code null}.</li>
 * <li>If the name is in overrides → return the override table.</li>
 * <li>Otherwise delegate to the underlying resolver.</li>
 * </ol>
 */
public final class OverridingResolver implements DatasetResolver.WithInventory
{

    private final DatasetResolver underlying;

    private final Map<String, IDataTable> overrides;

    private final Set<String> dropped;

    private OverridingResolver(DatasetResolver aUnderlying, Map<String, IDataTable> aOverrides,
            Set<String> aDropped)
    {
        this.underlying = aUnderlying;
        this.overrides = Collections.unmodifiableMap(new LinkedHashMap<>(aOverrides));
        this.dropped = Collections.unmodifiableSet(new LinkedHashSet<>(aDropped));
    }


    /**
     * Build a resolver with explicit overrides and no dropped names. Override keys are normalised
     * to upper case.
     */
    public static OverridingResolver overrides(DatasetResolver aUnderlying,
            Map<String, IDataTable> aOverrides)
    {
        Map<String, IDataTable> upper = new LinkedHashMap<>();
        if (aOverrides != null)
        {
            for (Map.Entry<String, IDataTable> e : aOverrides.entrySet())
            {
                if (e.getKey() != null)
                {
                    upper.put(e.getKey().toUpperCase(Locale.ROOT), e.getValue());
                }
            }
        }
        return new OverridingResolver(aUnderlying, upper, Set.of());
    }


    /**
     * Shorthand for a single-domain override.
     */
    public static OverridingResolver override(DatasetResolver aUnderlying, String aDomain,
            IDataTable aTable)
    {
        return overrides(aUnderlying, Map.of(aDomain.toUpperCase(Locale.ROOT), aTable));
    }


    /**
     * Build a resolver that hides the given names (returns {@code null} for them) while delegating
     * everything else to the underlying resolver.
     */
    public static OverridingResolver without(DatasetResolver aUnderlying, String... aDroppedDomains)
    {
        Set<String> set = new LinkedHashSet<>();
        for (String d : aDroppedDomains)
        {
            if (d != null)
            {
                set.add(d.toUpperCase(Locale.ROOT));
            }
        }
        return new OverridingResolver(aUnderlying, Map.of(), set);
    }


    public Map<String, IDataTable> getOverrides()
    {
        return overrides;
    }


    public Set<String> getDropped()
    {
        return dropped;
    }


    @Override
    public @Nullable IDataTable resolve(String aName)
    {
        if (aName == null)
        {
            return null;
        }
        String up = aName.toUpperCase(Locale.ROOT);
        if (dropped.contains(up))
        {
            return null;
        }
        IDataTable ov = overrides.get(up);
        if (ov != null)
        {
            return ov;
        }
        return underlying.resolve(aName);
    }


    /**
     * The underlying inventory plus the overrides, minus the dropped names — as an unmodifiable
     * <b>view</b>: {@code contains} asks the three parts directly and copies nothing (the engine
     * asks {@code availableDatasets().contains(name)} once per member of a walk,
     * {@code PLAN-oss-corej-cli-memory-thrash} MT-3, so a copy per call made a walk quadratic);
     * iteration and size read a fresh copy in the order the copy always had (underlying first, then
     * the overrides it does not list).
     */
    @Override
    public Set<String> availableDatasets()
    {
        return new AbstractSet<>()
        {

            @Override
            public boolean contains(Object o)
            {
                if (!(o instanceof String name) || dropped.contains(name))
                {
                    return false;
                }
                return overrides.containsKey(name)
                        || (underlying instanceof DatasetResolver.WithInventory wi
                                && wi.availableDatasets().contains(name));
            }


            @Override
            public Iterator<String> iterator()
            {
                return listed().iterator();
            }


            @Override
            public int size()
            {
                return listed().size();
            }
        };
    }


    /** The listed names, copied: underlying first, then the overrides, minus the dropped. */
    private Set<String> listed()
    {
        Set<String> base;
        if (underlying instanceof DatasetResolver.WithInventory wi)
        {
            base = new LinkedHashSet<>(wi.availableDatasets());
        }
        else
        {
            base = new LinkedHashSet<>();
        }
        base.addAll(overrides.keySet());
        base.removeAll(dropped);
        return Collections.unmodifiableSet(base);
    }


    /**
     * {@code PLAN-bugfix-engine-leftovers} EB2: the underlying inventory's Define declares the
     * member's domain — a decorator delegates it (a dropped member is not in the inventory, so
     * nothing asks for it).
     */
    @Override
    public @Nullable String declaredDomainOf(String aMemberName)
    {
        return underlying instanceof DatasetResolver.WithInventory wi
                ? wi.declaredDomainOf(aMemberName)
                : null;
    }
}
