package net.cumba.corej.core.exec;

import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;
import net.cumba.datatable.DataTableMeta;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.merge.SuppMergeSpec;
import net.cumba.datatable.study.DomainOfHead;
import net.cumba.datatable.study.SplitDatasets;
import net.cumba.datatable.values.IDataValue;
import org.jspecify.annotations.Nullable;

/**
 * The data-driven <b>identity</b> of a dataset and the {@code --} wildcard prefixes derived from
 * it: its CDISC domain code ({@link #domainPrefix}), the prefix that substitutes {@code --} in a
 * variable name ({@link #variableWildcardPrefix}, EC-36), its unsplit family name
 * ({@link #unsplitNameFromData}), a dataset-name wildcard resolved against it
 * ({@link #resolveWildcard}, Fix #33), a {@code --}-bearing variable template re-resolved per
 * dataset ({@link #resolveTemplate}), the member's SDTM domain ({@link #domainOfDataset}, J7) and
 * its column names ({@link #datasetColumnNames}).
 *
 * <p>
 * Runbook W8 ({@code PLAN-retire-operation-surface}): these statics lived on the retired operation
 * executor, whose operations were the first readers; every reader left is a registry function, the
 * rule runner, the specialiser, the scope machinery or a join resolver, none of which ever touched
 * an operation. Moved verbatim — the javadoc below is the original, its cross-references
 * re-pointed.
 * </p>
 *
 * <h2>The supplemental family ({@code PLAN-split-supp-resolution})</h2>
 * <p>
 * A supplemental-qualifier dataset belongs to the <b>family</b> of the domain it qualifies, named
 * as the IG names an unsplit supplemental: {@code SUPP<domain>} ({@code SUPPLB} for
 * {@code SUPPLBCH}, {@code SUPPLBHE}, {@code SUPPLBUR}; {@code SUPPAE} for {@code SUPPAE1} +
 * {@code SUPPAE2}) and {@code SQAP<xx>} for an associated-persons domain ({@code SQAPMH} for
 * {@code SQAPMH1}, SDTMIG-AP; SDTMIG v3.4 sec. 8.4.2). The family key ({@link #suppFamilyKey}, D1)
 * is decided by the member's row-0 {@code RDOMAIN} alone — never by the name heuristic
 * ({@code SplitDatasets.unsplitName("SUPPLBCH")} is {@code SUPPLBC}) and never by the member's own
 * prefix (a non-IG {@code SUPPAPMH} with {@code RDOMAIN = APMH} is a member of {@code SQAPMH}, D9).
 * A rule names the family ({@code record_count(domain="SUPPAE")}, {@code ds_exists("SUPPLB")},
 * {@code Requirements.Datasets: [SUPPPC]}) and {@code SplitDomainResolution} answers it with every
 * member; {@code SUPP--} / {@code SQAP--} in a dataset-name position is the family of the primary's
 * <em>domain code</em> ({@link #resolveDatasetWildcard}, {@link #resolveDatasetHalf} — D6, D10).
 * </p>
 */
public final class DatasetIdentity
{

    /** The {@code --} wildcard of a dataset-name position. */
    private static final String WILDCARD = "--";

    /** {@code SUPP--}: the supplemental family of the primary's domain (D6). */
    private static final String SUPP_WILDCARD = "SUPP--";

    /** {@code SQAP--}: a synonym of {@code SUPP--} in every dataset-name position (D10). */
    private static final String SQAP_WILDCARD = "SQAP--";

    private DatasetIdentity()
    {
    }


    /**
     * The supplemental-family key of a dataset (D1 of {@code PLAN-split-supp-resolution}): for a
     * dataset whose name starts {@code SUPP} or {@code SQ} (ignoring case) and whose row-0
     * {@code RDOMAIN} is a non-empty value, the IG's supplemental name of that domain —
     * {@link SuppMergeSpec#suppNameOf}: {@code SQ} + an associated-persons code ({@code APMH} ⇒
     * {@code SQAPMH}), else {@code SUPP} + it ({@code LB} ⇒ {@code SUPPLB}), upper case. The one
     * mapping the family resolution, the merge's IG names and the merge-source choice share, so a
     * member keys to exactly the name the merge would read it under.
     *
     * <p>
     * {@code null} for every other dataset: a non-supplemental name, a supplemental with no rows,
     * or one whose first {@code RDOMAIN} is missing or empty — such a table is <b>not</b> a member
     * by {@code RDOMAIN} (D5; the exactly-named table is a member of its own family regardless,
     * {@code SplitDomainResolution} adds it by name). The decision never falls back to the name:
     * the SUPP name heuristic is wrong for a letter split ({@code SUPPLBCH} ⇒ {@code SUPPLBC}).
     * </p>
     *
     * @param table
     *            the dataset
     * @return the family key, or {@code null}
     */
    public static @Nullable String suppFamilyKey(IDataTable table)
    {
        String name = table.getMetaData().getName();
        if (name == null || !isSuppOrSqName(name))
        {
            return null;
        }
        String rdomain = firstRowValue(table, "RDOMAIN");
        return rdomain == null ? null : suppFamilyNameOf(rdomain);
    }


