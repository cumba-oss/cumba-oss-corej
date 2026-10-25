package net.cumba.corej.core.model;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.SequencedSet;
import lombok.AccessLevel;
import lombok.Data;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.jspecify.annotations.Nullable;

/**
 * One {@code Match_Datasets} entry of a rule: a dataset joined to the evaluated one — its name,
 * join keys (same-named or sided), join type, declared cardinality, {@code Child} and string-join
 * flags, missing-key handling and filter. Bound by Jackson; the raw keys node is read through the
 * normalised key accessors.
 */
@Data
@NoArgsConstructor
public class MatchDataset
{

    @JsonProperty("Name")
    private @Nullable String name;

    /**
     * Raw {@code Match_Datasets} join keys. Each entry is EITHER a bare string (a <b>same-named</b>
     * key — the column carries the identical name on the primary/left and joined/right sides; the
     * historical shape) OR a JSON object {@code {"left": <col>, "right": <col>}} declaring a
     * <b>differently-named</b> key on each side (the "sided" shape). The sided shape mirrors the
     * Python reference engine, which already accepts it via {@code get_sided_match_keys}
     * ({@code cdisc_rules_engine/utilities/utils.py}) consumed in {@code dataset_preprocessor.py};
     * this field is the Java catch-up (EC-18 / P5c). No shipped rule uses the sided shape yet.
     * <p>
     * Held as a raw {@link JsonNode} so both shapes round-trip faithfully. Consumers read the
     * normalised accessors: {@link #getKeys()} returns the left/primary-side names (byte-identical
     * to the historical {@code List<String>} accessor for the bare-string shape) and
     * {@link #getRightKeys()} returns the joined/right-side names. JSON key {@code "Keys"}.
     */
    @JsonProperty("Keys")
    @Getter(AccessLevel.NONE)
    @Setter(AccessLevel.NONE)
    private @Nullable JsonNode keysNode;

    @JsonProperty("Child")
    private @Nullable Boolean child;

    @JsonProperty("Join_Type")
    private @Nullable String joinType;

    /**
     * The declared shape of this merge ({@code PLAN-merged-evaluation-table} §3.4, MET #12):
     * {@code 1:1}, {@code 1:n}, {@code n:1} or {@code n:m}, left = the evaluated dataset, right =
     * this entry's dataset. A side declared {@code 1} must carry each participating key once, over
     * the WHOLE side (P-16: a duplicate DM key whose subject never appears in the evaluated dataset
     * still counts); a duplicate there is a rule ERROR naming the dataset, the key and the first
     * two duplicate rows — never a silent expansion. Orthogonal to {@link #joinType}.
     *
     * <p>
     * ⭐ <b>{@code null} means {@code n:m}</b>: nothing is checked and a repeating partner key
     * expands the record, which is what every unauthored keyed entry did before the field existed
     * (§2.5). The IG states the cardinality of some entries — a {@code Child: true} entry is
     * {@code n:m} (P-13), a dataset-level RELREC relationship takes RELTYPE's (OD-5, OD-9); an
     * authored value wins there with a log WARNING when it disagrees (MET #12 (c)). The text is
     * kept as authored and parsed by {@link #cardinality()}; an unknown spelling is a load error
     * ({@code RulePackageLoader.checkCardinality}). JSON key {@code "Cardinality"}.
     * </p>
     */
    @JsonProperty("Cardinality")
    private @Nullable String cardinality;

