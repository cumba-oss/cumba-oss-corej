package net.cumba.corej.core.gen;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;
import lombok.CustomLog;
import net.cumba.corej.core.RulePackageLoader;
import net.cumba.corej.core.exec.ScopeVariableEntry;
import net.cumba.corej.core.exec.ScopeVariableSource;
import net.cumba.corej.core.expr.ExpressionPrinter;
import net.cumba.corej.core.expr.OperandClassifier;
import net.cumba.corej.core.expr.OperandKind;
import net.cumba.corej.core.expr.ast.Expr;
import net.cumba.corej.core.expr.eval.FunctionDescriptor;
import net.cumba.corej.core.expr.eval.FunctionRegistry;
import net.cumba.corej.core.expr.eval.NameSlots;
import net.cumba.corej.core.expr.eval.Parameter;
import net.cumba.corej.core.model.CheckCondition;
import net.cumba.corej.core.model.CheckConditionAll;
import net.cumba.corej.core.model.CheckConditionAny;
import net.cumba.corej.core.model.CheckConditionExpression;
import net.cumba.corej.core.model.CheckConditionNot;
import net.cumba.corej.core.model.Outcome;
import net.cumba.corej.core.model.OutputVariableToken;
import net.cumba.corej.core.model.Rule;
import net.cumba.corej.core.model.RuleCore;
import net.cumba.datatable.DataTableMeta;
import org.jspecify.annotations.Nullable;

/**
 * Expands template rules containing wildcard variable names into concrete rules by matching against
 * actual dataset columns.
 * <p>
 * Wildcard markers in variable names (lowercase characters in otherwise uppercase CDISC names):
 * <ul>
 * <li>{@code *} (prefix) — any characters (root), regex {@code (.+)}</li>
 * <li>{@code xx} — zero-padded 2-digit index, regex {@code (\d{2})}</li>
 * <li>{@code zz} — zero-padded 2-digit index, regex {@code (\d{2})}</li>
 * <li>{@code y} — non-zero-padded integer index, regex {@code (\d+)}</li>
 * <li>{@code w} — single digit index, regex {@code (\d)}</li>
 * </ul>
 * A name is a wildcard if it starts with {@code *} or contains any lowercase letter. Since CDISC
 * variable names are always uppercase, there is no ambiguity.
 * <p>
 * Expansion works on both the legacy operator-leaf Check model and a <strong>native
 * expression</strong> Check ({@code CheckConditionExpression}). For a native expression, every bare
 * wildcard column reference ({@code TRTxxPN}, {@code *FL}, {@code *GRyN}, …) is expanded wherever
 * it occurs — exists-family operands ({@code var_exists(TRTxxPN)}), boolean/value function
 * arguments ({@code not empty(*FN)}), group-operator name operands
 * ({@code has_multiple_values_for(TRTxxPN,
 * TRTxxP)}, {@code is_unique_relationship(...)}), comparison / membership operands
 * ({@code *FN not in [0, 1]}), and {@code group=}/{@code within=} list keywords. A wildcard
 * <em>string literal</em> is expanded only at a name slot ({@code var_exists("TRTxxPN")},
 * {@code var_label("TRTxxPN")}; {@link #isExpandableNameSlot(Expr.Call, int)}); value-position
 * strings and regex literals are never expanded, and the engine's own {@code ${*}} membership and
 * {@code --}-prefix domain wildcards are out of scope ({@link #isWildcard} excludes them).
 * Production loads the native {@code rules/} corpus, so without this path the shipped wildcard
 * rules would test literally-named columns ({@code TRTxxPN}, {@code *FN}, …) that never exist.
 */
@CustomLog
public final class WildcardExpander
{

    private WildcardExpander()
    {
    }

    /**
     * Outcome of {@link #tryExpand(Rule, DataTableMeta)}. Tells the caller whether the rule carries
     * real wildcard tokens that need column-name expansion, and if so whether any dataset columns
     * matched. Distinguishing these three states lets {@code DatasetRuleResolver} route each rule
     * to exactly one downstream pipeline (run as concrete rule, run the expansions, or skip with an
     * audit row) — replacing the previous heuristic-based filters that conflated "looks like a
     * wildcard" with "is a column-name template".
     */
    public sealed interface ExpansionResult
            permits
            ExpansionResult.Expanded,
            ExpansionResult.NotApplicable,
            ExpansionResult.NoMatch
    {

        /**
         * Rule was a template and produced one or more concrete expanded rules (the dataset has
         * columns matching every wildcard pattern). The caller adds {@code rules} directly to the
         * executed set; the source rule itself is not separately executed.
         *
         * @param rules
         *            the concrete rules, never empty
         * @param dropped
         *            the reason for every expansion that was minted and then dropped — a token
         *            surviving substitution, a join key the dataset does not carry
         *            ({@code TokenExpander}); empty for the wildcard mechanism. A partial drop is a
         *            "cannot check this one" case exactly like a total one, so the caller records
         *            it as an audit row rather than letting it vanish into a log line
         *            ({@code PLAN-expansion-token-delimiters} S7)
         */
        record Expanded(List<Rule> rules, List<String> dropped) implements ExpansionResult
        {

            /** Copies both lists. */
            public Expanded
            {
                rules = List.copyOf(rules);
                dropped = List.copyOf(dropped);
            }


            /** An expansion that dropped nothing. */
            public Expanded(List<Rule> rules)
            {
                this(rules, List.of());
            }
        }


        /**
         * Rule has no real wildcard tokens in its Check (parsing showed every lowercase run was an
         * "unknown marker → literal"). The caller treats the rule as a normal concrete rule and
         * runs it as-is. This is the path for the literal-mixed-case false positives the legacy
         * heuristic flagged (e.g. CDISC-CG0570's {@code "Screen Failure"}, {@code "Char"}, regex
         * literals).
         */
        record NotApplicable() implements ExpansionResult
        {
        }


        /**
         * Rule has real wildcards but no dataset column matches. The caller drops the rule with an
         * audit reason; running the un-expanded template would silently produce zero violations on
         * a non-existent column reference.
         */
        record NoMatch(String reason) implements ExpansionResult
        {
        }
    }

    /**
     * Single source-of-truth wildcard classifier. Walks the rule's Check tree, parses each
     * candidate name into a {@link WildcardPattern}, and decides:
     * <ul>
     * <li>If no candidate has any real wildcard tokens (every lowercase run parsed as an "unknown
     * marker → literal"), returns {@link ExpansionResult.NotApplicable}.</li>
     * <li>Otherwise calls {@link #expand(Rule, DataTableMeta)}; non-empty result is wrapped as
     * {@link ExpansionResult.Expanded}, empty result becomes {@link ExpansionResult.NoMatch}.</li>
     * </ul>
     * Replaces the legacy {@code containsWildcards} filter predicate: callers no longer guess
     * whether a rule is a template, they ask the expander directly and act on the returned variant.
     */
    public static ExpansionResult tryExpand(Rule rule, DataTableMeta meta)
    {
        if (!isTemplate(rule))
        {
            return new ExpansionResult.NotApplicable();
        }
        List<Rule> expanded = expand(rule, meta);
        if (expanded.isEmpty())
        {
            return new ExpansionResult.NoMatch("Template did not match any columns in dataset");
        }
        return new ExpansionResult.Expanded(expanded);
    }


    /**
     * Fix #147 — the expansion entry point that can also read data <em>outside</em> the dataset
     * under validation. A rule carrying an {@code Expansion:} block is routed to
     * {@link TokenExpander}; every other rule takes the two-arg path unchanged.
     *
     * <p>
     * The two mechanisms are deliberately separate walks over the same rule and are rejected in
     * combination at load ({@code RulePackageLoader.validateExpansionDirectives}). They differ in
     * kind, not degree: the engine-owned {@code xx}/{@code y}/{@code zz}/{@code w} markers are
     * fixed, match <em>inside</em> a name and read only this dataset's columns, whereas a declared
     * token is an exact string whose values may come from anywhere {@link TokenExpander.Context}
     * reaches.
     * </p>
     *
     * @param rule
     *            the rule to expand
     * @param meta
     *            the metadata of the dataset under validation
     * @param ctx
     *            the foreign-data inputs a declared-token source may read
     * @return the expansion outcome
     */
    public static ExpansionResult tryExpand(Rule rule, DataTableMeta meta,
            TokenExpander.Context ctx)
    {
        if (rule.getCheck() != null && rule.getExpansion() != null
                && !rule.getExpansion().isEmpty())
        {
            return TokenExpander.tryExpand(rule, meta, ctx);
        }
        return tryExpand(rule, meta, ctx.foreign());
    }


    /**
     * {@link #tryExpand(Rule, DataTableMeta)} with the foreign-metadata source a QUALIFIED marker
     * template expands over ({@code PLAN-merged-evaluation-table} W3d, N28 per MQ6): a
     * {@code J.TRTxxP} enumerates the columns of the dataset the rule's {@code Match_Datasets}
     * entry {@code J} names (the merged schema's {@code J.} names — its real columns, never a SUPP
     * qualifier), read through the join; without a source it enumerates nothing.
     *
     * @param rule
     *            the rule to expand
     * @param meta
     *            the metadata of the dataset under validation
     * @param foreign
     *            the foreign-metadata source, or {@code null}
     * @return the expansion outcome
     */
    public static ExpansionResult tryExpand(Rule rule, DataTableMeta meta,
            @Nullable ScopeVariableSource foreign)
    {
        if (!isTemplate(rule))
        {
            return new ExpansionResult.NotApplicable();
        }
        List<Rule> expanded = expand(rule, meta, foreign);
        if (expanded.isEmpty())
        {
            return new ExpansionResult.NoMatch("Template did not match any columns in dataset");
        }
        return new ExpansionResult.Expanded(expanded);
    }


    /**
     * Whether {@code rule} is an engine-owned wildcard <b>template</b> — the one decision both
     * {@code tryExpand} overloads make before expanding (anything else is
     * {@link ExpansionResult.NotApplicable}). A rule has a Check and some level of it carries a
     * real marker ({@link #hasRealWildcards}).
     *
     * <p>
     * ⚑ Plan C §3.3: a marker in ANY declared level makes the rule a template — the substitution
     * rewrites every level, so the detection must span every level too, or a weaker level would
     * keep its unresolved token as a literal column name.
     * </p>
     *
     * <p>
     * ⭐ The loader's template-only gates ({@code RulePackageLoader}: {@code wildcardExclude} and
     * {@code skipIfLibraryDefined: true} on a non-template are load errors,
     * {@code PLAN-silently-ignored-authoring-inputs} E2 / E3) call this same method, so the gate
     * refuses exactly what the expander ignores; {@code WildcardExpansionPostFilterTest} pins the
     * two together. A {@code varname()} cursor rule is not a template: its {@code "DT"} /
     * {@code stem=} literal is a string, never a collected name.
     * </p>
     *
     * @param rule
     *            the rule to classify
     * @return whether the expander treats it as a template
     */
    public static boolean isTemplate(Rule rule)
    {
        return rule.getCheck() != null
                && rule.checkConditions().stream().anyMatch(WildcardExpander::hasRealWildcards);
    }


