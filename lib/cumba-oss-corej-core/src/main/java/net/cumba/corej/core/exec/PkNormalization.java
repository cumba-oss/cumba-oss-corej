package net.cumba.corej.core.exec;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.cumba.corej.core.expr.eval.ComputedVector;
import net.cumba.corej.core.expr.eval.EvalRun;
import net.cumba.corej.core.expr.eval.ProviderNeed;
import net.cumba.corej.core.expr.eval.UnusableProviderAnswerException;
import net.cumba.corej.core.expr.eval.Vector;
import net.cumba.corej.core.metadata.MetadataKeys;
import net.cumba.datatable.metadata.ICodeList;
import net.cumba.datatable.metadata.ICodelistEntry;
import net.cumba.datatable.values.DataValueType;
import net.cumba.datatable.values.IDataValue;
import org.jspecify.annotations.Nullable;

/**
 * U4 ({@code PLAN-corej-engine-pack-l-gaps} P8, EP-Q2 (a), owner 2026-11-07) — a PK parameter's
 * normalisation class, and the PK unit terms of a class, both read from the run's <b>bound</b> CT
 * only (memory <i>bound CT only</i>). Built for {@code CDISC-CG0555} … {@code CG0560}: the codelist
 * of {@code PPORRESU} / {@code PPSTRESU} depends on whether the parameter is normalised, by dose
 * amount or by weight (SDTMIG 3.3 §6.3.11.2 / 3.4 §6.3.5.9.2, assumption 3).
 * <ul>
 * <li>{@code pk_normalization(<code>)} — per row: the class of the record's parameter. The code
 * (the record's {@code PPTESTCD}) is looked up among the bound {@code PKPARMCD} terms, its partner
 * by NCI concept id among the {@code PKPARM} terms gives the test name, and the test name's "Norm
 * by &lt;quantity&gt;" fragment (the CDISC PK naming rules: Normalized → Norm, Weight → WT) gives
 * the class: none ({@value #NONE}), by dose ({@value #DOSE}), by weight ({@value #WEIGHT}), or by
 * another quantity ({@value #OTHER}: surface area, BMI — named by no row, so out of scope).</li>
 * <li>{@code pk_unit_terms(normalization=)} — dataset level: the union of the term submission
 * values of the bound CT's PK unit codelists of that class, in CT order. The codelists are
 * enumerated from the bound CT ({@link MetadataProvider#getBoundCtCodelists}), never named: each is
 * a PK unit codelist when its NCI preferred term reads as one, and its class is the quantity the
 * preferred term names (none for {@code PKUNIT}; "… Dose" for {@code PKUDMG} / {@code PKUDUG}; "…
 * Weight" for {@code PKUWG} / {@code PKUWKG}). A test name does not decide mg vs µg or g vs kg, so
 * a class answers the union of its codelists.</li>
 * </ul>
 *
 * <p>
 * The arms (never {@code null}, memory {@code never-null-value-doctrine}):
 * </p>
 * <ul>
 * <li>{@code pk_normalization}: a missing argument answers that missing, its own cell; a blank
 * code, or one that is no term of the bound {@code PKPARMCD} (a sponsor parameter — the codelist is
 * extensible), answers the computed missing: the record's class is not decidable from the CT, so no
 * rule judges it;</li>
 * <li>a code whose test name falls in <b>no</b> class (a "Norm" without "by &lt;quantity&gt;") or
 * in <b>two</b>, or whose {@code PKPARMCD} term has no single {@code PKPARM} partner, SKIPs the
 * rule visibly, naming the term — never guessed (EP-Q2; P0.6 measured none in any of the 43 bound
 * SDTM CT packages the store holds, so the arm costs no reach today). The engine has no per-row
 * SKIP; a rule-level SKIP is the visible form;</li>
 * <li>no Library provider, or a bound CT without {@code PKPARMCD} / {@code PKPARM} (no CT bound),
 * SKIPs the rule before any row is read, wherever the call stands: the run-level arm
 * ({@code RunLevelReads}, T2 E-L1 / T2fix2) decides both halves for a call behind any {@code and}
 * part — in a binding, the Precondition, the Check of every level the run asks or a
 * {@code Match_Datasets} Filter — after the {@code library_available()} gate and the eager binding
 * arm, which decide the provider half first where they apply — so an empty PP dataset, or one whose
 * earlier part leaves no row, SKIPs too. The per-term arms above are decided when a record carries
 * the term;</li>
 * <li>{@code pk_unit_terms}: an empty union SKIPs — no CT bound, or a CT that holds no PK unit
 * codelist of the class (the eight packages 2014-09 … 2016-06 hold {@code PKUNIT} only, so their
 * dose and weight unions are empty): a {@code not in} over an empty list would fire on every
 * record. A dataset-level list, it is decided before any row by the eager binding arm or the
 * loader's {@code available(<call>)} gate. A codelist of the bound CT whose preferred term names a
 * PK unit codelist the classifier cannot class ({@link #classOfUnitCodelist} empty — a reworded or
 * new qualifier) is never dropped silently: its terms could belong to any class, so no union is
 * known and the read SKIPs naming the codelist, whatever class is asked — never guessed, as an
 * unclassable test name is (T2 E-L4; P0.6 measured none in the 43 bound packages).</li>
 * </ul>
 *
 * <p>
 * Pure and thread-safe: the per-row answers are computed once per distinct code before the vector
 * is returned, and the producer reads an immutable map.
 * </p>
 */
