package net.cumba.corej.core.metadata.store.seed;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.List;
import net.cumba.corej.core.metadata.store.StoredProduct;
import net.cumba.corej.core.metadata.store.StoredVariable;
import org.junit.jupiter.api.Test;

/**
 * An unpublished list field projects to {@code null}, distinct from a published empty list — the
 * contract both {@code codelistIds} and {@code stringList} document and the store round-trips (CJ-2
 * W6 lane V, NULLEMPTY rows; {@code cj2-w0-equivalences.md} marks both KILLABLE).
 */
class StoreProjectionUnpublishedTest
{

    private static final ObjectMapper MAPPER = new ObjectMapper();

    /** DM with AGE (nothing published) and SEX (an empty valueList, one codelist ref). */
    private static List<StoredVariable> dmVariables()
    {
        ObjectNode doc = MAPPER.createObjectNode();
        ObjectNode clazz = doc.putArray("classes").addObject();
        clazz.put("name", "Special-Purpose");
        ObjectNode dataset = clazz.putArray("datasets").addObject();
        dataset.put("name", "DM");
        ArrayNode variables = dataset.putArray("datasetVariables");
        variables.addObject().put("name", "AGE");
        ObjectNode sex = variables.addObject();
        sex.put("name", "SEX");
        sex.putArray("valueList");
        sex.putObject("_links").putArray("codelist").addObject().put("href",
                "/mdr/root/ct/sdtmct/codelists/C66731");

        StoredProduct product = new StoreProjection().product("standards/sdtmig/3-4", doc);
        return product.classes().get(0).datasets().get(0).variables();
    }


    @Test
    void anUnpublishedCodelistLinkIsNullNotAnEmptyList()
    {
        List<StoredVariable> dm = dmVariables();
        assertNull(dm.get(0).codelistIds(), "AGE publishes no _links.codelist");
        assertEquals(List.of("C66731"), dm.get(1).codelistIds());
    }


    @Test
    void anUnpublishedValueListIsNullAndAPublishedEmptyOneStaysEmpty()
    {
        List<StoredVariable> dm = dmVariables();
        assertNull(dm.get(0).valueList(), "AGE publishes no valueList");
        assertEquals(List.of(), dm.get(1).valueList(), "SEX publishes an empty one");
    }
}
