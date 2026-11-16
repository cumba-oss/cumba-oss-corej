package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

/**
 * {@link ViolationPartners} edges: the first index past the last violation is refused by the
 * class's own bounds check (an {@link IndexOutOfBoundsException} naming the index and the size),
 * never by the array beneath.
 */
class ViolationPartnersEdgesTest
{

    /** Two violations of two parts each. */
    private static ViolationPartners twoByTwo()
    {
        return new ViolationPartners(2, new int[]
        {
                4, 7, 9, ViolationPartners.NOT_RECORDED
        });
    }


    @Test
    void theIndexJustPastTheEndIsRefusedByTheBoundsCheck()
    {
        ViolationPartners partners = twoByTwo();
        IndexOutOfBoundsException refused = assertThrows(IndexOutOfBoundsException.class,
                () -> partners.isRecorded(2));
        assertEquals(IndexOutOfBoundsException.class, refused.getClass(),
                "the class's own refusal, not the array's");
        assertEquals("violation 2 of 2", refused.getMessage());
    }
}
