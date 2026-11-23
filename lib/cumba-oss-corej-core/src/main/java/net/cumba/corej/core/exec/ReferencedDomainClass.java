package net.cumba.corej.core.exec;

import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.cumba.corej.core.expr.eval.ComputedVector;
import net.cumba.corej.core.expr.eval.EvalRun;
import net.cumba.corej.core.expr.eval.ProviderNeed;
import net.cumba.corej.core.expr.eval.UnusableProviderAnswerException;
import net.cumba.corej.core.expr.eval.Vector;
import net.cumba.datatable.values.DataValueType;
import net.cumba.datatable.values.IDataValue;
import org.jspecify.annotations.Nullable;

/**
 * The registry function {@code referenced_domain_class(name)} — the CDISC-Library observation class
 * of the domain each record names, ported in wave 3 of {@code RUNBOOK-operations-to-functions}
 * ({@code PLAN-per-row-functions}) from the retired {@code REFERENCED_DOMAIN_CLASS} operation.
 * Backs {@code FDA-SD0095} / {@code PMDA-SD0095} and their {@code -A} splits (a SUPPQUAL
 * {@code RDOMAIN} must reference a general-observation-class domain).
 *
 * <p>
 * Per row it answers the class of the domain in the {@code name} column
 * ({@code MetadataProvider.getDatasetClass}), upper-cased so a Check compares against the canonical
 * tokens ({@code EVENTS}, {@code FINDINGS ABOUT}, …) whatever the provider tier's case, or
 * {@code ""} when the Library cannot classify the domain. A <b>missing</b> cell answers that cell,
 * identity kept (the runbook's missing hand-through) — the retired operation skipped the row and
 * the row read its grouped default {@code ""}; both fold alike in the corpus's
 * {@code $x not in [...] and RDOMAIN != "DM"} Checks ({@code FDA-SD0095-invalid_blank_rdomain}).
 * {@code name} is <b>required</b>: the operation's {@code RDOMAIN} default was an implicit read no
 * site relied on. An absent column is the absent-column constant (D4) — unreachable in the corpus,
 * where all four rules require {@code RDOMAIN} and SKIP on it first.
 * </p>
 *
 * <p>
 * ⭐ <b>Provider capability {@link ProviderNeed#LIBRARY}</b> — the runner's no-provider SKIP, the
 * forecast and the injected inline gate see it. The function never answers from a source the rule
 * does not claim: with no provider, with a Library that could not be consulted (Fix #369's
 * conditions 1 and 2) or with a degraded Library whose Define-XML fallback classified none of the
 * referenced domains (condition 3) it raises {@link UnusableProviderAnswerException}, which
 * {@code RuleRunner} turns into {@code SKIPPED} — the retired operation's library-not-available
 * SKIP, unchanged ({@code CodelistAttributes}' wave-0 precedent).
 * </p>
 *
 * <p>
 * <b>Associated Persons domain codes</b> ({@code PLAN-engine-gap-ap-referenced-domain-class}): on
 * SDTMIG 3.2 and later, an AP-- code ({@code APMH}: four characters, {@code AP} + the base domain,
 * SDTMIG-AP 1.0 section 2) the Library does not classify itself answers its base domain's class
 * ({@code EVENTS} for {@code APMH}) when that base is a general observation class domain,
 * Demographics or Comments — the domains an AP domain parallels (SDTMIG-AP 1.0 section 2.1). The
 * code's own class comes first ({@code APDM} keeps the Special-Purpose class the composed IG files
 * it under); the base is asked once, single level; any other base class, a base the Library cannot
 * classify, and any code that is no four-character AP-- code keep {@code ""}. The arm is off on
 * SDTMIG 3.1.x, SEND and every other known family ({@link #associatedPersonsInReach}), and on for a
 * standard or version the provider does not name (a Define-XML that names no standard); an
 * inherited class counts for Fix #369's condition 3.
 * </p>
 */
public final class ReferencedDomainClass
{

    /** The function name as authored. */
    public static final String NAME = "referenced_domain_class";

    /**
     * The general observation classes, upper-cased, as the store and the curated map spell them.
     */
    private static final Set<String> GENERAL_OBSERVATION_CLASSES = Set.of("EVENTS", "FINDINGS",
            "FINDINGS ABOUT", "INTERVENTIONS");

    /**
     * The first SDTMIG version SDTMIG-AP 1.0 applies to: 3.2 (SDTM 1.4; the store composes 3.2 –
     * 3.4).
     */
    private static final int FIRST_AP_MAJOR = 3;

    private static final int FIRST_AP_MINOR = 2;

    /**
     * A version's major and minor number, as a run ({@code 3-1-3}) or a Define-XML ({@code 3.2})
     * spells it.
     */
    private static final Pattern VERSION = Pattern
            .compile("(\\d{1,4})[-._](\\d{1,4})(?:[-._]\\d{1,4})*");

    private ReferencedDomainClass()
    {
    }