    /**
     * Whether {@code check} carries at least one <b>real</b> engine-owned wildcard marker — i.e. a
     * candidate name whose lowercase runs parse to an actual capture group ({@code xx}, {@code zz},
     * {@code y}, {@code w}) or that starts with {@code *}. False for the literal mixed-case names
     * the loose {@link #isWildcard} heuristic flags ({@code "Char"}, {@code "Screen Failure"},
     * {@code "TRTyyP"}).
     *
     * @param check
     *            the Check tree to inspect
     * @return whether any name is a real column-name template
     */
    public static boolean hasRealWildcards(CheckCondition check)
    {
        for (String candidate : collectWildcardNames(check))
        {
            if (!WildcardPattern.parse(candidate).groupNames().isEmpty())
            {
                return true;
            }
        }
        return false;
    }


    /**
     * Returns {@code true} if the rule's Check tree contains any wildcard variable names that
     * should be expanded — checks both leaf {@code name} and leaf {@code value} positions.
     * <p>
     * Note: this uses the loose {@link #isWildcard} heuristic which can flag literal mixed- case
     * strings (e.g. {@code "Char"}, {@code "Screen Failure"}) as wildcards. Prefer
     * {@link #tryExpand(Rule, DataTableMeta)} when the goal is to decide whether a rule is a
     * column-name template — that method runs the parser and only treats real wildcard tokens
     * ({@code *}, {@code xx}, {@code zz}, {@code y}, {@code w}) as wildcards.
     */
    public static boolean containsWildcards(Rule rule)
    {
        if (rule.getCheck() == null)
        {
            return false;
        }
        Set<String> wildcards = collectWildcardNames(rule);
        return !wildcards.isEmpty();
    }


    /**
     * Compiled column-matching regex for a {@code Requirements.Variables} entry written with the
     * wildcard markers ({@code xx}, {@code zz}, {@code y}, {@code w}, or a {@code *} root prefix),
     * or {@code null} when the entry carries no real marker (a concrete uppercase name, or a
     * mixed-case literal whose lowercase runs are all "unknown marker → literal", e.g.
     * {@code "Char"} or {@code "TRTyyP"} — {@code yy} is not a marker). The regex is the same
     * case-insensitive anchored pattern {@link #expand} matches against the dataset columns, so the
     * scope gate and the Check-side expansion agree on which concrete columns satisfy a template.
     * Used by {@link net.cumba.corej.core.exec.ScopeMatcher} to give wildcard scope entries
     * at-least-one-column matching semantics — without it the gate tests the marker text literally
     * ({@code TRTxxP}) and skips the rule even when a concrete column ({@code TRT01P}) exists.
     *
     * @param entry
     *            the {@code Requirements.Variables} All/Any/None entry to inspect
     * @return the compiled anchored pattern, or {@code null} when the entry is a literal
     */
    public static @Nullable Pattern scopeVariableWildcardPattern(String entry)
    {
        // ⚠⚠ Compile the VARIABLE half. Compiling the raw entry put the `:N` inside the anchored
        // regex, which then matched no column at all — the same silent universal skip as trap 2
        // (PLAN-variable-type-requirements §6 trap 3).
        ScopeVariableEntry parsed = ScopeVariableEntry.parse(entry);
        if (parsed.isQualified())
        {
            // ⚠ Review round 1, finding 7: reading the variable half WIDENED this method's
            // contract without saying so. `DM.TRTxxP` used to answer null (the whole string is not
            // a wildcard); reading the half would return a pattern that the caller then matches
            // against the PRIMARY dataset's columns, with the qualifier silently gone. No caller
            // passes a dotted value today — ScopeMatcher passes the variable half already — so
            // this restores the old contract rather than fixing a live defect.
            return null;
        }
        String variable = parsed.variable();
        if (!isWildcard(variable))
        {
            return null;
        }
        WildcardPattern pat = WildcardPattern.parse(variable);
        return pat.groupNames().isEmpty() ? null : pat.regex();
    }


    /**
     * The index-template view of a <b>published</b> variable name
     * ({@code PLAN-library-template-label-resolution}): the compiled pattern and its marker list
     * for a name that carries at least one of the engine's index markers ({@code xx}, {@code zz},
     * {@code y}, {@code w}) and no {@code *} root — {@code TRTxxP}, {@code PxxSw},
     * {@code AVALCATy}. {@code null} for a literal name ({@code TRTSDT}), for a stem ({@code *SDT}:
     * a stem resolves by suffix, never by pattern — see
     * {@code net.cumba.corej.core.metadata.LibraryTemplates}) and for a mixed-case literal whose
     * lowercase runs are no marker ({@code TRTyyP}, which {@link WildcardPattern#parse} quotes).
     *
     * <p>
     * It is the SAME compiled pattern {@link #scopeVariableWildcardPattern} gives the scope gate
     * and {@code LibraryLists.substituteNamingTemplates} the core-variable walks, so the three
     * cannot disagree about which concrete columns a template names.
     * </p>
     *
     * @param publishedName
     *            a name as the CDISC Library publishes it
     * @return the template, or {@code null} when the name is not an index template
     */
    public static @Nullable WildcardPattern indexTemplate(String publishedName)
    {
        if (publishedName == null || publishedName.startsWith("*") || !isWildcard(publishedName))
        {
            return null;
        }
        WildcardPattern pat = WildcardPattern.parse(publishedName);
        return pat.groupNames().isEmpty() ? null : pat;
    }


    /**
     * Expands a template rule into concrete rules by matching wildcard names against the dataset's
     * column names.
     *
     * @param templateRule
     *            the template rule with wildcard names in its Check
     * @param meta
     *            the dataset metadata to match columns against
     * @return list of expanded rules (may be empty if no columns match)
     */
    public static List<Rule> expand(Rule templateRule, DataTableMeta meta)
    {
        return expand(templateRule, meta, null);
    }


