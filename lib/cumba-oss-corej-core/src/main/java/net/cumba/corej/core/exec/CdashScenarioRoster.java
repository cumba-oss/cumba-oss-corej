package net.cumba.corej.core.exec;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.cumba.cdisc.metadata.store.StoredField;
import net.cumba.cdisc.metadata.store.StoredScenario;
import net.cumba.cdisc.metadata.store.standards.CdashDomain;
import org.jspecify.annotations.Nullable;

/**
 * The CDASHIG scenarios of the run's bound CDASH IG version, by domain
 * ({@code PLAN-corej-engine-cdash-scenarios} DS-D3): the roster {@code Scope.Scenarios} is judged
 * against and a placed scenario's field table is read from. Built once per bound provider from the
 * store's CDASH-mode view ({@code StoreStandardsView.cdashDomains()}); immutable, so it is shared
 * by every dataset of the run.
 *
 * <p>
 * Each scenario carries its <b>distinguishing set</b> (DS-Q2 (c)): the fields it has that none of
 * its sibling scenarios and the domain's own field table have, any core. A dataset is inferred into
 * the scenario when it carries <em>every</em> field of a non-empty set — a template field
 * ({@code [VSTESTCD]_VSORRES}) is carried when a column matches
 * {@code ^[A-Z][A-Z0-9]{0,7}_VSORRES$} (DS-D4), a literal field ({@code INTP_EGORRES}) by name,
 * ignoring letter case (register {@code CIT §1}). An empty set (LB <i>Central Processing</i>, EG
 * <i>Central Reading</i>) never infers: only a declaration places a dataset there.
 * </p>
 *
 * <p>
 * {@link #NONE} is the roster of every run that binds no CDASH IG (an SDTM, ADaM or degraded run):
 * a {@code Scope.Scenarios} rule SKIPs there with {@link #NONE}'s reason.
 * </p>
 */
public final class CdashScenarioRoster
{

    /** The roster of a run that binds no CDASH IG. */
    public static final CdashScenarioRoster NONE = new CdashScenarioRoster(null, Map.of());

    /** A scenario template field name: {@code [VSTESTCD]_VSORRES}. */
    private static final Pattern TEMPLATE = Pattern.compile("\\[[A-Z0-9]+\\](_[A-Z0-9_]+)");

    private final @Nullable String igName;

    private final Map<String, DomainScenarios> byDomain;

    private CdashScenarioRoster(@Nullable String aIgName, Map<String, DomainScenarios> aByDomain)
    {
        igName = aIgName;
        byDomain = aByDomain;
    }


    /**
     * The roster of a bound CDASH IG.
     *
     * @param aIgName
     *            the IG as a reason names it ({@code CDASHIG 2-3})
     * @param aDomains
     *            the IG's domains, with their field tables and scenarios
     * @return the roster
     */
    public static CdashScenarioRoster of(String aIgName, List<CdashDomain> aDomains)
    {
        Objects.requireNonNull(aIgName, "igName");
        Map<String, DomainScenarios> out = new LinkedHashMap<>();
        for (CdashDomain d : aDomains)
        {
            out.put(d.code(), DomainScenarios.of(d));
        }
        return new CdashScenarioRoster(aIgName, Map.copyOf(out));
    }


    /**
     * Whether a CDASH IG is bound — {@code false} only for {@link #NONE}.
     *
     * @return whether the roster is a bound IG's
     */
    public boolean isBound()
    {
        return igName != null;
    }


    /**
     * The bound IG as a reason names it ({@code CDASHIG 2-3}).
     *
     * @return the name; {@code "no CDASHIG"} for {@link #NONE}
     */
    public String igName()
    {
        return igName == null ? "no CDASHIG" : igName;
    }


    /**
     * The domain's scenarios.
     *
     * @param aDomain
     *            the domain code, any case
     * @return the domain, or empty when the IG defines no such domain
     */
    public Optional<DomainScenarios> domain(@Nullable String aDomain)
    {
        if (aDomain == null)
        {
            return Optional.empty();
        }
        return Optional.ofNullable(byDomain.get(aDomain.strip().toUpperCase(Locale.ROOT)));
    }

    /**
     * One domain of the roster: whether the IG publishes a domain-level field table for it, and its
     * scenarios in source order.
     *
     * @param domain
     *            the domain code
     * @param hasFieldTable
     *            whether the IG publishes a domain-level field table
     *            ({@link CdashDomain#hasFieldTable()})
     * @param scenarios
     *            the scenarios, in source order
     */
    public record DomainScenarios(String domain, boolean hasFieldTable, List<Scenario> scenarios)
    {

