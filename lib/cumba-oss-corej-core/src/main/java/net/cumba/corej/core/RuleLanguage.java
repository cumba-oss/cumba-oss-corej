package net.cumba.corej.core;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Function;
import net.cumba.corej.core.exec.GroupedAggregate;
import net.cumba.corej.core.exec.ReadValue;
import net.cumba.corej.core.expr.BuiltinRegistry;
import net.cumba.corej.core.expr.ExpressionLexer;
import net.cumba.corej.core.expr.MetadataOperandMapping;
import net.cumba.corej.core.expr.eval.ExprCompiler;
import net.cumba.corej.core.expr.eval.FunctionDescriptor;
import net.cumba.corej.core.expr.eval.FunctionRegistry;
import net.cumba.corej.core.expr.eval.MetadataAttribute;
import net.cumba.corej.core.expr.eval.MetadataLevel;
import net.cumba.corej.core.expr.eval.Parameter;
import net.cumba.corej.core.expr.typed.ElementTable;
import net.cumba.corej.core.expr.typed.ExprType;
import net.cumba.corej.core.expr.typed.StageAChecker;
import net.cumba.corej.core.model.Executability;
import net.cumba.corej.core.model.ExpansionSource;
import net.cumba.corej.core.model.Sensitivity;
import net.cumba.corej.core.model.VariableUniverse;
import net.cumba.datatable.report.Severity;

/**
 * The rule-language level — the one number an authoring tool compares to say <em>"this corpus was
 * gated against engine language level N; this engine runs level M"</em>.
 *
 * <h2>What the level is, honestly</h2>
 *
 * <p>
 * Both the engine and the corpus sit on {@code 0.1.0-SNAPSHOT}, so artifact versions say nothing.
 * The level is <b>declared</b> here and <b>surface-guarded</b>: {@code language-surface.txt} (a
 * golden file in this module's tests) records {@code LEVEL} together with the canonical listing
 * {@link #surface()} produces, and a test asserts both still hold. The corpus pins the level it was
 * written for in {@code rules-src/LANGUAGE-LEVEL} and a test there asserts equality. The level is
 * not a measurement of which features a rule uses.
 * </p>
 *
 * <h2>The level is bound to releases</h2>
 *
 * <p>
 * Owner, 2026-10-26 (precedent SR8 (b)): the first change to the language surface after a released
 * level N raises the level to N + 1, and it <b>stays</b> there until the next release — one raise
 * per release, not one per change. {@link #RELEASED_LEVEL} records N, and
 * {@code language-surface-released.txt} (beside the golden) the surface as released; only a release
 * commit changes either. The guard ({@code RuleLanguageSurfaceTest}) therefore requires
 * {@code LEVEL == RELEASED_LEVEL} while the live surface equals the released one, and
 * {@code LEVEL == RELEASED_LEVEL + 1} as soon as it differs: a surface change — a function, a
 * parameter, a bound key, an authored enum value — at the released level cannot go green, nor can a
 * second raise inside one release cycle. The golden regenerator
 * ({@code -Dcorej.languageSurface.regenerate=true}) refuses to write while {@code LEVEL} breaks
 * that rule, so "regenerate" is no way around it.
 * </p>
 *
 * <h2>Changing the surface, and releasing</h2>
 *
 * <p>
 * After a surface change: if {@code LEVEL} still equals {@code RELEASED_LEVEL}, raise it by one and
 * raise {@code rules-src/LANGUAGE-LEVEL} in the corpus (both twins) in the same round; if it is
 * already {@code RELEASED_LEVEL + 1}, leave both. Then regenerate the golden. At a release, the
 * release commit sets {@code RELEASED_LEVEL = LEVEL} and copies {@code language-surface.txt} over
 * {@code language-surface-released.txt} (both engine twins). The rule guide's "Changing the rule
 * language" page says the same from the author's side.
 * </p>
 */
public final class RuleLanguage
{

    /**
     * The declared rule-language level: {@link #RELEASED_LEVEL} while {@link #surface()} equals the
     * released surface, {@code RELEASED_LEVEL + 1} once it differs (bound to releases, see the
     * class comment).
     */
    public static final int LEVEL = 8;

    /**
     * The level of the last release — OSS engine {@code v0.9.0} and corpus {@code v0.8.0},
     * 2026-12-09. Only a release commit changes it, together with
     * {@code language-surface-released.txt}.
     */
    public static final int RELEASED_LEVEL = 8;

