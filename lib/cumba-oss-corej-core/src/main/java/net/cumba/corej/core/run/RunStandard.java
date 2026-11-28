package net.cumba.corej.core.run;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.cumba.cdisc.metadata.store.MetadataProductKeys;
import net.cumba.corej.core.model.StandardRef;
import org.jspecify.annotations.Nullable;

/**
 * What a run's selected rule packages say the run <em>is</em> — derived entirely from their
 * declared {@code primary} standards (Plan 2, R5/R7/R8), now that {@code --standard} /
 * {@code --version} / {@code --family} are gone.
 *
 * @param group
 *            the CDISC Library group the primaries share: {@code adam}, {@code sdtmig},
 *            {@code sendig}, {@code tig} or {@code cdashig}
 * @param standard
 *            the display standard for the report header, e.g. {@code sdtmig}, {@code adamig}
 * @param version
 *            the display version for the report header, e.g. {@code 3-4}, {@code dart-1-1}
 */
public record RunStandard(String group, String standard, String version)
{

    private static final String PREFIX = "standards/";

    /** The library group whose run binds one product for every dataset (G-615). */
    private static final String SDTM_GROUP = "sdtmig";

    /** The SEND library group, whose run binds one product too (owner SEND (a), 2026-11-28). */
    private static final String SEND_GROUP = "sendig";

    /**
     * A trailing version segment: digits, then any number of {@code -digits} groups. Used to split
     * an ADaM product id ({@code adamig-1-3} → {@code adamig} + {@code 1-3}, {@code adam-occds-1-1}
     * → {@code adam-occds} + {@code 1-1}).
     *
     * <p>
     * ⚠ This split is applied ONLY to the {@code adam} group, where the id is a single dashed
     * token. It is deliberately not a general key parser: {@code ProductKeyResolver} refuses to
     * parse keys for good reason, and every other group already carries its version as its own path
     * segment.
     * </p>
     */
    private static final Pattern ADAM_ID = Pattern.compile("^(.*?)-(\\d+(?:-\\d+)*)$");

    /**
     * Derives the run standard from the selected packages' declared primaries.
     *
     * @param declared
     *            every standard the selected packages declare
     * @return the derived run standard, or {@code null} when no primary is declared — the caller
     *         then has nothing to route on and must fail or degrade explicitly
     * @throws StudyValidationException
     *             when the declared primaries span more than one library group (R8), name one
     *             product line at two versions (R-3 / V3), name two SDTM product lines (G-615: a
     *             full SDTMIG beside a companion IG such as SDTMIG-MD), or name two SEND product
     *             lines (owner SEND (a): a base SENDIG beside a companion guide such as SENDIG-AR)
     */
    public static @Nullable RunStandard from(List<StandardRef> declared)
    {
        List<String> primaries = new ArrayList<>();
        for (StandardRef ref : declared)
        {
            if (ref.role() == StandardRef.Role.PRIMARY && !ref.id().isEmpty())
            {
                primaries.add(ref.id());
            }
        }
        if (primaries.isEmpty())
        {
            return null;
        }
        Set<String> groups = new LinkedHashSet<>();
        for (String id : primaries)
        {
            groups.add(groupOf(id));
        }
        if (groups.size() > 1)
        {
            // ⛔ R8 — "refined B": every primary must share one library group (two SEND guides
            // share `sendig` and are then held to one product line below); adamig-1-3 + sdtmig-3-4
            // as two primaries is refused, because routing, hasSdtmProduct() and the companion
            // decorator are all per-run — a mixed run would answer from the wrong provider on a
            // shared dataset.
            throw new StudyValidationException("The selected rule packages declare primary "
                    + "standards from more than one CDISC Library group " + groups + " (from "
                    + primaries + "). A run resolves ONE group; select packages that "
                    + "share one, or run them separately.");
        }
        checkOneVersionPerProductLine(primaries);
        checkOneSdtmProductLine(primaries);
        checkOneSendProductLine(primaries);
        return of(primaries.get(0));
    }