    /**
     * The supplemental family name of a domain code — the IG's name of its supplemental dataset
     * ({@link SuppMergeSpec#suppNameOf}): {@code SUPP<code>}, or {@code SQ<code>} for an
     * associated-persons code ({@code AP} + its parent, four characters or more): {@code LB} ⇒
     * {@code SUPPLB}, {@code APMH} ⇒ {@code SQAPMH} (D6, D10).
     *
     * @param domainCode
     *            the CDISC domain code
     * @return the family name, upper case
     */
    public static String suppFamilyNameOf(String domainCode)
    {
        return SuppMergeSpec.suppNameOf(domainCode);
    }


    /**
     * ⭐ <b>The one {@code --} resolution of a dataset-name position at run time</b> (D6 / D10 of
     * {@code PLAN-split-supp-resolution}; owner, 2026-10-05: {@code SUPP--} means "SUPP of my
     * domain" in every dataset-name position). {@code SUPP--} and its synonym {@code SQAP--}
     * (ignoring case) resolve to the supplemental family of the primary's <b>domain code</b>
     * ({@link #domainPrefix}: the row-0 {@code DOMAIN}, else the unsplit name — the D77c code the
     * specialiser's text policy receives, so the two policies agree): on {@code LBCH} ⇒
     * {@code SUPPLB} (every SUPP of the LB family), on {@code AE} ⇒ {@code SUPPAE}, on {@code APMH}
     * ⇒ {@code SQAPMH} — never {@code SUPPLBCH} (the table name, which {@link #resolveWildcard}
     * substitutes) and never {@code SUPPAPMH} (a name the IG does not use). A SUPP / SQAP primary
     * keeps Fix #33 untouched ({@link #resolveWildcard}: the parent prefix). A <b>bare</b>
     * {@code --} names the primary's own domain ({@code PLAN-engine-gap-split-domain-family-seq}
     * SDF-D7): its domain code ({@code LB} on {@code LBCH}), on a SUPP / SQ primary its family key
     * ({@link #suppFamilyKey}) — a one-argument read, so a {@code DOMAIN}-less member the Define
     * declares resolves by its name here. Every other {@code --} shape resolves as before.
     *
     * <p>
     * Serves the six run-time sites that used to call {@link #resolveWildcard} directly: a
     * non-{@code Child} {@code Match_Datasets} name ({@code RuleSpecialiser}), the keyed partner of
     * the merged view ({@code MergedEvaluation}), {@code Requirements.Datasets}
     * ({@code RuleRunner}), {@code domain=} of the grouped readers and {@code read_value}
     * ({@code GroupedAggregate}), the cross-dataset metadata call ({@code ScalarMetadataFunctions})
     * and a qualified scope / requirement entry ({@code ScopeVariableSource}). The text policy's
     * dataset half is {@link #resolveDatasetHalf}.
     * </p>
     *
     * @param name
     *            the authored dataset name, possibly carrying {@code --}
     * @param primary
     *            the dataset under evaluation
     * @return the resolved name; {@code name} itself when it carries no {@code --} or the primary
     *         supplies no code; {@code null} only for a {@code null} name
     */
    static @Nullable String resolveDatasetWildcard(@Nullable String name, IDataTable primary)
    {
        if (name == null || !name.contains(WILDCARD))
        {
            return name;
        }
        String upper = name.toUpperCase(Locale.ROOT);
        String tableNameOfPrimary = primary.getMetaData().getName();
        if (WILDCARD.equals(name))
        {
            // PLAN-engine-gap-split-domain-family-seq SDF-D7: a bare `--` names the evaluated
            // dataset's own domain - its domain code, or a SUPP / SQ primary's family key. ⚑ The
            // one-argument read (no resolver here): a DOMAIN-less member the Define declares
            // resolves by its name on this path; the grouped readers' domain="--" never reaches it
            // (SplitDomainResolution.resolveOwnFamily, the two-argument key)
            if (tableNameOfPrimary != null && isSuppOrSqName(tableNameOfPrimary))
            {
                String key = suppFamilyKey(primary);
                return key != null ? key : resolveWildcard(name, primary);
            }
            String code = domainPrefix(primary);
            return code.isEmpty() ? resolveWildcard(name, primary) : code;
        }
        if (!upper.equals(SUPP_WILDCARD) && !upper.equals(SQAP_WILDCARD))
        {
            return resolveWildcard(name, primary);
        }
        String tableName = primary.getMetaData().getName();
        if (tableName != null && isSuppOrSqName(tableName))
        {
            // Fix #33: on a SUPP / SQAP primary the wildcard is the parent prefix — unchanged
            return resolveWildcard(name, primary);
        }
        String code = domainPrefix(primary);
        return code.isEmpty() ? name : suppFamilyNameOf(code);
    }


