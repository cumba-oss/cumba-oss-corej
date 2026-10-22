package net.cumba.corej.define.conformance.library;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.ByteArrayInputStream;
import java.util.List;
import java.util.Optional;
import net.cumba.cdisc.define.DefineDomIo;
import net.cumba.corej.define.conformance.eval.DocumentContext;
import net.cumba.corej.define.conformance.eval.RuleEvaluator;
import net.cumba.corej.define.conformance.rule.ConformanceRule;
import net.cumba.corej.define.conformance.rule.RuleRepository;
import net.cumba.corej.define.conformance.tree.ElementNode;
import net.cumba.corej.define.conformance.tree.ElementNodeBuilder;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/**
 * The library-backed kinds' input guards, each faced with a library that WOULD answer: a blank
 * dataset name, variable name, standard name or version, Domain, CodedValue or English text is
 * absent, never looked up; a value-level ItemRef is never a dataset binding; a CodeList without a
 * Name is reported by its OID; and a hand-built rule that skips the {@code Requires: library} gate
 * fails loudly rather than evaluating against no library.
 *
 * <p>
 * ⚠ The answering fakes pin the EVALUATOR side of the provider SPI ("a blank key is never looked
 * up"), not what any shipped provider answers: no shipped provider is known to answer a blank key.
 * </p>
 */
class LibraryBlankAndReachEdgesTest
{

    /**
     * A test library: {@code aAnswer} gets the question ({@code datasetLabel},
     * {@code variableLabel}, {@code codelist}, {@code qualifierLabel}) and its arguments in the
     * interface's order; {@code aPublished} answers {@code publishedStandardVersions}.
     */
    private static LibraryProvider library(
            java.util.function.BiFunction<String, List<String>, Optional<String>> aAnswer,
            java.util.function.Function<String, List<String>> aPublished)
    {
        return new LibraryProvider()
        {

            @Override
            public Optional<String> datasetLabel(String aStandardName, String aStandardVersion,
                    String aDatasetName)
            {
                return aAnswer.apply("datasetLabel",
                        List.of(aStandardName, aStandardVersion, aDatasetName));
            }


            @Override
            public Optional<String> variableLabel(String aStandardName, String aStandardVersion,
                    String aDatasetName, String aVariableName)
            {
                return aAnswer.apply("variableLabel",
                        List.of(aStandardName, aStandardVersion, aDatasetName, aVariableName));
            }


            @Override
            public Optional<String> variableCodelistCCode(String aStandardName,
                    String aStandardVersion, String aDatasetName, String aVariableName)
            {
                return aAnswer.apply("codelist",
                        List.of(aStandardName, aStandardVersion, aDatasetName, aVariableName));
            }


            @Override
            public Optional<String> qualifierVariableLabel(String aStandardName,
                    String aStandardVersion, String aFragment)
            {
                return aAnswer.apply("qualifierLabel",
                        List.of(aStandardName, aStandardVersion, aFragment));
            }


            @Override
            public List<String> publishedStandardVersions(String aStandardName)
            {
                return aPublished.apply(aStandardName);
            }
        };
    }


    /** A library answering {@code aValue} to every {@code aQuestion}, and nothing else. */
    private static LibraryProvider answering(String aQuestion, String aValue)
    {
        return library((q, _) -> q.equals(aQuestion) ? Optional.of(aValue) : Optional.empty(),
                _ -> List.of());
    }


    private static DocumentContext context(String aBody, @Nullable LibraryProvider aLibrary)
    {
        String xml = """
                <ODM xmlns="http://www.cdisc.org/ns/odm/v1.3"
                     xmlns:def="http://www.cdisc.org/ns/def/v2.1">
                  <Study OID="ST.1">
                    <MetaDataVersion OID="MDV.1" Name="MDV">
                """ + aBody + """
                    </MetaDataVersion>
                  </Study>
                </ODM>
                """;
        try
        {
            ElementNode root = ElementNodeBuilder
                    .build(DefineDomIo.parse(new ByteArrayInputStream(xml.getBytes(UTF_8))));
            return new DocumentContext(root, "2.1", null, null, List.of(), aLibrary);
        }
        catch (Exception e)
        {
            throw new IllegalStateException("cannot parse test XML", e);
        }
    }


    private static ConformanceRule rule(String aElement, String aCheckBody)
    {
        return RuleRepository.parse("""
                Rule_Id: "PMDA-LIB02"
                Sheet_Rule_Identifier: "LIB02"
                Rule_Set: "PMDA"
                Element: "%s"
                Applicable_Versions: ["2.1"]
                Severity: "Error"
                Requires: "library"
                Plain_Text_Rule: "Test rule."
                Message: "Offending value [${value}]."
                Check:
                """.formatted(aElement) + aCheckBody.indent(2), "test");
    }


    private static List<String> values(ConformanceRule aRule, DocumentContext aContext)
    {
        return new RuleEvaluator().evaluate(aRule, aContext).findings().stream()
                .map(f -> f.getMessage().replace("Offending value [", "").replace("].", ""))
                .toList();
    }

