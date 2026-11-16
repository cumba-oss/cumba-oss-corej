package net.cumba.corej.core.expr.eval;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.cumba.corej.core.ShallowStackExtension;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.testkit.MockTable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

/**
 * {@code PLAN-corej-sdtm-big-hotspots} HS-3: a {@code date_*} comparison reads each distinct
 * operand text once per call ({@link IsoDateComparison.SideMemo}), and the memo never moves a
 * verdict — memo against no memo over the ISO comparison tests' literals, the masked date-time
 * forms, duration intervals with per-half tiers, offsets, fractions and garbage, every direction /
 * {@code orEqual} / {@code negate}; forced slot collisions and two texts of one hash; and the build
 * counter: 10 000 rows of one left text build at most one left {@code Side}.
 */
@ExtendWith(ShallowStackExtension.class)
class IsoDateComparisonMemoTest
{

    private static final List<String> SHAPES = List.of("2003", "2003-12", "2003-12-15",
            "2003-12-15T10", "2003-12-15T10:30", "2003-12-15T10:30:45", "2003-12-15T10:30:45.123",
            "2003-12-15T10:30:45,5", "2003-12-15T10:30Z", "2003-12-15T10:30+05:30",
            "2003-12-15T10:30-0800", "2003-12-15T08+05:30", "2003-12-15T08+05:00", " 2003-12-15",
            "2003-12-15 ", "2003-12-15T-:15", "2003-12-15T13:-:17", "2003---15T07:15", "2003---15",
            "--12-15", "--12-15T10", "-----T07:15", "2003-12-15/2003-12-16",
            "2003-12-15T10:00/PT2H", "P1D/2003-12-16", "2003-12/P1M", "2003-12-15T08+05:30/PT1H",
            "2003-12-15T10:00+01:00/2003-12-15T12:00Z", "PT2H/2003-12-15T12:00+02:00", "P1Y2M",
            "2003-12-15ZZ", "2012-06-15.000", "2003-13-45", "2003-02-29", "2004-02-29", "garbage",
            "", "15", "2003/", "/2003");

    @Test
    void tenThousandRowsOfOneLeftText_buildOneLeftSide()
    {
        int rows = 10_000;
        String[] left = new String[rows];
        String[] right = new String[rows];
        for (int r = 0; r < rows; r++)
        {
            left[r] = "2020-01-15";
            right[r] = "2020-01-" + (10 + r % 7);
        }
        IDataTable t = MockTable.of().col("L", left).col("R", right).build();
        ColumnVector l = col(t, "L");
        ColumnVector rv = col(t, "R");
        IsoDateComparison.SideMemo leftMemo = new IsoDateComparison.SideMemo();
        IsoDateComparison.SideMemo rightMemo = new IsoDateComparison.SideMemo();
        BitSet memoised = Primitives.dateComparison(l, rv, rows, 1, false, false, leftMemo,
                rightMemo);
        // T2 review B, LOW-3: against fresh reads (the public compareCells reads afresh), not
        // against the public dateComparison, which memoises too
        BitSet fresh = new BitSet(rows);
        for (int r = 0; r < rows; r++)
        {
            if (Primitives.compareCells(l.cell(r), right[r], 1, false, false, true))
            {
                fresh.set(r);
            }
        }
        assertEquals(fresh, memoised);
        assertTrue(fresh.cardinality() > 0 && fresh.cardinality() < rows, "a mixed verdict");
        assertEquals(rows, leftMemo.lookups());
        assertTrue(leftMemo.builds() <= 1,
                "10 000 rows of one left text built " + leftMemo.builds() + " left Sides");
        assertTrue(rightMemo.builds() <= 7,
                "seven right texts built " + rightMemo.builds() + " right Sides");
    }


    @Test
    void memoAndFreshReads_agree_overEveryDirection() throws IOException
    {
        List<String> texts = new ArrayList<>(new LinkedHashSet<>(SHAPES));
        for (String s : literals())
        {
            if (!texts.contains(s))
            {
                texts.add(s);
            }
        }
        assertTrue(texts.size() > 80, "texts: " + texts.size());
        IsoDateComparison.SideMemo a = new IsoDateComparison.SideMemo();
        IsoDateComparison.SideMemo b = new IsoDateComparison.SideMemo();
        for (String left : texts)
        {
            for (String right : texts)
            {
                assertAgree(left, right, a, b);
            }
        }
        assertTrue(a.builds() < a.lookups(), "the memo hit: " + a.builds() + " / " + a.lookups());
    }


    @Test
    void seededRandomShapes_agree()
    {
        Random rnd = new Random(0x15D8L);
        IsoDateComparison.SideMemo a = new IsoDateComparison.SideMemo();
        IsoDateComparison.SideMemo b = new IsoDateComparison.SideMemo();
        List<String> pool = new ArrayList<>();
        for (int i = 0; i < 400; i++)
        {
            pool.add(randomIso(rnd));
        }
        for (int i = 0; i < 40_000; i++)
        {
            // runs of one left text against a cycling right one, as a merged view orders them
            String left = pool.get(i / 7 % pool.size());
            String right = pool.get(rnd.nextInt(pool.size()));
            assertAgree(left, right, a, b);
        }
    }