    /**
     * {@link #expand(Rule, DataTableMeta)} with the foreign-metadata source a qualified template
     * enumerates (W3d, N28): a wildcard name {@code J.TRTxxP} is matched against the
     * {@code J.}-prefixed column names of the dataset the rule declares as {@code J} (ignoring the
     * qualifier's case, P-19), a bare name against the primary's own — so the two never see each
     * other's columns, and the concrete reference minted for the qualified one is the dotted
     * {@code J.TRT01P} the join serves.
     *
     * @param templateRule
     *            the template rule with wildcard names in its Check
     * @param meta
     *            the dataset metadata to match bare names against
     * @param foreign
     *            the foreign-metadata source, or {@code null} (a qualified template matches
     *            nothing)
     * @return list of expanded rules (may be empty if no columns match)
     */
    public static List<Rule> expand(Rule templateRule, DataTableMeta meta,
            @Nullable ScopeVariableSource foreign)
    {
        Set<String> wildcardNames = collectWildcardNames(templateRule);
        if (wildcardNames.isEmpty())
        {
            return List.of();
        }

        // Collect all column names from the dataset
        List<String> primaryColumns = new ArrayList<>(meta.getColumnCount());
        for (int i = 0; i < meta.getColumnCount(); i++)
        {
            primaryColumns.add(meta.getColumn(i).getName());
        }
        // W3d (N28): the column list a qualified wildcard name is matched against — the declared
        // join's real columns under its qualifier — memoised per qualifier
        Map<String, List<String>> qualifiedColumns = new LinkedHashMap<>();

        // Build regex patterns for each wildcard name.
        Map<String, WildcardPattern> patterns = new LinkedHashMap<>();
        for (String wc : wildcardNames)
        {
            patterns.put(wc, WildcardPattern.parse(wc));
        }

        // Fix #84 (Group B / B4) — empty-suffix pairing setup. A bare "*" leaf parses to
        // ^(.+)$ and would seed one candidate tuple per column (unbounded explosion). It is
        // allowed ONLY when co-anchored by a sibling "*N"/"*C" leaf sharing the root; the tuples
        // are then seeded from the ANCHORED side (Step 3 skips the bare-* pattern). A bare "*"
        // with no "*N"/"*C" anchor is rejected here (guarded) so it can never explode.
        //
        // The bare-* machinery keys off a "*" in a NAME (target-variable) position only. A literal
        // "*" appearing in a leaf VALUE / RHS position — `not contains(var_label("LIBRARY"), "*")`
        // in CDISC-AD0018 / AD0708 / AD0709 / PMDA-AD0018, where the "*" is arg 1 of contains() —
        // is NOT a bare-* target and must neither trigger the guard/WARNING nor change the seed
        // set; those rules expand exactly as they did before Fix #84.
        // ⚠ Spelling corrected 2026-09-21: this named `library_variable_label not contains
        // "*"`,
        // the pre-typed-engine form, which is no longer in the corpus.
        boolean hasBareStar = templateRule.checkConditions().stream()
                .anyMatch(WildcardExpander::hasNamePositionBareStar);
        if (hasBareStar)
        {
            boolean hasPairAnchor = patterns.values().stream()
                    .anyMatch(p -> "*N".equals(p.original()) || "*C".equals(p.original()));
            if (!hasPairAnchor)
            {
                String id = templateRule.effectiveId();
                LOGGER.log(System.Logger.Level.WARNING, "Wildcard template " + id
                        + " has a bare '*' leaf with no '*N'/'*C' anchor"
                        + " sibling — refusing to expand (would seed one tuple per column)");
                return List.of();
            }
        }

        // Fix #84 — anchored-secondary filters. wildcardExclude drops secondary columns matching
        // any exclusion pattern (blacklist, AD0376/AD1011); wildcardPairCatalogue keeps only
        // catalogued CDISC-standard secondaries (whitelist, AD1012A). Both apply to the non-bare
        // (anchored *N/*C) patterns only — the bare "*" primary resolves per tuple and is never
        // filtered.
        List<Pattern> excludePatterns = new ArrayList<>();
        List<String> excludeNames = templateRule.getWildcardExclude();
        if (excludeNames != null)
        {
            for (String ex : excludeNames)
            {
                if (ex != null && !ex.isBlank())
                {
                    excludePatterns.add(WildcardPattern.parse(ex).regex());
                }
            }
        }
        boolean useCatalogue = Boolean.TRUE.equals(templateRule.getWildcardPairCatalogue());

        // Fix #23 — mixed-group support. Earlier the expander required every
        // wildcard in one rule to share the same capture-group list and bailed
        // when a rule mixed e.g. {@code TRTxxP} ({@code [xx]}) with
        // {@code TRxxPGy} ({@code [xx, y]}). The new algorithm:
        // 1. Collects per-pattern matches as instances (column, captured
        // group→value).
        // 2. Identifies the union of all group names across all patterns.
        // 3. Seeds candidate tuples (full assignments over the union) from
        // patterns whose own group set equals the union — those are the
        // only patterns whose individual matches directly determine a
        // full tuple. (Same-group multi-wildcard rules: every pattern is
        // a seed; mixed-group rules: the wider patterns seed.)
        // 4. For each candidate tuple, computes each pattern's concrete
        // column by either looking up an instance whose partial capture
        // agrees with the tuple, or — when none — calling
        // {@link WildcardPattern#buildConcreteName} with the tuple's
        // values projected onto the pattern's own group list. The latter
        // handles {@code not_exists} leaves whose target column doesn't
        // exist in the dataset but should still be checked.
        // 5. Falls back to a cross-join across all anchored patterns when
        // no single pattern covers the union (disjoint-group rules — not
        // exercised by shipped rules today, but kept for completeness).

        // Step 1 — per-pattern instances.
        Map<String, net.cumba.corej.core.model.WildcardFilter> filters = templateRule
                .getWildcards();
        Map<String, List<Map.Entry<String, Map<String, String>>>> instances = new LinkedHashMap<>();
        for (var entry : patterns.entrySet())
        {
            String wcName = entry.getKey();
            WildcardPattern pat = entry.getValue();
            // Fix #84 — the anchored-secondary filters apply to non-bare patterns only. The bare
            // "*" primary must keep matching every column so it can resolve to the primary of an
            // anchored tuple; it never seeds (Step 3), so it can't explode.
            boolean isBareStar = "*".equals(pat.original());
            List<Map.Entry<String, Map<String, String>>> list = new ArrayList<>();
            for (String col : columnsFor(wcName, primaryColumns, qualifiedColumns, templateRule,
                    foreign))
            {
                Matcher m = pat.regex().matcher(col);
                if (m.matches())
                {
                    // Fix #84 — drop excluded / non-catalogued secondary columns before they can
                    // seed a tuple.
                    if (!isBareStar && isExcludedSecondary(col, excludePatterns, useCatalogue))
                    {
                        continue;
                    }
                    Map<String, String> captured = new LinkedHashMap<>();
                    for (int g = 0; g < pat.groupNames().size(); g++)
                    {
                        captured.put(pat.groupNames().get(g), m.group(g + 1));
                    }
                    // Fix #24: drop instances whose captured group values fall outside the
                    // rule's wildcards filter. Numeric markers (xx, zz, y, w) parse as
                    // integers; the * group (root) is never numeric and so is never filtered.
                    if (filters != null && !filters.isEmpty()
                            && !satisfiesFilters(captured, filters))
                    {
                        continue;
                    }
                    list.add(Map.entry(col, captured));
                }
            }
            instances.put(wcName, list);
        }
        boolean anyAnchor = false;
        for (List<?> list : instances.values())
        {
            if (!list.isEmpty())
            {
                anyAnchor = true;
                break;
            }
        }
        if (!anyAnchor)
        {
            return List.of();
        }

        // Step 2 — union of all group names.
        Set<String> unionGroups = new LinkedHashSet<>();
        for (WildcardPattern pat : patterns.values())
        {
            unionGroups.addAll(pat.groupNames());
        }

        // Step 3 — seed candidate tuples from patterns whose own group set
        // equals the union. Each such instance is itself a full assignment
        // over the union groups. Dedupe (different patterns may produce the
        // same group-value assignment); preserve the first-seen order so the
        // output is stable.
        List<Map<String, String>> candidateTuples = new ArrayList<>();
        Set<Map<String, String>> seenTuples = new LinkedHashSet<>();
        for (var entry : patterns.entrySet())
        {
            WildcardPattern pat = entry.getValue();
            // Fix #84 — never seed candidate tuples from a NAME-position bare "*" leaf (^(.+)$
            // matches every column). It is resolved per tuple in Step 4 to the primary of an
            // anchored (*N/*C) pairing; the anchored patterns do the seeding. Gated on
            // hasBareStar so a value-position literal "*" (not a bare-* target) still seeds
            // exactly as before Fix #84.
            if (hasBareStar && "*".equals(pat.original()))
            {
                continue;
            }
            if (!new LinkedHashSet<>(pat.groupNames()).equals(unionGroups))
            {
                continue;
            }
            var entryInstances = instances.get(entry.getKey());
            if (entryInstances == null)
            {
                continue;
            }
            for (var inst : entryInstances)
            {
                Map<String, String> captured = inst.getValue();
                if (seenTuples.add(captured))
                {
                    candidateTuples.add(captured);
                }
            }
        }

        // Step 5 (fallback) — if no full-group pattern is anchored, cross-join
        // anchored partial-group patterns on shared groups to assemble full
        // tuples. Drops any partial assignment that doesn't cover every union
        // group after the join. No shipped rule needs this branch today.
        if (candidateTuples.isEmpty())
        {
            List<Map<String, String>> joined = new ArrayList<>();
            joined.add(new LinkedHashMap<>());
            for (var entry : patterns.entrySet())
            {
                // Fix #84 — a NAME-position bare "*" leaf never participates in seeding (here or in
                // Step 3); it matches every column and would explode the cross-join. Gated on
                // hasBareStar so a value-position literal "*" still cross-joins as before Fix #84.
                if (hasBareStar && "*".equals(entry.getValue().original()))
                {
                    continue;
                }
                var patInstances = instances.get(entry.getKey());
                if (patInstances == null || patInstances.isEmpty())
                {
                    continue;
                }
                List<Map<String, String>> next = new ArrayList<>();
                for (Map<String, String> existing : joined)
                {
                    for (var inst : patInstances)
                    {
                        Map<String, String> partial = inst.getValue();
                        boolean consistent = true;
                        for (var e : partial.entrySet())
                        {
                            String existingVal = existing.get(e.getKey());
                            if (existingVal != null && !existingVal.equals(e.getValue()))
                            {
                                consistent = false;
                                break;
                            }
                        }
                        if (!consistent)
                        {
                            continue;
                        }
                        Map<String, String> merged = new LinkedHashMap<>(existing);
                        merged.putAll(partial);
                        next.add(merged);
                    }
                }
                joined = next;
            }
            for (Map<String, String> tup : joined)
            {
                if (tup.keySet().containsAll(unionGroups) && seenTuples.add(tup))
                {
                    candidateTuples.add(tup);
                }
            }
        }

        // Step 4 — for each candidate tuple, resolve every pattern's column.
        List<Rule> expanded = new ArrayList<>();
        for (Map<String, String> tuple : candidateTuples)
        {
            Map<String, String> allConcreteNames = new LinkedHashMap<>();
            for (var entry : patterns.entrySet())
            {
                String wcName = entry.getKey();
                WildcardPattern pat = entry.getValue();
                String matchedCol = null;
                var wcInstances = instances.get(wcName);
                if (wcInstances == null)
                {
                    continue;
                }
                for (var inst : wcInstances)
                {
                    Map<String, String> partial = inst.getValue();
                    boolean fits = true;
                    for (var e : partial.entrySet())
                    {
                        if (!e.getValue().equals(tuple.get(e.getKey())))
                        {
                            fits = false;
                            break;
                        }
                    }
                    if (fits)
                    {
                        matchedCol = inst.getKey();
                        break;
                    }
                }
                if (matchedCol != null)
                {
                    allConcreteNames.put(wcName, matchedCol);
                    continue;
                }
                String concreteName = concreteFromTuple(pat, tuple);
                if (concreteName != null)
                {
                    allConcreteNames.put(wcName, concreteName);
                }
            }
            if (allConcreteNames.isEmpty())
            {
                continue;
            }
            Rule expandedRule = expandRule(templateRule, allConcreteNames, tuple);
            // P5 (PLAN-native-engine-full-coverage): an expansion is a fresh concrete Rule that
            // bypassed RulePackageLoader — give it the loader's per-leaf compiled state and the
            // SAME single native-retention decision, so it executes on the native engine exactly
            // like a loader-loaded concrete rule. Identical concrete expansions share one compiled
            // program in the NativeExprEvaluator cache (Expr records compare structurally).
            RulePackageLoader.installNativeExpr(expandedRule);
            // EC-37: an expanded rule gets the same effective-Output_Variables derivation as a
            // loader-loaded one, computed on the post-expansion concrete Check.
            RulePackageLoader.deriveOutputVariables(expandedRule);
            expanded.add(expandedRule);
        }

        return expanded;
    }


    /**
     * The column names a wildcard name is matched against (W3d, N28): a name with a concrete
     * qualifier ({@code J.TRTxxP}) enumerates the real columns of the dataset the rule's
     * {@code Match_Datasets} entry {@code J} names — matched ignoring letter case (P-19), a
     * {@code --} template instantiated as the entry's own resolution does — each prefixed
     * {@code J.}; a qualifier naming no entry of the rule, a {@code Child: true} entry (W4) or a
     * dataset the source cannot see enumerates nothing. Every other name enumerates the primary.
     */
    private static List<String> columnsFor(String wcName, List<String> primaryColumns,
            Map<String, List<String>> qualifiedColumns, Rule rule,
            @Nullable ScopeVariableSource foreign)
    {
        int dot = wcName.indexOf('.');
        if (dot <= 0 || !wcName.substring(0, dot).matches("[A-Za-z][A-Za-z0-9_]*"))
        {
            return primaryColumns;
        }
        String qualifier = wcName.substring(0, dot);
        return qualifiedColumns.computeIfAbsent(qualifier, q ->
        {
            net.cumba.corej.core.model.MatchDataset entry = net.cumba.corej.core.model.MatchDataset
                    .declaredFor(rule.getMatchDatasets(), q);
            if (foreign == null || entry == null || entry.getName() == null
                    || Boolean.TRUE.equals(entry.getChild()))
            {
                return List.of();
            }
            List<String> out = new ArrayList<>();
            for (DataTableMeta member : foreign.metasOf(entry.getName()))
            {
                for (int i = 0; i < member.getColumnCount(); i++)
                {
                    out.add(q + "." + member.getColumn(i).getName());
                }
            }
            return out;
        });
    }


    /**
     * Fix #24: returns the set of capture-group tokens (e.g. {@code "xx"}, {@code "y"},
     * {@code "*"}) used by any wildcard name in {@code condition}. Used by rule-load validation to
     * verify that a rule's {@code wildcards} filter keys reference real groups.
     */
    public static Set<String> collectAvailableCaptureGroups(CheckCondition condition)
    {
        Set<String> groups = new LinkedHashSet<>();
        for (String wc : collectWildcardNames(condition))
        {
            groups.addAll(WildcardPattern.parse(wc).groupNames());
        }
        return groups;
    }