    /**
     * The dataset half of a dot-qualified reference under the bind-time text policy
     * ({@code CheckConditionTransformer.resolveTextWildcard}, {@code RuleRunner}'s
     * {@code Output_Variables}): {@code SUPP--} / {@code SQAP--} (ignoring case) ⇒ the supplemental
     * family of the domain code ({@link #suppFamilyNameOf}: {@code SUPP--.QVAL} on {@code APMH} is
     * {@code SQAPMH.QVAL}, D10; on a SUPP primary whose code is {@code SUPPAE} the answer is
     * today's {@code SUPPSUPPAE}); every other spelling substitutes the code for {@code --} as
     * before.
     *
     * @param dsHalf
     *            the dataset half as authored
     * @param datasetPrefix
     *            the primary's CDISC domain code (D77c)
     * @return the resolved dataset half
     */
    static String resolveDatasetHalf(String dsHalf, String datasetPrefix)
    {
        String upper = dsHalf.toUpperCase(Locale.ROOT);
        if (upper.equals(SUPP_WILDCARD) || upper.equals(SQAP_WILDCARD))
        {
            return suppFamilyNameOf(datasetPrefix);
        }
        return dsHalf.replace(WILDCARD, datasetPrefix);
    }


    /**
     * Whether a dataset has no supplemental of its own (the IG's rule): a {@code SUPP} / {@code SQ}
     * supplemental or {@code RELREC}, ignoring letter case. The merge, the merge-source chooser and
     * the scope gate's SUPP-QNAM probes all stop here.
     *
     * @param dataset
     *            the dataset name
     * @return whether no supplemental dataset qualifies it
     */
    static boolean hasNoSupplemental(String dataset)
    {
        String upper = dataset.toUpperCase(Locale.ROOT);
        return upper.startsWith("SUPP") || upper.startsWith("SQ") || "RELREC".equals(upper);
    }


    /**
     * Replaces the CDISC {@code --} wildcard with the target table's domain prefix. For example,
     * {@code "SUPP--"} becomes {@code "SUPPAE"} when the target table is named {@code "AE"}.
     * <p>
     * Fix #33: when the target table is itself a SUPP/SQAP primary (e.g. {@code "SUPPAE"}), the
     * {@code --} in patterns like {@code "SUPP--"} refers to the parent-domain prefix, not the full
     * primary name. Substituting with the full name would produce {@code "SUPPSUPPAE"} and the
     * downstream resolver would fail. Derive the parent prefix via
     * {@link SplitDatasets#unsplitName(String)} applied to the {@code tableName.substring(4)}.
     * Non-SUPP/SQAP primaries retain the original substitution behaviour.
     * </p>
     */
    static @Nullable String resolveWildcard(@Nullable String domain, IDataTable table)
    {
        if (domain == null || !domain.contains("--"))
        {
            return domain;
        }
        String tableName = table.getMetaData().getName();
        if (tableName == null || tableName.isEmpty())
        {
            return domain;
        }
        String substitutionPrefix = tableName;
        // the prefix test ignores letter case (R4 of PLAN-split-supp-resolution, review L3): a
        // lower-case `suppae1` primary keeps Fix #33 like SUPPAE1
        String upper = tableName.toUpperCase(Locale.ROOT);
        if ((upper.startsWith("SUPP") || upper.startsWith("SQAP")) && tableName.length() > 4)
        {
            substitutionPrefix = SplitDatasets.unsplitName(upper.substring(4));
        }
        return domain.replace("--", substitutionPrefix);
    }