    /**
     * <b>SEND (a), owner ruling 2026-11-28</b> — refuses a {@code sendig} run whose primaries name
     * two different product lines: a base SENDIG ({@code sendig/3-1-1}) beside a companion guide
     * ({@code sendig/ar-1-0}, {@code dart-1-1}, {@code genetox-1-0}), or two companion guides. Two
     * packages of ONE line at one version (a publisher and a COREJ package of SENDIG 3.1.1) stay
     * legal; two versions of one line stay refused by {@link #checkOneVersionPerProductLine}
     * (ruling V3's version arm).
     *
     * <p>
     * ⛔ A SEND run binds ONE library product, the first named, and the store composes a companion
     * guide with ITS base SENDIG ({@code BaseIgView}) only when the companion is the bound product.
     * So the rules of the guide that is not bound read another guide's metadata, and the order the
     * packages were named decided which (measured, lane MD-W2: with {@code fda-sendig-3-1-1} first,
     * FDA-SD1300 SKIPPED on AC; with {@code fda-sendig-dart-1-1} first, the 3.1.1 rules read DART
     * 1.1's base SENDIG 3.1 and FDA-SE0057 fired on seven domains).
     * </p>
     *
     * <p>
     * ⚑ The product line is LEXICAL, the version's leading letters ({@link #alphaPrefix}, the SDTM
     * check's key): a bare version ({@code 3-1-1}) is a base SENDIG, a lettered one
     * ({@code ar-1-0}, {@code dart-1-1}, {@code genetox-1-0}) a companion guide. The engine looks
     * nothing up; the rule agrees with the store's own composition map
     * ({@code BaseIgView.baseKeyFor}), which the corpus test {@code SendCompanionRefusalStoreTest}
     * walks over the seeded store's whole SEND catalogue — every companion the store knows must be
     * refused beside its base. This supersedes only ruling V3's two-line legality ("sendig/3-1-1 +
     * sendig/dart-1-1 is legal"); V3's version arm stands ({@link #checkOneVersionPerProductLine}).
     * </p>
     */
    private static void checkOneSendProductLine(List<String> primaries)
    {
        if (!SEND_GROUP.equals(groupOf(primaries.get(0))))
        {
            return;
        }
        String firstId = primaries.get(0);
        String firstLine = alphaPrefix(of(firstId).version());
        for (String id : primaries)
        {
            if (!firstLine.equals(alphaPrefix(of(id).version())))
            {
                throw new StudyValidationException("The selected rule packages declare two "
                        + "different SEND products — '" + firstId + "' and '" + id + "': a base "
                        + "SENDIG beside a companion guide (such as SENDIG-AR, SENDIG-DART or "
                        + "SENDIG-GENETOX), or two companion guides. A SEND run binds ONE library "
                        + "product for every dataset, so the rules of the guide that is not bound "
                        + "would read another guide's metadata, and the result would depend on the "
                        + "order the packages were named. Validate them in separate "
                        + "runs: one run for '" + firstId + "', another for '" + id + "'.");
            }
        }
    }