    /**
     * Fix #24: returns {@code true} when every entry in the rule's {@code wildcards} filter map
     * accepts the captured value of the corresponding group. Capture values that don't parse as
     * integers are silently passed through (the {@code *} root group is never numeric; only
     * {@code xx}, {@code zz}, {@code y}, {@code w} would carry a digit string).
     */
    private static boolean satisfiesFilters(Map<String, String> captured,
            Map<String, net.cumba.corej.core.model.WildcardFilter> filters)
    {
        for (var entry : filters.entrySet())
        {
            net.cumba.corej.core.model.WildcardFilter filter = entry.getValue();
            if (filter == null)
            {
                continue;
            }
            String captureValue = captured.get(entry.getKey());
            if (captureValue == null)
            {
                // Filter targets a group that isn't in this pattern's captures.
                // Defensive — rule-load validation should have rejected this; if it slips
                // through, leave the instance accepted to avoid silently dropping rows.
                continue;
            }
            int numeric;
            try
            {
                numeric = Integer.parseInt(captureValue);
            }
            catch (NumberFormatException _)
            {
                // Non-numeric capture (would be the * root) — bypass the filter.
                continue;
            }
            if (!filter.accepts(numeric))
            {
                return false;
            }
        }
        return true;
    }


    /**
     * Fix #84 (Group B / B4): returns {@code true} when an anchored secondary column ({@code *N} /
     * {@code *C} match) must be dropped before it can seed a pairing tuple — either because it
     * matches a {@code wildcardExclude} pattern (blacklist, AD0376 / AD1011) or because
     * {@code wildcardPairCatalogue} is active and the column is not a catalogued CDISC-standard
     * secondary (whitelist, AD1012A). Only ever called for non-bare patterns.
     *
     * @param col
     *            the concrete secondary column name
     * @param excludePatterns
     *            compiled {@code wildcardExclude} regexes (may be empty)
     * @param useCatalogue
     *            {@code true} when {@code wildcardPairCatalogue} is set
     * @return {@code true} if the column must not seed a tuple
     */
    private static boolean isExcludedSecondary(String col, List<Pattern> excludePatterns,
            boolean useCatalogue)
    {
        for (Pattern ex : excludePatterns)
        {
            if (ex.matcher(col).matches())
            {
                return true;
            }
        }
        return useCatalogue && !WildcardPairCatalogue.isCataloguedSecondary(col);
    }


    /**
     * Fix #84 (Group B / B4): returns {@code true} when a bare {@code "*"} wildcard appears in a
     * NAME (target-variable) position of the Check tree — a leaf {@code name}, a native column
     * {@link Expr.Ref}, or a string literal at an expandable name slot — as opposed to a leaf
     * {@code value} / comparison RHS / membership-list position. Only a name-position bare
     * {@code *} engages the empty-suffix pairing machinery (guard, seed-skip, fallback-skip); a
     * value-position literal {@code "*"} (e.g. the pre-existing
     * {@code not contains(var_label("LIBRARY"), "*")} leaves of CDISC-AD0018 / 0708 / 0709 and
     * PMDA-AD0018) must not.
     */
    private static boolean hasNamePositionBareStar(@Nullable CheckCondition condition)
    {
        return switch (condition)
        {
        case CheckConditionAll all -> all.getConditions().stream()
                .anyMatch(WildcardExpander::hasNamePositionBareStar);
        case CheckConditionAny any -> any.getConditions().stream()
                .anyMatch(WildcardExpander::hasNamePositionBareStar);
        case CheckConditionNot not -> hasNamePositionBareStar(not.getCondition());
        case CheckConditionExpression expr -> exprHasNamePositionBareStar(expr.expr());
        case null -> false;
        };
    }


    /**
     * Native-expression analogue of {@link #hasNamePositionBareStar}: a column {@link Expr.Ref} or
     * a string literal at an expandable name slot ({@link #nameSlotLiterals}) equal to {@code "*"}.
     * Value-position literals (comparison RHS, membership / list-literal elements) are never
     * counted.
     */
    private static boolean exprHasNamePositionBareStar(Expr e)
    {
        return switch (e)
        {
        case Expr.And a -> a.parts().stream()
                .anyMatch(WildcardExpander::exprHasNamePositionBareStar);
        case Expr.Or o -> o.parts().stream()
                .anyMatch(WildcardExpander::exprHasNamePositionBareStar);
        case Expr.Not n -> exprHasNamePositionBareStar(n.inner());
        case Expr.Binary b -> exprHasNamePositionBareStar(b.left())
                || exprHasNamePositionBareStar(b.right());
        case Expr.Call c -> nameSlotLiterals(c).stream().anyMatch("*"::equals)
                || c.args().stream().anyMatch(WildcardExpander::exprHasNamePositionBareStar)
                || c.kwargs().values().stream()
                        .anyMatch(WildcardExpander::exprHasNamePositionBareStar);
        case Expr.Ref r -> "*".equals(r.name());
        case Expr.Lit _ -> false;
        };
    }

    // ---- Wildcard name collection ----


    /**
     * The column-name wildcard templates (such as {@code TRTxxPN} or {@code *FL}) a check tree
     * names, in first-occurrence order: bare references anywhere, and quoted names only at an
     * expandable name slot (see {@code collectWildcardNamesFromExpr}).
     *
     * @param condition
     *            the check tree, or {@code null}
     * @return the wildcard names; empty for a {@code null} tree or one that names none
     */
    public static Set<String> collectWildcardNames(@Nullable CheckCondition condition)
    {
        Set<String> names = new LinkedHashSet<>();
        collectWildcardNamesRecursive(condition, names);
        return names;
    }


    /**
     * The wildcard names of <b>every</b> declared check level of {@code rule}, in ladder order
     * (Plan C &#167;3.3).
     *
     * <p>
     * The expansion substitutes over every level, so it must see every level's markers: a template
     * whose weaker level names {@code AyLO} while its strictest does not would otherwise expand the
     * strictest and ship the token verbatim in the other.
     * </p>
     *
     * @param rule
     *            the template rule
     * @return the union of the levels' wildcard names
     */
    public static Set<String> collectWildcardNames(Rule rule)
    {
        Set<String> names = new LinkedHashSet<>();
        for (CheckCondition condition : rule.checkConditions())
        {
            collectWildcardNamesRecursive(condition, names);
        }
        // PLAN-binding-expressions R22: a COMPILED binding is a named sub-expression of the
        // Check, so a marker it carries makes the rule a template exactly as if written inline.
        List<net.cumba.corej.core.model.CompiledBinding> compiled = rule.getCompiledBindings();
        if (compiled != null)
        {
            compiled.forEach(binding -> collectWildcardNamesFromExpr(binding.expression(), names));
        }
        return names;
    }


    /**
     * The compiled bindings with every expression rewritten through {@code rename} under
     * {@code policy} — the Check's own walk ({@code PLAN-binding-expressions} R21 / R22), so a
     * compiled binding is renamed exactly as the Check is. The binding names are carried over, as
     * an operation binding's id is: a {@code $}-name is never a template. Call names are never
     * rewritten by the walk (the operator-name trap of {@code PLAN-retire-dead-multi-match-lookup}
     * cannot reach a compiled expression).
     *
     * @param bindings
     *            the template's compiled bindings, may be {@code null}
     * @param rename
     *            the name rewriter
     * @param policy
     *            which string literals the pass may rewrite
     * @return the rewritten bindings, or {@code null} for {@code null}
     */
    static @Nullable List<net.cumba.corej.core.model.CompiledBinding> substituteCompiledBindings(
            @Nullable List<net.cumba.corej.core.model.CompiledBinding> bindings,
            java.util.function.UnaryOperator<String> rename, StringLiteralPolicy policy)
    {
        if (bindings == null)
        {
            return null;
        }
        return bindings.stream()
                .map(binding -> binding
                        .withExpression(substituteExpr(binding.expression(), rename, policy)))
                .toList();
    }


    private static void collectWildcardNamesRecursive(@Nullable CheckCondition condition,
            Set<String> names)
    {
        switch (condition)
        {
        case CheckConditionAll all -> all.getConditions()
                .forEach(c -> collectWildcardNamesRecursive(c, names));
        case CheckConditionAny any -> any.getConditions()
                .forEach(c -> collectWildcardNamesRecursive(c, names));
        case CheckConditionNot not -> collectWildcardNamesRecursive(not.getCondition(), names);
        case null ->
        {
            // null tree — nothing to collect
        }
        case CheckConditionExpression expr -> collectWildcardNamesFromExpr(expr.expr(), names);
        }
    }

    /**
     * Runbook W2 WX ({@code PLAN-wildcard-expander-name-slots} W2): {@code find_vars} resolves its
     * template entry itself at run time (D93c, SPEC §7.2 item 6), so the expander leaves every slot
     * of it alone — a static expansion would turn its one call into one rule per column.
     */
    private static final String FIND_VARS = "find_vars";

    /**
     * Runbook W2 WX (W3): {@code cross_dataset_variable_metadata}'s {@code domain} — positional 1
     * or the keyword — where {@code "*"} means every dataset, not a column-name template.
     */
    private static final String CROSS_DATASET_VARIABLE_METADATA = "cross_dataset_variable_metadata";

    private static final String DOMAIN_PARAMETER = "domain";

    /**
     * Whether a STRING literal at positional argument {@code position} of {@code call} is a
     * column-name template the expander expands: a name slot ({@code NameSlots} — the registry's
     * marked parameters, the metadata accessors' name positions; runbook W2 WX, replacing the
     * hand-kept exists-family list) other than the two ruled exclusions ({@link #FIND_VARS},
     * {@link #CROSS_DATASET_VARIABLE_METADATA}'s {@code domain}). A bare-reference wildcard is
     * expanded wherever it appears (a {@code WILDCARD_COLUMN} ref is unambiguously a column); this
     * question exists only to expand a quoted name without ever expanding a value-position string
     * (the {@code "*"} in {@code contains(var_label("LIBRARY"), "*")}). Read reflectively by
     * {@code NameSlotRosterTest} (X2).
     *
     * @param call
     *            the call
     * @param position
     *            the positional argument index
     * @return whether a quoted template there is expanded
     */
    static boolean isExpandableNameSlot(Expr.Call call, int position)
    {
        if (FIND_VARS.equals(call.name()) || !NameSlots.isNameSlot(call, position))
        {
            return false;
        }
        FunctionDescriptor d = FunctionRegistry.descriptor(call.name());
        Parameter p = d == null ? null : NameSlots.parameterAt(d, position);
        return p == null || !isExcludedParameter(call.name(), p.name());
    }


    /**
     * {@link #isExpandableNameSlot(Expr.Call, int)} for a keyword argument.
     *
     * @param call
     *            the call
     * @param keyword
     *            the keyword argument's name
     * @return whether a quoted template given for that keyword is expanded
     */
    static boolean isExpandableNameSlot(Expr.Call call, String keyword)
    {
        return !FIND_VARS.equals(call.name()) && !isExcludedParameter(call.name(), keyword)
                && NameSlots.isNameSlot(call, keyword);
    }