    /**
     * Returns the dataset's CDISC domain code (the row-0 {@code DOMAIN} value, else the domain the
     * data set declares for itself — the run's dataset → domain alias, P5 / E-7, or the run's
     * Define-XML declaration of a member without a usable {@code DOMAIN} cell, P70 — else the
     * unsplit table name;
     * {@link net.cumba.corej.core.metadata.CdiscDomainResolver#cdiscDomainOf(IDataTable)}, which
     * this forwards to). This is the dataset's <em>identity</em>, used for {@code --} in an
     * Operation's {@code domain:} and for the injected {@code DOMAIN} value — <b>not</b> the
     * variable-name replacement, which is {@link #variableWildcardPrefix} (EC-36). It formerly
     * claimed to mirror Python's {@code wildcard_replacement}; that claim belongs to the sibling.
     * Prefers the first-row {@code DOMAIN} column value (authoritative for split datasets where the
     * table name carries a suffix); falls back to the unsplit table name via
     * {@link SplitDatasets#unsplitName(String)} (e.g. {@code "LB1"} → {@code "LB"}).
     * <p>
     * Used by {@code --} template re-resolution (Fix #1 {@code variable_count}), library-metadata
     * operations (Fixes #2/#3), and once the retired RELREC per-row {@code **} resolution (Fix #5)
     * and the Child-match pre-merge (Fix #6), both replaced by the merged evaluation table. Public
     * (Phase 4, PLAN-extend-expression-engine) so
     * {@link net.cumba.corej.core.exec.DatasetRuleResolver} can derive the prefix for resolving
     * {@code --} placeholders in {@code Scope.Variables} entries at generation time with the same
     * semantics as execution-time resolution.
     * </p>
     *
     * @param table
     *            the dataset (must be non-null)
     * @return the domain prefix, or {@code ""} when no prefix can be derived
     */
    public static String domainPrefix(IDataTable table)
    {
        if (table == null)
        {
            return "";
        }
        // P5 (E-7, PLAN-corej-engine-cdash-metadata): the one-argument domain read — the row-0
        // DOMAIN cell, then the data set's own declared domain (the run's alias), then the unsplit
        // name; one definition, so `--` and the scope / library reads cannot disagree
        return net.cumba.corej.core.metadata.CdiscDomainResolver.cdiscDomainOf(table);
    }


    /**
     * Python's {@code SDTMDatasetMetadata.ap_suffix}: the 2-character parent-domain suffix of an
     * Associated Persons dataset ({@code APMH} &rarr; {@code MH}), or {@code ""} when the dataset
     * is not an AP dataset.
     * <p>
     * The predicate mirrors Python's {@code is_ap} + {@code ap_suffix} pair exactly: an
     * {@code APID} column must be present ({@code "APID" in first_record}), the {@code DOMAIN}
     * value must be at least 4 characters and start with {@code AP}, and SUPP/SQ datasets return
     * {@code ""} unconditionally.
     * </p>
     * <p>
     * {@code ScopeClassLadder.classOf} computes the same Python {@code ap_suffix} to inherit an AP
     * dataset's class from its parent domain. The two are deliberately <em>not</em> shared: that
     * one gates on the {@code DOMAIN} <em>column</em> and reads an already-resolved CDISC domain,
     * this one gates on a non-empty row-0 {@code DOMAIN} <em>value</em>. Unifying them would change
     * which class an AP dataset inherits — a {@code Scope.Classes}-wide blast radius unrelated to
     * EC-36. If either is edited, re-check the other.
     * </p>
     */
    static String apSuffixOf(IDataTable table, @Nullable String domainCode)
    {
        if (domainCode == null || domainCode.length() < AP_DOMAIN_MIN_LENGTH
                || !domainCode.toUpperCase(Locale.ROOT).startsWith("AP")
                || isSuppOrSqName(domainCode))
        {
            return "";
        }
        // Python is_ap (non-supp) is exactly `"APID" in first_record`. Java additionally requires
        // the domain code to look like an AP code (the checks above) — a DELIBERATE deviation:
        // upstream chops the leading two characters off ANY >=4-character domain that happens to
        // carry an APID column, so `POOLDEF` + APID yields "OLDEF" there. Recorded in EC-36.
        // APID is looked up as a column name, so ignoring letter case (CIT §1): a SAS-exported
        // aplb carrying apid is an AP dataset like APLB carrying APID.
        return table.getMetaData().getColumnIndex("APID") >= 0 ? domainCode.substring(2) : "";
    }

