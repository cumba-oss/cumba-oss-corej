package net.cumba.corej.ruletest.cdt.ruletest;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import lombok.CustomLog;
import net.cumba.cdisc.metadata.store.MetadataProductKeys;
import net.cumba.corej.core.exec.MetadataProvider;
import net.cumba.corej.core.metadata.store.StoreMetadataProviderFactory;
import net.cumba.corej.core.run.CompanionSdtmDefaults;
import org.jspecify.annotations.Nullable;

/**
 * Turns a declarative {@link LibraryRef} into a real {@link MetadataProvider} built from the
 * <b>unified metadata store</b> (cache plan P4 — the CDISC Library API path this resolver used
 * until then no longer exists), or signals that no library metadata is available.
 *
 * <p>
 * Two entry points. {@link #resolve(LibraryRef)} finds the store itself through
 * {@link StoreMetadataProviderFactory#resolveConfiguredFile} — empty when no
 * {@code CDISC_METADATA_STORE} (env) / {@code cdisc.metadata.store} (sysprop) names a store file —
 * and opens it per call. {@link #resolve(LibraryRef, StoreMetadataProviderFactory)} takes a store
 * the caller already holds and reads no ambient setting at all: the path for a caller that owns its
 * store (the rule corpus's suites seed one per JVM), so it never has to publish that store into the
 * global system property and never reopens it per scenario. Callers should treat
 * {@link Optional#empty()} as "skip this scenario", exactly as they did for the missing-API-key
 * gate this replaces.
 * </p>
 *
 * <p>
 * ⚠ A CT package the ref pins ({@code ct=}) but the store lacks does <b>not</b> empty the result:
 * the factory substitutes an empty package for the ref's own CT root (logged as a WARNING) and
 * drops a missing {@code sdtmct} fallback of an ADaM ref, so the rule runs against no terms of that
 * package. A caller for which that would be a vacuous pass checks
 * {@link StoreMetadataProviderFactory#presence} for each pinned id first.
 * </p>
 *
 * <p>
 * The provider is the pure product-derived library — the store factory builds over
 * {@code CdiscLibraryMetadataLibrary} with no study overlay, matching the old
 * {@code libraryAsStudy()} mode — so the verdict is judged against the real Library products (IG /
 * Model / pinned CT) plus the scenario's own declared columns and data.
 * </p>
 */
@CustomLog
public final class ScenarioLibraryResolver
{

    private ScenarioLibraryResolver()
    {
    }


    /**
     * Resolve {@code aRef} to a real provider, or {@link Optional#empty()} when no metadata store
     * is configured, it cannot be opened, or it lacks the referenced product. An unreadable store
     * is logged and treated as unavailable (the caller's skip gate), preserving the no-throw
     * contract of the {@code buildOrDegraded()} call this replaces — with ONE exception: an
     * OLD-FORMAT store THROWS (PLAN-define-ct-evaluation T1-10 a / S17). Under a stale store
     * "unavailable" would skip every {@code #library-ref} scenario and leave the corpus gate green
     * over a store nothing can read; a format bump is a stop, not a skip.
     *
     * @throws java.io.UncheckedIOException
     *             when the configured store is of another format version, naming the store and the
     *             re-seed
     */
    public static Optional<MetadataProvider> resolve(LibraryRef aRef)
    {
        Path file = StoreMetadataProviderFactory.resolveConfiguredFile(null);
        if (file == null)
        {
            return Optional.empty();
        }
        StoreMetadataProviderFactory factory;
        try
        {
            factory = StoreMetadataProviderFactory.open(file);
        }
        catch (net.cumba.cdisc.metadata.store.StoreFormatException e)
        {
            throw new java.io.UncheckedIOException("Configured metadata store " + file
                    + " cannot serve #library-ref scenarios: " + e.getMessage()
                    + " (an old-format store fails the scenario; it never skips it)", e);
        }
        catch (IOException e)
        {
            LOGGER.log(System.Logger.Level.WARNING,
                    "Configured metadata store {0} cannot be opened for a #library-ref scenario "
                            + "({1}); the scenario will be skipped.",
                    file, e.getMessage());
            return Optional.empty();
        }
        return resolve(aRef, factory);
    }


    /**
     * Resolve {@code aRef} against a store the caller has already opened. Reads no environment
     * variable and no system property, and neither opens nor closes the store — the caller owns it,
     * so one factory can serve every scenario of a run.
     *
     * @param aRef
     *            the scenario's {@code #library-ref}
     * @param aFactory
     *            a factory over the store to resolve against
     * @return the provider, or {@link Optional#empty()} when the store lacks the referenced product
     *         (IG, or a declared ADaM product). A pinned CT package the store lacks is NOT a reason
     *         for empty — see the class javadoc.
     */
    public static Optional<MetadataProvider> resolve(LibraryRef aRef,
            StoreMetadataProviderFactory aFactory)
    {
        return resolve(aRef, aFactory, null);
    }