    private static final String STANDARDS = """
            <def:Standards>
              <def:Standard OID="STD.IG" Name="SDTMIG" Type="IG" Version="3.4"/>
              <def:Standard OID="STD.NONAME" Name=" " Type="IG" Version="3.4"/>
              <def:Standard OID="STD.NOVERSION" Name="SDTMIG" Type="IG" Version=" "/>
            </def:Standards>
            """;

    private static String description(String aText)
    {
        return "<Description><TranslatedText xml:lang=\"en\">" + aText
                + "</TranslatedText></Description>";
    }


    @Test
    void aBlankDatasetNameIsNotLookedUp()
    {
        LibraryProvider any = answering("datasetLabel", "Demographics");
        assertEquals(List.of("Not It vs Demographics"), values(rule("ItemGroupDef", """
                kind: "library_dataset_label_matches"
                """), context(STANDARDS + """
                <ItemGroupDef OID="IG.DM" Name="DM" Domain="DM" def:StandardOID="STD.IG">
                """ + description("Not It") + """
                </ItemGroupDef>
                <ItemGroupDef OID="IG.BLANK" Name=" " Domain="DM" def:StandardOID="STD.IG">
                """ + description("Not It Either") + """
                </ItemGroupDef>
                """, any)));
    }


    /** The variable-label kind over every input guard of the binding and the English text. */
    @Test
    void aVariableBindingNeedsANameADatasetAndAStandardThatAreNotBlank()
    {
        // answers for dataset DM only, any variable, any standard
        LibraryProvider dmOnly = library(
                (q, args) -> q.equals("variableLabel") && "DM".equals(args.get(2))
                        ? Optional.of("Sex")
                        : Optional.empty(),
                _ -> List.of());
        String body = STANDARDS + """
                <ItemGroupDef OID="IG.A" Name="DM" Domain=" " def:StandardOID="STD.IG">
                  <ItemRef ItemOID="IT.WRONG" Mandatory="No"/>
                </ItemGroupDef>
                <ItemGroupDef OID="IG.B" Name="DM" def:StandardOID="STD.IG">
                  <ItemRef ItemOID="IT.WRONG2" Mandatory="No"/>
                </ItemGroupDef>
                <ItemGroupDef OID="IG.C" Name="DM" Domain="DM" def:StandardOID="STD.IG">
                  <ItemRef ItemOID="IT.BLANKNAME" Mandatory="No"/>
                  <ItemRef ItemOID="IT.SECONDTEXT" Mandatory="No"/>
                </ItemGroupDef>
                <ItemGroupDef OID="IG.D" Name="DM" Domain="DM" def:StandardOID="STD.NOVERSION">
                  <ItemRef ItemOID="IT.WRONG3" Mandatory="No"/>
                </ItemGroupDef>
                <ItemDef OID="IT.WRONG" Name="SEX" DataType="text">""" + description("Gender") + """
                </ItemDef>
                <ItemDef OID="IT.WRONG2" Name="RACE" DataType="text">""" + description("Ethnos")
                + """
                        </ItemDef>
                        <ItemDef OID="IT.WRONG3" Name="AGE" DataType="text">"""
                + description("Years") + """
                        </ItemDef>
                        <ItemDef OID="IT.BLANKNAME" Name=" " DataType="text">"""
                + description("Nameless") + """
                        </ItemDef>
                        <ItemDef OID="IT.SECONDTEXT" Name="ETHNIC" DataType="text">
                          <Description>
                            <TranslatedText xml:lang="en">&#x2003;</TranslatedText>
                            <TranslatedText xml:lang="en">Sex</TranslatedText>
                          </Description>
                        </ItemDef>
                        """;
        // IG.A: a blank Domain falls back to Name (DM); IG.B: no Domain, Name (DM); IG.C: the blank
        // ItemDef Name binds nothing, and a first English text of only U+2003 (which trim()
        // keeps but isBlank() does not) yields to the next ("Sex",
        // equal to the label); IG.D: a blank standard Version governs nothing
        assertEquals(List.of("SEX: Gender vs Sex", "RACE: Ethnos vs Sex"),
                values(rule("ItemGroupDef/ItemRef", """
                        kind: "library_variable_label_matches"
                        """), context(body, dmOnly)));
    }


    @Test
    void aBlankDatasetAnchorBindsNothingEvenForALibraryThatAnswersEverything()
    {
        LibraryProvider any = answering("variableLabel", "Sex");
        assertEquals(List.of(), values(rule("ItemGroupDef/ItemRef", """
                kind: "library_variable_label_matches"
                """), context(STANDARDS + """
                <ItemGroupDef OID="IG.A" Name=" " def:StandardOID="STD.IG">
                  <ItemRef ItemOID="IT.1" Mandatory="No"/>
                </ItemGroupDef>
                <ItemDef OID="IT.1" Name="SEX" DataType="text">""" + description("Gender") + """
                </ItemDef>
                """, any)));
    }