    private static boolean isExcludedParameter(String function, String parameter)
    {
        return CROSS_DATASET_VARIABLE_METADATA.equals(function)
                && DOMAIN_PARAMETER.equals(parameter);
    }


    /**
     * The STRING literals {@code call} carries at its expandable name slots — positional and
     * keyword — the one reading the three readers (the bare-star guard, the collection and the
     * substitution's twin) share.
     */
    private static List<String> nameSlotLiterals(Expr.Call call)
    {
        List<String> out = new ArrayList<>(1);
        for (int i = 0; i < call.args().size(); i++)
        {
            if (call.args().get(i) instanceof Expr.Lit lit && lit.kind() == Expr.LitKind.STRING
                    && isExpandableNameSlot(call, i))
            {
                out.add((String) lit.value());
            }
        }
        for (Map.Entry<String, Expr> kw : call.kwargs().entrySet())
        {
            if (kw.getValue() instanceof Expr.Lit lit && lit.kind() == Expr.LitKind.STRING
                    && isExpandableNameSlot(call, kw.getKey()))
            {
                out.add((String) lit.value());
            }
        }
        return out;
    }


    /**
     * Collects wildcard names from a native expression tree — the {@link Expr} analogue of
     * {@link #collectWildcardNamesRecursive}. A bare {@link Expr.Ref} that {@link #isWildcard} (a
     * column-name template such as {@code TRTxxPN}, {@code *FL}, {@code *GRyN}) is collected
     * wherever it occurs — comparison operands, function arguments, group-operator name operands,
     * membership operands, and list / keyword positions. The engine's own {@code ${*}} membership
     * wildcards and {@code --}-prefix domain wildcards are excluded by {@link #isWildcard} (no
     * lowercase / not a bare {@code *}). A wildcard <em>string literal</em> is collected only at an
     * expandable name slot ({@link #nameSlotLiterals}), never in a value position.
     *
     * @param e
     *            the expression node to walk
     * @param names
     *            the accumulating wildcard-name set
     */
    private static void collectWildcardNamesFromExpr(Expr e, Set<String> names)
    {
        switch (e)
        {
        case Expr.And a -> a.parts().forEach(p -> collectWildcardNamesFromExpr(p, names));
        case Expr.Or o -> o.parts().forEach(p -> collectWildcardNamesFromExpr(p, names));
        case Expr.Not n -> collectWildcardNamesFromExpr(n.inner(), names);
        case Expr.Binary b ->
        {
            collectWildcardNamesFromExpr(b.left(), names);
            collectWildcardNamesFromExpr(b.right(), names);
        }
        case Expr.Call c ->
        {
            for (String literal : nameSlotLiterals(c))
            {
                if (isWildcard(literal))
                {
                    names.add(literal);
                }
            }
            c.args().forEach(a -> collectWildcardNamesFromExpr(a, names));
            c.kwargs().values().forEach(a -> collectWildcardNamesFromExpr(a, names));
        }
        case Expr.Ref r ->
        {
            if (isWildcard(r.name()))
            {
                names.add(r.name());
            }
        }
        case Expr.Lit l ->
        {
            // Recurse into a list literal's elements (e.g. wildcard refs inside a group=/within=
            // list); scalar string/regex/number/bool value literals are never expanded.
            if (l.kind() == Expr.LitKind.LIST)
            {
                listElements(l).forEach(el -> collectWildcardNamesFromExpr(el, names));
            }
        }
        }
    }


    @SuppressWarnings("unchecked")
    private static List<Expr> listElements(Expr.Lit listLit)
    {
        return (List<Expr>) listLit.value();
    }


    /**
     * Returns {@code true} if the name contains wildcard markers. A name is a wildcard if it starts
     * with {@code *} or contains any lowercase letter. Engine metadata names (variable_name, etc.)
     * contain underscores and lowercase but are not wildcards — they never start with an uppercase
     * letter or {@code *}. A {@code /…/}-delimited name is a regular-expression requirement, never
     * a wildcard template — its lowercase letters are regex syntax ({@code \d}), not markers; the
     * delimiter test is {@code ScopeMatcher.scopePattern}'s, which decides the regex form first
     * (EL8, O-463).
     */
    static boolean isWildcard(String name)
    {
        if (name == null || name.isEmpty())
        {
            return false;
        }
        if (name.length() > 2 && name.startsWith("/") && name.endsWith("/"))
        {
            return false;
        }
        if (name.startsWith("*"))
        {
            return true;
        }
        // W3d (N28, P-19): a qualified name is judged by its VARIABLE half — the qualifier may be
        // spelled in lower case (j.TRTxxP names the entry J) and is never a marker itself
        int dot = name.indexOf('.');
        if (dot > 0 && dot < name.length() - 1
                && name.substring(0, dot).matches("[A-Za-z][A-Za-z0-9_]*"))
        {
            return isWildcard(name.substring(dot + 1));
        }
        // Engine metadata/operation names start with lowercase or $
        if (name.charAt(0) == '$' || Character.isLowerCase(name.charAt(0)))
        {
            return false;
        }
        // CDISC variable names are uppercase. Any lowercase = wildcard marker.
        for (int i = 0; i < name.length(); i++)
        {
            if (Character.isLowerCase(name.charAt(i)))
            {
                return true;
            }
        }
        return false;
    }

    // ---- Pattern parsing ----

    /**
     * Parsed wildcard pattern: the original name, a compiled regex, and the ordered list of capture
     * group names (*, xx, zz, y, w).
     *
     * <p>
     * A fourth {@code literals} component used to track the literal segments between the capture
     * groups. Nothing ever read it — the accessor had no caller anywhere in the reactor — so it was
     * removed along with the bookkeeping that maintained it; the compiled {@code regex} is the only
     * product of that walk.
     * </p>
     */
    public record WildcardPattern(String original, Pattern regex, List<String> groupNames)
    {

        public WildcardPattern
        {
            groupNames = List.copyOf(groupNames); // immutable: the accessor exposes nothing mutable
        }


        /**
         * The index markers a concrete column name binds under this pattern, marker → captured
         * digits in group order ({@code TRT01P} under {@code TRTxxP} → {@code {xx=01}};
         * {@code P02S1SDT} under {@code PxxSwSDT} → {@code {xx=02, w=1}}), or {@code null} when the
         * column does not match. A marker that appears twice in one name must capture the same
         * digits both times, else the column does not match it (there is no such published name
         * today; the rule keeps the substitution well defined).
         *
         * @param column
         *            the dataset's column name, matched case-insensitively
         * @return the captured markers, or {@code null} when the column does not match
         */
        public @Nullable Map<String, String> capture(String column)
        {
            Matcher m = regex.matcher(column);
            if (!m.matches() || m.groupCount() != groupNames.size())
            {
                return null;
            }
            Map<String, String> out = new LinkedHashMap<>();
            for (int i = 0; i < groupNames.size(); i++)
            {
                String marker = groupNames.get(i);
                String value = m.group(i + 1);
                String previous = out.putIfAbsent(marker, value);
                if (previous != null && !previous.equals(value))
                {
                    return null;
                }
            }
            return out;
        }


        /**
         * Parses a wildcard name into a regex pattern.
         * <p>
         * The name is scanned left to right. Uppercase characters, digits, and underscores are
         * literal. Lowercase sequences and {@code *} are replaced with capture groups.
         * <p>
         * The compiled regex is {@link Pattern#CASE_INSENSITIVE}: column names match
         * case-insensitively on every surface (owner ruling 2026-09-28,
         * {@code PLAN-case-insensitive-templates} — the rulings register entry {@code CIT §1}), so
         * {@code TRTxxP} matches {@code trt01p} exactly as the datatable lookup, a {@code /regex/}
         * entry and a glob already did. What is bound is the dataset's <em>actual</em> column name;
         * the captured marker digits are unaffected. ⛔ A revision of the case rule changes every
         * surface together, never this one alone.
         * </p>
         */
        static WildcardPattern parse(String name)
        {
            StringBuilder regex = new StringBuilder("^");
            List<String> groups = new ArrayList<>();
            int i = 0;

            if (name.startsWith("*"))
            {
                regex.append("(.+)");
                groups.add("*");
                i = 1;
            }

            while (i < name.length())
            {
                char c = name.charAt(i);
                if (Character.isLowerCase(c))
                {
                    // Collect the full lowercase sequence: c itself, then the run behind it
                    int start = i++;
                    while (i < name.length() && Character.isLowerCase(name.charAt(i)))
                    {
                        i++;
                    }
                    String marker = name.substring(start, i);
                    switch (marker)
                    {
                    case "xx", "zz" ->
                    {
                        regex.append("(\\d{2})");
                        groups.add(marker);
                    }
                    case "y" ->
                    {
                        regex.append("(\\d+)");
                        groups.add("y");
                    }
                    case "w" ->
                    {
                        regex.append("(\\d)");
                        groups.add("w");
                    }
                    default ->
                    {
                        // Unknown lowercase sequence — treat as literal
                        // (should not happen with well-formed ADaM wildcards)
                        regex.append(Pattern.quote(marker));
                    }
                    }
                }
                else
                {
                    regex.append(Pattern.quote(String.valueOf(c)));
                    i++;
                }
            }
            regex.append("$");
            return new WildcardPattern(name,
                    Pattern.compile(regex.toString(), Pattern.CASE_INSENSITIVE), groups);
        }


        /**
         * Reconstructs a concrete variable name from a tuple key. The tuple key is the capture
         * group values joined by {@code '\0'}.
         */
        @Nullable
        String buildConcreteName(String tupleKey)
        {
            String[] values = tupleKey.split("\0", -1);
            if (values.length != groupNames.size())
            {
                return null;
            }
            StringBuilder sb = new StringBuilder();
            int groupIdx = 0;
            int i = 0;

            if (original.startsWith("*"))
            {
                sb.append(values[groupIdx++]);
                i = 1;
            }

            while (i < original.length())
            {
                char c = original.charAt(i);
                if (Character.isLowerCase(c))
                {
                    int start = i++;
                    while (i < original.length() && Character.isLowerCase(original.charAt(i)))
                    {
                        i++;
                    }
                    String marker = original.substring(start, i);
                    if ("xx".equals(marker) || "zz".equals(marker) || "y".equals(marker)
                            || "w".equals(marker))
                    {
                        if (groupIdx < values.length)
                        {
                            sb.append(values[groupIdx++]);
                        }
                    }
                    else
                    {
                        sb.append(marker);
                    }
                }
                else
                {
                    sb.append(c);
                    i++;
                }
            }
            return sb.toString();
        }
    }

    // ---- Rule expansion ----