public final class PkNormalization
{

    /** {@code pk_normalization(<code>)}. */
    public static final String NAME = "pk_normalization";

    /** {@code pk_unit_terms(normalization=)}. */
    public static final String UNIT_TERMS = "pk_unit_terms";

    /** The one parameter of {@link #NAME}: the record's PK parameter code. */
    public static final String CODE_PARAMETER = "code";

    /** The {@code normalization} parameter of {@link #UNIT_TERMS}. */
    public static final String NORMALIZATION_PARAMETER = "normalization";

    /** The class of a non-normalised parameter. */
    public static final String NONE = "none";

    /** The class of a parameter normalised by dose amount. */
    public static final String DOSE = "dose";

    /** The class of a parameter normalised by weight. */
    public static final String WEIGHT = "weight";

    /** The class of a parameter normalised by any other quantity (surface area, BMI). */
    public static final String OTHER = "other";

    /** The answers of {@link #NAME}, besides a MissingValue. */
    public static final Set<String> CLASSES = Set.of(NONE, DOSE, WEIGHT, OTHER);

    /**
     * The {@code normalization} vocabulary of {@link #UNIT_TERMS}: the classes a PK unit codelist
     * serves ({@value #OTHER} has none). A literal, checked at load.
     */
    public static final Set<String> UNIT_CLASSES = Set.of(NONE, DOSE, WEIGHT);

    /** The bound CT's PK parameter code codelist (PPTESTCD's, SDTMIG). */
    static final String PARAMETER_CODES = "PKPARMCD";

    /** The bound CT's PK parameter name codelist (PPTEST's, SDTMIG). */
    static final String PARAMETER_NAMES = "PKPARM";

    /**
     * The "Norm by &lt;quantity&gt;" fragment of a PK test name (the PK naming rules: Normalized →
     * Norm), compared ignoring case; the quantity is the next word.
     */
    private static final Pattern NORM_BY = Pattern.compile("NORM(?:ALIZED)?\\s*BY\\s*([A-Z]+)");

    /** The word "Norm" without a quantity: a name in no class. */
    private static final String NORM = "NORM";

    /**
     * A PK unit codelist's NCI preferred term: {@code CDISC SDTM Pharmacokinetic Parameter Unit of
     * Measure Terminology} (PKUNIT) or {@code CDISC SDTM PK Unit of Measure <qualifier>
     * Terminology} (the sub-codelists), the qualifier naming the normalising quantity last
     * ({@code Milligram Dose}, {@code Kilogram Weight}).
     */
    private static final Pattern UNIT_CODELIST = Pattern.compile(
            "CDISC [A-Z]+ (?:PK|Pharmacokinetic Parameter) Unit of Measure(?: (.+))? Terminology");

    private PkNormalization()
    {
    }


    /**
     * The class of a PK test name: {@value #NONE}, {@value #DOSE}, {@value #WEIGHT} or
     * {@value #OTHER}; empty when the name falls in no class (a "Norm" without a quantity) or in
     * two.
     *
     * @param aTestName
     *            the {@code PKPARM} term's submission value
     * @return the class, or empty
     */
    public static Optional<String> classOfTestName(String aTestName)
    {
        String upper = aTestName.toUpperCase(Locale.ROOT);
        Matcher m = NORM_BY.matcher(upper);
        Set<String> classes = new TreeSet<>();
        while (m.find())
        {
            classes.add(switch (m.group(1))
            {
            case "DOSE" -> DOSE;
            case "WT", "WEIGHT" -> WEIGHT;
            default -> OTHER;
            });
        }
        if (classes.isEmpty())
        {
            return upper.contains(NORM) ? Optional.empty() : Optional.of(NONE);
        }
        return classes.size() == 1 ? Optional.of(classes.iterator().next()) : Optional.empty();
    }