    /**
     * Whether this entry's join keys are compared as <b>text</b> rather than by the sealed
     * {@code KeyPart} type identity ({@code PLAN-join-key-type-identity}; ruling {@code D4-R3}).
     *
     * <p>
     * ⭐⭐ <b>{@code null} means {@code false} — typed identity, which is the DEFAULT
     * ({@code D4-R1}).</b> Owner, 2026-09-22: <i>"I take B 'typed identity everywhere' as default
     * but with optional C 'declared coercion' to overrule … `Join_As_String: true` is agreed."</i>
     * Two key columns whose {@link net.cumba.corej.core.expr.eval.ColumnTypeGate.Kind} differ are
     * not the same key, and a rule that meets such a pair <b>errors</b> rather than joining
     * silently ({@code D4-R2}: <i>"I do not want a silent mismatch"</i>).
     * </p>
     *
     * <p>
     * Setting this to {@code true} is the author's statement that the divergence is understood and
     * the keys should be matched by their rendered text anyway. It applies to <b>every</b> key of
     * the entry, not only a divergent component, so that an entry's behaviour cannot depend on the
     * study. ⚠ Because the rendering is {@code KeyPart.reportingForm()} — the cleaned cell text — a
     * flagged entry compares its <b>numeric</b> keys with floating-point noise (within
     * {@code 1e-12} of the value's decade) folded, rather than exactly.
     * </p>
     *
     * <p>
     * ⛔ There is deliberately no numeric counterpart ({@code D4-R6}). Coercing text to a number is
     * partial ({@code "ABC"} has no numeric value) and it invents identity ({@code "05"},
     * {@code "5.0"} and {@code " 5"} would all collapse onto {@code 5}), so the character side —
     * the wider type — is the only direction offered.
     * </p>
     *
     * <p>
     * ⛔⛔ It has no effect on a {@code Child:true} / {@code RELREC} / {@code SUPP--} entry
     * ({@code D4-R5}): those join a text-carried foreign key against a typed column by design and
     * are excluded from the type check altogether, with their own ruled coercions ({@code JKM R6}).
     * JSON key {@code "Join_As_String"}.
     * </p>
     */
    @JsonProperty("Join_As_String")
    @Getter(AccessLevel.NONE)
    @Setter(AccessLevel.NONE)
    private @Nullable JsonNode joinAsStringNode;

    /**
     * Whether rows whose key is <b>blank</b> — {@code ""} or any
     * {@link net.cumba.datatable.values.MissingValue} — take part in this join
     * ({@code PLAN-join-key-missing-semantics}; register {@code JKM R4}).
     *
     * <p>
     * ⭐⭐ <b>{@code null} means KEEP.</b> Owner, 2026-09-21: <i>"From my point of view the DROP is
     * the bug we need to fix. There is no reason to remove a row from the merge because there is a
     * missing value in one of the keys. Especially if both tables have rows that would match up.
     * Therefore I rule KEEP is the default and DROP must explicitly be authored if needed."</i> ⇒
     * the join surface's default is the <b>opposite</b> of the Check-level {@code Grouping:}
     * default ({@link GroupingSpec#getKeepMissings()}, which stays <b>drop</b>) — deliberately,
     * because grouping <em>collapses</em> blank-keyed rows into one bucket while a join
     * <em>pairs</em> them, so the 2026-08 flood mechanism is not present in the same shape.
     * </p>
     *
     * <p>
     * ⛔ <b>This flag governs PARTICIPATION only, never IDENTITY</b> ({@code JKM R5}, owner: <i>"if
     * they are kept, they are kept as separate identities. a MIS will not join a record with an
     * empty string and a MIS_A will not join a record with a MIS or MIS_B."</i>). Identity is exact
     * with the flag on <b>or</b> off, and it is carried by
     * {@link net.cumba.datatable.values.GroupKeyPolicy.KeyPart} rather than by any rendered key — a
     * stringified key would make a participating {@code MIS} collide with a present {@code "."}.
     * </p>
     *
     * <p>
     * ⚠ The flag judges the key components that join: a key column <b>absent on one side</b> leaves
     * the key ({@code REG-Q3}), so it is never a blank component and an authored {@code false}
     * drops nothing for it. JSON key {@code "keep_missings"} — the same spelling the two grouping
     * surfaces use.
     * </p>
     *
     * <p>
     * ⛔ <b>Honoured by the ordinary keyed join only</b> (the merged view's keyed part,
     * {@code MergedEvaluation}; the D4 entries {@code JoinKeyTypes.governedByKeyTypeCheck} admits).
     * The text-carried family — {@code Child: true}, {@code RELREC}, {@code SUPP--} / {@code SQ*} —
     * keeps a blank key unconditionally — with ONE ruled exception, decided in the shared pairing
     * and not by this flag ({@code PLAN-corej-engine-followups-0e} EF2 (a), owner 2026-10-23; the
     * register row <i>"A RELREC dataset-level link never pairs a blank link value"</i>): a RELREC
     * <b>dataset-level</b> link ({@code IDVARVAL} blank) never pairs a record whose link variable
     * is blank, because SDTMIG 3.4 §8.3 relates the records that have the same value of
     * {@code IDVAR}; such a record is <em>not addressed</em> by the link, so under the entry's
     * default inner join ({@code Join_Type} omitted — every shipped forward-RELREC rule) it leaves
     * the view like any unaddressed record, and under {@code Join_Type: LEFT} it stays, unmatched
     * and not {@code _matched_} (J-a fold R2, by precedent: inner semantics; this is the ruled
     * RELREC exception that overrides {@code JKM R4}'s "no row removed"). Record-level RELREC,
     * SUPP-- and Child keep every blank key as before — so authoring the flag on such an entry (or
     * on a nameless or keyless one) with the non-default {@code false} is a <b>load error</b>
     * saying it has no effect — an authored {@code true} states what they do and is accepted —
     * ({@code RulePackageLoader.checkKeepMissingsOnUngovernedEntry}, the sibling of the
     * {@code Join_As_String} gate on the same predicate). Zero corpus entries author the flag.
     * </p>
     */
    @JsonProperty("keep_missings")
    private @Nullable Boolean keepMissings;