    /**
     * The concrete column name {@code pat} takes under {@code tuple}, or {@code null} when the
     * tuple does not bind every capture group the pattern needs. Extracted from {@link #expand}'s
     * Step 4 so the Check-side expansion and the Fix #124 qualified-scope substitution
     * ({@link #substituteNameList}) derive names the same way and cannot drift apart.
     *
     * @param pat
     *            the parsed wildcard pattern
     * @param tuple
     *            the candidate tuple, group name → captured value
     * @return the concrete name, or {@code null} when the tuple is missing a needed group
     */
    private static @Nullable String concreteFromTuple(WildcardPattern pat,
            Map<String, String> tuple)
    {
        StringBuilder key = new StringBuilder();
        for (int i = 0; i < pat.groupNames().size(); i++)
        {
            String g = pat.groupNames().get(i);
            String v = tuple.get(g);
            if (v == null)
            {
                return null;
            }
            if (i > 0)
            {
                key.append('\0');
            }
            key.append(v);
        }
        return pat.buildConcreteName(key.toString());
    }


    private static Rule expandRule(Rule template, Map<String, String> wildcardToColumn,
            Map<String, String> tuple)
    {
        // Determine the primary concrete name for the Core ID suffix
        String primaryCol = wildcardToColumn.values().iterator().next();

        String origCoreId = template.effectiveId();
        String expandedCoreId = origCoreId + "-" + primaryCol;

        // Fix #152 (engine-gap ADaM-G6) — the substitution map the whole rule body shares.
        //
        // `wildcardToColumn` is keyed by the templates the CHECK names, because that is the only
        // tree `collectWildcardNames` walks. An `Operations[]` entry names columns too, and its
        // template is routinely a DIFFERENT one: CDISC-AD0353/0354/0702/0703/0790 all pair a Check
        // over `ByIND` with `max("AyIND", filter=ABLFL="Y", group=[…])`. `AyIND` is not a key here,
        // so a whole-name lookup leaves it alone — which is exactly how those five shipped rules
        // came to read a column named literally "AyIND": absent ⇒ `max` yields nothing ⇒ the
        // `not_equal_to $baseline_ayind` comparison fired on every populated row. Same hole for the
        // `AyIND` entry in AD0790's `Output_Variables` and for the `AyIND` occurrences in every one
        // of the five Descriptions / Outcome messages.
        //
        // The fix bound those operation-side templates the way a qualified scope entry is bound
        // (Fix #124): derive the concrete name from THIS expansion tuple, so `y=1` maps `AyIND` and
        // `ByIND` onto `A1IND` / `B1IND` together and the two sides can never disagree. Since
        // runbook W8 there is no operation list: a binding is a compiled expression, and its
        // templates are collected by collectWildcardNames like the Check's own (R22), so the map
        // needs no second source.
        Map<String, String> nameMap = new LinkedHashMap<>(wildcardToColumn);
        // Whole-name map lookup: the engine-owned markers bind a complete template name to a
        // complete column name, so a name that is not a key is carried over untouched.
        java.util.function.UnaryOperator<String> rename = n -> nameMap.getOrDefault(n, n);

        // Transform the Check tree. expandRule is only reached for templates that carry a
        // wildcard-bearing Check (collectWildcardNames walked it upstream), so getCheck is
        // non-null.
        CheckCondition expandedCheck = substituteNames(
                Objects.requireNonNull(template.getCheck(), "wildcard template has no Check"),
                rename);

        // Expand Outcome
        String message = template.getOutcome() != null ? template.getOutcome().getMessage()
                : origCoreId;
        List<String> outputVars = template.getOutcome() != null
                ? template.getOutcome().getOutputVariables()
                : null;
        if (outputVars != null)
        {
            // Fix #356: rename the NAME inside the token (see TokenExpander) — a raw `!AyLO` is
            // not a key of the whole-name map and would survive unresolved.
            outputVars = outputVars.stream().map(v -> OutputVariableToken.mapName(v, rename))
                    .toList();
        }

        // Expand description
        String desc = template.getDescription() != null
                ? substituteInText(template.getDescription(), nameMap)
                : expandedCoreId;

        // Build the expanded rule
        Rule rule = new Rule();
        rule.setId(deterministicUuid(expandedCoreId));

        RuleCore core = new RuleCore();
        core.setId(expandedCoreId);
        core.setStatus("Generated");
        core.setVersion("1");
        rule.setCore(core);

        rule.setDescription(desc);
        rule.setVariableUniverse(template.getVariableUniverse());
        rule.setSensitivity(template.getSensitivity());
        // ⚠⚠ Plan C: carry Severity onto every expanded child. This method builds the child field
        // by field from a fresh `new Rule()`, so an unnamed top-level field is SILENTLY DROPPED —
        // invisible to the loader, the schemas and the writer, because the TEMPLATE still has it.
        // Measured when this line was missing: 15 `--`-wildcard rules / 944 finding rows reported
        // ERROR while their template was authored Warning.
        rule.setSeverity(template.getSeverity());
        rule.setCheck(expandedCheck);
        // ⚠⚠ Plan C: the level-keyed Check is rebuilt with the SAME rename, for the same reason
        // Severity is copied above — a top-level field this method does not name is silently
        // dropped from every expanded child, and the drop is invisible to the loader, the schemas
        // and the writer because the TEMPLATE still carries it. A level left un-substituted would
        // ship the template's wildcard tokens (`AyLO`) as literal column names.
        rule.setCheckLevels(net.cumba.corej.core.model.LevelCheck
                .mapConditions(template.getCheckLevels(), c -> substituteNames(c, rename)));

        Outcome outcome = new Outcome();
        outcome.setMessage(substituteInText(message, nameMap));
        if (outputVars != null)
        {
            outcome.setOutputVariables(outputVars);
        }
        // PACK 4 review HIGH-1 (PLAN-present-empty-column-fold): the two opt-in keys of the
        // collapse travel like their siblings — Message_Folded substituted like Message,
        // Keep_Row_Findings renamed like Output_Variables — or every y / zz expansion of an
        // opted-in template silently loses its fold (WildcardExpansionRuleFieldsTest pins every
        // Outcome property reflectively, so the next key cannot drop).
        if (template.getOutcome() != null)
        {
            outcome.setMessageFolded(
                    substituteInText(template.getOutcome().getMessageFolded(), nameMap));
            List<String> keep = template.getOutcome().getKeepRowFindings();
            if (keep != null)
            {
                outcome.setKeepRowFindings(
                        keep.stream().map(v -> OutputVariableToken.mapName(v, rename)).toList());
            }
        }
        rule.setOutcome(outcome);

        // Scope carries over BY REFERENCE: since PLAN-scope-requirements-split phase 5 every
        // remaining Scope axis (Classes, Domains, Datasets, Use_Case, Data_Structures, Subclasses)
        // is a closed vocabulary or a dataset-name pattern, none of which can hold a wildcard
        // token. The wildcard substitution that used to live here moved with the field it served,
        // into expandRequirements — otherwise the concrete rule keeps the template's literal
        // wildcard tokens (e.g. "AyLO") and the RuleRunner requirement gate skips it, since
        // ScopeMatcher matches those tokens literally, never as wildcards.
        rule.setScope(template.getScope());
        rule.setRequirements(expandRequirements(template.getRequirements(), nameMap, tuple));
        // PLAN-binding-expressions R22: the compiled bindings are renamed like the Check — a
        // fresh `new Rule()` would otherwise drop them silently from every expanded child.
        rule.setCompiledBindings(substituteCompiledBindings(template.getCompiledBindings(), rename,
                StringLiteralPolicy.EXISTS_NAME_ONLY));
        // PLAN-stage-a-parameter-type-arming review r1 (semantics M2): the Precondition rides
        // onto the expansion like every other evaluation block — the engine-injected availability
        // gate included — exactly as TokenExpander copies it. Without it a template with an inline
        // library / dictionary call expanded into rules that PASSed silently when the provider was
        // absent, where the template itself SKIPs.
        if (template.getPrecondition() != null)
        {
            rule.setPrecondition(substituteNames(template.getPrecondition(), rename));
        }
        rule.setMatchDatasets(template.getMatchDatasets());
        // Supp_Merge is a top-level field like Severity: this method builds the child from a fresh
        // `new Rule()`, so a template's `Supp_Merge: false` was silently dropped and every expanded
        // child pivoted SUPP-- qualifiers the template had switched off (combined review W2 M2).
        rule.setSuppMerge(template.getSuppMerge());
        // Supp_Keys rides with it (PLAN-merged-evaluation-table W3f), verbatim like the
        // Match_Datasets keys above: a fresh Rule would drop it and key the SUPP merge on the IG.
        rule.setSuppKeys(template.getSuppKeys());
        rule.setGrouping(template.getGrouping());
        // The expanded rule inherits the template's Check, so its Sensitivity is derivable from the
        // rule body like any other (PLAN-derive-rule-type-sensitivity phase 7). The old blanket
        // `Sensitivity.RECORD` fallback predates the classifier and was wrong for every template
        // whose Check yields a single dataset-level verdict. Derivation runs after setCheck because
        // it reads the expanded tree, not the template's.
        RulePackageLoader.deriveOmittedFields(rule);

        return rule;
    }


    /**
     * Returns a concrete copy of {@code template}'s {@code Requirements} with the wildcard tokens
     * in {@code Variables.All} / {@code .Any} / {@code .None} substituted per
     * {@code wildcardToColumn}. It is the successor of the retired {@code expandScope}, and
     * load-bearing for the same reason: an unexpanded token in a requirement is matched literally
     * by a gate that runs before expansion, so the expanded rule is skipped for every dataset.
     *
     * <p>
     * Returns the template block as-is when there is nothing to substitute, so a requirement with
     * no variable facet keeps the shared reference. ⚠ <b>Two-branch hazard:</b> every field
     * survives the identity return BY IDENTITY, so a field added to
     * {@link net.cumba.corej.core.model.Requirements} without a copy line below is dropped only on
     * the OTHER branch — a test that drives one branch passes while the bug ships.
     * {@code WildcardExpanderScopeCompletenessTest} drives both.
     * </p>
     */
    private static net.cumba.corej.core.model.@Nullable Requirements expandRequirements(
            net.cumba.corej.core.model.@Nullable Requirements template,
            Map<String, String> wildcardToColumn, Map<String, String> tuple)
    {
        if (template == null)
        {
            return null;
        }
        net.cumba.corej.core.model.VariableRequirement variables = template.getVariables();
        if (variables == null || (variables.getAll() == null && variables.getAnyGroups() == null
                && variables.getNone() == null && variables.getAllOrNoneGroups() == null))
        {
            return template;
        }
        net.cumba.corej.core.model.Requirements copy = new net.cumba.corej.core.model.Requirements();
        copy.setDatasets(template.getDatasets());
        copy.setLibrary(template.getLibrary());
        copy.setDefine(template.getDefine());
        copy.setDictionary(template.getDictionary());
        net.cumba.corej.core.model.VariableRequirement expanded = new net.cumba.corej.core.model.VariableRequirement();
        expanded.setAll(substituteNameList(variables.getAll(), wildcardToColumn, tuple));
        expanded.setAnyGroups(
                substituteNameGroups(variables.getAnyGroups(), wildcardToColumn, tuple));
        expanded.setNone(substituteNameList(variables.getNone(), wildcardToColumn, tuple));
        expanded.setAllOrNoneGroups(
                substituteNameGroups(variables.getAllOrNoneGroups(), wildcardToColumn, tuple));
        copy.setVariables(expanded);
        return copy;
    }