    @Test
    void forcedSlotCollisions_andOneHashTwoTexts_neverAnswerForTheOtherText()
    {
        // two texts of one String.hashCode: (+1, -31) on two neighbouring characters
        String date = "2012-06-15";
        String twin = "2012-06-2" + (char) ('5' - 31);
        assertEquals(date.hashCode(), twin.hashCode());
        IsoDateComparison.SideMemo memo = new IsoDateComparison.SideMemo();
        IsoDateComparison.Side probe = new IsoDateComparison.Side("2012-06-14", false);
        boolean dateFires = IsoDateComparison.fires(memo.side(date), probe, 1, false, false);
        boolean twinFires = IsoDateComparison.fires(memo.side(twin), probe, 1, false, false);
        assertEquals(IsoDateComparison.fires(date, "2012-06-14", 1, false, false), dateFires);
        assertEquals(IsoDateComparison.fires(twin, "2012-06-14", 1, false, false), twinFires);
        assertNotEquals(dateFires, twinFires,
                "the twin is no date: a hash-keyed memo answers wrong");

        // texts sharing a slot, read alternately: each read answers for its own text
        List<String> sameSlot = new ArrayList<>();
        int target = slotOf("2003-12-15");
        for (int day = 1; day <= 28 && sameSlot.size() < 4; day++)
        {
            for (int month = 1; month <= 12 && sameSlot.size() < 4; month++)
            {
                String s = String.format("2003-%02d-%02d", month, day);
                if (slotOf(s) == target)
                {
                    sameSlot.add(s);
                }
            }
        }
        assertTrue(sameSlot.size() >= 2, "same-slot texts: " + sameSlot);
        IsoDateComparison.SideMemo a = new IsoDateComparison.SideMemo();
        IsoDateComparison.SideMemo b = new IsoDateComparison.SideMemo();
        for (int round = 0; round < 3; round++)
        {
            for (String left : sameSlot)
            {
                for (String right : sameSlot)
                {
                    assertAgree(left, right, a, b);
                }
            }
        }
    }


    private static ColumnVector col(IDataTable aTable, String aName)
    {
        int idx = aTable.getMetaData().getColumnIndex(aName);
        return new ColumnVector(aName, aTable.getColumn(idx),
                aTable.getMetaData().getColumn(idx).getType());
    }


    private static int slotOf(String aText)
    {
        int h = aText.hashCode();
        return (h ^ (h >>> 16)) & (IsoDateComparison.SideMemo.SLOTS - 1);
    }


    /** The memoised verdict equals the fresh one, for all three directions × orEqual × negate. */
    private static void assertAgree(String aLeft, String aRight, IsoDateComparison.SideMemo aA,
            IsoDateComparison.SideMemo aB)
    {
        for (int direction = -1; direction <= 1; direction++)
        {
            for (int flags = 0; flags < 4; flags++)
            {
                boolean orEqual = (flags & 1) != 0;
                boolean negate = (flags & 2) != 0;
                boolean fresh = IsoDateComparison.fires(aLeft, aRight, direction, orEqual, negate);
                boolean memo = IsoDateComparison.fires(aA.side(aLeft), aB.side(aRight), direction,
                        orEqual, negate);
                if (fresh != memo)
                {
                    assertEquals(fresh, memo, "'" + aLeft + "' vs '" + aRight + "' direction "
                            + direction + " orEqual " + orEqual + " negate " + negate);
                }
            }
        }
    }


    private static String randomIso(Random aRnd)
    {
        StringBuilder sb = new StringBuilder();
        sb.append(2000 + aRnd.nextInt(6));
        int depth = aRnd.nextInt(7);
        if (depth >= 1)
        {
            sb.append(aRnd.nextInt(10) == 0 ? "--" : String.format("-%02d", 1 + aRnd.nextInt(12)));
        }
        if (depth >= 2)
        {
            sb.append(String.format("-%02d", 1 + aRnd.nextInt(30)));
        }
        if (depth >= 3)
        {
            sb.append(aRnd.nextInt(8) == 0 ? "T-" : String.format("T%02d", aRnd.nextInt(24)));
        }
        if (depth >= 4)
        {
            sb.append(aRnd.nextInt(8) == 0 ? ":-" : String.format(":%02d", aRnd.nextInt(60)));
        }
        if (depth >= 5)
        {
            sb.append(String.format(":%02d", aRnd.nextInt(60)));
            if (aRnd.nextBoolean())
            {
                sb.append('.').append(aRnd.nextInt(1000));
            }
        }
        if (depth >= 3)
        {
            switch (aRnd.nextInt(5))
            {
            case 0 -> sb.append('Z');
            case 1 -> sb.append(
                    String.format("+%02d:%02d", aRnd.nextInt(14), aRnd.nextBoolean() ? 0 : 30));
            case 2 -> sb.append(String.format("-%02d%02d", aRnd.nextInt(12), 0));
            default ->
            {
                // local time
            }
            }
        }
        switch (aRnd.nextInt(10))
        {
        case 0 -> sb.append("/P").append(1 + aRnd.nextInt(3)).append('D');
        case 1 -> sb.append("/PT").append(1 + aRnd.nextInt(12)).append('H');
        case 2 -> sb.insert(0, "P" + (1 + aRnd.nextInt(3)) + "M/");
        case 3 -> sb.append('/').append(2000 + aRnd.nextInt(6));
        case 4 -> sb.append(aRnd.nextBoolean() ? "x" : " ");
        default ->
        {
            // a single instant
        }
        }
        return sb.toString();
    }


    /** The string literals of the ISO comparison tests of this module that hold a digit. */
    private static Set<String> literals() throws IOException
    {
        Set<String> out = new LinkedHashSet<>();
        for (String name : List.of("IsoDateComparisonTest.java", "IsoDateBoundsTest.java"))
        {
            String text = Files.readString(
                    Path.of("src/test/java/net/cumba/corej/core/expr/eval").resolve(name));
            Matcher m = Pattern.compile("\"((?:[^\"\\\\\\n]|\\\\.)*)\"").matcher(text);
            while (m.find())
            {
                String s = m.group(1);
                if (s.length() <= 48 && s.chars().anyMatch(Character::isDigit))
                {
                    out.add(s);
                }
            }
        }
        return out;
    }
}