    /**
     * The effective participation policy: {@code true} unless the rule authored {@code false}.
     *
     * @return whether blank-keyed rows take part in this join ({@code JKM R4}: the default is KEEP)
     */
    @JsonIgnore
    public boolean keepMissingKeys()
    {
        return keepMissings == null || keepMissings;
    }


    /**
     * The parsed {@code Cardinality} ({@code PLAN-merged-evaluation-table} §3.4).
     *
     * @return the authored cardinality, or {@code null} when the entry authors none (the IG's
     *         default applies: {@code n:m} for a keyed entry)
     * @throws IllegalArgumentException
     *             for a spelling other than {@code 1:1}, {@code 1:n}, {@code n:1}, {@code n:m} —
     *             the loader turns this into a load error before any execution
     */
    @JsonIgnore
    public net.cumba.datatable.merge.@Nullable Cardinality cardinality()
    {
        return cardinality == null ? null
                : net.cumba.datatable.merge.Cardinality.parse(cardinality);
    }


    /**
     * Whether this entry's join keys compare as rendered text ({@code D4-R3}).
     *
     * <p>
     * ⭐ The <b>absent</b> spelling and an explicit {@code false} mean the same thing — typed
     * identity, the {@code D4-R1} default — mirroring {@link #keepMissingKeys()}, which bakes its
     * own default in rather than leaving every caller to re-derive it from a {@code null}.
     * </p>
     *
     * @return {@code true} only when the entry explicitly declares {@code Join_As_String: true}.
     */
    @JsonIgnore
    public boolean joinKeysAsString()
    {
        return joinAsStringNode != null && joinAsStringNode.isBoolean()
                && joinAsStringNode.booleanValue();
    }


    /**
     * Whether {@code Join_As_String} is present but is <b>not</b> a JSON boolean.
     *
     * <p>
     * ⚠⚠ Held as a raw {@link JsonNode} — like {@link #keysNode} — precisely so this can be
     * answered. Bound as a {@code Boolean}, Jackson silently coerces the <b>strings</b>
     * {@code "true"} / {@code "false"} and numeric {@code 1} / {@code 0}, so a typo'd spelling
     * would take effect instead of being rejected. A flag whose wrong spelling silently works is
     * the no-op shape this stack distrusts, and {@code D4-R2}'s whole point is that nothing about
     * this axis happens silently.
     * </p>
     *
     * @return {@code true} when the value is present and of a non-boolean JSON type.
     */
    @JsonIgnore
    public boolean hasMalformedJoinAsString()
    {
        return joinAsStringNode != null && !joinAsStringNode.isNull()
                && !joinAsStringNode.isBoolean();
    }


    /**
     * The raw {@code Join_As_String} token, for a load-error message.
     *
     * @return its text form, or {@code null} when the field is absent.
     */
    @JsonIgnore
    public @Nullable String rawJoinAsString()
    {
        return joinAsStringNode == null ? null : joinAsStringNode.asText();
    }

    /**
     * The pre-merge filter (phase 5b-J — spec §3.3 / D88c, {@code PLAN-join-match-flag.md} §8): a
     * {@code boolean}-typed expression evaluated against the joined dataset's <b>own</b> rows,
     * <b>before</b> the key index is built. Rows failing it can never become a join partner, so
     * {@code Filter: 'AEOUT == "FATAL"'} + {@code AE._matched_} asks <i>"does this subject have a
     * fatal AE?"</i> without depending on which AE row survives the join collapse.
     *
     * <p>
     * Right-side columns only (a left-side or {@code $}-reference is a stage-A load error — spec
     * §3.3's SPEC CHOICE: a correlated sub-join is a different feature); an unresolvable filter
     * column is a bind error unless declared in {@code Requirements.Variables}, which skips cleanly
     * (D89/D89a). JSON key {@code "Filter"}.
     * </p>
     */
    @JsonProperty("Filter")
    private @Nullable String filter;

