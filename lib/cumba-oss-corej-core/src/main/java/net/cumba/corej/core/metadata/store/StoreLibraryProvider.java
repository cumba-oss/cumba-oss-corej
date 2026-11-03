package net.cumba.corej.core.metadata.store;

import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentSkipListSet;
import net.cumba.cdisc.metadata.store.BaseIgView;
import net.cumba.cdisc.metadata.store.MetadataProductKeys;
import net.cumba.cdisc.metadata.store.MetadataStore;
import net.cumba.cdisc.metadata.store.standards.StoreCatalogue;
import net.cumba.cdisc.metadata.store.standards.StoreLabels;
import net.cumba.corej.define.conformance.library.LibraryProvider;

/**
 * A {@link LibraryProvider} over the unified metadata store's IG and model products
 * (PLAN-define-ct-evaluation §4.4) — the one library binding on every surface (T1-7, T1-8): no API
 * key, no network, the same store the dataset run reads. The lookups are the store's API
 * ({@link StoreLabels}, {@link StoreCatalogue#publishedStandardVersions}, PLAN-metadata-store-split
 * P4); this adapter keeps the library interface and the run's record of the products asked for and
 * not held ({@link #missedProducts}).
 *
 * <p>
 * <b>Coverage (D-10):</b> the SDTMIG/SENDIG families and their variants only, as the API provider
 * it replaced; an ADaM (or any other) standard answers empty and is NOT recorded as a miss. <b>Keys
 * (D-11):</b> the document's standard name is folded hyphen-insensitively ({@code SDTMIG},
 * {@code SDTM-IG}) and a variant maps to its real catalogue key — {@code SDTMIG-MD 1.1} →
 * {@code standards/sdtmig/md-1-1}, {@code SENDIG-AR 1.0} → {@code standards/sendig/ar-1-0},
 * likewise {@code -AP}, {@code -DART}, {@code -GENETOX}. <b>Multi-codelist variables (D-12):</b>
 * {@link #variableCodelistCCodes} answers the whole {@code codelistIds} list;
 * {@link #variableCodelistCCode} its head. <b>Published versions (D-13):</b> from the store's
 * product catalogue, as of the seed. <b>Misses (D-14):</b> a product the store does not hold
 * answers empty AND is recorded, so the run's library-basis line can name it — the store
 * counterpart of the API provider's degraded-lookup list. <b>Base-IG view</b>
 * ({@code PLAN-bugfix-engine-define} SV): a SENDIG-AR / SENDIG-DART product is read through
 * {@link BaseIgView#productOf}, so the SENDIG domains the document does not print ({@code LB} on an
 * AR define) are answered from the base SENDIG it names, exactly as the data side reads them; a
 * base the store lacks is a recorded miss (D-14) and the product answers as stored.
 * </p>
 */
public final class StoreLibraryProvider implements LibraryProvider
{

    private final StoreCatalogue catalogue;

    private final StoreLabels labels;

    /** Store keys asked for and not held — sorted, for a deterministic basis line (D-14). */
    private final Set<String> missed = new ConcurrentSkipListSet<>();

    private StoreLibraryProvider(MetadataStore aStore)
    {
        catalogue = new StoreCatalogue(aStore);
        labels = catalogue.labels(missed::add);
    }


    /** A provider over an open store. */
    public static StoreLibraryProvider over(MetadataStore aStore)
    {
        return new StoreLibraryProvider(aStore);
    }


    @Override
    public Optional<String> datasetLabel(String aStandardName, String aStandardVersion,
            String aDatasetName)
    {
        return labels.datasetLabel(aStandardName, aStandardVersion, aDatasetName);
    }


    @Override
    public Optional<String> variableLabel(String aStandardName, String aStandardVersion,
            String aDatasetName, String aVariableName)
    {
        return labels.variableLabel(aStandardName, aStandardVersion, aDatasetName, aVariableName);
    }


    @Override
    public Optional<String> variableCodelistCCode(String aStandardName, String aStandardVersion,
            String aDatasetName, String aVariableName)
    {
        List<String> all = variableCodelistCCodes(aStandardName, aStandardVersion, aDatasetName,
                aVariableName);
        return all.isEmpty() ? Optional.empty() : Optional.of(all.get(0));
    }


    @Override
    public List<String> variableCodelistCCodes(String aStandardName, String aStandardVersion,
            String aDatasetName, String aVariableName)
    {
        return labels.variableCodelistCCodes(aStandardName, aStandardVersion, aDatasetName,
                aVariableName);
    }


    @Override
    public Optional<String> variableCoreDesignation(String aStandardName, String aStandardVersion,
            String aDatasetName, String aVariableName)
    {
        return labels.variableCoreDesignation(aStandardName, aStandardVersion, aDatasetName,
                aVariableName);
    }


    @Override
    public Optional<String> variableDescription(String aStandardName, String aStandardVersion,
            String aDatasetName, String aVariableName)
    {
        return labels.variableDescription(aStandardName, aStandardVersion, aDatasetName,
                aVariableName);
    }


    @Override
    public Optional<String> qualifierVariableLabel(String aStandardName, String aStandardVersion,
            String aFragment)
    {
        return labels.qualifierVariableLabel(aStandardName, aStandardVersion, aFragment);
    }


    @Override
    public List<String> publishedStandardVersions(String aStandardName)
    {
        return catalogue.publishedStandardVersions(aStandardName);
    }


    /**
     * The store keys asked for and not held, sorted — for the run's library-basis line (D-14).
     * Meaningful after the engine ran; empty before.
     */
    public List<String> missedProducts()
    {
        return List.copyOf(missed);
    }


    /**
     * The catalogue key for an IG standard the document names, or empty for a standard outside the
     * SDTM/SEND families (D-10) — {@link MetadataProductKeys#igStoreKey}, the one D-11 grammar the
     * rule editor shares. Package-private for the key-grammar test (D-11).
     */
    static Optional<String> igKey(String aStandardName, String aStandardVersion)
    {
        return MetadataProductKeys.igStoreKey(aStandardName, aStandardVersion);
    }
}
