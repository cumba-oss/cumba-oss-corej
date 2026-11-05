package net.cumba.corej.core.model;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.SequencedSet;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.jspecify.annotations.Nullable;

/**
 * One {@code Scope.Scenarios} entry ({@code PLAN-corej-engine-cdash-scenarios} DS-D2): a CDASHIG
 * scenario of one domain, spelled {@code {Domain: EG, Scenario: "Central Reading with Investigator
 * Assessment"}}. The scenario name is the store's exact string (DS-D4: case-sensitive; a {@code /}
 * or {@code :} in it needs no escaping), the domain its {@code domainName} code.
 *
 * <p>
 * A rule carrying {@code Scope.Scenarios} runs on a dataset only when the dataset's domain has an
 * entry here and the dataset is <b>placed</b> in one of that domain's scenarios — by declaration
 * ({@code --cdash-scenario}, {@code cdash_scenario=}) or by inference from its columns (DS-Q2 (c));
 * an undecidable placement SKIPs, as does a scenario the run's CDASHIG version lacks
 * ({@code net.cumba.corej.core.exec.ScopeMatcher#describeScenarioMismatch}).
 * </p>
 */
@Data
@NoArgsConstructor
public class ScenarioScope
{

    @JsonProperty("Domain")
    private @Nullable String domain;

    @JsonProperty("Scenario")
    private @Nullable String scenario;

    /**
     * JSON keys under a {@code Scope.Scenarios[i]} entry that bound to no modelled property —
     * per-rule load errors ({@code RulePackageLoader.validateUnknownKeys}), as
     * {@link SubclassScope#getUnknownKeys()}. Populated only at parse time, never serialised.
     */
    @JsonIgnore
    @lombok.Setter(lombok.AccessLevel.NONE)
    @lombok.EqualsAndHashCode.Exclude
    @lombok.ToString.Exclude
    private @Nullable SequencedSet<String> unknownKeys;

    /** The shared empty view every clean instance answers with. */
    private static final SequencedSet<String> NO_UNKNOWN_KEYS = Collections
            .unmodifiableSequencedSet(new LinkedHashSet<>());

    /**
     * A scenario entry.
     *
     * @param aDomain
     *            the domain code
     * @param aScenario
     *            the exact scenario name
     * @return the entry
     */
    public static ScenarioScope of(String aDomain, String aScenario)
    {
        ScenarioScope s = new ScenarioScope();
        s.setDomain(aDomain);
        s.setScenario(aScenario);
        return s;
    }


    /**
     * Jackson's catch-all for unbound JSON keys; records the key name and drops the value.
     *
     * @param name
     *            the unbound JSON key
     * @param value
     *            its value — deliberately unread
     */
    @JsonAnySetter
    void recordUnknownKey(String name, @Nullable Object value)
    {
        if (unknownKeys == null)
        {
            unknownKeys = new LinkedHashSet<>();
        }
        unknownKeys.add(name);
    }


    /**
     * The JSON keys of this entry that bound to no modelled property, in encounter order.
     *
     * @return an unmodifiable view of the collected unknown keys
     */
    public SequencedSet<String> getUnknownKeys()
    {
        return unknownKeys == null ? NO_UNKNOWN_KEYS
                : Collections.unmodifiableSequencedSet(unknownKeys);
    }
}