    /**
     * Memoised parse of {@link #filter} — computed on first use, shared safely across threads
     * (parsing is deterministic, so a rare double parse is harmless). Never serialised; survives
     * {@code RuleSpecialiser}'s reflective shallow copy (the filter text is never specialised, so
     * the cached tree stays valid). Excluded from equals/hashCode/toString: it is derived state.
     */
    @JsonIgnore
    @Getter(AccessLevel.NONE)
    @Setter(AccessLevel.NONE)
    @lombok.EqualsAndHashCode.Exclude
    @lombok.ToString.Exclude
    private transient net.cumba.corej.core.expr.ast.@Nullable Expr filterExprCache;

    /** Replaces the Lombok setter: a new filter text must drop the memoised parse. */
    public void setFilter(@Nullable String filter)
    {
        this.filter = filter;
        this.filterExprCache = null;
    }


    /**
     * The parsed {@link #filter} expression, or {@code null} when the entry declares none.
     *
     * @throws net.cumba.corej.core.expr.ExpressionException
     *             if the filter text does not parse — the loader's stage-A pass converts this into
     *             a load error ({@code FILTER_INVALID}), so a malformed filter parks the rule
     *             rather than silently filtering nothing or everything
     */
    @JsonIgnore
    public net.cumba.corej.core.expr.ast.@Nullable Expr filterExpr()
    {
        String text = filter;
        if (text == null || text.isBlank())
        {
            return null;
        }
        net.cumba.corej.core.expr.ast.Expr cached = filterExprCache;
        if (cached == null)
        {
            // Canonicalised once here (PLAN-metadata-accessor-default-level V11, runbook W1a
            // MA-r1): the Filter is the one expression surface RulePackageLoader.installNativeExpr
            // does not pass through MetadataOperandMapping, so the metadata-operand lowering and
            // the DATA-level fill of a level-less accessor hold on this path too.
            cached = net.cumba.corej.core.expr.MetadataOperandMapping.canonicalizeMetadataOperands(
                    net.cumba.corej.core.expr.CheckExpressionParser.parse(text));
            filterExprCache = cached;
        }
        return cached;
    }


    /**
     * Left/primary-side join key names. A bare-string entry contributes its own name; a sided
     * {@code {left, right}} entry contributes its {@code left} name. Returns {@code null} when no
     * keys are declared, matching the historical field accessor so existing callers
     * ({@code RelrecEntries}, {@code MergedEvaluation}, {@code ChildEntries}) stay byte-identical
     * for the bare-string shape.
     */
    @JsonIgnore
    public @Nullable List<String> getKeys()
    {
        return sidedKeys("left");
    }


    /**
     * Joined/right-side join key names. A bare-string entry contributes its own name — or, for a
     * <b>qualified</b> bare string {@code Q.V} ({@link #qualifierOf}), the unqualified {@code V}; a
     * sided {@code {left, right}} entry contributes its {@code right} name. Returns {@code null}
     * when no keys are declared. Equal to {@link #getKeys()} whenever every entry is a bare,
     * unqualified string.
     *
     * <p>
     * ⭐ <b>The qualified key</b> ({@code PLAN-rprfdy-offset-tp-join} C1; owner 2026-09-29: <i>"I
     * would like to be able to give a qualified variable like DM.RPATHCD in the join key … The
     * joined data set needs the same variable without the domain qualification, so DM.RPATHCD joins
     * on RPATHCD."</i>): {@code Keys: ["DM.RPATHCD", "RPHASE"]} on entry {@code TP} reads the
     * record side of its first component from the row's bound {@code DM} record (an
     * <em>earlier</em> ordinary {@code inner} entry of the same rule — the loader's gate) and the
     * joined side from {@code TP.RPATHCD}. {@link #getKeys()} keeps {@code DM.RPATHCD} as authored
     * — it is the record-side spelling, and the join-key declaration gate declares it under that
     * name.
     * </p>
     */
    @JsonIgnore
    public @Nullable List<String> getRightKeys()
    {
        return sidedKeys("right");
    }