    /**
     * Minimum {@code DOMAIN} length for an AP suffix to exist — Python's {@code len(domain) >= 4}.
     */
    private static final int AP_DOMAIN_MIN_LENGTH = 4;

    /** SUPP / SQ supplemental-qualifier datasets, by name prefix. */
    private static boolean isSuppOrSqName(String name)
    {
        String upper = name.toUpperCase(Locale.ROOT);
        return upper.startsWith("SUPP") || upper.startsWith("SQ");
    }


    /**
     * Returns the prefix that substitutes {@code --} in a <em>variable name</em>, derived from the
     * caller-supplied {@code domainCode}.
     *
     * <p>
     * <b>The domain code stays the source of truth.</b> For every dataset except AP and SUPP/SQ
     * this returns {@code domainCode} unchanged, so EC-36 alters nothing outside the two families
     * it was scoped to fix. An earlier revision re-derived the prefix from the table's row-0
     * {@code DOMAIN} cell instead; that silently changed the answer for <em>every</em> dataset
     * whose {@code DOMAIN} value disagrees with its identity — precisely the corruption
     * {@code CDISC-CG0413} exists to detect — making rules resolve to columns that cannot exist and
     * report "no finding". It failed <em>open</em>, and
     * {@code SdtmAllRuleTest.CDISC_CG0028_invalid} caught it.
     * </p>
     *
     * <p>
     * ⚑ <b>The citation deliberately departs from the census.</b> This sentence used to name
     * {@code CORE-000015}, and {@code plans/findings/CENSUS-core-rule-disposition.tsv} maps that id
     * to {@code CDISC-CG0088} — so a census-driven rewrite would have written {@code CG0088} here.
     * It would be wrong: {@code CORE-000015} was
     * {@code not var_exists("--PRESP") and var_exists("--OCCUR")}, which has nothing to do with the
     * DOMAIN-versus-dataset-name corruption this paragraph describes. The rule that does is
     * {@code CORE-000598} ({@code prefix(dataset_name, 2) != DOMAIN}), whose census successor is
     * {@code CDISC-CG0413}. The old id was a mis-citation; the census faithfully carries it
     * forward, and the fix is to cite the right rule rather than the mapped one.
     * </p>
     *
     * <p>
     * The two deviations, mirroring Python's {@code wildcard_replacement}
     * ({@code ap_suffix or domain or ""}):
     * </p>
     * <ul>
     * <li><b>AP</b> — an AP dataset carries <em>parent-prefixed</em> variables ({@code APMH} holds
     * {@code MHTERM}, not {@code APMHTERM}), so the replacement is the AP suffix
     * ({@code domainCode.substring(2)}), gated on an {@code APID} column.</li>
     * <li><b>SUPP/SQ</b> — the replacement is {@code ""}, so {@code --QNAM} resolves to
     * {@code QNAM}, the column that actually exists. Contrast job (a): {@code --} in an Operation's
     * {@code domain:} is a <em>dataset-name</em> wildcard and keeps the full code (Fix
     * #59/#33).</li>
     * </ul>
     *
     * <p>
     * Returns {@code null} only when {@code domainCode} is itself {@code null} — a degraded or
     * synthetic context with no domain at all. Callers substitute nothing in that case, exactly as
     * they did before EC-36.
     * </p>
     *
     * @param table
     *            the dataset, consulted only for the {@code APID} column (may be {@code null})
     * @param domainCode
     *            the caller-supplied CDISC domain code — the same value used for job (a)
     * @return the variable-wildcard prefix, or {@code null} when {@code domainCode} is {@code null}
     */
    public static @Nullable String variableWildcardPrefix(@Nullable IDataTable table,
            @Nullable String domainCode)
    {
        if (domainCode == null)
        {
            return null;
        }
        if (isSuppOrSqName(domainCode))
        {
            return "";
        }
        if (table != null)
        {
            String apSuffix = apSuffixOf(table, domainCode);
            if (!apSuffix.isEmpty())
            {
                return apSuffix;
            }
        }
        return domainCode;
    }


