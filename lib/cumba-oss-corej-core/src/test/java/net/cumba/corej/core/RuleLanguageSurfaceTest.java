package net.cumba.corej.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The language-surface golden ({@code PLAN-rule-authoring-api} §3.2): {@code language-surface.txt}
 * must carry {@link RuleLanguage#LEVEL} in its header <b>and</b> the live
 * {@link RuleLanguage#surface()} in its body, and the level must be the one the release binding
 * demands.
 *
 * <h2>Why an equality on the level alone is the wrong guard</h2>
 *
 * <p>
 * It catches bumping one side only; the likely failure is a developer adding a function or a bound
 * key and bumping <em>neither</em> side. So the level is tied to the measured surface: a surface
 * change makes the body comparison red.
 * </p>
 *
 * <h2>The level is bound to releases (owner, 2026-10-26)</h2>
 *
 * <p>
 * The first surface change after a released level N raises the level to N + 1, and it stays there
 * until the next release. {@code language-surface-released.txt} holds the surface of the last
 * release under the header {@link RuleLanguage#RELEASED_LEVEL}; {@link #requiredLevel} derives the
 * one level the live surface allows — {@code RELEASED_LEVEL} while it equals the released one,
 * {@code RELEASED_LEVEL + 1} once it differs — and both the guard and the regenerator
 * ({@code -Dcorej.languageSurface.regenerate=true}) hold {@code LEVEL} to it. A surface change at
 * the released level is red, and so is a second raise inside one release cycle; a further change
 * inside the cycle regenerates at the same level.
 * </p>
 */
class RuleLanguageSurfaceTest
{

    static final String REGENERATE_PROPERTY = "corej.languageSurface.regenerate";

    private static Path golden()
    {
        return resource("language-surface.txt");
    }


    private static Path releasedGolden()
    {
        return resource("language-surface-released.txt");
    }


    private static Path resource(String aName)
    {
        return Path.of(System.getProperty("projectBasedir"), "src", "test", "resources", aName);
    }


    @Test
    void theGoldenCarriesTheDeclaredLevelAndTheLiveSurface() throws IOException
    {
        Path file = golden();
        String live = RuleLanguage.goldenText();
        String released = readReleased();
        if (Boolean.getBoolean(REGENERATE_PROPERTY))
        {
            regenerate(file, live, RuleLanguage.LEVEL, released);
        }
        assertTrue(Files.isRegularFile(file),
                file + " is missing — run with -D" + REGENERATE_PROPERTY + "=true to write it");
        String committed = Files.readString(file, StandardCharsets.UTF_8);
        assertEquals(RuleLanguage.LEVEL, RuleLanguage.headerLevel(committed),
                "RuleLanguage.LEVEL and the golden's header disagree — regenerate with -D"
                        + REGENERATE_PROPERTY + "=true");
        assertEquals(committed, live,
                "the rule-language surface changed (a function, a parameter,"
                        + " a bound key or an authored enum value): regenerate with -D"
                        + REGENERATE_PROPERTY + "=true (it says whether RuleLanguage.LEVEL and"
                        + " rules-src/LANGUAGE-LEVEL must be raised)");
    }


    /**
     * The release binding: {@code LEVEL} is {@code RELEASED_LEVEL} while the live surface equals
     * the released one and {@code RELEASED_LEVEL + 1} once it differs.
     */
    @Test
    void theLevelIsTheOneTheReleaseBindingDemands() throws IOException
    {
        String released = readReleased();
        assertEquals(RuleLanguage.RELEASED_LEVEL, RuleLanguage.headerLevel(released),
                "language-surface-released.txt and RuleLanguage.RELEASED_LEVEL disagree — only a"
                        + " release commit changes them, and it changes both");
        String verdict = levelVerdict(RuleLanguage.LEVEL, released, RuleLanguage.goldenText());
        assertNull(verdict, verdict);
    }


    private static String readReleased() throws IOException
    {
        Path released = releasedGolden();
        assertTrue(Files.isRegularFile(released), released + " is missing — it holds the surface"
                + " of the last release (header LEVEL=" + RuleLanguage.RELEASED_LEVEL + ")");
        return Files.readString(released, StandardCharsets.UTF_8);
    }


    /**
     * The one level the live surface allows: the released golden's level while the bodies agree,
     * one above it once they differ.
     */
    static int requiredLevel(String aReleasedGolden, String aLiveGolden)
    {
        int released = RuleLanguage.headerLevel(aReleasedGolden);
        return body(aReleasedGolden).equals(body(aLiveGolden)) ? released : released + 1;
    }


    /**
     * Why {@code aLevel} breaks the release binding, or {@code null} when it holds.
     */
    static String levelVerdict(int aLevel, String aReleasedGolden, String aLiveGolden)
    {
        int released = RuleLanguage.headerLevel(aReleasedGolden);
        int required = requiredLevel(aReleasedGolden, aLiveGolden);
        if (aLevel == required)
        {
            return null;
        }
        if (required == released)
        {
            return "the rule-language surface equals the one released at level " + released
                    + ", so RuleLanguage.LEVEL must stay " + released + ", not " + aLevel;
        }
        if (aLevel == released)
        {
            return "the rule-language surface changed since the release of level " + released
                    + ": raise RuleLanguage.LEVEL and rules-src/LANGUAGE-LEVEL to " + required;
        }
        return "the level is bound to releases — one raise per release cycle: the surface changed"
                + " since the release of level " + released + ", so RuleLanguage.LEVEL must be "
                + required + ", not " + aLevel;
    }


    /**
     * The refusing regenerator: it writes the golden only when {@code aLevel} is the level the
     * release binding demands for the live surface.
     */
    static void regenerate(Path aFile, String aLive, int aLevel, String aReleasedGolden)
        throws IOException
    {
        String verdict = levelVerdict(aLevel, aReleasedGolden, aLive);
        if (verdict != null)
        {
            throw new IllegalStateException("refusing to regenerate " + aFile + ": " + verdict);
        }
        Files.createDirectories(aFile.getParent());
        Files.writeString(aFile, aLive, StandardCharsets.UTF_8);
    }


    static String body(String aGolden)
    {
        int eol = aGolden.indexOf('\n');
        return eol < 0 ? "" : aGolden.substring(eol + 1);
    }


    @Test
    void theSurfaceListsFunctionsKeysAndEnums()
    {
        String surface = RuleLanguage.surface();
        assertTrue(surface.startsWith("functions:\n"));
        assertTrue(surface.contains("\nkeys:\n"));
        assertTrue(surface.contains("\nenums:\n"));
        assertTrue(surface.contains("\nRULE: "), "the BoundRuleKeys.RULE roster is listed");
        assertTrue(surface.contains("\nvar_exists("), "a registered function is listed");
        assertTrue(surface.contains("\nSensitivity: "), "an authored enum is listed");
        assertEquals(surface, RuleLanguage.surface(), "deterministic");
    }


    /**
     * {@code PLAN-engine-language-runbook} §6.0 (unit G): the surface lists every language element
     * the waves change, not only the registered functions — the metadata accessors with their
     * levels and result types, the operators / keywords / literal forms, the built-in operands, the
     * retired call names, the static (literal-only) parameters with their vocabularies, the
     * enumerated parameter values and the keyed result types.
     */
    @Test
    void theSurfaceListsTheWidenedSections()
    {
        String surface = RuleLanguage.surface();
        assertTrue(surface.contains("\naccessors:\n"), surface);
        assertTrue(surface.contains(
                "\nds_name scope=dataset levels=DATA,DEFINE,LIBRARY result=string default=DATA\n"),
                surface);
        assertTrue(surface.contains(
                "\nvar_label scope=variable levels=DATA,DEFINE,LIBRARY result=string default=DATA kwargs=dataset\n"),
                surface);
        assertTrue(surface.contains(
                "\nlabel_template scope=variable levels=LIBRARY result=string kwargs=stem\n"),
                surface);
        assertTrue(surface.contains(
                "\nvar_codelist_coded_codes scope=variable levels=DEFINE,LIBRARY result=list<string>\n"),
                surface);
        assertTrue(surface.contains("\nvar_length scope=variable levels=DATA,DEFINE,LIBRARY"
                + " result=number default=DATA kwargs=dataset\n"), surface);
        assertTrue(surface.contains("\noperators: "), surface);
        assertTrue(surface.contains(" =~ "), "the regex-match operator is listed");
        assertTrue(surface.contains(" !~ "), "the regex-non-match operator is listed");
        // runbook W1b KW (owner O21): the keywords are read in any letter case
        assertTrue(surface.contains("\nkeywords: and,false,in,not,or,true (any letter case)\n"),
                surface);
        // runbook W1b VA: the value-addressed readers and the qualifiers flag
        // T2 fold (review L1-M2): a declared row reader - its count is per pointer row;
        // G-303 (PLAN-corej-landing-engine-gaps): the optional target-side filter
        assertTrue(surface.contains("\nreferenced_record_count(dataset:unknown@name,"
                + " value:unknown, key_variable:unknown, keys:list<column-reference>?,"
                + " filter:unknown?) kind=value perRow\n"), surface);
        assertTrue(surface.contains("\nreferenced_dataset_variables(name:column-reference,"
                + " qualifiers:boolean?) kind=value\n"), surface);
        // W1a fold (R5 review A-L1): the plan-build parameters, literal by construction
        assertTrue(surface.contains("\nrecord_count.keep_missings: literal boolean plan-build\n"),
                surface);
        assertTrue(surface.contains(
                "\ncolumn_series_metadata.min_length: literal non-negative-integer plan-build\n"),
                surface);
        assertTrue(surface.contains("\nliteral-forms: "), surface);
        assertTrue(surface.contains(" &NAME& "), "the expansion token form is listed");
        assertTrue(surface.contains("\noperands:\n"), surface);
        assertTrue(surface.contains("\nlibrary_variable_label_template\n"),
                "every BuiltinRegistry operand is listed");
        assertTrue(surface.contains("\ndataset_name\n"), surface);
        // PLAN-language-retirements: every retired name with its full hint, and the retired
        // parameter spellings
        assertTrue(surface.contains(
                "\nupcase -> renamed to upper (same semantics) \u2014 write" + " upper(\u2026)\n"),
                surface);
        assertTrue(surface.contains("\nvar_is_null -> renamed to var_is_empty (same semantics)"
                + " \u2014 write var_is_empty(\u2026)\n"), surface);
        assertTrue(surface.contains("\nretired-parameters:\ncontains_all keys= -> "), surface);
        // runbook W4 MA6: the retired metadata aliases with their accessor spellings
        assertTrue(surface.contains("\nretired-operands:\ndataset_class -> ds_class()\n"), surface);
        assertTrue(surface.contains("\ndefine_variable_codelist_coded_codes"
                + " -> var_codelist_coded_codes(\"DEFINE\")\n"), surface);
        assertTrue(
                surface.contains(
                        "\nlibrary_variable_label_template -> label_template(\"LIBRARY\")\n"),
                surface);
        assertTrue(surface.contains("\nstatic-parameters:\n"), surface);
        assertTrue(surface.contains(
                "\ncodelist_terms.returntype: literal {code,extensible,pref_term,synonym,value}\n"),
                surface);
        assertTrue(surface.contains("\nrow_max.name_pattern: literal\n"), surface);
        assertTrue(surface.contains("\ncolumn_series_metadata.name: literal\n"), surface);
        assertTrue(
                surface.contains(
                        "\nvalid_external_dictionary_code.dictionary_term_type: literal\n"),
                surface);
        // W1a BS1 widened these to dataset-level expressions: no literal line any more
        assertFalse(surface.contains("extract_metadata.name:"), surface);
        assertFalse(surface.contains("codelist_terms.codelists:"), surface);
        assertFalse(surface.contains(".case_sensitive:"), surface);
        assertTrue(surface.contains("\nparameter-values:\n"), surface);
        assertTrue(surface.contains("\nread_value.mode: FIRST,MAX,MIN,ONLY\n"), surface);
        assertTrue(surface.contains("\nmax_date.missing_values: indeterminate,skip\n"), surface);
        assertTrue(surface.contains("\nhas_next_corresponding_record.relation: "), surface);
        assertTrue(surface.contains("\nmetadata-level: DATA,DEFINE,LIBRARY\n"), surface);
        assertTrue(surface.contains("\nkeyed-results:\n"), surface);
        assertTrue(surface.contains("\nextract_metadata: dataset_label:string,"), surface);
        assertTrue(surface.contains("encoding_source:string"), surface);
        assertTrue(surface.contains("\ncross_dataset_variable_metadata: data_type:string,"
                + "data_type_values:list<string>,format:string,label:string,"
                + "label_values:list<string>,length:number\n"), surface);
        // functions stay first: the authoring tools read the listing from the top
        assertTrue(surface.indexOf("\naccessors:\n") > surface.indexOf("functions:\n"));
        assertTrue(surface.indexOf("\nkeys:\n") > surface.indexOf("\nkeyed-results:\n"));
    }


    /** T2 fold (review L4-LOW-1): the sort-key descriptor surface has its own section. */
    @Test
    void theSurfaceListsTheSortKeyDescriptors()
    {
        String surface = RuleLanguage.surface();
        assertTrue(surface.contains("\nsort-keys:\n"), surface);
        assertTrue(surface.contains("\ndescriptors: asc(column, nulls=?),desc(column, nulls=?)\n"),
                surface);
        assertTrue(surface.contains("\nbare-column: asc\n"), surface);
        assertTrue(surface.contains("\nnulls: first,last (static string literal; default first)\n"),
                surface);
        assertTrue(
                surface.contains("\nkeyword-only: empty_within_except_last_row,"
                        + "has_next_corresponding_record,is_last_in_group,is_sorted_by\n"),
                surface);
        assertTrue(
                surface.contains("\nsingle-key: empty_within_except_last_row,"
                        + "has_next_corresponding_record,is_last_in_group (one ascending key)\n"),
                surface);
    }


    /**
     * The release binding, case by case, on planted goldens (released at level 6): a change at the
     * released level and a second raise are refused, a raise without a change too; a further change
     * inside the cycle regenerates at the same level.
     */
    @Test
    void theRegeneratorHoldsTheLevelToTheReleaseBinding(@TempDir Path aDir) throws IOException
    {
        Path file = aDir.resolve("language-surface.txt");
        String released = "LEVEL=6\nfunctions:\nreleased(x:string) kind=value\n";
        String changed = "LEVEL=7\nfunctions:\nreleased(x:string) kind=value\n"
                + "planted(x:string) kind=value\n";
        assertEquals(6, requiredLevel(released, "LEVEL=6\n" + body(released)));
        assertEquals(7, requiredLevel(released, changed));
        // a surface change at the released level: red
        IllegalStateException atReleased = assertThrows(IllegalStateException.class,
                () -> regenerate(file, "LEVEL=6\n" + body(changed), 6, released));
        assertTrue(atReleased.getMessage()
                .contains("changed since the release of level 6: raise RuleLanguage.LEVEL and"
                        + " rules-src/LANGUAGE-LEVEL to 7"),
                atReleased.getMessage());
        assertFalse(Files.exists(file), "a refused regeneration writes nothing");
        // a second raise past RELEASED_LEVEL + 1: red
        IllegalStateException secondRaise = assertThrows(IllegalStateException.class,
                () -> regenerate(file, "LEVEL=8\n" + body(changed), 8, released));
        assertTrue(secondRaise.getMessage().contains(
                "one raise per release cycle: the surface changed since the release of level 6,"
                        + " so RuleLanguage.LEVEL must be 7, not 8"),
                secondRaise.getMessage());
        // a raise without a change: red
        IllegalStateException raiseAlone = assertThrows(IllegalStateException.class,
                () -> regenerate(file, "LEVEL=7\n" + body(released), 7, released));
        assertTrue(raiseAlone.getMessage().contains(
                "equals the one released at level 6, so RuleLanguage.LEVEL must stay 6, not 7"),
                raiseAlone.getMessage());
        // the first change raises to 7 ...
        regenerate(file, changed, 7, released);
        assertEquals(changed, Files.readString(file, StandardCharsets.UTF_8));
        // ... and a further change inside the cycle regenerates at the same level
        String changedAgain = changed + "planted_too(x:string) kind=value\n";
        regenerate(file, changedAgain, 7, released);
        assertEquals(changedAgain, Files.readString(file, StandardCharsets.UTF_8));
        // an unchanged surface at the released level needs no raise
        regenerate(file, released, 6, released);
        assertEquals(released, Files.readString(file, StandardCharsets.UTF_8));
    }


    @Test
    void theHeaderParserRejectsAFileWithoutALevel()
    {
        assertThrows(IllegalArgumentException.class,
                () -> RuleLanguage.headerLevel("functions:\n"));
        assertEquals(3, RuleLanguage.headerLevel("LEVEL=3\nfunctions:\n"));
    }


    /**
     * The header is the FIRST line: a file that opens with an empty line has no level, even when
     * the level line follows it (Pack CJ-2 W7, the end-of-line index at position 0).
     */
    @Test
    void anEmptyFirstLineIsNoHeaderEvenBeforeALevelLine()
    {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> RuleLanguage.headerLevel("\nLEVEL=3\nfunctions:\n"));
        assertEquals("language-surface golden does not start with LEVEL=<n>: ''", e.getMessage());
        assertEquals(3, RuleLanguage.headerLevel("LEVEL=3"), "a header without a line end");
    }
}
