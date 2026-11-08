package net.cumba.corej.core.metadata;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import net.cumba.datatable.metadata.ICodeList;
import net.cumba.datatable.metadata.ICodelistEntry;

/**
 * The extensibility of one codelist and of a union of codelists of the bound CT — the one rule
 * behind {@code var_codelist_extensible} on a field bound to several codelists (G-515
 * {@code PLAN-corej-engine-cdash-multi-codelist-fields} MC-D3) and the by-name read
 * {@code codelist_terms(…, level="codelist", returntype="extensible")} (G-516
 * {@code PLAN-corej-engine-pack-l-gaps} EP-D3), so the two can never disagree. Moved here from
 * {@code MetadataLibraryProvider} unchanged when the second reader arrived; the scenario library of
 * the {@code .cdt} harness reads it too.
 */
public final class CodelistUnionExtensibility
{

    private CodelistUnionExtensibility()
    {
    }


    /**
     * A resolved codelist's extensibility. Per the {@link ICodeList} contract {@code null} means
     * "unknown" — a FOUND codelist with an unspecified flag is treated extensible (a real answer,
     * not an absence).
     *
     * @param aCodelist
     *            the resolved codelist
     * @return its flag, {@code true} when unpublished
     */
    public static boolean of(ICodeList aCodelist)
    {
        Boolean extensible = aCodelist.isExtensible();
        return extensible == null || extensible;
    }


    /**
     * The extensibility of a union of resolved codelists, in member order. A member every
     * submission value of which is a submission value of ONE earlier member (not merely of their
     * union) is that member's subset — a CDASH subset cut from its SDTM parent (CDASHIG 2.3 p.
     * 21:16-21) — and its parent's extensibility governs it; the union is extensible iff any other
     * member is ({@link #of(ICodeList)}: an unspecified flag counts extensible). The first member
     * always governs. The classification is measured in the bound CT, never read from the IG column
     * a reference came from.
     *
     * @param aMembers
     *            the resolved members, in order; not empty
     * @return the union's flag
     */
    public static boolean of(List<ICodeList> aMembers)
    {
        List<Set<String>> earlier = new ArrayList<>(aMembers.size());
        for (ICodeList member : aMembers)
        {
            Set<String> values = submissionValues(member);
            boolean subset = false;
            for (Set<String> parent : earlier)
            {
                if (parent.containsAll(values))
                {
                    subset = true;
                    break;
                }
            }
            if (!subset && of(member))
            {
                return true;
            }
            earlier.add(values);
        }
        return false;
    }


    private static Set<String> submissionValues(ICodeList aCodelist)
    {
        Set<String> values = new HashSet<>();
        for (ICodelistEntry entry : aCodelist.getEntries())
        {
            if (entry.getCodeValue() != null)
            {
                values.add(entry.getCodeValue());
            }
        }
        return values;
    }
}