    /**
     * {@link #substituteNameList} mapped over {@code Any}'s groups — and {@code All_Or_None}'s,
     * which share the shape — <b>preserving the grouping</b>.
     *
     * <p>
     * ⚠⚠ Never flatten here: this method both reads and writes the facet back, so substituting over
     * {@code anyUnion()} would silently collapse {@code [[A,B],[C,D]]} — "one of each" — into
     * {@code [A,B,C,D]} — "one of the four" — for <b>every</b> wildcard-expanded rule, with
     * everything still compiling and every entry still substituted (§D7's second silently-wrong
     * site; negative control N4).
     * </p>
     */
    private static @Nullable List<List<String>> substituteNameGroups(
            @Nullable List<List<String>> groups, Map<String, String> wildcardToColumn,
            Map<String, String> tuple)
    {
        if (groups == null)
        {
            return null;
        }
        List<List<String>> out = new ArrayList<>(groups.size());
        for (List<String> group : groups)
        {
            List<String> substituted = substituteNameList(group, wildcardToColumn, tuple);
            out.add(substituted == null ? group : substituted);
        }
        return out;
    }


    /**
     * Maps each entry through {@code wildcardToColumn} (identity for non-wildcard entries).
     * <p>
     * Fix #124 — a <b>qualified</b> entry ({@code ADSL.TRTxxPN}) is split first, and only its
     * variable half is substituted, because the whole entry can never be a key of
     * {@code wildcardToColumn} (which is keyed by the Check's template names). Two levels of
     * substitution are tried, in order:
     * </p>
     * <ol>
     * <li>the Check uses the very same template token ⇒ reuse its concrete column, so both sides
     * agree exactly;</li>
     * <li>otherwise derive the name from this tuple via {@link #concreteFromTuple} — the case that
     * actually matters: a Check over {@code TRTxxP} paired with a scope entry {@code ADSL.TRTxxPN}
     * must bind the <em>same</em> {@code xx}, so the {@code xx=01} expansion requires
     * {@code ADSL.TRT01PN} and is not satisfied by {@code ADSL.TRT02PN}.</li>
     * </ol>
     * <p>
     * When the tuple binds none of the groups the entry needs, the entry is left as a template and
     * falls through to {@code ScopeMatcher}'s at-least-one marker matching. Unqualified entries
     * keep the exact pre-Fix-#124 behaviour (whole-entry map lookup only) — extending the
     * tuple-derived form to them would change how the ~883 rules already carrying a variable scope
     * are expanded.
     * </p>
     */
    private static @Nullable List<String> substituteNameList(@Nullable List<String> names,
            Map<String, String> wildcardToColumn, Map<String, String> tuple)
    {
        if (names == null)
        {
            return null;
        }
        return names.stream().map(n -> substituteScopeEntry(n, wildcardToColumn, tuple)).toList();
    }


    /**
     * Single-entry core of {@link #substituteNameList}.
     * <p>
     * Review H1: the tuple-derived fallback must mirror {@code ScopeMatcher.scopeEntryPattern}'s
     * <b>precedence</b> — there, a glob / {@code /…/} regex half
     * ({@code ScopeMatcher.scopePattern}) wins over the wildcard-marker reading. Running
     * {@link WildcardPattern#parse} on such a half instead would capture the lowercase runs that
     * occur inside globs and regexes by construction and rewrite them: {@code DM.*DY} would
     * collapse to the literal {@code DM.AESTDY} (losing the glob), and {@code DM./^\w+DTC$/} would
     * become {@code DM./^\3+DTC$/} — an invalid regex that throws at match time, since an expansion
     * bypasses {@code RulePackageLoader} and is never re-validated. Both halves are load-clean
     * shapes, so this is a supported-entry bug, not an authoring one.
     * </p>
     * <p>
     * The whole-entry map lookup still applies to a pattern half: that mirrors what the unqualified
     * path does with the same token and means "the Check bound this very template to a concrete
     * column".
     * </p>
     */
    private static String substituteScopeEntry(String entry, Map<String, String> wildcardToColumn,
            Map<String, String> tuple)
    {
        ScopeVariableEntry parsed = ScopeVariableEntry.parse(entry);
        // ⚠⚠ The type tag is carried through the substitution and re-appended, never looked up.
        // This branch used to be `wildcardToColumn.getOrDefault(entry, entry)` — a WHOLE-STRING
        // lookup in a map keyed by the bare wildcard name — so `TRTxxP:N` missed the map, passed
        // through unsubstituted, and the expanded rule required a column literally named
        // "TRTxxP:N". No dataset has one, so the rule skipped everywhere, silently
        // (PLAN-variable-type-requirements §6 trap 2).
        String tag = typeTagOf(entry, parsed);
        String variable = parsed.variable();
        if (!parsed.isQualified())
        {
            return wildcardToColumn.getOrDefault(variable, variable) + tag;
        }
        String substituted = wildcardToColumn.get(variable);
        if (substituted == null && !isScopePatternHalf(variable))
        {
            substituted = concreteFromTuple(WildcardPattern.parse(variable), tuple);
        }
        return substituted == null ? entry : parsed.qualifier() + "." + substituted + tag;
    }


    /**
     * The entry's trailing type tag including its {@code :}, or {@code ""} when it carries none.
     * Reconstructed from the raw entry rather than from {@link ScopeVariableEntry#requiredKind()},
     * so the author's own spelling survives expansion — an expanded {@code TRTxxP:Num} stays
     * {@code TRT01P:Num}, not {@code TRT01P:N}.
     */
    private static String typeTagOf(String entry, ScopeVariableEntry parsed)
    {
        if (parsed.requiredKind() == null)
        {
            return "";
        }
        int colon = entry.lastIndexOf(':');
        return colon < 0 ? "" : entry.substring(colon);
    }


    /**
     * Whether the variable half of a qualified scope entry is a glob / {@code /…/} regex, i.e. a
     * shape {@code ScopeMatcher.scopeEntryPattern} resolves ahead of the wildcard markers. A
     * malformed regex cannot reach here (the loader compiles every entry and tags a load error),
     * but the compile is guarded anyway so expansion can never throw.
     */
    private static boolean isScopePatternHalf(String variable)
    {
        try
        {
            return net.cumba.corej.core.exec.ScopeMatcher.scopePattern(variable) != null;
        }
        catch (PatternSyntaxException _)
        {
            // Unreachable for a loaded rule; treat as a pattern so we never rewrite it.
            return true;
        }
    }


    /**
     * Rewrites every name-position string of a Check tree through {@code rename}, leaving
     * value-position scalar literals alone. Both expansion mechanisms share this walk: the
     * engine-owned wildcard markers pass a whole-name map lookup, a declared {@code Expansion:}
     * token passes the scan-based {@code TokenExpander.substitute} (every {@code &NAME&} occurrence
     * whose text is a bound token). The walk itself is deliberately ignorant of which — "name in,
     * name out" is the whole contract.
     *
     * @param condition
     *            the Check tree to rewrite
     * @param rename
     *            the name rewriter; must return its argument unchanged when there is nothing to do
     * @return a fresh, rewritten tree
     */
    static CheckCondition substituteNames(CheckCondition condition,
            java.util.function.UnaryOperator<String> rename)
    {
        return substituteNames(condition, rename, StringLiteralPolicy.EXISTS_NAME_ONLY);
    }

    /**
     * Which Check <b>string literals</b> a substitution pass may rewrite.
     *
     * <p>
     * The two expansion mechanisms need different answers, and the difference is not a preference:
     * the engine-owned markers ({@code *}, {@code xx}, {@code y}, …) are matched <em>inside</em> a
     * name and are ambiguous by design, so rewriting an arbitrary string literal under them would
     * corrupt values — {@code CDISC-AD0018} / {@code AD0708} / {@code AD0709} / {@code PMDA-AD0018}
     * each carry a value-position {@code "*"} as arg 1 of {@code contains()}. A declared
     * {@code Expansion:} token is {@code &NAME&}, delimited on both sides (enforced at load,
     * {@code RulePackageLoader.validateExpansionDirective} gate G1), so it cannot collide with a
     * CDISC name; rewriting it wherever it appears is what lets a rule say
     * {@code var_label("&VAR&", "DATA")}, whose name operand the compiler accepts only as a string
     * literal.
     * </p>
     */
    enum StringLiteralPolicy
    {

        /**
         * Wildcard flavour: only the string literals at an expandable name slot
         * ({@link #isExpandableNameSlot(Expr.Call, int)}; until runbook W2 WX, arg 0 of the exists
         * family).
         */
        EXISTS_NAME_ONLY,

        /**
         * Declared-token flavour: additionally, any scalar STRING literal that {@code rename}
         * actually changes. {@code REGEX} is a separate {@link Expr.LitKind} and is never a
         * candidate, so a regex literal cannot be corrupted.
         */
        DECLARED_TOKEN_BEARING
    }

    /**
     * Rewrites every name-position string of a Check tree through {@code rename}, and — under
     * {@link StringLiteralPolicy#DECLARED_TOKEN_BEARING} — every scalar STRING literal the rewriter
     * actually changes.
     *
     * @param condition
     *            the Check tree to rewrite
     * @param rename
     *            the name rewriter; must return its argument unchanged when there is nothing to do
     * @param policy
     *            which string literals this pass may rewrite
     * @return a fresh, rewritten tree
     */
    static CheckCondition substituteNames(CheckCondition condition,
            java.util.function.UnaryOperator<String> rename, StringLiteralPolicy policy)
    {
        return switch (condition)
        {
        case CheckConditionAll all -> new CheckConditionAll(
                all.getConditions().stream().map(c -> substituteNames(c, rename, policy)).toList());
        case CheckConditionAny any -> new CheckConditionAny(
                any.getConditions().stream().map(c -> substituteNames(c, rename, policy)).toList());
        case CheckConditionNot not -> new CheckConditionNot(
                substituteNames(not.getCondition(), rename, policy));
        case CheckConditionExpression e ->
        {
            Expr substituted = substituteExpr(e.expr(), rename, policy);
            yield new CheckConditionExpression(substituted, ExpressionPrinter.print(substituted));
        }
        };
    }


