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
 * One row of a rule-id map ({@code PLAN-bugfix-corej-rule-per-domain-copies} 3.9, owner ruling R4:
 * <i>"map them to the surviving id"</i>): the value under a removed rule id in a package's or a
 * manifest's {@code ruleIdMap} object.
 *
 * <pre>
 * "ruleIdMap": {
 *   "COREJ-SEND-0938": {"survivor": "COREJ-SEND-0908", "class": "UNION",
 *                       "scope": {"Domains": {"Include": ["CL"]}}}
 * }
 * </pre>
 *
 * <ul>
 * <li>{@code survivor} — the id the removed id was merged into (a later merge of the survivor
 * chains: resolution is transitive, {@code net.cumba.corej.core.RuleIdMap});</li>
 * <li>{@code class} — how the merge moved the rule: {@code UNION}, {@code GENERALISED},
 * {@code ALIGN}, {@code REWRITE} or {@code VERSION-WIDENED} (the register's {@code class} column;
 * the review marker reads it, MD-10);</li>
 * <li>{@code scope} — the removed rule's own {@code Scope} as it was authored: what its id used to
 * cover, in the rule format's {@code Scope} shape.</li>
 * </ul>
 *
 * <p>
 * Keys the parser could not bind are collected ({@link #getUnknownKeys()}) and fail the package
 * load ({@code RulePackageLoader.validateRuleIdMap}), as every package-level key does.
 * </p>
 */
@Data
@NoArgsConstructor
public class RuleIdMapRow
{

    /** The surviving rule id. */
    @JsonProperty("survivor")
    private @Nullable String survivor;

    /** The map class — one of {@code net.cumba.corej.core.RuleIdMap.MAP_CLASSES}. */
    @JsonProperty("class")
    private @Nullable String mapClass;

    /** The removed rule's own {@code Scope}. */
    @JsonProperty("scope")
    private @Nullable Scope scope;

    /** The JSON keys of this row that bound to no modelled property, in encounter order. */
    @JsonIgnore
    @lombok.EqualsAndHashCode.Exclude
    @lombok.ToString.Exclude
    private final SequencedSet<String> unknownKeys = new LinkedHashSet<>();

    /**
     * Jackson's catch-all for unbound JSON keys; records the key name and drops the value.
     *
     * @param name
     *            the unbound JSON key
     * @param value
     *            its value — deliberately unread; only the key's presence is diagnostic
     */
    @JsonAnySetter
    void recordUnknownKey(String name, @Nullable Object value)
    {
        unknownKeys.add(name);
    }


    /**
     * The JSON keys of this row that bound to no modelled property.
     *
     * @return an unmodifiable view of the collected unknown keys
     */
    public SequencedSet<String> getUnknownKeys()
    {
        return Collections.unmodifiableSequencedSet(unknownKeys);
    }

}
