package net.cumba.corej.core.metadata.store;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentSkipListSet;
import net.cumba.cdisc.metadata.store.BaseIgView;
import net.cumba.cdisc.metadata.store.MetadataProductKeys;
import net.cumba.cdisc.metadata.store.MetadataStore;
import net.cumba.cdisc.metadata.store.StoredClass;
import net.cumba.cdisc.metadata.store.StoredDataset;
import net.cumba.cdisc.metadata.store.StoredProduct;
import net.cumba.cdisc.metadata.store.StoredVariable;
import net.cumba.cdisc.metadata.store.standards.UsageRestrictions;
import net.cumba.corej.define.conformance.library.LibraryProvider;
import org.jspecify.annotations.Nullable;

/**
 * A {@link LibraryProvider} over the unified metadata store's IG and model products
 * (PLAN-define-ct-evaluation §4.4) — the one library binding on every surface (T1-7, T1-8): no API
 * key, no network, the same store the dataset run reads.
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

    private static final String STANDARDS = "standards/";

    private static final String MODELS = "models/";

    private static final String MDR = "/mdr/";

    /** The domain an Event/Intervention qualifier fragment is borrowed into (FATESTCD). */
    private static final String FA_DOMAIN = "FA";

    /** The normalised observation class the model walk passes for the FA domain. */
    private static final String FA_CLASS = "FINDINGS ABOUT";

    private final MetadataStore store;

    private final Map<String, Optional<StoredProduct>> products = new ConcurrentHashMap<>();

    /** Store keys asked for and not held — sorted, for a deterministic basis line (D-14). */
    private final Set<String> missed = new ConcurrentSkipListSet<>();

    private StoreLibraryProvider(MetadataStore aStore)
    {
        store = aStore;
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
        return igProduct(aStandardName, aStandardVersion).flatMap(p -> dataset(p, aDatasetName))
                .map(StoredDataset::label);
    }


    @Override
    public Optional<String> variableLabel(String aStandardName, String aStandardVersion,
            String aDatasetName, String aVariableName)
    {
        return variable(aStandardName, aStandardVersion, aDatasetName, aVariableName)
                .map(StoredVariable::label);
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
        List<String> ids = variable(aStandardName, aStandardVersion, aDatasetName, aVariableName)
                .map(StoredVariable::codelistIds).orElse(null);
        return ids == null ? List.of() : ids;
    }


    @Override
    public Optional<String> variableCoreDesignation(String aStandardName, String aStandardVersion,
            String aDatasetName, String aVariableName)
    {
        return variable(aStandardName, aStandardVersion, aDatasetName, aVariableName)
                .map(StoredVariable::core);
    }


    /**
     * The IG's CDISC Notes are the store's {@code description} — populated on every SENDIG 3.1.1
     * (675) and SDTMIG 3.3 (1 723) variable record, where {@code notes} is empty on all of them
     * (measured 2026-10-08, runbook W1b DT1 phase 0).
     */
    @Override
    public Optional<String> variableDescription(String aStandardName, String aStandardVersion,
            String aDatasetName, String aVariableName)
    {
        return variable(aStandardName, aStandardVersion, aDatasetName, aVariableName)
                .map(StoredVariable::description);
    }


    @Override
    public Optional<String> qualifierVariableLabel(String aStandardName, String aStandardVersion,
            String aFragment)
    {
        Optional<StoredProduct> model = igProduct(aStandardName, aStandardVersion)
                .map(StoredProduct::modelHref).flatMap(this::modelProduct);
        if (model.isEmpty())
        {
            return Optional.empty();
        }
        String wanted = "--" + aFragment;
        for (StoredClass clazz : model.get().classes())
        {
            String name = clazz.name();
            if (name == null
                    || !(name.equalsIgnoreCase("Events") || name.equalsIgnoreCase("Interventions")))
            {
                continue;
            }
            for (StoredVariable variable : clazz.classVariables())
            {
                if (wanted.equals(variable.name()) && variable.label() != null
                        && usableInFindingsAbout(variable))
                {
                    return Optional.of(variable.label());
                }
            }
        }
        return Optional.empty();
    }


    /**
     * Whether a qualifier root answers for an FA test code (review F8): the fragment is a FATESTCD
     * value, so the variable is judged as the model walk judges it for the FA domain, class
     * {@code FINDINGS ABOUT} ({@link UsageRestrictions#allowsDomain}). A root restricted to another
     * domain ({@code --METHOD} "EX domain only" in the SDTM 1.5–1.8 models after the errata,
     * {@code --EVDTYP} "MH domain only") is not a qualifier FA can borrow; a root without a
     * restriction, or with a study-type one, still is.
     */
    private static boolean usableInFindingsAbout(StoredVariable aVariable)
    {
        return aVariable.usageRestrictions() == null || UsageRestrictions
                .parse(aVariable.usageRestrictions()).allowsDomain(FA_DOMAIN, FA_CLASS);
    }


    @Override
    public List<String> publishedStandardVersions(String aStandardName)
    {
        MetadataProductKeys.IgFamily family = MetadataProductKeys.IgFamily.of(aStandardName);
        if (family == null)
        {
            return List.of();
        }
        String prefix = STANDARDS + family.family() + "/";
        List<String> versions = new ArrayList<>();
        for (String key : store.productCatalogue())
        {
            if (!key.startsWith(prefix))
            {
                continue;
            }
            String tail = key.substring(prefix.length());
            if (family.variant().isEmpty())
            {
                if (!tail.isEmpty() && Character.isDigit(tail.charAt(0)) && !tail.contains("/"))
                {
                    versions.add(tail.replace('-', '.'));
                }
            }
            else if (tail.startsWith(family.variant() + "-"))
            {
                versions.add(tail.substring(family.variant().length() + 1).replace('-', '.'));
            }
        }
        return List.copyOf(versions);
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


    private Optional<StoredProduct> igProduct(String aStandardName, String aStandardVersion)
    {
        return igKey(aStandardName, aStandardVersion).flatMap(this::product);
    }


    /** {@code /mdr/sdtm/2-0} → {@code models/sdtm/2-0}; empty for a null or foreign href. */
    private Optional<StoredProduct> modelProduct(@Nullable String aModelHref)
    {
        if (aModelHref == null || !aModelHref.startsWith(MDR))
        {
            return Optional.empty();
        }
        return product(MODELS + aModelHref.substring(MDR.length()).replaceAll("/+$", ""));
    }


    /**
     * The product under {@code aKey}, cached per key: an IG product composed with its base
     * ({@link BaseIgView#productOf} — {@code PLAN-bugfix-engine-define} SV, T1), a model as stored.
     * A product the store lacks is a miss (D-14); so is the base of an AR / DART product the store
     * lacks — the product then answers as stored, and the basis line names the base.
     */
    private Optional<StoredProduct> product(String aKey)
    {
        return products.computeIfAbsent(aKey, key ->
        {
            Optional<StoredProduct> held = aKey.startsWith(STANDARDS)
                    ? BaseIgView.productOf(store, key)
                    : store.product(key);
            if (held.isEmpty())
            {
                missed.add(key);
                return held;
            }
            String baseKey = BaseIgView.baseKeyFor(key);
            if (baseKey != null && store.product(baseKey).isEmpty())
            {
                missed.add(baseKey);
            }
            return held;
        });
    }


    private Optional<StoredVariable> variable(String aStandardName, String aStandardVersion,
            String aDatasetName, String aVariableName)
    {
        Optional<StoredDataset> dataset = igProduct(aStandardName, aStandardVersion)
                .flatMap(p -> dataset(p, aDatasetName));
        if (dataset.isEmpty())
        {
            return Optional.empty();
        }
        for (StoredVariable variable : dataset.get().variables())
        {
            if (aVariableName.equals(variable.name()))
            {
                return Optional.of(variable);
            }
        }
        return Optional.empty();
    }


    /** The IG's dataset by name: under a class first, then the product's top-level list. */
    private static Optional<StoredDataset> dataset(StoredProduct aProduct, String aDatasetName)
    {
        for (StoredClass clazz : aProduct.classes())
        {
            for (StoredDataset dataset : clazz.datasets())
            {
                if (aDatasetName.equals(dataset.name()))
                {
                    return Optional.of(dataset);
                }
            }
        }
        for (StoredDataset dataset : aProduct.datasets())
        {
            if (aDatasetName.equals(dataset.name()))
            {
                return Optional.of(dataset);
            }
        }
        return Optional.empty();
    }

}