    /**
     * The entry a qualifier names — the ONE resolution shared by Stage A, the template expansion
     * and the loader's D-SRC gate ({@code PLAN-merged-evaluation-table} W3d): the entry whose
     * {@code Name} equals the qualifier ignoring letter case (P-19 / MET #6), else the entry whose
     * {@code --} template it instantiates ({@code SUPPAE} names {@code SUPP--}; an exact match wins
     * over a template match). {@code null} when none is named.
     *
     * @param aEntries
     *            the rule's entries, possibly {@code null}
     * @param aQualifier
     *            the qualifier as written
     * @return the entry, or {@code null}
     */
    public static @Nullable MatchDataset declaredFor(@Nullable List<MatchDataset> aEntries,
            String aQualifier)
    {
        if (aEntries == null)
        {
            return null;
        }
        for (MatchDataset m : aEntries)
        {
            if (m != null && aQualifier.equalsIgnoreCase(m.getName()))
            {
                return m;
            }
        }
        for (MatchDataset m : aEntries)
        {
            if (m != null && instantiatesTemplate(m.getName(), aQualifier))
            {
                return m;
            }
        }
        return null;
    }


    /**
     * Whether {@code aQualifier} is an instance of the {@code --} template {@code aName}: the same
     * text before and after the {@code --} (ignoring letter case, P-19), with a non-empty domain in
     * its place — the shape {@code DatasetIdentity.resolveWildcard} produces ({@code SUPP--} →
     * {@code SUPPAE}). A name with no {@code --} is not a template of anything.
     *
     * @param aName
     *            an entry name, possibly {@code null}
     * @param aQualifier
     *            the concrete qualifier
     * @return whether the qualifier instantiates the template
     */
    public static boolean instantiatesTemplate(@Nullable String aName, String aQualifier)
    {
        if (aName == null)
        {
            return false;
        }
        int at = aName.indexOf("--");
        if (at < 0)
        {
            return false;
        }
        String prefix = aName.substring(0, at);
        String suffix = aName.substring(at + 2);
        return aQualifier.length() > prefix.length() + suffix.length()
                && aQualifier.regionMatches(true, 0, prefix, 0, prefix.length())
                && aQualifier.regionMatches(true, aQualifier.length() - suffix.length(), suffix, 0,
                        suffix.length());
    }


    /**
     * The qualifier of a bare qualified key element — {@code "DM"} for {@code "DM.RPATHCD"} — or
     * {@code null} for an unqualified name. A key is qualified when it carries exactly one
     * {@code .} with text on both sides; nothing else is read into it (a {@code --} or {@code &}
     * inside either part is the loader's business, {@code checkQualifiedKeys}).
     *
     * @param aBareKey
     *            a bare-string key element
     * @return its qualifier, or {@code null}
     */
    public static @Nullable String qualifierOf(String aBareKey)
    {
        int dot = aBareKey.indexOf('.');
        if (dot <= 0 || dot == aBareKey.length() - 1 || aBareKey.indexOf('.', dot + 1) >= 0)
        {
            return null;
        }
        return aBareKey.substring(0, dot);
    }


    /**
     * Per key element, its qualifier ({@link #qualifierOf}) — {@code null} for an unqualified bare
     * string and for every sided element (a dotted side inside a sided element is a load error,
     * {@code D-SIDED}, never a qualifier). Index-aligned with {@link #getKeys()} for a well-formed
     * list; empty when no keys are declared.
     *
     * @return the qualifiers, position-wise
     */
    @JsonIgnore
    public List<@Nullable String> keyQualifiers()
    {
        List<@Nullable String> out = new ArrayList<>();
        if (keysNode == null || keysNode.isNull() || !keysNode.isArray())
        {
            return out;
        }
        for (JsonNode n : keysNode)
        {
            if (n.isTextual())
            {
                out.add(qualifierOf(n.asText()));
            }
            else if (n.isObject())
            {
                out.add(null);
            }
        }
        return out;
    }


    /** {@code true} when at least one key element is a bare qualified string ({@code Q.V}). */
    @JsonIgnore
    public boolean hasQualifiedKeys()
    {
        for (String q : keyQualifiers())
        {
            if (q != null)
            {
                return true;
            }
        }
        return false;
    }


