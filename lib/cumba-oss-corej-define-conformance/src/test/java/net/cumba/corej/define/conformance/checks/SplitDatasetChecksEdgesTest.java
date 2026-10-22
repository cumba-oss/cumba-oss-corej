package net.cumba.corej.define.conformance.checks;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.Optional;
import net.cumba.cdisc.define.DefineDomIo;
import net.cumba.corej.define.conformance.eval.DocumentContext;
import net.cumba.corej.define.conformance.tree.ElementNode;
import net.cumba.corej.define.conformance.tree.ElementNodeBuilder;
import org.junit.jupiter.api.Test;

/**
 * The split-dataset checks' {@code SASDatasetName} edges beyond {@code SplitDatasetChecksTest}: a
 * blank name is absent, a two-part group is a split group, and a class child with a blank name
 * yields to the next.
 */
class SplitDatasetChecksEdgesTest
{

    private static DocumentContext context(String aBody)
    {
        String doc = """
                <ODM xmlns="http://www.cdisc.org/ns/odm/v1.3"
                     xmlns:def="http://www.cdisc.org/ns/def/v2.1">
                  <Study OID="ST.1">
                    <MetaDataVersion OID="MDV.1" Name="MDV">
                """ + aBody + """
                    </MetaDataVersion>
                  </Study>
                </ODM>
                """;
        try (var in = new ByteArrayInputStream(doc.getBytes(StandardCharsets.UTF_8)))
        {
            return new DocumentContext(ElementNodeBuilder.build(DefineDomIo.parse(in)), "2.1", null,
                    null);
        }
        catch (Exception e)
        {
            throw new IllegalStateException(e);
        }
    }


    private static ElementNode itemGroupDef(DocumentContext aContext, String aOid)
    {
        return aContext.allNodes().stream()
                .filter(n -> "ItemGroupDef".equals(n.localName())
                        && n.attribute("OID").map(aOid::equals).orElse(false))
                .findFirst().orElseThrow();
    }


    /** DD0049 on a non-split dataset: the SAS name must equal the domain; a blank one is absent. */
    @Test
    void aNonSplitDatasetsSasNameIsComparedUnlessBlank()
    {
        NonSplitDatasetNameConsistencyCheck check = new NonSplitDatasetNameConsistencyCheck();
        DocumentContext ctx = context("""
                <ItemGroupDef OID="IG.LB" Name="LB" Domain="LB" SASDatasetName="LB"/>
                <ItemGroupDef OID="IG.VS" Name="VS" Domain="VS" SASDatasetName="VSX"/>
                <ItemGroupDef OID="IG.EG" Name="EG" Domain="EG" SASDatasetName=" "/>
                """);
        assertTrue(check.satisfied(itemGroupDef(ctx, "IG.LB"), ctx));
        assertFalse(check.satisfied(itemGroupDef(ctx, "IG.VS"), ctx));
        assertTrue(check.satisfied(itemGroupDef(ctx, "IG.EG"), ctx), "a blank SAS name is absent");
    }


    /**
     * DD0050 on a split group of exactly two parts: the SAS name's first two characters must be the
     * domain; a blank SAS name is absent.
     */
    @Test
    void aTwoPartSplitGroupIsJudgedOnItsSasNamePrefix()
    {
        SplitDatasetSasNamePrefixCheck check = new SplitDatasetSasNamePrefixCheck();
        DocumentContext ctx = context("""
                <ItemGroupDef OID="IG.QS1" Name="QSCG" Domain="QS" SASDatasetName="XXCG"/>
                <ItemGroupDef OID="IG.QS2" Name="QSMD" Domain="QS" SASDatasetName=" "/>
                <ItemGroupDef OID="IG.FA1" Name="FAAE" Domain="FA" SASDatasetName="FAAE"/>
                <ItemGroupDef OID="IG.FA2" Name="FAMH" Domain="FA" SASDatasetName="FAMH"/>
                """);
        assertFalse(check.satisfied(itemGroupDef(ctx, "IG.QS1"), ctx));
        assertTrue(check.satisfied(itemGroupDef(ctx, "IG.QS2"), ctx), "a blank SAS name is absent");
        assertTrue(check.satisfied(itemGroupDef(ctx, "IG.FA1"), ctx));
    }


    @Test
    void aClassChildWithABlankNameYieldsToTheNext()
    {
        DocumentContext ctx = context("""
                <ItemGroupDef OID="IG.AE" Name="AE" Domain="AE">
                  <def:Class Name=" "/>
                  <def:Class Name="EVENTS"/>
                </ItemGroupDef>
                """);
        assertEquals(Optional.of("EVENTS"), SplitDatasets.datasetClass(itemGroupDef(ctx, "IG.AE")));
    }
}
