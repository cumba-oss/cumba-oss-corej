package net.cumba.corej.define.conformance.rule;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.util.List;
import java.util.Optional;
import net.cumba.cdisc.define.DefineDomIo;
import net.cumba.corej.define.conformance.ct.CodelistClass;
import net.cumba.corej.define.conformance.eval.DocumentContext;
import net.cumba.corej.define.conformance.tree.ElementNode;
import net.cumba.corej.define.conformance.tree.ElementNodeBuilder;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/**
 * Rule-model edges: the codelist-class exemption's validation and version floor, two check records'
 * defaults and level vocabulary, {@link DefineRulePackage#of}, and the deref grammar of
 * {@link PathResolver#valuesWithDeref}.
 */
class RuleModelEdgesTest
{

    private static final CodelistClass TEST_CODE = new CodelistClass("Questionnaire",
            Optional.of("Test Code"));

    private static CheckDefinition.CtClassExemption exemption(@Nullable String aStandard,
            @Nullable String aSince)
    {
        return new CheckDefinition.CtClassExemption(List.of("QS"), List.of("QSTESTCD"),
                "Questionnaire", "Test Code", aStandard, aSince);
    }


    @Test
    void aBlankStandardWithoutAFloorIsRefused()
    {
        IllegalStateException blank = assertThrows(IllegalStateException.class,
                () -> exemption(" ", null).validate());
        assertEquals("library_codelist_ccode_matches exempt entry: standard must not be blank",
                blank.getMessage());
        assertDoesNotThrow(() -> exemption(null, null).validate());
        assertDoesNotThrow(() -> exemption("SDTMIG", null).validate());
    }


    /** Without a floor every version is covered; with one, versions compare part by part. */
    @Test
    void theVersionFloorComparesNumericPartsOfAnyLength()
    {
        assertTrue(exemption(null, null).covers("SDTMIG", "anything", "QS", "QSTESTCD", TEST_CODE));
        CheckDefinition.CtClassExemption since33 = exemption("SDTMIG", "3.3");
        assertTrue(since33.covers("SDTMIG", "3.3", "qs", "qstestcd", TEST_CODE));
        assertTrue(since33.covers("SDTMIG", "3.4", "QS", "QSTESTCD", TEST_CODE));
        assertFalse(since33.covers("SDTMIG", "3.2", "QS", "QSTESTCD", TEST_CODE));
        // a shorter actual version: the missing part is 0
        assertFalse(since33.covers("SDTMIG", "3", "QS", "QSTESTCD", TEST_CODE));
        assertTrue(since33.covers("SDTMIG", "4", "QS", "QSTESTCD", TEST_CODE));
        // a shorter floor: the missing part is 0
        CheckDefinition.CtClassExemption since3 = exemption("SDTMIG", "3");
        assertTrue(since3.covers("SDTMIG", "3.0", "QS", "QSTESTCD", TEST_CODE));
        assertTrue(since3.covers("SDTMIG", "3.1.2", "QS", "QSTESTCD", TEST_CODE));
        assertFalse(since3.covers("SDTMIG", "2.9", "QS", "QSTESTCD", TEST_CODE));
        assertFalse(since33.covers("SDTMIG", "3.x", "QS", "QSTESTCD", TEST_CODE),
                "a non-numeric version is never covered by a floor");
    }


    @Test
    void anOmittedExemptExtendedValuesFlagIsOff()
    {
        assertFalse(new CheckDefinition.TermInCtCodelist(null, null, null, null, null)
                .exemptExtendedValuesOrDefault());
        assertFalse(new CheckDefinition.TermInCtCodelist(null, null, null, false, null)
                .exemptExtendedValuesOrDefault());
        assertTrue(new CheckDefinition.TermInCtCodelist(null, null, null, true, null)
                .exemptExtendedValuesOrDefault());
    }


