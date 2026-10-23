package net.cumba.corej.core.expr.eval;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import net.cumba.corej.core.expr.eval.MetadataNormalizer.Normalization;
import org.junit.jupiter.api.Test;

/**
 * {@link MetadataNormalizer}'s {@code ROLE} title case (Pack CJ-2 W7, the BOUND row of
 * {@code titleCase}): words are capitalised and joined by one space, and whitespace the plain
 * {@link String#trim()} leaves — an ideographic space {@code U+3000} — never becomes a leading or
 * trailing space either.
 */
class MetadataNormalizerTest
{

    @Test
    void aRoleIsTitleCasedWithEveryWhitespaceTrimmed()
    {
        assertEquals("Identifier", MetadataNormalizer.normalize(Normalization.ROLE, "　identifier"));
        assertEquals("Record Qualifier",
                MetadataNormalizer.normalize(Normalization.ROLE, "record　　QUALIFIER　"));
        assertEquals("Topic", MetadataNormalizer.normalize(Normalization.ROLE, "  topic  "));
        assertNull(MetadataNormalizer.normalize(Normalization.ROLE, " \t "));
    }
}