    /** The header line of the golden file. */
    public static final String LEVEL_HEADER = "LEVEL=";

    private RuleLanguage()
    {
    }


    /**
     * The canonical listing of the language surface: every registered function with its parameters
     * ({@code functions:}, always first), then — since {@code PLAN-engine-language-runbook} §6.0
     * (G) — the metadata accessors with their scope, levels, result type and keywords
     * ({@code accessors:}), the operator spellings, keywords and literal forms the lexer reads
     * ({@code operators:}, {@code keywords:}, {@code literal-forms:}), the comparison markers
     * ({@code markers:}, since runbook W1b DO), the built-in operands ({@code operands:}), the
     * retired call names with their hints ({@code retired:}) and the retired parameter spellings
     * ({@code retired-parameters:}, {@code PLAN-language-retirements}), the metadata aliases
     * retired in expressions with their accessor spellings ({@code retired-operands:}, runbook W4
     * MA6), the static — literal-only — parameters with their vocabularies
     * ({@code static-parameters:}), the enumerated parameter values read at plan build
     * ({@code parameter-values:}), the sort-key descriptors and their readers ({@code sort-keys:},
     * T2 fold), the keyed result types ({@code keyed-results:}), the bound JSON property rosters of
     * the rule model ({@code keys:}) and the authored enum values ({@code enums:}). Deterministic:
     * sorted, one entry per line, no measured figures. Every element a wave of the runbook changes
     * has a line here, so the golden sees the change.
     *
     * @return the listing (without the {@code LEVEL=} header)
     */
    public static String surface()
    {
        StringBuilder sb = new StringBuilder(16384);
        sb.append("functions:\n");
        List<String> functions = new ArrayList<>();
        for (FunctionDescriptor d : FunctionRegistry.all())
        {
            functions.add(describe(d));
        }
        functions.stream().distinct().sorted().forEach(line -> sb.append(line).append('\n'));
        sb.append("accessors:\n");
        for (String line : accessorLines())
        {
            sb.append(line).append('\n');
        }
        sb.append("operators: ").append(String.join(" ", sorted(ExpressionLexer.operators())))
                .append('\n');
        // the comparison markers (runbook W1b DO, coordinator D6): the names that select a
        // comparison family — derived from the compiler's own roster, never transcribed
        sb.append("markers: ").append(String.join(" ", ExprCompiler.comparisonMarkers()))
                .append('\n');
        // runbook W1b KW (owner O21): the keywords are read in any letter case
        sb.append("keywords: ").append(String.join(",", sorted(ExpressionLexer.keywords())))
                .append(" (any letter case)").append('\n');
        sb.append("literal-forms: ").append(String.join(" ", ExpressionLexer.literalForms()))
                .append('\n');
        sb.append("operands:\n");
        for (String name : sorted(BuiltinRegistry.names()))
        {
            sb.append(name).append('\n');
        }
        sb.append("retired:\n");
        for (Map.Entry<String, String> e : new java.util.TreeMap<>(
                RulePackageLoader.retiredFunctionNames()).entrySet())
        {
            sb.append(e.getKey()).append(" -> ").append(e.getValue()).append('\n');
        }
        // PLAN-language-retirements: the retired parameter spellings, each with its hint
        sb.append("retired-parameters:\n");
        for (String line : net.cumba.corej.core.expr.RetiredSpellings.parameterLines())
        {
            sb.append(line).append('\n');
        }
        // runbook W4 MA6: the metadata aliases retired in expressions, each with its accessor
        // spelling (they stay Output_Variables report columns, listed under operands:)
        sb.append("retired-operands:\n");
        Set<String> retiredOperands = new TreeSet<>(MetadataOperandMapping.retiredOperands());
        // PLAN-language-retirements O1: the second roster, in the same section
        retiredOperands.addAll(MetadataOperandMapping.retiredBareOperands());
        for (String name : retiredOperands)
        {
            sb.append(name).append(" -> ").append(MetadataOperandMapping.retiredOperandHint(name))
                    .append('\n');
        }
        sb.append("static-parameters:\n");
        for (String line : staticParameterLines())
        {
            sb.append(line).append('\n');
        }
        sb.append("parameter-values:\n");
        for (String line : parameterValueLines())
        {
            sb.append(line).append('\n');
        }
        // T2 fold (review L4-LOW-1): the sort-key descriptor surface (asc / desc, a bare column's
        // direction, nulls=, the keyword-only by= readers, the single-key readers)
        sb.append("sort-keys:\n");
        for (String line : net.cumba.corej.core.exec.SortKeys.surfaceLines())
        {
            sb.append(line).append('\n');
        }
        sb.append("keyed-results:\n");
        for (Map.Entry<String, Map<String, ExprType>> e : new java.util.TreeMap<>(
                ElementTable.keyedResultTypes()).entrySet())
        {
            List<String> keyed = new ArrayList<>();
            for (Map.Entry<String, ExprType> k : new java.util.TreeMap<>(e.getValue()).entrySet())
            {
                keyed.add(k.getKey() + ":" + k.getValue().describe());
            }
            sb.append(e.getKey()).append(": ").append(String.join(",", keyed)).append('\n');
        }
        sb.append("keys:\n");
        for (String line : keyRosters())
        {
            sb.append(line).append('\n');
        }
        sb.append("enums:\n");
        sb.append(enumLine("Sensitivity", Sensitivity.values(), Sensitivity::getJsonValue));
        sb.append(enumLine("Executability", Executability.values(), Executability::getJsonValue));
        sb.append(enumLine("Variable_Universe", VariableUniverse.values(),
                VariableUniverse::getJsonValue));
        sb.append(enumLine("Expansion.source", ExpansionSource.values(),
                ExpansionSource::getJsonValue));
        sb.append(enumLine("Severity", Severity.values(), Severity::name));
        return sb.toString();
    }