    @Test
    void theCtAliasRequirementAcceptsEachItemLevel()
    {
        for (String level : List.of("codelist", "enumerated_item", "code_list_item"))
        {
            assertDoesNotThrow(
                    () -> new CheckDefinition.LibraryCtAliasRequired(level, null).validate(),
                    level);
        }
        assertThrows(IllegalStateException.class,
                () -> new CheckDefinition.LibraryCtAliasRequired("item", null).validate());
    }


    private static ConformanceRule rule(String aId)
    {
        return RuleRepository.parse("""
                Rule_Id: "%s"
                Sheet_Rule_Identifier: "X"
                Rule_Set: "CDISC"
                Element: "ODM"
                Applicable_Versions: ["2.1"]
                Plain_Text_Rule: "t"
                Message: "m"
                Check:
                  kind: "exists"
                  target: "@FileOID"
                """.formatted(aId), "test");
    }


    @Test
    void aPackageBuiltFromAListIsKeyedAndOrderedByRuleId()
    {
        ConformanceRule b = rule("DEFINE-XML-0002");
        ConformanceRule a = rule("DEFINE-XML-0001");
        ConformanceRule c = rule("DEFINE-XML-0010");
        DefineRulePackage pkg = DefineRulePackage.of("CDISC", "2.1", List.of(b, c, a));
        assertEquals("CDISC", pkg.family());
        assertEquals("2.1", pkg.version());
        assertEquals(List.of("DEFINE-XML-0001", "DEFINE-XML-0002", "DEFINE-XML-0010"),
                List.copyOf(pkg.rules().keySet()));
        assertEquals(List.of(a, b, c), pkg.ruleList());
    }

    // ---- PathResolver deref -----------------------------------------------------------------


    private static DocumentContext context()
    {
        String xml = """
                <ODM xmlns="http://www.cdisc.org/ns/odm/v1.3"
                     xmlns:def="http://www.cdisc.org/ns/def/v2.1">
                  <def:leaf ID="LF.1" xlink:href="dm.xpt"
                            xmlns:xlink="http://www.w3.org/1999/xlink">
                    <def:title>Domain DM</def:title>
                  </def:leaf>
                  <ItemGroupDef OID="IG.DM" def:ArchiveLocationID="LF.1"/>
                </ODM>
                """;
        try
        {
            ElementNode root = ElementNodeBuilder
                    .build(DefineDomIo.parse(new ByteArrayInputStream(xml.getBytes(UTF_8))));
            return new DocumentContext(root, "2.1", null, null);
        }
        catch (Exception e)
        {
            throw new IllegalStateException("cannot parse test XML", e);
        }
    }


    private static ElementNode itemGroupDef(DocumentContext aContext)
    {
        return aContext.allNodes().stream().filter(n -> "ItemGroupDef".equals(n.localName()))
                .findFirst().orElseThrow();
    }


    @Test
    void aDerefPathEndingOnElementsAnswersTheirText()
    {
        DocumentContext ctx = context();
        assertEquals(List.of("Domain DM"), PathResolver.valuesWithDeref(itemGroupDef(ctx),
                "@def:ArchiveLocationID->def:leaf@ID/def:title", ctx.oidResolver()));
        assertEquals(List.of("LF.1"), PathResolver.valuesWithDeref(itemGroupDef(ctx),
                "@def:ArchiveLocationID->def:leaf@ID/@ID", ctx.oidResolver()));
    }


    @Test
    void aDerefStepWithoutATargetElementIsRefused()
    {
        DocumentContext ctx = context();
        IllegalStateException refused = assertThrows(IllegalStateException.class,
                () -> PathResolver.valuesWithDeref(itemGroupDef(ctx),
                        "@def:ArchiveLocationID->@ID/@ID", ctx.oidResolver()));
        assertEquals("deref step needs the form @Attr->Element@Key: @def:ArchiveLocationID->@ID",
                refused.getMessage());
    }


    @Test
    void anEmptyPrefixIsStrippedToo()
    {
        assertEquals("Standard", PathResolver.stripPrefix(":Standard"));
        assertEquals("Standard", PathResolver.stripPrefix("def:Standard"));
        assertEquals("Standard", PathResolver.stripPrefix("Standard"));
    }
}