    /**
     * As {@link #resolve(LibraryRef, StoreMetadataProviderFactory)}, with the host's
     * packaging-declared companion products ({@code PLAN-corej-engine-followups-0e} D11): an ADaM
     * ref's declared product list is its own product, then the scenario's extra products
     * ({@code product=}, {@code PLAN-feature-cdt-multi-product-library-ref} MP-Q2), then the
     * package's companions (R7's order) — {@code [primary] + [products] + [host companions]} — the
     * provider is built over it, and the first SDTM-family companion is wrapped in through the same
     * {@code CompanionSdtmDefaults.wrap} a validation run uses — so a scenario sees
     * {@code standard_domains} and the carried-over variable lookup
     * ({@code getPublishedVariablesByName}, R11) exactly as its package does in production. A ref
     * with {@code companion=none}, or a host without packaging data ({@code null}), stays on the
     * bare product — the R10 no-companion SKIP path. A companion the store lacks is logged and not
     * wrapped, as in production; it never empties the result.
     *
     * @param aRef
     *            the scenario's {@code #library-ref}
     * @param aFactory
     *            a factory over the store to resolve against
     * @param aCompanions
     *            the host's companion products, or {@code null}
     * @return the provider, or {@link Optional#empty()} when the store lacks the referenced product
     */
    public static Optional<MetadataProvider> resolve(LibraryRef aRef,
            StoreMetadataProviderFactory aFactory, @Nullable CompanionProducts aCompanions)
    {
        // PLAN-engine-tig-standard-runs X-25 / X-42: a TIG ref dispatches by its leg's family
        // (TigLegs) to the arm a validation run of that leg takes, with the leg-qualified version
        // <v>/<leg> every TIG provider is built with; any other ref by its own standard.
        String standard = aRef.family();
        String version = aRef.effectiveVersion();
        if (standard.startsWith("adam"))
        {
            // The declared product an omitted --metadata-products implies for this pair, then the
            // scenario's extra products (product=, MP-Q2), then the package's companions as R7
            // appends them (D11) — for a TIG ADaM leg the companion the TIG-ADAM package declares.
            List<String> declared = new ArrayList<>();
            declared.add(MetadataProductKeys.standardsKey(aRef.getStandard(), version));
            for (String product : aRef.getProducts())
            {
                declared.add("standards/" + product);
            }
            List<String> companions = aCompanions == null || aRef.declinesCompanion() ? List.of()
                    : aCompanions.companionKeys(aRef.packageStandard(), aRef.getVersion());
            declared.addAll(companions);
            Optional<MetadataProvider> adam = aFactory.forAdam(aRef.getStandard(), version,
                    declared, ctIdsWithPrefix(aRef.getCtPackages(), "adamct"),
                    ctIdsWithPrefix(aRef.getCtPackages(), "sdtmct"));
            if (companions.isEmpty())
            {
                // J-a fold R3 LOW: no companion to wrap (the host has no packaging data, or the
                // scenario declines one) — say so at INFO in the scenario's own words rather than
                // let the wrap log the CLI's "declare one via --metadata-products" WARNING
                LOGGER.log(System.Logger.Level.INFO,
                        "#library-ref {0} {1}: no companion SDTM product ({2}); standard_domains "
                                + "rules SKIP",
                        aRef.getStandard(), version,
                        aCompanions == null ? "the host has no packaging data"
                                : aRef.declinesCompanion() ? "the scenario declines it"
                                        : "the package declares none");
                return adam;
            }
            return adam.map(base -> CompanionSdtmDefaults.wrap(base, declared, c -> aFactory
                    .forSdtm(c.loaderStandard(), c.loaderVersion(), List.of()).orElse(null)));
        }
        if (standard.startsWith("cdash"))
        {
            // PLAN-corej-engine-cdash-metadata C-12 (CE-D7): a CDASH IG is served from the
            // store's CDASH view, as a validation run serves it (tryStoreProvider's CDASH branch)
            // — never through forSdtm, whose binding refuses a non-SDTM-family key (C-3b) and
            // before it served the CDASH product as if it were an SDTMIG (probe 9907-ref). The two
            // CT roots stay apart: cdashct then sdtmct, the codetables following the sdtmct head.
            return aFactory.forCdash(aRef.getStandard(), version,
                    ctIdsWithPrefix(aRef.getCtPackages(), "cdashct"),
                    ctIdsWithPrefix(aRef.getCtPackages(), "sdtmct"));
        }
        // SDTM family — a SEND-family ref's own CT root precedes the sdtmct fallback root,
        // mirroring StudyValidationService.tryStoreProvider.
        List<String> ctIds = new ArrayList<>();
        if (standard.startsWith("send"))
        {
            ctIds.addAll(ctIdsWithPrefix(aRef.getCtPackages(), "sendct"));
        }
        ctIds.addAll(ctIdsWithPrefix(aRef.getCtPackages(), "sdtmct"));
        return aFactory.forSdtm(aRef.getStandard(), version, ctIds);
    }


    /** Every id starting with {@code aPrefix}, newest first (CT ids end in an ISO date). */
    private static List<String> ctIdsWithPrefix(List<String> aIds, String aPrefix)
    {
        List<String> out = new ArrayList<>();
        for (String id : aIds)
        {
            if (id != null && id.startsWith(aPrefix))
            {
                out.add(id);
            }
        }
        out.sort(Comparator.reverseOrder());
        return out;
    }
}