    /**
     * The class a PK unit codelist serves, read from its NCI preferred term: {@value #NONE} for the
     * unqualified PK unit codelist, {@value #DOSE} / {@value #WEIGHT} for a qualifier ending in
     * "Dose" / "Weight"; empty for any codelist that is no PK unit codelist, or a qualifier naming
     * another quantity.
     *
     * @param aPreferredTerm
     *            the codelist's NCI preferred term, or {@code null}
     * @return the class, or empty
     */
    public static Optional<String> classOfUnitCodelist(@Nullable String aPreferredTerm)
    {
        if (aPreferredTerm == null)
        {
            return Optional.empty();
        }
        Matcher m = UNIT_CODELIST.matcher(aPreferredTerm.strip());
        if (!m.matches())
        {
            return Optional.empty();
        }
        String qualifier = m.group(1);
        if (qualifier == null)
        {
            return Optional.of(NONE);
        }
        String last = qualifier.substring(qualifier.lastIndexOf(' ') + 1);
        return switch (last)
        {
        case "Dose" -> Optional.of(DOSE);
        case "Weight" -> Optional.of(WEIGHT);
        default -> Optional.empty();
        };
    }


    /**
     * Whether a codelist's NCI preferred term names a PK unit codelist at all — classable or not
     * ({@link #classOfUnitCodelist} answers the class).
     *
     * @param aPreferredTerm
     *            the codelist's NCI preferred term, or {@code null}
     * @return whether it reads as a PK unit codelist
     */
    public static boolean namesUnitCodelist(@Nullable String aPreferredTerm)
    {
        return aPreferredTerm != null && UNIT_CODELIST.matcher(aPreferredTerm.strip()).matches();
    }


    /**
     * {@code pk_normalization(<code>)}.
     *
     * @param run
     *            the evaluation run
     * @param args
     *            the bound code vector
     * @return one STRING value per row: the class, or a MissingValue
     */
    public static Vector evaluate(EvalRun run, List<Vector> args)
    {
        MetadataProvider provider = ListFunctionSupport.library(run, NAME);
        // a CT without the PK parameter codelists SKIPs here too; RunLevelReads decided it before
        // any row (T2 E-L1), so an inline call behind a part that leaves no row SKIPs alike
        Map<String, List<String>> namesByCode = parameterNames(provider);
        Vector code = args.get(0);
        int rowCount = run.rowCount();
        Map<String, String> classes = new HashMap<>();
        for (int r = 0; r < rowCount; r++)
        {
            String text = presentText(code.value(r).cell());
            if (text.isEmpty() || classes.containsKey(text))
            {
                continue;
            }
            List<String> names = namesByCode.get(text);
            if (names == null)
            {
                // a code the bound PKPARMCD does not hold: not decidable, not judged
                classes.put(text, "");
                continue;
            }
            if (names.size() != 1)
            {
                throw refusal(text + " has " + names.size() + " " + PARAMETER_NAMES
                        + " partners by concept id " + names + " in the bound CT");
            }
            String name = names.get(0);
            String klass = classOfTestName(name).orElseThrow(() -> refusal(
                    text + " (" + name + ") is in no normalisation class, or in two"));
            classes.put(text, klass);
        }
        Map<String, String> answers = Map.copyOf(classes);
        return new ComputedVector(rowCount, DataValueType.STRING, row ->
        {
            IDataValue cell = code.value(row).cell();
            if (cell.isMissingOrInvalid())
            {
                return cell;
            }
            String klass = answers.getOrDefault(presentText(cell), "");
            return klass.isEmpty() ? ScalarSemantics.computedMissing() : klass;
        });
    }