    /**
     * The first sided {@code {left, right}} element whose {@code left} or {@code right} is a dotted
     * name, as its text — or {@code null} when there is none. The qualified form is a <b>bare
     * string only</b> ({@code D-SIDED}; owner: <i>"I don't want this group=[{left: DM.RPATHCD,
     * right: RPATHCD}, RPHASE] but only a single group=[DM.RPATHCD, RPHASE]"</i>), so the loader
     * turns this into a load error naming the bare spelling.
     *
     * @return the dotted side's text, or {@code null}
     */
    @JsonIgnore
    public @Nullable String dottedSidedElement()
    {
        if (keysNode == null || !keysNode.isArray())
        {
            return null;
        }
        for (JsonNode n : keysNode)
        {
            if (!n.isObject())
            {
                continue;
            }
            for (String side : List.of("left", "right"))
            {
                JsonNode s = n.get(side);
                if (s != null && s.isTextual() && qualifierOf(s.asText()) != null)
                {
                    return s.asText();
                }
            }
        }
        return null;
    }


    /**
     * A description of the first malformed {@code Keys} element, or {@code null} when every element
     * is usable ({@code PLAN-join-key-type-identity}, review round 2).
     *
     * <p>
     * ⛔⛔ <b>Validated PER ELEMENT, and that is the point.</b> {@link #sidedKeys} <b>skips</b> an
     * element it cannot read a side from, so the two lists can be equal in length while describing
     * different things — {@code [{"left":"A"}, {"right":"B"}]} yields {@code ["A"]} and
     * {@code ["B"]}, sizes 1 and 1, and the engine would join {@code A} against {@code B} as ONE
     * component when the author declared two. A size comparison is a <em>proxy</em> for "every
     * element is usable", and the proxy is satisfiable without the property. An element skipped on
     * <b>both</b> sides ({@code {}}, a non-textual side, a {@code null} element) is the same class:
     * sizes agree and the component silently leaves the join, widening every match.
     * </p>
     *
     * @return the offending element's description, or {@code null} when the list is well formed.
     */
    @JsonIgnore
    public @Nullable String malformedKeyElement()
    {
        return malformedKeyElementOf(keysNode);
    }


    /**
     * {@link #malformedKeyElement()} over any key list in the {@code Keys} shape — shared with the
     * rule-level {@code Supp_Keys} ({@code Rule.getSuppKeys()},
     * {@code PLAN-merged-evaluation-table} W3f), so the two sided-key lists cannot judge an element
     * differently.
     *
     * @param aKeys
     *            the raw list, possibly {@code null}
     * @return the offending element's description, or {@code null} when the list is well formed
     */
    public static @Nullable String malformedKeyElementOf(@Nullable JsonNode aKeys)
    {
        if (aKeys == null || aKeys.isNull() || !aKeys.isArray())
        {
            return null;
        }
        for (JsonNode n : aKeys)
        {
            if (n.isTextual())
            {
                continue;
            }
            if (!n.isObject())
            {
                return "element " + n + " is neither a column name nor a {left, right} pair";
            }
            JsonNode left = n.get("left");
            JsonNode right = n.get("right");
            if (left == null || !left.isTextual() || right == null || !right.isTextual())
            {
                return "element " + n + " must declare BOTH \"left\" and \"right\" as strings";
            }
        }
        return null;
    }

    /**
     * One key a sided {@code Keys} element carries beside {@code left} / {@code right}, with the
     * element's own keys (so a hint never proposes a side the element already has).
     */
    public record StrayElementKey(int index, String key, java.util.Set<String> present)
    {

        /** Defensive, unmodifiable copy — the pattern {@link RuleCheck} uses for its map. */
        public StrayElementKey
        {
            present = Collections.unmodifiableSet(new LinkedHashSet<>(present));
        }
    }

    /**
     * Every key of a sided {@code {left, right}} element that is neither side, with the element's
     * index ({@code PLAN-rule-unknown-keys-gate}). {@link #sidedKeys} reads exactly {@code left}
     * and {@code right} and ignores the rest, so {@code {"left": "A", "right": "B", "lfet": "C"}}
     * used to join on {@code A}/{@code B} with the extra key dropped; the loader's
     * {@code validateUnknownKeys} makes each one a load error. Bare-string elements and malformed
     * elements ({@link #malformedKeyElement}) contribute nothing here.
     *
     * @return the stray keys in element order, empty for a well-formed list
     */
    @JsonIgnore
    public List<StrayElementKey> strayElementKeys()
    {
        return strayElementKeysOf(keysNode);
    }