    /**
     * <b>G-615, fix shape 2</b> (owner ruling MD-Q4 (a), 2026-11-28) — refuses an {@code sdtmig}
     * run whose primaries name two different product lines: a full SDTMIG ({@code sdtmig/3-4})
     * beside a companion IG ({@code sdtmig/md-1-1}, SDTMIG-MD), or two companion IGs.
     *
     * <p>
     * ⛔ An SDTM-kind run binds ONE library product for every dataset — the first SDTM product of
     * the effective list ({@code MetadataProductKeys.firstSdtmLoader}, one {@code forSdtm}
     * provider; there is no per-dataset companion as ADaM has). A companion IG's product describes
     * only its own datasets (SDTMIG-MD: DI, DO, DR, DT, DU, DE, DX), so before this check the
     * selection was accepted and the ORDER the packages were named decided which half of the run
     * read nothing: SDTMIG first, every MD rule read an empty class and core on DI (and a class
     * test fired falsely); MD first, every SDTMIG rule read nothing on DM and TS (probe 4, meta
     * {@code PLAN-corej-sdtm-companion-igs}). The refusal names the separate run.
     * </p>
     *
     * <p>
     * ⚑ The {@code sdtmig} group; the {@code sendig} group has its own refusal
     * ({@link #checkOneSendProductLine}, owner SEND (a)). TIG legs share one version. Two versions
     * of ONE line ({@code md-1-0} + {@code md-1-1}) are already refused by
     * {@link #checkOneVersionPerProductLine}, which runs first.
     * </p>
     */
    private static void checkOneSdtmProductLine(List<String> primaries)
    {
        if (!SDTM_GROUP.equals(groupOf(primaries.get(0))))
        {
            // one group per run (R8 above): a non-sdtmig run has nothing to check here
            return;
        }
        refuseTwoSdtmLines(primaries, "The selected rule packages declare");
    }


    /**
     * <b>G-615, fix shape 2, the metadata-product arm</b> (review RV-MD M2, confirmation look CL-MD
     * L-1 / L-2): the same refusal over the run's EFFECTIVE metadata products — the user's
     * {@code --metadata-products} / Metadata Products entries first, then the selected packages'
     * declared standards (R7). The SDTM provider binds the first of them that
     * {@code MetadataProductKeys.sdtmLoaderOf} accepts — an {@code sdtmig} or {@code sendig} key,
     * or a TIG {@code sdtm} / {@code send} leg — so exactly those keys are compared, by the
     * binder's own classifier. Without this {@code -rp corej-sdtmig-md-1-1 -mp sdtmig/3-4} bound
     * SDTMIG 3.4 for the MD rules (probe 4's "SDTMIG first" misread, silently), {@code -mp
     * sendig/3-1-1} bound a SENDIG, and a package declaring no standard took the fallback with no
     * check at all. Called for an {@code sdtmig} run (G-615) and a {@code sendig} run (owner SEND
     * (a): {@code -rp fda-sendig-3-1-1 -mp sendig/ar-1-0} is refused like the two packages); TIG
     * and CDASH runs are untouched.
     *
     * <p>
     * ⚑ Outside the check: an ADaM run. It binds ONE SDTM companion per run, the first SDTM-family
     * key of the effective list ({@code CompanionSdtmDefaults} through {@code firstSdtmLoader}) —
     * the same first-key-wins shape — but an ADaMIG-MD run may legitimately take SDTMIG-MD as that
     * companion, so {@code -mp sdtmig/md-1-1} beside an ADaMIG package is not refused here (a G-615
     * residual, CL-MD L-2 / RV-SEND L-3).
     * </p>
     *
     * @param productKeys
     *            the run's effective metadata products, in binding order
     * @param userProducts
     *            the run's own {@code --metadata-products} / Metadata Products entries, so the
     *            refusal can say which clashing product the user should remove
     * @throws StudyValidationException
     *             when two of the bindable SDTM-family keys name different product lines
     */
    public static void requireOneSdtmProductLine(List<String> productKeys,
            List<String> userProducts)
    {
        List<String> ids = new ArrayList<>();
        List<String> lines = new ArrayList<>();
        for (String key : productKeys)
        {
            MetadataProductKeys.SdtmLoader loader = key == null ? null
                    : MetadataProductKeys.sdtmLoaderOf(key);
            if (loader != null)
            {
                ids.add(key);
                lines.add(lineOf(loader));
            }
        }
        if (ids.isEmpty())
        {
            return;
        }
        for (int i = 0; i < ids.size(); i++)
        {
            if (!lines.get(0).equals(lines.get(i)))
            {
                throw new StudyValidationException(
                        metadataProductRefusal(ids.get(0), ids.get(i), userProducts));
            }
        }
    }


