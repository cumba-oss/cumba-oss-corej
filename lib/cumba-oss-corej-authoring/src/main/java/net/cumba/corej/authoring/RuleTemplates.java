package net.cumba.corej.authoring;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import com.fasterxml.jackson.dataformat.yaml.YAMLGenerator;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * The one general template a new authored rule starts from
 * ({@code PLAN-feature-rule-editor-add-rule-action}, owner ruling NR-Q4: <i>"one general template,
 * just to have all possible fields with there name given … The template gets the family and it's id
 * pre filled."</i>), the id grammar of each family, and the strip of the fields an author left
 * empty.
 *
 * <p>
 * <b>The field set.</b> {@link #general} names every field {@code rule-check.schema.json} declares,
 * each with an empty value (YAML null), derived from the schema by one rule (rule R): recurse
 * through declared {@code properties}, through {@code $ref}, through {@code allOf}, through an
 * array's {@code items} as a one-element list, and through the union of the object variants of
 * {@code anyOf} / {@code oneOf}; stop at a free-keyed map ({@code additionalProperties} given as a
 * schema, {@code patternProperties} — its keys are the author's), at a {@code $ref} already being
 * expanded (the recursive condition node), and at scalars. The corpus's
 * {@code RuleTemplateSchemaTest} derives the same set from the schema files by the same rule and
 * holds this template equal to it, so a schema that grows a field reds there until the template
 * names it. The top-level keys are in the corpus's canonical order ({@code RuleCanonicalizer}).
 * </p>
 *
 * <p>
 * <b>Prefilled, and nothing else:</b> {@code Core.Id}, and — for the four published families, whose
 * every rule names its own family as its first authority — {@code Standards[0].Organization}. The
 * family itself is the directory the file goes into ({@link RuleFamily#of}). No comments: rules
 * need no notes (owner, 2026-09-28).
 * </p>
 */
public final class RuleTemplates
{

    /** The families a rule id may name, in the corpus's directory order. */
    public static final List<String> FAMILIES = List.of("CDISC", "COREJ", "DRAFT", "FDA", "PMDA");

    /** The families whose first authority is the family itself, so it is prefilled. */
    private static final Set<String> PUBLISHED = Set.of("CDISC", "COREJ", "FDA", "PMDA");

    /** A COREJ id: the standard family and four digits, no suffix (catalog id allocation, Q82). */
    private static final Pattern COREJ_ID = Pattern.compile("COREJ-(SDTM|SEND|CDASH|ADAM)-\\d{4}");

    /** A COREJ id with a sibling suffix, refused with its own message. */
    private static final Pattern COREJ_SUFFIXED = Pattern
            .compile("COREJ-(SDTM|SEND|CDASH|ADAM)-\\d{4}-?[A-Z]");

    /**
     * The letter codes each publisher family uses (census of the corpus, RV-P31 L5): another code
     * is well-formed but warned about.
     */
    public static final Map<String, List<String>> FAMILY_CODES = Map.of("CDISC",
            List.of("AD", "CG", "SEND"), "FDA", List.of("SD", "SE", "CT"), "PMDA",
            List.of("AD", "SD", "CT"));

    /** The letter code that opens a publisher id's tail. */
    private static final Pattern LETTER_CODE = Pattern.compile("[A-Z]+");

    /** A DRAFT id: six digits. */
    private static final Pattern DRAFT_ID = Pattern.compile("DRAFT-\\d{6}");

    /**
     * The tail of a publisher id (CDISC, FDA, PMDA): a letter code, an optional dash, four digits,
     * an optional {@code .n} split and an optional sibling letter with or without a dash — every
     * shape the published corpus holds ({@code CDISC-SEND-0002.1-A}, {@code FDA-SD0002A},
     * {@code PMDA-AD0001-B}), so no sibling is merged or refused.
     */
    private static final Pattern PUBLISHER_TAIL = Pattern
            .compile("[A-Z]+-?\\d{4}(\\.\\d)?(-?[A-Z])?");

    /** An empty inline value: nothing, {@code ~}, {@code null}, {@code []} or {@code {}}. */
    private static final Pattern EMPTY_VALUE = Pattern
            .compile("#.*|(~|null|Null|NULL|\\[\\s*]|\\{\\s*})?(\\s+#.*)?");

    /** A block mapping key line: indentation, a plain or quoted key, a colon, the inline rest. */
    private static final Pattern KEY_LINE = Pattern.compile(
            "( *)([^\\s\"'#\\-?:][^#]*?|\"(?:[^\"\\\\]|\\\\.)*\"|'(?:[^']|'')*'):(?:\\s+(.*))?");

    /** A block sequence item line: indentation, the dash, the inline rest. */
    private static final Pattern ITEM_LINE = Pattern.compile("( *)-(?: +(.*))?");

    private static final ObjectMapper YAML_WRITE = new ObjectMapper(
            YAMLFactory.builder().disable(YAMLGenerator.Feature.WRITE_DOC_START_MARKER).build());

    /** The condition node's keys, as a plain condition and in each level of a level map. */
    private static final String[] CONDITION =
    {
            "all", "any", "not", "expression"
    };

    /** The check file's fields under rule R, top-level keys in the canonical order. */
    private static final List<Field> CHECK_FIELDS = List.of(
            group("Core", leaf("Id"), leaf("Status"), leaf("Version")), leaf("Description"),
            leaf("Severity"), leaf("Sensitivity"), leaf("Executability"),
            group("ExecutabilityHint", leaf("Category"), leaf("Detail")),
            group("Scope", leaf("Classes"), leaf("Domains"),
                    group("Datasets", leaf("Include"), leaf("Exclude")), leaf("Use_Case"),
                    leaf("Data_Structures"), leaf("Subclasses"),
                    list("Scenarios", leaf("Domain"), leaf("Scenario"))),
            group("Requirements",
                    group("Variables", leaf("All"), leaf("Any"), leaf("None"), leaf("All_Or_None")),
                    leaf("Datasets"), leaf("Library"), leaf("Define"), leaf("Dictionary")),
            list("Match_Datasets", leaf("Name"), list("Keys", leaf("left"), leaf("right")),
                    leaf("Child"), leaf("keep_missings"), leaf("Join_Type"), leaf("Filter"),
                    leaf("Join_As_String"), leaf("Cardinality")),
            group("Grouping", leaf("Variables"), leaf("keep_missings")), leaf("Variable_Universe"),
            list("Bindings", leaf("name"), leaf("expression")),
            group("Check", level("REJECT"), level("ERROR"), level("WARNING"), level("INFO"),
                    leaf(CONDITION[0]), leaf(CONDITION[1]), leaf(CONDITION[2]), leaf(CONDITION[3])),
            group("Outcome", leaf("Message"), leaf("Output_Variables"), leaf("Message_Folded"),
                    leaf("Keep_Row_Findings")),
            list("Expansion", leaf("token"), leaf("over"), leaf("with"), leaf("pattern"),
                    leaf("known_domain_only")),
            leaf("wildcards"), leaf("wildcardExclude"), leaf("wildcardPairCatalogue"),
            leaf("skipIfLibraryDefined"), leaf("Source_Proposed"), leaf("Supp_Merge"),
            list("Supp_Keys", leaf("left"), leaf("right")), leaf("Source"),
            list("Standards", leaf("Organization"),
                    list("Standards", leaf("Name"), leaf("Version"), leaf("Scope"),
                            leaf("Substandard"),
                            list("References", leaf("Origin"), leaf("Version"),
                                    group("Rule_Identifier", leaf("Id"), leaf("Version")),
                                    leaf("Citations")))));

    private RuleTemplates()
    {
    }

    // ---- the template ------------------------------------------------------------------------


    /**
     * The check file of a new rule: the corpus's licence header
     * ({@link CorpusLicenseText#ruleFileHeader()}; none without a licence), then every field the
     * check schema declares with an empty value; {@code Core.Id} and, outside DRAFT,
     * {@code Standards[0].Organization} prefilled. The licence is the corpus's input, read from its
     * own {@code LICENSE} (PLAN-feature-rule-editor-packaging PK-C2): this jar carries no corpus's
     * licence text.
     *
     * @param aId
     *            the new rule's id
     * @param aLicense
     *            the licence of the corpus the rule is authored in; {@code null} when the corpus
     *            names none, and the file then opens with its first key
     * @return the check file's text
     * @throws IllegalArgumentException
     *             when {@link #idProblem} finds the id malformed
     */
    public static String general(String aId, @Nullable CorpusLicenseText aLicense)
    {
        String family = requireValid(aId);
        StringBuilder out = new StringBuilder(header(aLicense));
        render(out, CHECK_FIELDS, 0, null, "", Map.of("Core.Id", aId, "Standards.Organization",
                PUBLISHED.contains(family) ? family : ""));
        return out.toString();
    }


    /**
     * The docs sidecar of a new rule: the corpus's licence header as {@link #general} writes it,
     * {@code Core: <id>} and an empty {@code Citations} map (its entries live under free citation
     * keys, which the rule guide describes).
     *
     * @param aId
     *            the new rule's id
     * @param aLicense
     *            the licence of the corpus the rule is authored in; {@code null} for none
     * @return the docs sidecar's text
     * @throws IllegalArgumentException
     *             when {@link #idProblem} finds the id malformed
     */
    public static String generalDocs(String aId, @Nullable CorpusLicenseText aLicense)
    {
        requireValid(aId);
        return header(aLicense) + "Core: \"" + aId + "\"\nCitations:\n";
    }


    private static String header(@Nullable CorpusLicenseText aLicense)
    {
        return aLicense == null ? "" : aLicense.ruleFileHeader();
    }


    /**
     * What is wrong with a new rule's id, judged by its family's grammar; {@code null} when it is
     * well-formed. COREJ: {@code COREJ-(SDTM|SEND|CDASH|ADAM)-nnnn}, no suffix; DRAFT:
     * {@code DRAFT-nnnnnn}; CDISC, FDA and PMDA: a letter code, four digits, an optional {@code .n}
     * split and an optional sibling letter. Nothing is minted: whether the id is free is the
     * caller's to check.
     *
     * @param aId
     *            the id as typed
     * @return the problem, or {@code null}
     */
    public static @Nullable String idProblem(String aId)
    {
        Objects.requireNonNull(aId, "id");
        String family = RuleFamily.of(aId);
        if (!FAMILIES.contains(family) || !aId.startsWith(family + "-"))
        {
            return "a rule id starts with its family and a dash: one of " + FAMILIES;
        }
        boolean matches = switch (family)
        {
        case "COREJ" -> COREJ_ID.matcher(aId).matches();
        case "DRAFT" -> DRAFT_ID.matcher(aId).matches();
        default -> PUBLISHER_TAIL.matcher(aId.substring(family.length() + 1)).matches();
        };
        if (matches)
        {
            return null;
        }
        return switch (family)
        {
        case "COREJ" -> COREJ_SUFFIXED.matcher(aId).matches() ? "COREJ ids have no suffix"
                : "a COREJ id is COREJ-SDTM-, COREJ-SEND-, COREJ-CDASH- or COREJ-ADAM- and four digits";
        case "DRAFT" -> "a DRAFT id is DRAFT- and six digits";
        default -> "a " + family + " id is " + family
                + "- , a letter code and four digits, optionally .n and a sibling letter";
        };
    }


    /**
     * What looks off about a well-formed new id, as warnings — never a refusal, the publisher
     * grammars are loose by design (RV-P31 L5): a CDISC, FDA or PMDA id whose letter code is none
     * the family uses ({@link #FAMILY_CODES}), and an id that differs from an existing one of its
     * family only by dashes ({@code FDA-SD0002A} beside {@code FDA-SD0002-A},
     * {@code CDISC-SEND0001} beside {@code CDISC-SEND-0001}) — the same rule written another way,
     * which neither the exact-id check nor the named-id index can see. COREJ and DRAFT ids have one
     * shape each, so they get none.
     *
     * @param aId
     *            a well-formed id ({@link #idProblem} is {@code null})
     * @param aExisting
     *            the ids the family already has; the id itself among them is ignored
     * @return the warnings, in a fixed order, empty when nothing looks off
     * @throws IllegalArgumentException
     *             when {@link #idProblem} finds the id malformed
     */
    public static List<String> idWarnings(String aId, Collection<String> aExisting)
    {
        String family = requireValid(aId);
        List<String> codes = FAMILY_CODES.get(family);
        if (codes == null)
        {
            return List.of();
        }
        List<String> out = new ArrayList<>();
        String tail = aId.substring(family.length() + 1);
        Matcher code = LETTER_CODE.matcher(tail);
        if (code.lookingAt() && !codes.contains(code.group()))
        {
            out.add(family + " ids use the codes " + String.join(", ", codes) + "; " + code.group()
                    + " is none of them.");
        }
        String undashed = aId.replace("-", "");
        aExisting.stream()
                .filter(e -> !e.equals(aId) && e.startsWith(family + "-")
                        && e.replace("-", "").equals(undashed))
                .sorted().findFirst().ifPresent(e -> out.add(aId + " differs from the existing " + e
                        + " only by dashes: it may be the same rule written another way."));
        return out;
    }


    private static String requireValid(String aId)
    {
        String problem = idProblem(aId);
        if (problem != null)
        {
            throw new IllegalArgumentException(aId + ": " + problem);
        }
        return RuleFamily.of(aId);
    }

    // ---- the strip ---------------------------------------------------------------------------

    /**
     * A stripped text and how many empty fields it lost.
     *
     * @param text
     *            the text without its empty fields
     * @param removed
     *            the empty fields removed: keys and list items whose value was empty
     */
    public record Stripped(String text, int removed)
    {
    }

    /**
     * {@link #strip}'s text.
     *
     * @param aText
     *            a rule file's text
     * @return the text without its empty fields
     */
    public static String stripEmpty(String aText)
    {
        return strip(aText).text();
    }


    /**
     * Removes every field whose value is still empty — a key with no value, {@code ~},
     * {@code null}, {@code []} or {@code {}}, a list item likewise, and every mapping or list left
     * empty by that, recursively — keeping every comment, the licence header among them, and the
     * layout of everything else, line by line. The line edit is checked against the same strip on
     * the parsed tree; a layout it does not follow (flow collections, an anchor, …) is written anew
     * from the stripped tree instead, so the result is always the stripped data, after the text's
     * leading comment lines (the licence header, whichever licence it names). A text that does not
     * parse as a YAML mapping has no fields to remove and comes back unchanged (the analysis
     * reports why).
     *
     * @param aText
     *            a rule file's text
     * @return the text without its empty fields and the count of fields removed
     */
    public static Stripped strip(String aText)
    {
        Objects.requireNonNull(aText, "text");
        JsonNode tree;
        try
        {
            tree = AuthoredRuleAssembler.readYamlTree(aText);
        }
        catch (JsonProcessingException e)
        {
            return new Stripped(aText, 0);
        }
        if (!(tree instanceof ObjectNode root))
        {
            return new Stripped(aText, 0);
        }
        int[] removed = new int[1];
        ObjectNode expected = root.deepCopy();
        stripTree(expected, removed);
        if (removed[0] == 0)
        {
            return new Stripped(aText, 0);
        }
        String edited = stripLines(aText);
        if (edited != null && sameData(edited, expected))
        {
            return new Stripped(edited, removed[0]);
        }
        String header = leadingComments(aText);
        try
        {
            String body = expected.isEmpty() ? "" : YAML_WRITE.writeValueAsString(expected);
            return new Stripped(header + body.stripTrailing() + (body.isEmpty() ? "" : "\n"),
                    removed[0]);
        }
        catch (JsonProcessingException e)
        {
            // an ObjectNode parsed from YAML always writes back
            throw new IllegalStateException("could not write the stripped rule", e);
        }
    }


    /** The text's leading lines that open with {@code #}, each with its line end. */
    private static String leadingComments(String aText)
    {
        int end = 0;
        while (end < aText.length() && aText.charAt(end) == '#')
        {
            int nl = aText.indexOf('\n', end);
            end = nl < 0 ? aText.length() : nl + 1;
        }
        return aText.substring(0, end);
    }


    private static boolean sameData(String aEdited, JsonNode aExpected)
    {
        try
        {
            JsonNode back = AuthoredRuleAssembler.readYamlTree(aEdited);
            return aExpected.isEmpty() ? back.isMissingNode() || back.isEmpty()
                    : aExpected.equals(back);
        }
        catch (JsonProcessingException e)
        {
            return false;
        }
    }


    /** Strips {@code aNode} in place; true when it is left empty. */
    private static boolean stripTree(JsonNode aNode, int[] aRemoved)
    {
        if (aNode instanceof ObjectNode object)
        {
            List<String> gone = new ArrayList<>();
            for (Map.Entry<String, JsonNode> field : object.properties())
            {
                if (emptied(field.getValue(), aRemoved))
                {
                    gone.add(field.getKey());
                }
            }
            object.remove(gone);
            return object.isEmpty();
        }
        if (aNode instanceof ArrayNode array)
        {
            for (int i = array.size() - 1; i >= 0; i--)
            {
                if (emptied(array.get(i), aRemoved))
                {
                    array.remove(i);
                }
            }
            return array.isEmpty();
        }
        return false;
    }


    private static boolean emptied(JsonNode aValue, int[] aRemoved)
    {
        if (aValue.isNull() || (aValue.isContainerNode() && aValue.isEmpty()))
        {
            aRemoved[0]++;
            return true;
        }
        return aValue.isContainerNode() && stripTree(aValue, aRemoved);
    }

    // ---- the line edit
    // ---------------------------------------------------------------------------

    /** One block entry: a mapping key or a sequence item, the lines it spans and its children. */
    private static final class Entry
    {

        final int start;

        /** The column of the key, or of the dash. */
        final int column;

        final boolean item;

        /** Whether the inline value (or a block scalar it opens) is a value. */
        final boolean valued;

        final List<Entry> children = new ArrayList<>();

        int end;

        Entry(int aStart, int aColumn, boolean aItem, boolean aValued)
        {
            start = aStart;
            column = aColumn;
            item = aItem;
            valued = aValued;
        }


        boolean empty()
        {
            if (valued)
            {
                return false;
            }
            for (Entry c : children)
            {
                if (!c.empty())
                {
                    return false;
                }
            }
            return true;
        }
    }


    /** The parse state of the line edit: the lines and the cursor. */
    private static final class Lines
    {

        final String[] text;

        int next;

        Lines(String[] aText)
        {
            text = aText;
        }
    }

    /**
     * The line edit of {@link #strip}: null when the text's layout is not the plain block style it
     * follows. Its result is checked against the tree strip by the caller.
     */
    private static @Nullable String stripLines(String aText)
    {
        String[] text = aText.split("\n", -1);
        Lines lines = new Lines(text);
        skipTrivia(lines);
        int bodyStart = lines.next;
        List<Entry> top = new ArrayList<>();
        try
        {
            while (true)
            {
                skipTrivia(lines);
                if (lines.next >= text.length)
                {
                    break;
                }
                Entry e = entry(lines, 0);
                if (e == null || e.item)
                {
                    return null;
                }
                top.add(e);
            }
        }
        catch (IllegalStateException e)
        {
            return null;
        }
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < bodyStart; i++)
        {
            out.append(text[i]).append('\n');
        }
        for (Entry e : top)
        {
            if (!emit(out, text, e, null))
            {
                return null;
            }
        }
        // the split keeps the text's last line end as a trailing empty element
        String result = out.toString();
        return aText.endsWith("\n") || result.isEmpty() ? result
                : result.substring(0, result.length() - 1);
    }


    private static void skipTrivia(Lines aLines)
    {
        while (aLines.next < aLines.text.length && trivia(aLines.text[aLines.next]))
        {
            aLines.next++;
        }
    }


    private static boolean trivia(String aLine)
    {
        String s = aLine.strip();
        return s.isEmpty() || s.startsWith("#");
    }


    private static int indent(String aLine)
    {
        int i = 0;
        while (i < aLine.length() && aLine.charAt(i) == ' ')
        {
            i++;
        }
        return i;
    }


    /**
     * The entry starting at the cursor, which must sit at {@code aColumn} exactly; its children
     * read recursively. Throws {@link IllegalStateException} on a layout outside the plain block
     * style (the caller answers null).
     */
    private static @Nullable Entry entry(Lines aLines, int aColumn)
    {
        String line = aLines.text[aLines.next];
        if (indent(line) != aColumn)
        {
            throw new IllegalStateException("unexpected indentation");
        }
        int start = aLines.next;
        Matcher item = ITEM_LINE.matcher(line);
        if (item.matches())
        {
            String rest = item.group(2) == null ? "" : item.group(2);
            int content = line.length() - rest.length();
            Entry e = new Entry(start, aColumn, true, false);
            aLines.next++;
            if (!rest.isEmpty() && KEY_LINE.matcher(rest).matches())
            {
                // the item is a mapping whose first key sits on the dash line
                e.children.add(inlineKey(aLines, start, content, rest));
                readChildren(aLines, e, content, false);
            }
            else if (EMPTY_VALUE.matcher(rest).matches())
            {
                readNested(aLines, e, aColumn);
            }
            else
            {
                Entry scalar = new Entry(start, aColumn, true, true);
                skipContent(aLines, aColumn);
                scalar.end = aLines.next;
                return scalar;
            }
            e.end = aLines.next;
            return e;
        }
        Matcher key = KEY_LINE.matcher(line);
        if (!key.matches())
        {
            throw new IllegalStateException("not a block entry");
        }
        aLines.next++;
        return keyEntry(aLines, start, aColumn, key.group(3) == null ? "" : key.group(3));
    }


    private static Entry inlineKey(Lines aLines, int aStart, int aColumn, String aRest)
    {
        Matcher key = KEY_LINE.matcher(aRest);
        if (!key.matches())
        {
            throw new IllegalStateException("not a key");
        }
        return keyEntry(aLines, aStart, aColumn, key.group(3) == null ? "" : key.group(3));
    }


    private static Entry keyEntry(Lines aLines, int aStart, int aColumn, String aRest)
    {
        if (!EMPTY_VALUE.matcher(aRest).matches())
        {
            Entry e = new Entry(aStart, aColumn, false, true);
            skipContent(aLines, aColumn);
            e.end = aLines.next;
            return e;
        }
        Entry e = new Entry(aStart, aColumn, false, false);
        if (aRest.isEmpty() || aRest.startsWith("#"))
        {
            readNested(aLines, e, aColumn);
        }
        else
        {
            // an explicit ~ / null / [] / {}: nothing can be nested under it
            skipContent(aLines, aColumn);
            if (aLines.next > aStart + 1 && !blankUpTo(aLines, aStart + 1))
            {
                throw new IllegalStateException("content under an explicit empty value");
            }
        }
        e.end = aLines.next;
        return e;
    }


    private static boolean blankUpTo(Lines aLines, int aFrom)
    {
        for (int i = aFrom; i < aLines.next; i++)
        {
            if (!trivia(aLines.text[i]))
            {
                return false;
            }
        }
        return true;
    }


    /**
     * The value of an entry with no inline value: a nested block mapping (deeper), a sequence
     * (deeper, or at the key's own column for a key), or nothing.
     */
    private static void readNested(Lines aLines, Entry aEntry, int aColumn)
    {
        int probe = aLines.next;
        while (probe < aLines.text.length && trivia(aLines.text[probe]))
        {
            probe++;
        }
        if (probe >= aLines.text.length)
        {
            aLines.next = probe;
            return;
        }
        String line = aLines.text[probe];
        int col = indent(line);
        boolean dash = ITEM_LINE.matcher(line).matches();
        if (col > aColumn || (!aEntry.item && col == aColumn && dash))
        {
            aLines.next = probe;
            readChildren(aLines, aEntry, col, true);
        }
    }


    /**
     * Reads the entries at exactly {@code aColumn} into {@code aParent}, until one is shallower.
     */
    private static void readChildren(Lines aLines, Entry aParent, int aColumn, boolean aFirst)
    {
        boolean first = aFirst;
        while (true)
        {
            int probe = aLines.next;
            while (probe < aLines.text.length && trivia(aLines.text[probe]))
            {
                probe++;
            }
            if (probe >= aLines.text.length)
            {
                aLines.next = probe;
                return;
            }
            String line = aLines.text[probe];
            int col = indent(line);
            if (col < aColumn || (col == aColumn && !first && sequenceEnds(aParent, line)))
            {
                return;
            }
            if (col > aColumn)
            {
                throw new IllegalStateException("unexpected indentation");
            }
            aLines.next = probe;
            Entry child = entry(aLines, aColumn);
            if (child == null)
            {
                throw new IllegalStateException("no entry");
            }
            aParent.children.add(child);
            first = false;
        }
    }


    /**
     * Whether a line at the children's column ends them: an indentless sequence under a key ends at
     * the first non-dash line (the key's next sibling), a mapping at the first dash line.
     */
    private static boolean sequenceEnds(Entry aParent, String aLine)
    {
        boolean dash = ITEM_LINE.matcher(aLine).matches();
        boolean sequence = !aParent.children.isEmpty()
                && aParent.children.get(aParent.children.size() - 1).item;
        return sequence != dash;
    }


    /** Skips the content lines of a valued entry: everything deeper than its column. */
    private static void skipContent(Lines aLines, int aColumn)
    {
        int probe = aLines.next;
        int last = aLines.next;
        while (probe < aLines.text.length)
        {
            String line = aLines.text[probe];
            if (line.isBlank())
            {
                probe++;
                continue;
            }
            if (indent(line) <= aColumn)
            {
                break;
            }
            probe++;
            last = probe;
        }
        aLines.next = last;
    }


    /**
     * Writes {@code aEntry} unless it is empty. {@code aDash} is the column of an item's dash still
     * owed to this entry's first line (its item's first key was removed), else null.
     *
     * @return false when the layout cannot carry the dash over
     */
    private static boolean emit(StringBuilder aOut, String[] aText, Entry aEntry,
            @Nullable Integer aDash)
    {
        if (aEntry.empty())
        {
            return true;
        }
        if (aEntry.valued)
        {
            for (int i = aEntry.start; i < aEntry.end; i++)
            {
                appendLine(aOut, aText[i], i == aEntry.start ? aDash : null);
            }
            return aDash == null || aEntry.column >= aDash + 2;
        }
        if (aEntry.item)
        {
            Integer owed = aEntry.column;
            boolean firstInline = !aEntry.children.isEmpty()
                    && aEntry.children.get(0).start == aEntry.start;
            if (!firstInline)
            {
                // "-" alone on its line, the content nested below: keep the dash line
                appendLine(aOut, aText[aEntry.start], aDash);
                owed = null;
            }
            for (Entry c : aEntry.children)
            {
                if (c.empty())
                {
                    continue;
                }
                if (!emit(aOut, aText, c, owed))
                {
                    return false;
                }
                owed = null;
            }
            return true;
        }
        // a key with nested children: its own line, the trivia before its first child, the rest
        appendLine(aOut, aText[aEntry.start], aDash);
        if (aDash != null && aEntry.column < aDash + 2)
        {
            return false;
        }
        for (Entry c : aEntry.children)
        {
            if (!emit(aOut, aText, c, null))
            {
                return false;
            }
        }
        return true;
    }


    private static void appendLine(StringBuilder aOut, String aLine, @Nullable Integer aDash)
    {
        if (aDash == null)
        {
            aOut.append(aLine).append('\n');
            return;
        }
        int d = aDash;
        if (aLine.length() < d + 2 || !aLine.substring(d, d + 2).isBlank())
        {
            // the caller's column check rejects this layout; keep the line as it is
            aOut.append(aLine).append('\n');
            return;
        }
        aOut.append(aLine, 0, d).append("- ").append(aLine, d + 2, aLine.length()).append('\n');
    }

    // ---- rendering -----------------------------------------------------------------------------

    /** A field of the template: a leaf, a mapping, or a one-element list of a mapping. */
    private record Field(String name, boolean list, List<Field> children)
    {
    }

    private static Field leaf(String aName)
    {
        return new Field(aName, false, List.of());
    }


    private static Field group(String aName, Field... aChildren)
    {
        return new Field(aName, false, List.of(aChildren));
    }


    private static Field list(String aName, Field... aChildren)
    {
        return new Field(aName, true, List.of(aChildren));
    }


    /** A level of a level-keyed {@code Check}: one condition's keys and its own Message. */
    private static Field level(String aName)
    {
        return group(aName, leaf(CONDITION[0]), leaf(CONDITION[1]), leaf(CONDITION[2]),
                leaf(CONDITION[3]), leaf("Message"));
    }


    /**
     * Renders {@code aFields} in the corpus's block style (two-space indentation, sequences at
     * their key's column). {@code aFirst} replaces the indentation of the first line (a list item's
     * dash); {@code aPath} is the dotted path of the parent, list levels unmarked.
     */
    private static void render(StringBuilder aOut, List<Field> aFields, int aIndent,
            @Nullable String aFirst, String aPath, Map<String, String> aValues)
    {
        String pad = " ".repeat(aIndent);
        boolean first = true;
        for (Field f : aFields)
        {
            aOut.append(first && aFirst != null ? aFirst : pad).append(f.name()).append(':');
            first = false;
            String path = aPath.isEmpty() ? f.name() : aPath + "." + f.name();
            if (f.children().isEmpty())
            {
                String value = aValues.get(path);
                if (value != null && !value.isEmpty())
                {
                    aOut.append(" \"").append(value).append('"');
                }
                aOut.append('\n');
            }
            else if (f.list())
            {
                aOut.append('\n');
                render(aOut, f.children(), aIndent + 2, pad + "- ", path, aValues);
            }
            else
            {
                aOut.append('\n');
                render(aOut, f.children(), aIndent + 2, null, path, aValues);
            }
        }
    }
}
