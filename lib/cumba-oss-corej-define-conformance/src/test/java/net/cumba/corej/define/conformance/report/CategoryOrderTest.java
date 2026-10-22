package net.cumba.corej.define.conformance.report;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * {@link Category#compareTo}: the engine categories first, in their order, then families by name.
 */
class CategoryOrderTest
{

    @Test
    void engineCategoriesPrecedeEveryFamilyWhateverItsName()
    {
        Category aaa = Category.of("AAA");
        assertEquals(-1, Category.XSD.compareTo(aaa), "the first engine category before a family");
        assertEquals(1, aaa.compareTo(Category.XSD));
        assertEquals(1, aaa.compareTo(Category.SPECIFICATION));
        assertTrue(Category.SCHEMA.compareTo(Category.XSD) > 0);
        assertTrue(Category.XSD.compareTo(Category.SCHEMA) < 0);
        assertTrue(Category.of("FDA").compareTo(Category.of("PMDA")) < 0);
        List<Category> sorted = new ArrayList<>(List.of(Category.of("PMDA"), aaa,
                Category.SPECIFICATION, Category.XSD, Category.SCHEMA));
        sorted.sort(null);
        assertEquals(List.of(Category.XSD, Category.SCHEMA, Category.SPECIFICATION, aaa,
                Category.of("PMDA")), sorted);
    }
}