    /**
     * Returns the canonical unsplit (base) name of a dataset, mirroring Python's
     * {@code SDTMDatasetMetadata.unsplit_name} — the <em>data-driven</em> split-detection key used
     * by scope matching and split-family dedup. Unlike {@link SplitDatasets#unsplitName(String)}
     * (which guesses the base from the name alone), this reads the dataset's {@code DOMAIN} column
     * (row 0): a dataset named {@code FAAE} carrying {@code DOMAIN=FA} resolves to {@code FA}, so
     * it is correctly recognised as a split of FA. Resolution order, faithful to Python:
     * <ol>
     * <li>row-0 {@code DOMAIN} value, when present and non-empty (Python {@code if self.domain}) —
     * never for a data set the SDTM Model names
     * ({@link net.cumba.datatable.study.DomainOfHead#namedByTheModel}: {@code SUPP…}, {@code SQ…},
     * RELREC, RELSUB, RELSPEC, RELREF, POOLDEF, APRELSUB), which has no {@code DOMAIN} variable at
     * any SDTM version: there the cell is an extra variable, so a RELREC carrying {@code DOMAIN=AE}
     * is no split of AE ({@code PLAN-engine-gap-model-column-order-supp-relrec} MCO-D3, the shared
     * reader's predicate);</li>
     * <li>the domain the data set declares for itself
     * ({@link net.cumba.corej.core.metadata.CdiscDomainResolver#declaredDomainOf}: the run's
     * dataset → domain alias, P5 / E-7, or the run's Define-XML declaration of a member without a
     * usable {@code DOMAIN} cell, P70; never for a supplemental or relationship data set);</li>
     * <li>for SUPP/SQ datasets with no {@code DOMAIN} value, the base is reconstructed as
     * {@code SUPP}/{@code SQ} + the row-0 {@code RDOMAIN} value; when {@code RDOMAIN} is absent the
     * raw name is returned (treated as not-split — this guards against Python's literal
     * {@code "SUPPNone"} quirk for a SUPP dataset with no resolvable parent);</li>
     * <li>otherwise the raw name (Python {@code return self.name}).</li>
     * </ol>
     * The final fallback is the raw name, <em>not</em> {@link SplitDatasets#unsplitName(String)},
     * so a rows-less / metadata-only dataset is treated as not-split — matching Python, whose
     * {@code unsplit_name} reduces to the name when there is no {@code first_record}.
     *
     * @param table
     *            the dataset (must be non-null)
     * @return the data-driven unsplit name, or {@code ""} when no name is available
     */
    public static String unsplitNameFromData(IDataTable table)
    {
        if (table == null)
        {
            return "";
        }
        String name = table.getMetaData().getName();
        if (name == null)
        {
            name = "";
        }
        // MCO-D3: one predicate with DomainOfHead, so the scope identity and the walk identity
        // of a Model-named data set cannot drift apart
        String domainVal = DomainOfHead.namedByTheModel(name) ? null
                : firstRowValue(table, "DOMAIN");
        if (domainVal != null)
        {
            return domainVal;
        }
        // P5 (E-7, PLAN-corej-engine-cdash-metadata): a data set without a DOMAIN cell that
        // declares its domain (the run's alias, never for a SUPP / SQ / RDOMAIN / Model-named data
        // set) is a member of that domain for scope matching too; the Define's declaration
        // outranks it at the scope site (DatasetRuleResolver's declaredBase)
        String declared = net.cumba.corej.core.metadata.CdiscDomainResolver.declaredDomainOf(table);
        if (declared != null)
        {
            return declared;
        }
        // R4 of PLAN-split-supp-resolution: the prefix test ignores letter case (a hand-built
        // resolver may carry `supplbch`); the result keeps the member's OWN prefix, upper-cased
        // — a SUPPAPFAMH still scopes as SUPPAPFA. Only resolution keys by RDOMAIN alone
        // (suppFamilyKey, D1 / D9).
        if (isSuppOrSqName(name))
        {
            String rdomain = firstRowValue(table, "RDOMAIN");
            if (rdomain != null)
            {
                return (name.toUpperCase(Locale.ROOT).startsWith("SUPP") ? "SUPP" : "SQ") + rdomain;
            }
        }
        return name;
    }