    /**
     * {@link #strayElementKeys()} over any key list in the {@code Keys} shape (shared with
     * {@code Supp_Keys}, W3f).
     *
     * @param aKeys
     *            the raw list, possibly {@code null}
     * @return the stray keys in element order, empty for a well-formed list
     */
    public static List<StrayElementKey> strayElementKeysOf(@Nullable JsonNode aKeys)
    {
        List<StrayElementKey> out = new ArrayList<>();
        if (aKeys == null || !aKeys.isArray())
        {
            return out;
        }
        int index = 0;
        for (JsonNode n : aKeys)
        {
            if (n.isObject())
            {
                java.util.Set<String> present = new LinkedHashSet<>();
                n.fieldNames().forEachRemaining(present::add);
                for (String k : present)
                {
                    if (!"left".equals(k) && !"right".equals(k))
                    {
                        out.add(new StrayElementKey(index, k, present));
                    }
                }
            }
            index++;
        }
        return out;
    }


    /** {@code true} when at least one key entry is a sided {@code {left, right}} object. */
    @JsonIgnore
    public boolean hasSidedKeys()
    {
        if (keysNode == null || !keysNode.isArray())
        {
            return false;
        }
        for (JsonNode n : keysNode)
        {
            if (n.isObject())
            {
                return true;
            }
        }
        return false;
    }


    /**
     * Programmatic setter — stores a same-named key list (every element becomes a bare string
     * entry). Sided keys are only authored via JSON, so there is no {@code List}-based sided
     * setter.
     */
    public void setKeys(@Nullable List<String> keys)
    {
        if (keys == null)
        {
            this.keysNode = null;
            return;
        }
        ArrayNode arr = JsonNodeFactory.instance.arrayNode();
        for (String k : keys)
        {
            arr.add(k);
        }
        this.keysNode = arr;
    }


    private @Nullable List<String> sidedKeys(String side)
    {
        if (keysNode == null || keysNode.isNull() || !keysNode.isArray())
        {
            return null;
        }
        List<String> out = new ArrayList<>();
        for (JsonNode n : keysNode)
        {
            if (n.isTextual())
            {
                String key = n.asText();
                String qualifier = "right".equals(side) ? qualifierOf(key) : null;
                // The joined side of a qualified key is the unqualified name (C1).
                out.add(qualifier == null ? key : key.substring(qualifier.length() + 1));
            }
            else if (n.isObject())
            {
                JsonNode s = n.get(side);
                if (s != null && s.isTextual())
                {
                    out.add(s.asText());
                }
            }
        }
        return out;
    }

    /**
     * JSON keys under this {@code Match_Datasets} entry that bound to no modelled property
     * ({@code PLAN-match-datasets-wildcard}, T1-3). The mapper runs with
     * {@code FAIL_ON_UNKNOWN_PROPERTIES} disabled, so without this collector a misspelled key —
     * {@code Join_type}, {@code Keep_Missings}, {@code filter} — was dropped at parse and the join
     * ran on its default. Read by {@code RulePackageLoader.checkMatchDatasetKeys}, which makes
     * every collected key a load error. Mirrors {@link DatasetScope#getUnknownKeys()}.
     *
     * <p>
     * ⚑ {@code Wildcard} lands here too: it was bound since the monorepo and read by nothing, and
     * is retired (the gate names it as such). Populated only at parse time, never serialised, and
     * excluded from {@code equals} / {@code hashCode} / {@code toString}. ⚠ A copy made through a
     * JSON round trip ({@code TokenExpander.substituteMatchDatasets}) does not carry it, while
     * {@code RuleSpecialiser}'s reflective copy does (it copies a final collection's content). Both
     * run after the load gates, at execution time, on rules that have already passed them.
     * </p>
     */
    @JsonIgnore
    @Getter(AccessLevel.NONE)
    @Setter(AccessLevel.NONE)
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
     * The JSON keys of this entry that bound to no modelled property, in encounter order.
     *
     * @return an unmodifiable view of the collected unknown keys
     */
    @JsonIgnore
    public SequencedSet<String> getUnknownKeys()
    {
        return Collections.unmodifiableSequencedSet(unknownKeys);
    }

}