    /**
     * Rewrites the wildcards of a native expression tree to their concrete columns for one
     * expansion tuple, mirroring {@link #collectWildcardNamesFromExpr}: every wildcard bare
     * {@link Expr.Ref} is rewritten wherever it occurs (and re-classified so a former
     * {@code WILDCARD_COLUMN} becomes a plain {@code COLUMN}); a string literal at an expandable
     * name slot is rewritten to a concrete string literal; list-literal elements are rewritten
     * recursively; every other node is structurally copied unchanged so value-position scalar
     * literals are never substituted.
     *
     * @param e
     *            the expression node to rewrite
     * @param rename
     *            the name rewriter for one expansion binding
     * @return the rewritten expression (a fresh tree)
     */
    private static Expr substituteExpr(Expr e, java.util.function.UnaryOperator<String> rename,
            StringLiteralPolicy policy)
    {
        return switch (e)
        {
        case Expr.And a -> new Expr.And(
                a.parts().stream().map(p -> substituteExpr(p, rename, policy)).toList());
        case Expr.Or o -> new Expr.Or(
                o.parts().stream().map(p -> substituteExpr(p, rename, policy)).toList());
        case Expr.Not n -> new Expr.Not(substituteExpr(n.inner(), rename, policy));
        case Expr.Binary b -> new Expr.Binary(b.op(), substituteExpr(b.left(), rename, policy),
                substituteExpr(b.right(), rename, policy));
        case Expr.Call c -> substituteCall(c, rename, policy);
        case Expr.Ref r -> substituteRef(r, rename);
        case Expr.Lit l -> substituteLit(l, rename, policy);
        };
    }


    /**
     * Rewrites a template bare ref to its concrete column (re-classified from the concrete text, so
     * a former {@code WILDCARD_COLUMN} becomes {@code COLUMN} and a substituted {@code ADSL.&VAR&}
     * becomes a {@code DOTTED_REF}); else unchanged.
     */
    private static Expr substituteRef(Expr.Ref r, java.util.function.UnaryOperator<String> rename)
    {
        String concrete = rename.apply(r.name());
        if (concrete != null && !concrete.equals(r.name()))
        {
            return new Expr.Ref(concrete, classifyConcrete(concrete));
        }
        return r;
    }

    /**
     * A dotted {@code DATASET.COLUMN} binding in any letter case. {@code OperandClassifier}'s own
     * dotted pattern is upper-case only — an <em>authoring</em> rule on rule text — so a binding
     * such as {@code ADSL.trt01p} or {@code ae.aeSEQ} would otherwise fall through to
     * {@link OperandKind#COLUMN}.
     */
    private static final Pattern DOTTED_ANY_CASE = Pattern
            .compile("^[A-Za-z][A-Za-z0-9]*\\.[A-Za-z][A-Za-z0-9_]*$");

    /**
     * Classifies a substituted concrete name — reached by the wildcard expansion ({@code TRTxxP} →
     * {@code trt01p}) and by the declared-token expansion ({@link TokenExpander}: {@code &VAR&} →
     * {@code trt01p}, {@code ADSL.&VAR&} → {@code ADSL.trt01p}, {@code &DOM&.&DOM&SEQ} →
     * {@code ae.aeSEQ}). The bound name is the dataset's <em>actual</em> column name, which may be
     * lower- or mixed-case since column names match case-insensitively on every surface (owner
     * ruling 2026-09-28, {@code PLAN-case-insensitive-templates}, register entry {@code CIT §1}).
     *
     * <p>
     * {@link OperandClassifier#classify} enforces <em>authoring</em> rules on rule text: a
     * lowercase-leading or underscore-bearing operand must be a registered built-in, and a dotted
     * reference must be upper case. Neither applies to a name the expansion bound to a real column,
     * so the result is decided here:
     * </p>
     * <ul>
     * <li>a dotted binding in any letter case is {@link OperandKind#DOTTED_REF} — the kind every
     * kind-keyed reader (the stage-A dotted-reference checks, the absent-dataset skip) keys on, so
     * {@code ae.aeSEQ} reads exactly as {@code AE.AESEQ} does;</li>
     * <li>a name the classifier refuses, or answers {@link OperandKind#BUILTIN} for (a lowercase
     * column that happens to spell a built-in), is {@link OperandKind#COLUMN};</li>
     * <li>a name WILDCARD_COLUMN only by the ADaM capture ({@code MyID}) is
     * {@link OperandKind#COLUMN} — a concrete bound name is never a wildcard (BF-Q10);</li>
     * <li>any other classification ({@link OperandKind#COLUMN}, and the {@code $} /
     * {@code _matched_} / still-wildcard kinds a substitution cannot produce from a column) is
     * kept.</li>
     * </ul>
     */
    private static OperandKind classifyConcrete(String concrete)
    {
        OperandKind kind;
        try
        {
            kind = OperandClassifier.classify(concrete, -1);
        }
        catch (net.cumba.corej.core.expr.ExpressionException _)
        {
            kind = OperandKind.COLUMN;
        }
        if (kind == OperandKind.BUILTIN || isAdamCaptureOnly(kind, concrete))
        {
            kind = OperandKind.COLUMN;
        }
        if (kind == OperandKind.COLUMN && DOTTED_ANY_CASE.matcher(concrete).matches())
        {
            return OperandKind.DOTTED_REF;
        }
        return kind;
    }


    /**
     * CJ-2 C23 / C69 (BF-Q10 (a), owner 2026-10-24): whether {@code kind} is WILDCARD_COLUMN only
     * because the ADaM wildcard capture ({@code [A-Z](xx|zz|y|w)[A-Z0-9]}) {@code find()}s inside a
     * concrete bound name — {@code MyID} holds {@code MyI}. A name with no {@code *}, no {@code --}
     * and no {@code ${…}} is a real column the expansion bound, never a wildcard: COLUMN /
     * DOTTED_REF by shape, as this class's javadoc says. (Until then the rule ERRORed, "no native
     * expression form", on a study holding such a mixed-case column.)
     */
    private static boolean isAdamCaptureOnly(OperandKind kind, String concrete)
    {
        return kind == OperandKind.WILDCARD_COLUMN && concrete.indexOf('*') < 0
                && !concrete.contains("--") && !concrete.contains("${");
    }


    /**
     * Recurses into a list literal's elements. A scalar value literal is returned unchanged, except
     * that {@link StringLiteralPolicy#DECLARED_TOKEN_BEARING} rewrites a STRING literal the
     * rewriter actually changes.
     *
     * <p>
     * The predicate is deliberately <em>"{@code rename} changed it"</em> rather than a token-set
     * membership test: {@code TokenExpander}'s rewriter is a scan-based substitution that returns
     * its argument unchanged when no token matched (and {@code substituteNames} documents that as
     * the contract every rewriter owes), so the two are equivalent and this one needs no token set
     * threaded through the walk. {@code REGEX} is a distinct {@link Expr.LitKind} and never reaches
     * this branch, so a regex literal cannot be corrupted.
     * </p>
     */
    private static Expr substituteLit(Expr.Lit l, java.util.function.UnaryOperator<String> rename,
            StringLiteralPolicy policy)
    {
        if (l.kind() == Expr.LitKind.STRING)
        {
            if (policy != StringLiteralPolicy.DECLARED_TOKEN_BEARING)
            {
                return l;
            }
            String original = (String) l.value();
            String substituted = rename.apply(original);
            return substituted != null && !substituted.equals(original)
                    ? new Expr.Lit(Expr.LitKind.STRING, substituted)
                    : l;
        }
        if (l.kind() != Expr.LitKind.LIST)
        {
            return l;
        }
        return new Expr.Lit(Expr.LitKind.LIST,
                listElements(l).stream().map(el -> substituteExpr(el, rename, policy)).toList());
    }


    /**
     * Rewrites a call: a string literal at an expandable name slot
     * ({@link #isExpandableNameSlot(Expr.Call, int)}, positional or keyword) becomes a concrete
     * string literal; every other arg and every keyword value is rewritten via the generic walk (so
     * bare wildcard refs anywhere — including group-operator name operands and {@code group=}/
     * {@code within=} list kwargs — are expanded).
     */
    private static Expr substituteCall(Expr.Call c, java.util.function.UnaryOperator<String> rename,
            StringLiteralPolicy policy)
    {
        List<Expr> newArgs = new ArrayList<>(c.args().size());
        for (int i = 0; i < c.args().size(); i++)
        {
            Expr arg = c.args().get(i);
            if (arg instanceof Expr.Lit lit && lit.kind() == Expr.LitKind.STRING
                    && isExpandableNameSlot(c, i))
            {
                newArgs.add(renamedLiteral(lit, rename));
            }
            else
            {
                newArgs.add(substituteExpr(arg, rename, policy));
            }
        }
        Map<String, Expr> newKwargs = c.kwargs();
        if (!newKwargs.isEmpty())
        {
            Map<String, Expr> rebuilt = new LinkedHashMap<>();
            for (Map.Entry<String, Expr> kw : newKwargs.entrySet())
            {
                Expr value = kw.getValue();
                rebuilt.put(kw.getKey(),
                        value instanceof Expr.Lit lit && lit.kind() == Expr.LitKind.STRING
                                && isExpandableNameSlot(c, kw.getKey())
                                        ? renamedLiteral(lit, rename)
                                        : substituteExpr(value, rename, policy));
            }
            newKwargs = rebuilt;
        }
        return new Expr.Call(c.name(), newArgs, newKwargs);
    }


    /** A name-slot string literal under {@code rename}: the concrete name, else as written. */
    private static Expr renamedLiteral(Expr.Lit lit,
            java.util.function.UnaryOperator<String> rename)
    {
        String original = (String) lit.value();
        String concrete = rename.apply(original);
        return concrete != null && !concrete.equals(original)
                ? new Expr.Lit(Expr.LitKind.STRING, concrete)
                : lit;
    }


    /**
     * Substitutes template names inside free text (description / outcome message) for the wildcard
     * mechanism. Plain textual replacement; the declared-token expansion uses its own scan-based
     * {@code TokenExpander.substitute} for every surface.
     *
     * @param text
     *            the text to rewrite, possibly {@code null}
     * @param substitutions
     *            the template-name → concrete-text map, applied longest key first so a key that
     *            contains another cannot make the result order-dependent
     * @return the rewritten text, or {@code null} when {@code text} was {@code null}
     */
    static @Nullable String substituteInText(@Nullable String text,
            Map<String, String> substitutions)
    {
        if (text == null)
        {
            return null;
        }
        String result = text;
        for (var entry : substitutions.entrySet().stream().sorted(java.util.Comparator
                .comparingInt((Map.Entry<String, String> e) -> e.getKey().length()).reversed())
                .toList())
        {
            result = result.replace(entry.getKey(), entry.getValue());
        }
        return result;
    }


    private static String deterministicUuid(String input)
    {
        return java.util.UUID
                .nameUUIDFromBytes(input.getBytes(java.nio.charset.StandardCharsets.UTF_8))
                .toString();
    }

}