    /**
     * The {@code EvalFunction} body: {@code args} holds the bound {@code name} vector.
     *
     * @param run
     *            the evaluation run
     * @param args
     *            the bound argument vectors
     * @return the per-row class
     * @throws UnusableProviderAnswerException
     *             when the Library cannot answer
     */
    public static Vector evaluate(EvalRun run, List<Vector> args)
    {
        MetadataProvider provider = run.ctx().getLibraryProvider();
        if (provider == null)
        {
            throw new UnusableProviderAnswerException(NAME, ProviderNeed.Kind.LIBRARY,
                    "no CDISC Library provider");
        }
        if (provider.isLibraryUnavailable() && !LibraryAnswerability.libraryAnswerable(provider))
        {
            throw new UnusableProviderAnswerException(NAME, ProviderNeed.Kind.LIBRARY,
                    LibraryAnswerability.unavailableCause(provider));
        }
        Vector domain = args.get(0);
        int rowCount = run.rowCount();
        boolean apInReach = associatedPersonsInReach(provider.getStandard(), provider.getVersion());
        // One Library question per distinct domain, not per row — the retired operation's
        // computeIfAbsent, kept: a study's SUPP datasets name a handful of domains over many rows.
        Map<String, String> classes = new HashMap<>();
        for (int row = 0; row < rowCount; row++)
        {
            IDataValue cell = domain.value(row).cell();
            if (!cell.isMissingOrInvalid())
            {
                classes.computeIfAbsent(cell.getValueAsString(),
                        dom -> classOf(provider, dom, apInReach));
            }
        }
        if (provider.isLibraryUnavailable() && classes.values().stream().allMatch(String::isBlank))
        {
            // Fix #369 condition 3: the define fallback is engaged but classified nothing.
            throw new UnusableProviderAnswerException(NAME, ProviderNeed.Kind.LIBRARY,
                    "the Define-XML fallback could not classify any referenced domain");
        }
        return new ComputedVector(rowCount, DataValueType.STRING, row ->
        {
            IDataValue cell = domain.value(row).cell();
            return cell.isMissingOrInvalid() ? cell
                    : java.util.Objects.requireNonNullElse(classes.get(cell.getValueAsString()),
                            "");
        });
    }


    /**
     * The upper-cased class of one domain code: the Library's own answer; else, for an AP-- code in
     * reach, its base domain's when that base parallels an AP domain; else {@code ""}.
     */
    private static String classOf(MetadataProvider aProvider, String aDomain, boolean aApInReach)
    {
        String own = aProvider.getDatasetClass(aDomain, aDomain);
        if (own != null && !own.isBlank())
        {
            return own.toUpperCase(Locale.ROOT);
        }
        String base = aApInReach ? associatedPersonsBase(aDomain) : null;
        if (base == null)
        {
            return own != null ? own.toUpperCase(Locale.ROOT) : "";
        }
        // single level: the base is classified by the provider alone, never stripped again
        String inherited = aProvider.getDatasetClass(base, base);
        return inherited != null && parallelsAnApDomain(base, inherited)
                ? inherited.toUpperCase(Locale.ROOT)
                : "";
    }


    /**
     * Whether a base domain is one an AP domain parallels (SDTMIG-AP 1.0 section 2.1: the general
     * observation class domains, Demographics and Comments).
     */
    private static boolean parallelsAnApDomain(String aBase, String aClass)
    {
        return GENERAL_OBSERVATION_CLASSES.contains(aClass.strip().toUpperCase(Locale.ROOT))
                || "DM".equalsIgnoreCase(aBase) || "CO".equalsIgnoreCase(aBase);
    }


    /**
     * The base domain of an Associated Persons domain code: a four-character code starting with
     * {@code AP} (any case) is {@code AP} + its base (SDTMIG-AP 1.0 section 2: "AP domain codes are
     * therefore four characters long"), so {@code APMH} answers {@code MH}; any other code
     * ({@code APMH1}, {@code APX}, {@code APRELSUB}) answers {@code null}.
     *
     * @param aDomain
     *            the domain code as written
     * @return the base code as written, or {@code null}
     */
    static @Nullable String associatedPersonsBase(String aDomain)
    {
        return aDomain.length() == 4 && aDomain.regionMatches(true, 0, "AP", 0, 2)
                ? aDomain.substring(2)
                : null;
    }


    /**
     * Whether the AP-- arm runs for a provider's {@code (standard, version)}: SDTMIG-AP 1.0 applies
     * to SDTMIG 3.2 and later. Read through {@link TigLegs#familyOf} (a TIG leg as its family) and
     * by name prefix as the scenario resolver and {@code MergeStandard} dispatch: {@code send…},
     * {@code adam…} and {@code cdash…} are off; {@code sdtmig} (or a Define-XML's {@code SDTM-IG})
     * is on from version 3.2 ({@code 3-2} or {@code 3.2}) and off below; any other or unknown
     * standard, an unparseable version and a TIG SDTM leg (whose version names the TIG, not its
     * SDTMIG) are on — the arm is gated only where the standard is known to be out of reach.
     *
     * @param aStandard
     *            the provider's standard, may be {@code null}
     * @param aVersion
     *            its version, may be {@code null}
     * @return whether an AP-- code may inherit its base domain's class
     */
    static boolean associatedPersonsInReach(@Nullable String aStandard, @Nullable String aVersion)
    {
        String family = TigLegs.familyOf(aStandard, aVersion);
        if (family == null || family.isBlank())
        {
            return true;
        }
        String name = family.strip().toLowerCase(Locale.ROOT);
        if (name.startsWith("send") || name.startsWith("adam") || name.startsWith("cdash"))
        {
            return false;
        }
        boolean sdtmig = "sdtmig".equals(name) || "sdtm-ig".equals(name);
        if (!sdtmig || TigLegs.isTig(aStandard) || aVersion == null)
        {
            return true;
        }
        Matcher version = VERSION.matcher(aVersion.strip());
        if (!version.matches())
        {
            return true;
        }
        int major = Integer.parseInt(version.group(1));
        int minor = Integer.parseInt(version.group(2));
        return major > FIRST_AP_MAJOR || (major == FIRST_AP_MAJOR && minor >= FIRST_AP_MINOR);
    }

}