        public DomainScenarios
        {
            Objects.requireNonNull(domain, "domain");
            scenarios = List.copyOf(scenarios);
        }


        static DomainScenarios of(CdashDomain aDomain)
        {
            List<String> base = aDomain.fieldNames();
            List<Scenario> out = new ArrayList<>();
            for (StoredScenario sc : aDomain.scenarios())
            {
                if (sc.scenario() == null || sc.scenario().isBlank())
                {
                    continue;
                }
                List<String> others = new ArrayList<>(base);
                for (StoredScenario sibling : aDomain.scenarios())
                {
                    if (sibling != sc)
                    {
                        for (StoredField f : sibling.fields())
                        {
                            others.add(f.name());
                        }
                    }
                }
                List<FieldMatch> distinguishing = new ArrayList<>();
                List<StoredField> named = new ArrayList<>();
                for (StoredField f : sc.fields())
                {
                    if (f.name() == null || f.name().isBlank())
                    {
                        continue;
                    }
                    named.add(f);
                    if (!others.contains(f.name()))
                    {
                        distinguishing.add(FieldMatch.of(f.name()));
                    }
                }
                out.add(new Scenario(aDomain.code(), sc.scenario(), named, distinguishing));
            }
            return new DomainScenarios(aDomain.code(), aDomain.hasFieldTable(), out);
        }


        /**
         * The scenario of this name — exact, case-sensitive (DS-D4).
         *
         * @param aName
         *            the scenario name
         * @return the scenario, or empty
         */
        public Optional<Scenario> scenario(@Nullable String aName)
        {
            for (Scenario s : scenarios)
            {
                if (s.name().equals(aName))
                {
                    return Optional.of(s);
                }
            }
            return Optional.empty();
        }
    }


    /**
     * One scenario: its fields in source order (template fields included) and its distinguishing
     * set.
     *
     * @param domain
     *            the domain code
     * @param name
     *            the exact store name
     * @param fields
     *            the named fields, in source order
     * @param distinguishing
     *            the fields no sibling scenario and no domain-level field has; empty when the
     *            scenario cannot be told apart by its columns
     */
    public record Scenario(String domain, String name, List<StoredField> fields,
            List<FieldMatch> distinguishing)
    {

        public Scenario
        {
            Objects.requireNonNull(domain, "domain");
            Objects.requireNonNull(name, "name");
            fields = List.copyOf(fields);
            distinguishing = List.copyOf(distinguishing);
        }


        /**
         * The field names in source order — template fields as the IG prints them.
         *
         * @return the names
         */
        public List<String> fieldNames()
        {
            List<String> out = new ArrayList<>(fields.size());
            for (StoredField f : fields)
            {
                out.add(Objects.requireNonNull(f.name(), "named by DomainScenarios.of"));
            }
            return List.copyOf(out);
        }
    }


    /**
     * A distinguishing field as a column test (DS-D4): a literal name compared ignoring letter
     * case, or a template {@code [XXTESTCD]_YYY} as the pattern {@code ^[A-Z][A-Z0-9]{0,7}_YYY$}
     * over the upper-cased column name.
     *
     * @param field
     *            the field as the IG prints it
     * @param upperName
     *            the literal name upper-cased, or {@code null} for a template
     * @param template
     *            the template's column pattern, or {@code null} for a literal
     */
    public record FieldMatch(String field, @Nullable String upperName, @Nullable Pattern template)
    {

        static FieldMatch of(String aField)
        {
            Matcher m = TEMPLATE.matcher(aField);
            if (m.matches())
            {
                return new FieldMatch(aField, null,
                        Pattern.compile("[A-Z][A-Z0-9]{0,7}" + Pattern.quote(m.group(1))));
            }
            return new FieldMatch(aField, aField.toUpperCase(Locale.ROOT), null);
        }


        /**
         * Whether a dataset with these columns carries the field.
         *
         * @param aUpperColumns
         *            the dataset's column names, upper-cased
         * @return whether one column is the field (or matches the template)
         */
        public boolean carriedBy(java.util.Set<String> aUpperColumns)
        {
            if (upperName != null)
            {
                return aUpperColumns.contains(upperName);
            }
            Pattern p = Objects.requireNonNull(template, "a template has a pattern");
            for (String c : aUpperColumns)
            {
                if (p.matcher(c).matches())
                {
                    return true;
                }
            }
            return false;
        }
    }
}
