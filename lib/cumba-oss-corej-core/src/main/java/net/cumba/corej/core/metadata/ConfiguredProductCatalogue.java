package net.cumba.corej.core.metadata;

import java.nio.file.Path;
import java.util.Set;
import net.cumba.cdisc.metadata.store.MetadataProductCatalogue;
import net.cumba.cdisc.metadata.store.MetadataStoreLocation;
import org.jspecify.annotations.Nullable;

/**
 * The product catalogue of the store the engine run is configured to read: the run's location rule
 * ({@link MetadataStoreLocation#resolveConfiguredFile(String)}: explicit, then
 * {@code CDISC_METADATA_STORE}, then {@code cdisc.metadata.store}) over
 * {@link MetadataProductCatalogue#open(Path)}. The catalogue itself lives with the store in
 * {@code cumba-cdisc-metadata-store}; only this resolution step is the engine's
 * (PLAN-metadata-store-split D4). Deliberately unmemoised, like the catalogue: a re-seeded store is
 * picked up on the next call.
 */
public final class ConfiguredProductCatalogue
{

    private ConfiguredProductCatalogue()
    {
    }


    /**
     * The catalogue of the ambiently configured store, i.e. {@link #configuredFrom(String)
     * configuredFrom(null)}.
     *
     * @return the configured catalogue (possibly empty)
     */
    public static MetadataProductCatalogue configured()
    {
        return configuredFrom(null);
    }


    /**
     * The catalogue for the current configuration, with an explicit store file taking precedence
     * over the ambient one: a surface that lets the user <em>name</em> a store must not have that
     * choice outranked by an ambient {@code CDISC_METADATA_STORE} (F2). Empty when nothing resolves
     * or the store cannot be read.
     *
     * @param aExplicitStore
     *            the caller's explicitly named store file (a dialog field, a CLI flag);
     *            {@code null}/blank resolves the ambient configuration
     * @return the configured catalogue (possibly empty)
     */
    public static MetadataProductCatalogue configuredFrom(@Nullable String aExplicitStore)
    {
        Path store = MetadataStoreLocation.resolveConfiguredFile(aExplicitStore);
        return store == null ? MetadataProductCatalogue.of(Set.of())
                : MetadataProductCatalogue.open(store);
    }
}
