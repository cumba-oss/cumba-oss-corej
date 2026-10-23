package net.cumba.corej.core.metadata.store.seed;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import net.cumba.corej.core.metadata.store.StoredCodelist;
import net.cumba.corej.core.metadata.store.StoredProduct;
import org.junit.jupiter.api.Test;

/**
 * Pack CJ-2 W5 — what {@link StoreProjection} returns: the normalised sites and their counts by
 * kind, a lone (non-array) codelist link, and {@code extensible} read in every shape a source
 * serves (absent and unrecognisable stay {@code null}, never a silent boolean).
 */
class StoreProjectionTest
{

    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Test
    void theNormalisedSitesAndTheirCountsAreReported()
    {
        ObjectNode doc = MAPPER.createObjectNode();
        doc.put("name", "X");
        doc.put("label", "Label \\n");
        doc.put("description", "First. \\n Second.");
        doc.put("source", "Prepared by A &amp; B");
        StoreProjection projection = new StoreProjection();

        StoredProduct product = projection.product("standards/x/1-0", doc);

        assertEquals("Label", product.label());
        assertEquals(List.of("standards/x/1-0.label", "standards/x/1-0.description",
                "standards/x/1-0.source"), projection.normalisedSites());
        assertEquals(Map.of(StoreTextNormaliser.Kind.SHORT_FIELD_NEWLINE, 1,
                StoreTextNormaliser.Kind.LITERAL_NEWLINE, 1, StoreTextNormaliser.Kind.HTML_ENTITY,
                1), projection.normalisationCounts());
    }


    @Test
    void aLoneCodelistLinkObjectIsOneRef()
    {
        ObjectNode doc = MAPPER.createObjectNode();
        ObjectNode clazz = doc.putArray("classes").addObject();
        clazz.put("name", "Special-Purpose");
        ObjectNode dataset = clazz.putArray("datasets").addObject();
        dataset.put("name", "DM");
        ObjectNode sex = dataset.putArray("datasetVariables").addObject();
        sex.put("name", "SEX");
        sex.putObject("_links").putObject("codelist").put("href",
                "/mdr/root/ct/sdtmct/codelists/C66731");

        StoredProduct product = new StoreProjection().product("standards/sdtmig/3-4", doc);

        assertEquals(List.of("C66731"),
                product.classes().get(0).datasets().get(0).variables().get(0).codelistIds());
    }


    @Test
    void extensibleIsReadInEveryShapeAndOtherwiseAbsent()
    {
        ObjectNode pkg = MAPPER.createObjectNode();
        ArrayNode codelists = pkg.putArray("codelists");
        codelists.addObject().put("submissionValue", "ABSENT");
        codelists.addObject().put("submissionValue", "JSONNULL").putNull("extensible");
        codelists.addObject().put("submissionValue", "BOOLTRUE").put("extensible", true);
        codelists.addObject().put("submissionValue", "BOOLFALSE").put("extensible", false);
        codelists.addObject().put("submissionValue", "TEXTTRUE").put("extensible", "True");
        codelists.addObject().put("submissionValue", "TEXTFALSE").put("extensible", "FALSE");
        codelists.addObject().put("submissionValue", "TEXTOTHER").put("extensible", "maybe");
        codelists.addObject().put("submissionValue", "NUMBER").put("extensible", 1);

        List<Boolean> extensible = new StoreProjection().ctPackage("sdtmct-2024-01-01", pkg)
                .codelists().stream().map(StoredCodelist::extensible).toList();

        assertEquals(Arrays.asList(null, null, Boolean.TRUE, Boolean.FALSE, Boolean.TRUE,
                Boolean.FALSE, null, null), extensible);
    }
}