    /**
     * ⭐ <b>The scope base</b> of a dataset — the one value {@code Scope.Domains} matches against
     * ({@code DatasetRuleResolver}) and {@code ds_domain()} answers ({@code ExprCompiler}), so the
     * two agree by construction ({@code PLAN-engine-gap-split-domain-family-seq} SDF-D15, RV-P57
     * MED-5): {@link #unsplitNameFromData}, replaced by the two-argument
     * {@code CdiscDomainResolver.cdiscDomainOf(table, resolver)} only where that differs from the
     * one-argument read — i.e. where the run's declaration decided (a {@code DOMAIN}-less
     * {@code LBCH} the Define declares {@code LB}; EB2 / review RB2 L4). Not {@code cdiscDomainOf}
     * wholesale: it differs for a Model-named or SUPP data set, where {@link #unsplitNameFromData}
     * keeps {@code SUPP} + {@code RDOMAIN}.
     *
     * @param table
     *            the dataset
     * @param resolver
     *            the run's resolver (its Define's declared domains), or {@code null}
     * @return the scope base, never {@code null}
     */
    public static String scopeBase(IDataTable table, @Nullable DatasetResolver resolver)
    {
        String base = unsplitNameFromData(table);
        String declared = net.cumba.corej.core.metadata.CdiscDomainResolver.cdiscDomainOf(table,
                resolver);
        return declared.equals(
                net.cumba.corej.core.metadata.CdiscDomainResolver.cdiscDomainOf(table, null)) ? base
                        : declared;
    }


    /**
     * Reads the row-0 value of {@code column} as a non-empty string, or {@code null} when the
     * column is absent, the table has no rows, or the value is missing/empty. Read by
     * {@link #unsplitNameFromData(IDataTable)}; {@link #domainPrefix(IDataTable)} forwards to
     * {@code CdiscDomainResolver.cdiscDomainOf}, whose shared study reader reads the cell under the
     * same conditions.
     *
     * <p>
     * <b>Fix #370</b> widened this from {@code private} to {@code public}: the {@code SUPP--}/
     * {@code SQ--} tier of the {@code ds_*("LIBRARY")} accessor
     * ({@code ExprCompiler#readProviderLevel}) reads {@code RDOMAIN} to substitute the Library
     * {@code SUPPQUAL} label template, and a second row-0 reader is exactly how the
     * {@code DOMAIN}/{@code RDOMAIN} conventions drift apart. One definition, three callers.
     * </p>
     */
    public static @Nullable String firstRowValue(IDataTable table, String column)
    {
        DataTableMeta meta = table.getMetaData();
        int idx = meta.getColumnIndex(column);
        if (idx < 0 || table.getRowCount() <= 0)
        {
            return null;
        }
        IDataValue dv = table.getColumn(idx).getDataValue(0);
        if (dv.isMissingOrInvalid())
        {
            return null;
        }
        String val = dv.getValueAsString();
        return val == null || val.isEmpty() ? null : val;
    }


    /**
     * Re-resolves a {@code --}-bearing template against the given dataset's prefix. Returns the
     * template unchanged when it contains no {@code --}. Used by the study-wide
     * {@code variable_count("--LNKGRP")} function ({@link ScalarMetadataFunctions}), which iterates
     * every dataset and must resolve the template per iterated dataset rather than once at
     * rule-prep time.
     */
    static @Nullable String resolveTemplate(@Nullable String template, IDataTable table)
    {
        if (template == null || !template.contains("--"))
        {
            return template;
        }
        // EC-36: `--` in a variable-name template takes the variable prefix (Python's
        // wildcard_replacement), not the CDISC domain code. Null = unresolvable; the callers
        // already treat a null column name as "nothing to read from this dataset".
        return resolveTemplateWithPrefix(template,
                variableWildcardPrefix(table, domainPrefix(table)));
    }


    /**
     * {@link #resolveTemplate(String, IDataTable)} with the dataset's variable-wildcard prefix
     * already known ({@code InventoryMemberFacts}' recorded {@code wildcardPrefix}): the template
     * unchanged when it holds no {@code --}, {@code null} when the prefix is {@code null}, else the
     * template with {@code --} replaced by the prefix.
     *
     * @param template
     *            the {@code --}-bearing template, or {@code null}
     * @param prefix
     *            {@code variableWildcardPrefix(table, domainPrefix(table))} of the dataset
     * @return the resolved name, or {@code null}
     */
    static @Nullable String resolveTemplateWithPrefix(@Nullable String template,
            @Nullable String prefix)
    {
        if (template == null || !template.contains("--"))
        {
            return template;
        }
        return prefix != null ? template.replace("--", prefix) : null;
    }