    /**
     * {@code pk_unit_terms(normalization=)}.
     *
     * @param run
     *            the evaluation run
     * @param args
     *            the bound {@code normalization} (a literal of {@link #UNIT_CLASSES})
     * @return the broadcast list, never empty
     */
    public static Vector unitTerms(EvalRun run, List<Vector> args)
    {
        MetadataProvider provider = ListFunctionSupport.library(run, UNIT_TERMS);
        // a literal of UNIT_CLASSES (the load-time vocabulary): read through the carrier
        net.cumba.corej.core.expr.eval.TypedValue carried = Minus.operandValue(args.get(0),
                run.rowCount());
        IDataValue cell = carried == null ? null : carried.cell();
        String wanted = cell == null || cell.isMissingOrInvalid() ? null : cell.getValueAsString();
        Set<String> terms = new LinkedHashSet<>();
        List<String> codelists = new ArrayList<>();
        List<String> unclassed = new ArrayList<>();
        for (ICodeList cl : provider.getBoundCtCodelists())
        {
            Object preferred = cl.getMetaValue(MetadataKeys.CODELIST_PREFERRED_TERM).orElse(null);
            String preferredTerm = preferred == null ? null : preferred.toString();
            Optional<String> klass = classOfUnitCodelist(preferredTerm);
            if (klass.isEmpty() && namesUnitCodelist(preferredTerm))
            {
                // T2 E-L4: a PK unit codelist the classifier cannot class — never dropped silently
                unclassed.add(cl.getName() + " (" + preferredTerm + ")");
            }
            else if (wanted != null && klass.filter(wanted::equals).isPresent())
            {
                codelists.add(cl.getName());
                cl.getEntries().stream().map(ICodelistEntry::getCodeValue).filter(Objects::nonNull)
                        .forEach(terms::add);
            }
        }
        if (!unclassed.isEmpty())
        {
            throw UnusableProviderAnswerException.refusal(UNIT_TERMS, ProviderNeed.Kind.LIBRARY,
                    "the bound CT holds a PK unit codelist of no known normalization class "
                            + unclassed + ", so the union of the class " + wanted
                            + " is not known");
        }
        if (terms.isEmpty())
        {
            throw UnusableProviderAnswerException.refusal(UNIT_TERMS, ProviderNeed.Kind.LIBRARY,
                    "the bound CT holds no PK unit codelist for the normalization " + wanted
                            + (codelists.isEmpty() ? "" : " with a term (" + codelists + ")"));
        }
        return ListFunctionSupport.broadcast(UNIT_TERMS, List.copyOf(terms));
    }


    /**
     * The bound CT's {@code PKPARMCD} submission values, each with the {@code PKPARM} submission
     * values that share its NCI concept id (one, in every bound package measured; a code without a
     * concept id has no partner). SKIPs when the CT holds either codelist not at all.
     */
    private static Map<String, List<String>> parameterNames(MetadataProvider aProvider)
    {
        ICodeList codes = requireParameterTerminology(aProvider);
        ICodeList names = aProvider.getCodelist(PARAMETER_NAMES).orElseThrow();
        Map<String, List<String>> byConcept = new HashMap<>();
        for (ICodelistEntry e : names.getEntries())
        {
            if (e.getConceptId() != null && e.getCodeValue() != null)
            {
                byConcept.computeIfAbsent(e.getConceptId(), _ -> new ArrayList<>())
                        .add(e.getCodeValue());
            }
        }
        Map<String, List<String>> byCode = new HashMap<>();
        for (ICodelistEntry e : codes.getEntries())
        {
            if (e.getCodeValue() != null)
            {
                String concept = e.getConceptId();
                byCode.put(e.getCodeValue(), concept == null ? List.of()
                        : List.copyOf(byConcept.getOrDefault(concept, List.of())));
            }
        }
        return byCode;
    }


    /**
     * The run-level arm of {@code pk_normalization}: the bound CT's {@code PKPARMCD} codelist, or
     * the SKIP signal when the CT holds it or {@code PKPARM} not at all (no CT bound, or no PK
     * parameter terminology) — shared by {@link #evaluate} and the arm that decides it before any
     * row ({@code RunLevelReads}, T2 E-L1).
     *
     * @param aProvider
     *            the run's Library provider
     * @return the {@code PKPARMCD} codelist
     * @throws UnusableProviderAnswerException
     *             when either codelist is absent
     */
    static ICodeList requireParameterTerminology(MetadataProvider aProvider)
    {
        ICodeList codes = aProvider.getCodelist(PARAMETER_CODES).orElse(null);
        if (codes == null || aProvider.getCodelist(PARAMETER_NAMES).isEmpty())
        {
            throw refusal(
                    "the bound CT holds no " + (codes == null ? PARAMETER_CODES : PARAMETER_NAMES)
                            + " codelist (no CT bound, or no PK parameter terminology)");
        }
        return codes;
    }


    /** A cell's present text, {@code ""} for a missing or invalid cell. */
    private static String presentText(IDataValue aCell)
    {
        return aCell.isMissingOrInvalid() ? ""
                : Objects.requireNonNullElse(aCell.getValueAsString(), "");
    }


    private static UnusableProviderAnswerException refusal(String aReason)
    {
        return UnusableProviderAnswerException.refusal(NAME, ProviderNeed.Kind.LIBRARY, aReason);
    }
}