    private static String describe(FunctionDescriptor aDescriptor)
    {
        StringBuilder sb = new StringBuilder(64);
        sb.append(aDescriptor.name()).append('(');
        boolean first = true;
        for (Parameter p : aDescriptor.parameters())
        {
            if (!first)
            {
                sb.append(", ");
            }
            first = false;
            sb.append(p.name()).append(':').append(p.type().describe());
            if (p.nameSlot())
            {
                // a name slot (PLAN-string-literal-prefix-rewrite S2; level 4): a quoted spelling
                // here is a name, specialised at bind time — every other STRING literal is a value
                sb.append("@name");
            }
            if (!p.required())
            {
                sb.append('?');
            }
            if (p.collector())
            {
                sb.append("...");
            }
        }
        sb.append(") kind=").append(aDescriptor.kind().name().toLowerCase(Locale.ROOT));
        if (aDescriptor.aggregate())
        {
            sb.append(" aggregate");
            if (aDescriptor.rowParameter() != null)
            {
                // ENG-D11: one descriptor, an aggregate unless this parameter is bound
                sb.append("(perRow with ").append(aDescriptor.rowParameter()).append("=)");
            }
        }
        if (aDescriptor.perRow())
        {
            sb.append(" perRow");
        }
        if (aDescriptor.perVariableMap())
        {
            sb.append(" perVariable");
        }
        if (aDescriptor.elementwise())
        {
            // the element-wise lift over a list at parameter 0 (PLAN-elementwise-list-functions
            // §3.4, runbook W1a E4)
            sb.append(" elementwise");
        }
        if (aDescriptor.provider() != null)
        {
            sb.append(" provider=")
                    .append(aDescriptor.provider().kind().name().toLowerCase(Locale.ROOT));
            if (aDescriptor.provider().typeParameter() != null)
            {
                sb.append('<').append(aDescriptor.provider().typeParameter()).append('>');
            }
        }
        return sb.toString();
    }


