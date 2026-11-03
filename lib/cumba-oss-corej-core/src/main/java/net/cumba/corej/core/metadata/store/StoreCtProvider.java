package net.cumba.corej.core.metadata.store;

import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import net.cumba.cdisc.metadata.store.MetadataStore;
import net.cumba.cdisc.metadata.store.Presence;
import net.cumba.cdisc.metadata.store.standards.CtBinding;
import net.cumba.cdisc.metadata.store.standards.StoreCatalogue;
import net.cumba.corej.define.conformance.ct.CodelistClass;
import net.cumba.corej.define.conformance.ct.CtCodelist;
import net.cumba.corej.define.conformance.ct.CtProvider;

/**
 * A {@link CtProvider} over the unified metadata store's CT packages, merged in precedence order
 * (PLAN-define-ct-evaluation §4.1): the store's {@link CtBinding} — the FIRST package that holds a
 * c-code (or a name) wins, D-6 and D-15 applied there (PLAN-metadata-store-split P4) — adapted to
 * the conformance module's CT types. Each bound codelist becomes one {@link CtCodelist}, shared by
 * its c-code and name entries, and the QRS class of each c-code winner is read once from its
 * preferred term ({@link CodelistClass#of}).
 *
 * <p>
 * Perf: only the SELECTED packages are materialised, once per define run — one {@code sdtmct}
 * package is ~1 100 codelists, a few MB of {@code String} maps; no boxed-primitive structures.
 * </p>
 */
public final class StoreCtProvider implements CtProvider
{

    private final Map<String, CtCodelist> byCCode;

    private final Map<String, CtCodelist> byName;

    /**
     * The QRS class of each c-code WINNER (PLAN-stopped-rule-engine-fixes SR3 / T8): an
     * {@link Optional} value because {@code Map.copyOf} rejects {@code null}, and a classless
     * winner records empty so a later package's classed loser of the same c-code cannot lend it a
     * class.
     */
    private final Map<String, Optional<CodelistClass>> classByCCode;

    private final List<String> packageIds;

    private StoreCtProvider(CtBinding aBinding)
    {
        IdentityHashMap<CtBinding.Codelist, CtCodelist> converted = new IdentityHashMap<>();
        Map<String, CtCodelist> cCodes = new HashMap<>();
        Map<String, Optional<CodelistClass>> classes = new HashMap<>();
        for (CtBinding.Codelist codelist : aBinding.codelists())
        {
            cCodes.put(codelist.conceptId(),
                    converted.computeIfAbsent(codelist, StoreCtProvider::toCtCodelist));
            classes.put(codelist.conceptId(), CodelistClass.of(codelist.preferredTerm()));
        }
        Map<String, CtCodelist> names = new HashMap<>();
        for (String name : aBinding.names())
        {
            CtBinding.Codelist codelist = aBinding.byName(name).orElseThrow();
            names.put(name, converted.computeIfAbsent(codelist, StoreCtProvider::toCtCodelist));
        }
        byCCode = Map.copyOf(cCodes);
        byName = Map.copyOf(names);
        classByCCode = Map.copyOf(classes);
        packageIds = aBinding.packageIds();
    }


    /**
     * Materialises the named packages from {@code aStore}.
     *
     * @param aStore
     *            the open store
     * @param aPackageIds
     *            the packages to bind, in precedence order; every id must be
     *            {@link Presence#PRESENT} — the caller checks (D3) and this method fails loudly on
     *            one that is not
     * @return the provider
     * @throws IllegalStateException
     *             if a package is not held after all
     */
    public static StoreCtProvider of(MetadataStore aStore, List<String> aPackageIds)
    {
        return new StoreCtProvider(new StoreCatalogue(aStore).ctBinding(aPackageIds));
    }


    private static CtCodelist toCtCodelist(CtBinding.Codelist aCodelist)
    {
        return new CtCodelist(aCodelist.conceptId(), aCodelist.extensible(), aCodelist.terms());
    }


    @Override
    public Optional<CtCodelist> codelistByCCode(String aCCode)
    {
        return Optional.ofNullable(byCCode.get(aCCode));
    }


    @Override
    public Optional<CtCodelist> codelistByName(String aName)
    {
        return Optional.ofNullable(byName.get(aName));
    }


    /** {@code true}: the store carries codelist names since format 3 (T1-3 b). */
    @Override
    public boolean hasNameLookup()
    {
        return true;
    }


    /**
     * The QRS class and role of the c-code's winning codelist, read from its NCI preferred term
     * (the store's {@code preferredTerm}); empty for a c-code the bound packages do not hold, or
     * whose winner is in no QRS class.
     */
    @Override
    public Optional<CodelistClass> codelistClass(String aCCode)
    {
        return classByCCode.getOrDefault(aCCode, Optional.empty());
    }


    /** The bound package ids, in precedence order (an immutable copy). */
    public List<String> packageIds()
    {
        return List.copyOf(packageIds);
    }


    /** How many distinct codelists (by c-code) the bound packages contribute. */
    public int codelistCount()
    {
        return byCCode.size();
    }
}