    /**
     * The dataset's column names in declaration order, in the dataset's own spelling — read by
     * {@code ScopeClassLadder.classOf} (the scope matcher's tier-3 sniff, and through it the SDTM
     * walks' class for a domain the run's IG does not define, {@code PLAN-custom-domain-model-walk}
     * S2), which hands the set to the class sniffer; the sniffer folds the case itself. Public
     * because {@code ScopeClassLadder} lives outside this package.
     */
    public static Set<String> datasetColumnNames(IDataTable table)
    {
        DataTableMeta meta = table.getMetaData();
        int n = meta.getColumnCount();
        Set<String> names = LinkedHashSet.newLinkedHashSet(n);
        for (int i = 0; i < n; i++)
        {
            names.add(meta.getColumn(i).getName());
        }
        return names;
    }


    /**
     * J7: the data-driven SDTM domain of a dataset member, mirroring Python's
     * {@code SDTMDatasetMetadata.domain}. {@code SUPP}/{@code SQ}/{@code RELREC} have no
     * {@code DOMAIN} column (&rarr; {@code null}); an {@code AP--} member's domain is its full
     * 4-char name (e.g. {@code APQS}); otherwise the authoritative source is the {@code DOMAIN}
     * cell ({@link net.cumba.corej.core.metadata.CdiscDomainResolver#cdiscDomainOf}) when the table
     * resolves, else the first two characters of the (unsplit) member name.
     *
     * @param memberName
     *            the dataset member name (e.g. {@code lbch})
     * @param resolver
     *            resolver used to read the table's {@code DOMAIN} cell
     * @return the domain, or {@code null} for a no-domain dataset
     */
    static @Nullable String domainOfDataset(String memberName, DatasetResolver resolver)
    {
        return domainOfDataset(memberName, resolver, null);
    }


    /**
     * {@link #domainOfDataset(String, DatasetResolver)} inside a walk over the inventory
     * ({@link DatasetResolver.WithInventory#availableDomains}) that fetched the run's facts memo
     * once ({@link InventoryMemberFacts#memo}), so the walk takes the memo's lock once, not once
     * per member.
     *
     * @param memberName
     *            the dataset member name
     * @param resolver
     *            resolver used to read the table's {@code DOMAIN} cell
     * @param walkMemo
     *            {@code InventoryMemberFacts.memo(resolver)}, or {@code null} to fetch it here
     * @return the domain, or {@code null} for a no-domain dataset
     */
    static @Nullable String domainOfDataset(String memberName, DatasetResolver resolver,
            InventoryMemberFacts.@Nullable Memo walkMemo)
    {
        if (memberName == null || memberName.isEmpty())
        {
            return null;
        }
        String n = memberName.toUpperCase(Locale.ROOT);
        if (n.startsWith("SUPP") || n.startsWith("SQ") || n.equals("RELREC"))
        {
            return null;
        }
        if (n.startsWith("AP") && n.length() >= 4)
        {
            return n.substring(0, 4);
        }
        if (n.length() >= 2)
        {
            // MT-3 (PLAN-oss-corej-cli-memory-thrash): an exactly listed member's domain is its
            // recorded fact — the same two-argument read as below, loaded once per run. Any other
            // name, any other resolver, a member not recorded yet, a throw (propagates), a null
            // resolve (records nothing) and a fact read that throws all take the read below
            InventoryMemberFacts.Memo memo = null;
            if (resolver instanceof DatasetResolver.WithInventory inv
                    && InventoryMemberFacts.tracks(inv, memberName))
            {
                memo = walkMemo != null ? walkMemo : InventoryMemberFacts.memo(inv);
            }
            InventoryMemberFacts.Facts known = memo != null ? memo.recorded(memberName) : null;
            if (known != null)
            {
                return known.cdiscDomain();
            }
            IDataTable t = resolver.resolve(memberName);
            if (t == null)
            {
                return n.substring(0, 2);
            }
            InventoryMemberFacts.Facts facts = memo != null ? memo.record(memberName, t) : null;
            // EB2: the member's Define-declared domain when its DOMAIN cell cannot say
            return facts != null ? facts.cdiscDomain()
                    : net.cumba.corej.core.metadata.CdiscDomainResolver.cdiscDomainOf(t, resolver);
        }
        return n;
    }

}