    /**
     * One line per {@link MetadataAttribute}: {@code name scope=… levels=… result=…}, the
     * {@code default=DATA} marker where a level-less call reads DATA, then the keywords the
     * accessor takes ({@code dataset=} on the four cross-dataset readers, {@code stem=} on
     * {@code label_template}). Sorted by accessor name.
     */
    private static List<String> accessorLines()
    {
        List<String> out = new ArrayList<>();
        for (MetadataAttribute attr : MetadataAttribute.values())
        {
            StringBuilder sb = new StringBuilder(96);
            sb.append(attr.functionName()).append(" scope=")
                    .append(attr.scope().name().toLowerCase(Locale.ROOT)).append(" levels=");
            List<String> levels = new ArrayList<>();
            for (MetadataLevel level : attr.supportedLevels())
            {
                levels.add(level.name());
            }
            sb.append(String.join(",", levels)).append(" result=")
                    .append(StageAChecker.accessorType(attr).describe());
            if (attr.supports(MetadataLevel.DATA))
            {
                // PLAN-metadata-accessor-default-level D1 (runbook W1a MA-r1): a call with no
                // level reads DATA
                sb.append(" default=DATA");
            }
            List<String> keywords = new ArrayList<>();
            if (ExprCompiler.takesDatasetKeyword(attr))
            {
                keywords.add("dataset");
            }
            if (attr == MetadataAttribute.LABEL_TEMPLATE)
            {
                keywords.add(ExprCompiler.STEM_KEYWORD);
            }
            if (!keywords.isEmpty())
            {
                sb.append(" kwargs=").append(String.join(",", keywords));
            }
            out.add(sb.toString());
        }
        out.sort(null);
        return out;
    }


    /**
     * One line per <b>(function, parameter)</b> the compiler holds to a literal: {@code literal} (a
     * string literal; with its closed vocabulary in braces where one exists). A unit that widens a
     * parameter to computed values drops its line: W1a U3 dropped {@code minus}'s / {@code union}'s
     * {@code binding-or-list} lines ({@code PLAN-union-function} §3.3); W1a BS1 dropped the
     * {@code literal-list} lines ({@code codelists}, {@code ct_package_types}), the dictionary
     * functions' {@code case_sensitive} lines and the open-vocabulary {@code literal} lines
     * ({@code extract_metadata} / {@code variable_count} {@code name}, {@code key_value}) — each is
     * any dataset-level expression of its type now, judged by its level
     * ({@code ListOperandLevel.PER_CALL_PARAMETERS}, {@code PLAN-binding-substitutability} C9–C11).
     * The plan-build parameters ({@code ExprCompiler.planBuildLiteralParameters}: every
     * {@code keep_missings}, {@code column_series_metadata.min_length}) are listed as
     * {@code literal <form> plan-build} (W1a fold, R5 review A-L1).
     */
    private static List<String> staticParameterLines()
    {
        Set<String> out = new TreeSet<>();
        for (Map.Entry<String, Set<String>> e : ExprCompiler.staticStringParameters().entrySet())
        {
            for (String param : e.getValue())
            {
                out.add(e.getKey() + "." + param + ": literal");
            }
        }
        for (Map.Entry<String, Map<String, Set<String>>> e : ExprCompiler.staticStringVocabularies()
                .entrySet())
        {
            for (Map.Entry<String, Set<String>> p : e.getValue().entrySet())
            {
                Set<String> vocabulary = p.getValue();
                // OD-Q3 (a): a non-literal alternative the parameter admits beside its literals
                String alternative = ExprCompiler.staticVocabularyAlternatives()
                        .getOrDefault(e.getKey(), Map.of()).get(p.getKey());
                out.add(e.getKey() + "." + p.getKey() + ": literal"
                        + (vocabulary == null ? ""
                                : " {" + String.join(",", sorted(vocabulary)) + "}")
                        + (alternative == null ? "" : " | " + alternative));
            }
        }
        // PLAN-corej-engine-cdash-metadata CE-Q1: the list parameters held to a list literal of a
        // closed vocabulary (core=)
        for (Map.Entry<String, Map<String, Set<String>>> e : ExprCompiler.staticListVocabularies()
                .entrySet())
        {
            for (Map.Entry<String, Set<String>> p : e.getValue().entrySet())
            {
                out.add(e.getKey() + "." + p.getKey() + ": literal-list {"
                        + String.join(",", sorted(p.getValue())) + "}");
            }
        }
        // W1a fold (R5 review A-L1): the plan-build parameters — literal by construction
        for (Map.Entry<String, String> e : ExprCompiler.planBuildLiteralParameters().entrySet())
        {
            out.add(e.getKey() + ": literal " + e.getValue() + " plan-build");
        }
        return new ArrayList<>(out);
    }