    /**
     * The product line of a bindable key: family plus the version's alphabetic prefix
     * ({@code sdtmig/}, {@code sdtmig/md}, {@code sendig/dart}); a TIG leg is its own line
     * ({@code tig/sdtm}, {@code tig/send}).
     */
    private static String lineOf(MetadataProductKeys.SdtmLoader loader)
    {
        String version = loader.version();
        if ("tig".equals(loader.standard()))
        {
            return "tig/" + version.substring(version.lastIndexOf('/') + 1);
        }
        return loader.standard() + "/" + alphaPrefix(version);
    }


    /** Whether {@code key} is one of the user's own Metadata Products entries (any spelling). */
    private static boolean isUserProduct(String key, List<String> userProducts)
    {
        for (String typed : userProducts)
        {
            if (typed != null && canonical(typed).equals(canonical(key)))
            {
                return true;
            }
        }
        return false;
    }


    private static String metadataProductRefusal(String firstId, String id,
            List<String> userProducts)
    {
        String separate = "separate runs: one run for '" + firstId + "', another for '" + id + "'.";
        String remedy = "Validate them in " + separate;
        if (isUserProduct(firstId, userProducts))
        {
            remedy = "'" + firstId
                    + "' comes from Metadata Products / --metadata-products: remove it "
                    + "there, or validate them in " + separate;
        }
        else if (isUserProduct(id, userProducts))
        {
            remedy = "'" + id + "' comes from Metadata Products / --metadata-products: remove it "
                    + "there, or validate them in " + separate;
        }
        return "The run's metadata products (Metadata Products / --metadata-products, then the "
                + "selected rule packages' declared standards) name two different SDTM-family "
                + "products — '" + firstId + "' and '" + id + "': a base implementation guide "
                + "beside a companion guide (such as SDTMIG-MD, SENDIG-AR, SENDIG-DART or "
                + "SENDIG-GENETOX), two companion guides, or two SDTM-family guides (an SDTMIG "
                + "beside a SENDIG or a TIG leg). An SDTM-family run binds ONE library product "
                + "for every dataset, so the rules of the product that is not bound would read "
                + "another product's metadata, or none, and the result would depend on the order "
                + "they were named. " + remedy;
    }


    /** The shared refusal: every id against the first, by product line (the version's prefix). */
    private static void refuseTwoSdtmLines(List<String> ids, String subject)
    {
        String firstId = ids.get(0);
        String firstLine = alphaPrefix(of(firstId).version());
        for (String id : ids)
        {
            if (!firstLine.equals(alphaPrefix(of(id).version())))
            {
                throw new StudyValidationException(subject
                        + " two different SDTM-family products — '" + firstId + "' and '" + id
                        + "': a full implementation guide beside a "
                        + "companion implementation guide (such as SDTMIG-MD), or two companion "
                        + "guides. An SDTM run binds ONE library product for every dataset, so the "
                        + "rules of one would read no metadata on the other's datasets, and which "
                        + "half went blind would depend on the order they were named. Validate them "
                        + "in separate runs: one run for '" + firstId + "', another for '" + id
                        + "'.");
            }
        }
    }