    /**
     * The CT-alias requirement's reach: only an ItemGroupDef ItemRef bound under a NAMED standard
     * makes its codelist CT-required — never a value-level ItemRef, even one whose ValueListDef
     * carries dataset attributes — and a codelist without a Name is reported by its OID.
     */
    @Test
    void onlyADatasetVariableUnderANamedStandardMakesACodelistCtRequired()
    {
        LibraryProvider everyVariable = answering("codelist", "C66731");
        assertEquals(List.of("CL.NONAME"), values(rule("CodeList", """
                kind: "library_ct_alias_required"
                level: "codelist"
                """), context(STANDARDS + """
                <ItemGroupDef OID="IG.DM" Name="DM" Domain="DM" def:StandardOID="STD.IG">
                  <ItemRef ItemOID="IT.SEX" Mandatory="No"/>
                </ItemGroupDef>
                <ItemGroupDef OID="IG.AE" Name="AE" Domain="AE" def:StandardOID="STD.NONAME">
                  <ItemRef ItemOID="IT.AESEV" Mandatory="No"/>
                </ItemGroupDef>
                <def:ValueListDef OID="VL.1" Name="LB" Domain="LB" def:StandardOID="STD.IG">
                  <ItemRef ItemOID="IT.LBORRES" Mandatory="No"/>
                </def:ValueListDef>
                <ItemDef OID="IT.SEX" Name="SEX" DataType="text">
                  <CodeListRef CodeListOID="CL.NONAME"/>
                </ItemDef>
                <ItemDef OID="IT.AESEV" Name="AESEV" DataType="text">
                  <CodeListRef CodeListOID="CL.SEV"/>
                </ItemDef>
                <ItemDef OID="IT.LBORRES" Name="LBORRES" DataType="text">
                  <CodeListRef CodeListOID="CL.VLM"/>
                </ItemDef>
                <CodeList OID="CL.NONAME" DataType="text"/>
                <CodeList OID="CL.SEV" Name="Severity" DataType="text"/>
                <CodeList OID="CL.VLM" Name="Value level" DataType="text"/>
                """, everyVariable)));
    }


    /**
     * DD0116 over one FATESTCD ItemDef: its codelist is walked (once), a blank CodedValue is not a
     * qualifier fragment.
     */
    @Test
    void aSingleReferrersCodelistIsWalkedAndABlankCodedValueSkipped()
    {
        LibraryProvider anyFragment = answering("qualifierLabel", "Severity/Intensity");
        assertEquals(List.of("FA Test Code (SEV: Severity vs Severity/Intensity)"),
                values(rule("ItemDef", """
                        kind: "library_qualifier_label_decode"
                        """), context(STANDARDS + """
                        <ItemDef OID="IT.FATESTCD" Name="FATESTCD" DataType="text">
                          <CodeListRef CodeListOID="CL.FATESTCD"/>
                        </ItemDef>
                        <CodeList OID="CL.FATESTCD" Name="FA Test Code" DataType="text">
                          <CodeListItem CodedValue=" ">
                            <Decode><TranslatedText xml:lang="en">Blank</TranslatedText></Decode>
                          </CodeListItem>
                          <CodeListItem CodedValue="SEV">
                            <Decode><TranslatedText xml:lang="en">Severity</TranslatedText></Decode>
                          </CodeListItem>
                        </CodeList>
                        """, anyFragment)));
    }


    @Test
    void aStandardNameThatIsBlankAfterTrimmingIsNotLookedUp()
    {
        LibraryProvider anyName = library((_, _) -> Optional.empty(), _ -> List.of("3.3"));
        assertEquals(List.of("SDTMIG 3.4"), values(rule("Standard", """
                kind: "library_standard_version_known"
                """), context("""
                <def:Standards>
                  <def:Standard OID="STD.IG" Name="SDTMIG" Type="IG" Version="3.4"/>
                  <def:Standard OID="STD.BLANK" Name="  " Type="IG" Version="3.4"/>
                </def:Standards>
                """, anyName)));
    }


    /** A hand-built rule that skipped {@code Requires: library} cannot run without a library. */
    @Test
    void aLibraryKindWithoutALibraryFailsLoudly()
    {
        ConformanceRule gated = rule("ItemGroupDef", """
                kind: "library_dataset_label_matches"
                """);
        ConformanceRule ungated = new ConformanceRule(gated.ruleId(), gated.sheetRuleIdentifier(),
                gated.ruleSet(), gated.element(), gated.attribute(), gated.applicableVersions(),
                gated.sourceType(), gated.severity(), null, gated.plainTextRule(), gated.message(),
                gated.check());
        IllegalStateException e = assertThrows(IllegalStateException.class,
                () -> new RuleEvaluator().evaluate(ungated, context(STANDARDS + """
                        <ItemGroupDef OID="IG.DM" Name="DM" def:StandardOID="STD.IG"/>
                        """, null)));
        assertEquals("library-backed check evaluated without a LibraryProvider - the rule must "
                + "declare 'Requires: library'", e.getMessage());
    }
}