    /**
     * The enumerated values of parameters a function reads at plan build rather than per row —
     * {@code read_value}'s {@code mode}, the {@code missing_values} policy, the grouped date
     * extremes' {@code ties} mode, the next-record {@code relation} — one line per (function,
     * parameter) that declares the parameter, plus the metadata level vocabulary of the accessors.
     */
    private static List<String> parameterValueLines()
    {
        Set<String> out = new TreeSet<>();
        List<String> modes = new ArrayList<>();
        for (ReadValue.Mode mode : ReadValue.Mode.values())
        {
            modes.add(mode.name());
        }
        Set<String> missingValues = Set.of(GroupedAggregate.MISSING_VALUES_SKIP,
                GroupedAggregate.MISSING_VALUES_INDETERMINATE);
        for (FunctionDescriptor d : FunctionRegistry.all())
        {
            if (ReadValue.NAME.equals(d.name()) && d.parameter("mode") != null)
            {
                out.add(d.name() + ".mode: " + String.join(",", sorted(modes)));
            }
            if (d.parameter(GroupedAggregate.MISSING_VALUES_PARAMETER) != null)
            {
                out.add(d.name() + "." + GroupedAggregate.MISSING_VALUES_PARAMETER + ": "
                        + String.join(",", sorted(missingValues)));
            }
            // PLAN-date-extreme-precision-tie C4d: the grouped extremes read ties at plan build;
            // earliest_date / latest_date's ties is a static vocabulary (staticParameterLines),
            // so only the compiler-dispatched pair is listed here
            if (GroupedAggregate.isFunction(d.name())
                    && d.parameter(GroupedAggregate.TIES_PARAMETER) != null)
            {
                out.add(d.name() + "." + GroupedAggregate.TIES_PARAMETER + ": "
                        + String.join(",", sorted(GroupedAggregate.TIES)));
            }
            if (d.parameter("relation") != null)
            {
                out.add(d.name() + ".relation: " + String.join(",",
                        sorted(net.cumba.corej.core.model.NextRecordRelation.SPELLINGS)));
            }
        }
        List<String> levels = new ArrayList<>();
        for (MetadataLevel level : MetadataLevel.values())
        {
            levels.add(level.name());
        }
        out.add("metadata-level: " + String.join(",", levels));
        return new ArrayList<>(out);
    }


    private static List<String> sorted(Collection<String> aValues)
    {
        List<String> out = new ArrayList<>(aValues);
        out.sort(null);
        return out;
    }


    /**
     * Every {@code public static final Set<String>} roster of {@link BoundRuleKeys}, by field name,
     * sorted members — found reflectively so a roster added there enters the surface by itself.
     */
    private static List<String> keyRosters()
    {
        List<String> out = new ArrayList<>();
        for (Field f : BoundRuleKeys.class.getFields())
        {
            if (!Modifier.isStatic(f.getModifiers()) || !Set.class.isAssignableFrom(f.getType()))
            {
                continue;
            }
            try
            {
                Object value = f.get(null);
                if (value instanceof Collection<?> members)
                {
                    Set<String> sorted = new TreeSet<>();
                    for (Object m : members)
                    {
                        sorted.add(String.valueOf(m));
                    }
                    out.add(f.getName() + ": " + String.join(",", sorted));
                }
            }
            catch (IllegalAccessException e)
            {
                throw new IllegalStateException("cannot read BoundRuleKeys." + f.getName(), e);
            }
        }
        out.sort(null);
        return out;
    }


    private static <E extends Enum<E>> String enumLine(String aName, E[] aValues,
            Function<E, String> aJson)
    {
        Set<String> sorted = new TreeSet<>();
        for (E v : aValues)
        {
            sorted.add(aJson.apply(v));
        }
        return aName + ": " + String.join(",", sorted) + "\n";
    }


    /** The golden text: the header line, then {@link #surface()}. */
    public static String goldenText()
    {
        return LEVEL_HEADER + LEVEL + "\n" + surface();
    }


    /**
     * The level a golden text declares in its header.
     *
     * @param aGolden
     *            the file text
     * @return the level
     * @throws IllegalArgumentException
     *             when the first line is not {@code LEVEL=<n>}
     */
    public static int headerLevel(String aGolden)
    {
        int eol = aGolden.indexOf('\n');
        String first = (eol < 0 ? aGolden : aGolden.substring(0, eol)).strip();
        if (!first.startsWith(LEVEL_HEADER))
        {
            throw new IllegalArgumentException("language-surface golden does not start with "
                    + LEVEL_HEADER + "<n>: '" + first + "'");
        }
        return Integer.parseInt(first.substring(LEVEL_HEADER.length()).strip());
    }
}