    /**
     * <b>R8, refined by review finding R-3 / ruling V3</b> — refuses two primaries that name the
     * SAME product line at DIFFERENT versions.
     *
     * <p>
     * ⛔ The group check alone is not enough. {@code -rp cdisc-adamig-1-1,cdisc-adamig-1-3} shares
     * the group {@code adam}, so it passed — and {@code from()} then returned
     * {@code of(primaries.get(0))}, letting the ORDER THE PACKAGES WERE TYPED decide the library
     * product silently: the report header named ADaMIG 1-1 while every ADaMIG 1.3 rule executed,
     * and reversing the two tokens flipped it. Before Phase 4, {@code -s}/{@code -v} made that an
     * explicit user choice, so declaration order could never decide it.
     * </p>
     *
     * <p>
     * ⚠⚠ <b>The key is the PRODUCT LINE, not {@code (group, standard)}.</b> {@link #of} gives
     * {@code sendig/3-1-1} and {@code sendig/dart-1-1} BOTH {@code standard = "sendig"}, so a
     * {@code (group, standard)} key would call them two versions of one standard. They are two
     * product lines: the line includes the version's alphabetic prefix ({@code dart-1-1} ⇒
     * {@code dart}, {@code 3-1-1} ⇒ {@code ""}), which separates a named product line from a bare
     * version. (Ruling V3 kept such a pair legal; since owner SEND (a), 2026-11-28, it is refused
     * by {@link #checkOneSendProductLine}, with its own reason. This version arm of V3 stands.)
     * </p>
     *
     * <p>
     * ⚑ TIG legs are unaffected: {@code tig/1-0/adam} and {@code tig/1-0/cdash} both derive version
     * {@code 1-0}, so they share a line at the SAME version and are not a conflict.
     * </p>
     */
    private static void checkOneVersionPerProductLine(List<String> primaries)
    {
        Map<String, String> versionByLine = new LinkedHashMap<>();
        Map<String, String> idByLine = new LinkedHashMap<>();
        for (String id : primaries)
        {
            RunStandard rs = of(id);
            String line = rs.group() + "/" + rs.standard() + "/" + alphaPrefix(rs.version());
            String seen = versionByLine.putIfAbsent(line, rs.version());
            idByLine.putIfAbsent(line, id);
            if (seen != null && !seen.equals(rs.version()))
            {
                throw new StudyValidationException("The selected rule packages declare the same "
                        + "standard at two different versions — '" + idByLine.get(line) + "' and '"
                        + id + "'. A run resolves ONE version per standard, and which one won "
                        + "would otherwise depend on the order the packages were named. Select "
                        + "packages that agree on the version, or run them separately.");
            }
        }
    }


    /**
     * The leading alphabetic run of a version token — the product-line marker that separates
     * {@code dart-1-1} ({@code "dart"}) from a bare {@code 3-1-1} ({@code ""}).
     */
    private static String alphaPrefix(String version)
    {
        int i = 0;
        while (i < version.length() && Character.isLetter(version.charAt(i)))
        {
            i++;
        }
        return version.substring(0, i);
    }


    /**
     * Derives the run standard from a single primary product id or cache key.
     *
     * @param idOrKey
     *            e.g. {@code adam/adamig-1-3}, {@code standards/sdtmig/3-4}, {@code tig/1-0/adam}
     * @return the derived run standard
     */
    public static RunStandard of(String idOrKey)
    {
        String id = canonical(idOrKey);
        String group = groupOf(id);
        String rest = id.length() > group.length() ? id.substring(group.length() + 1) : "";
        return switch (group)
        {
        // A TIG key is standards/tig/<version>/<leg>; the version is the first segment.
        case "tig" -> new RunStandard(group, "tig",
                rest.contains("/") ? rest.substring(0, rest.indexOf('/')) : rest);
        case "adam" -> adamOf(group, rest);
        // sdtmig / sendig / cdashig and anything else: the remainder IS the version
        // (sendig/dart-1-1 -> version "dart-1-1", which is how the library names it).
        default -> new RunStandard(group, group, rest);
        };
    }


    private static RunStandard adamOf(String group, String productId)
    {
        Matcher m = ADAM_ID.matcher(productId);
        return m.matches() ? new RunStandard(group, m.group(1), m.group(2))
                : new RunStandard(group, group, productId);
    }


    /** The library group of a product id / key: its first segment after any {@code standards/}. */
    public static String groupOf(String idOrKey)
    {
        String id = canonical(idOrKey);
        int slash = id.indexOf('/');
        return slash < 0 ? id : id.substring(0, slash);
    }


    private static String canonical(String idOrKey)
    {
        String t = idOrKey == null ? "" : idOrKey.trim().toLowerCase(Locale.ROOT);
        return t.startsWith(PREFIX) ? t.substring(PREFIX.length()) : t;
    }
}
