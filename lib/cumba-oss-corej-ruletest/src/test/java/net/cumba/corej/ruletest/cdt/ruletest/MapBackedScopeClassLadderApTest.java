package net.cumba.corej.ruletest.cdt.ruletest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.util.Locale;
import net.cumba.corej.core.exec.DatasetResolver;
import net.cumba.corej.core.exec.MetadataProvider;
import net.cumba.corej.core.metadata.CdiscDomainResolver;
import net.cumba.corej.core.metadata.ScopeClassLadder;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.view.OverlayDataTable;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/**
 * {@link ScopeClassLadder#classOf} over {@link MapBackedLibraryMetadataProvider} for an Associated
 * Persons dataset ({@code AP--}): the pin PLAN-metadata-store-split proof 1 adds before its P4 edit
 * (the AP-- predicate and the inheritance step become a value function of the store API, which
 * {@code ScopeClassLadder} calls). Neither the scenario provider's ladder nor
 * {@code ScopeClassLadder} over it changes in P4, so a differential would compare a body with
 * itself; this pins today's answers instead, and must hold after.
 *
 * <p>
 * Two arms. <b>As shipped:</b> the scenario provider answers every member-keyed
 * {@code getDatasetClass} call with the interface default ({@code null}, its documented zero
 * radius, C10), so an {@code APLB} head — like its parent {@code LB} — has no class through the
 * ladder, although the map holds LB's. <b>The inheritance step:</b> over the same map served
 * member-keyed (a two-method view of the provider), {@code APLB} inherits {@code LB}'s class, and
 * only when the head carries both an {@code APID} and a {@code DOMAIN} column (ignoring case) and
 * its domain has at least four characters starting {@code AP}. A parent not in the study is
 * classified by its code ({@code G-610}, PLAN-corej-engine-coverage-gaps EG-D1, 2026-11-14): the
 * map's {@code LB} answers for an {@code APLB} alone.
 * </p>
 */
class MapBackedScopeClassLadderApTest
{

    private static final String FINDINGS = "FINDINGS";

    private static final IDataTable LB = table("LB", "LB", "STUDYID", "DOMAIN", "USUBJID",
            "LBTESTCD");

    private static final IDataTable APLB = table("APLB", "APLB", "STUDYID", "DOMAIN", "APID",
            "LBTESTCD");

    private final MapBackedLibraryMetadataProvider provider = MapBackedLibraryMetadataProvider
            .builder().datasetClass("LB", FINDINGS).build();

    private static OverlayDataTable table(String aName, String aDomainValue, String... aColumns)
    {
        OverlayDataTable t = OverlayDataTable.empty(aName, aName, 1);
        for (String column : aColumns)
        {
            t.addColumn(column);
            t.setValue(0, column, "DOMAIN".equalsIgnoreCase(column) ? aDomainValue : "x");
        }
        return t;
    }


    private static DatasetResolver study(IDataTable... aTables)
    {
        return aName ->
        {
            if (aName == null)
            {
                return null;
            }
            for (IDataTable t : aTables)
            {
                if (aName.equalsIgnoreCase(t.getMetaData().getName()))
                {
                    return t;
                }
            }
            return null;
        };
    }


    /**
     * The provider's own map served member-keyed — the tier-1 answer a production provider gives: a
     * view of {@code aProvider} whose column-aware {@code getDatasetClass} answers the null-member
     * call (the {@code #library dataset-class} map) and forwards everything else.
     */
    private static MetadataProvider memberKeyed(MapBackedLibraryMetadataProvider aProvider)
    {
        return (MetadataProvider) Proxy.newProxyInstance(MetadataProvider.class.getClassLoader(),
                new Class<?>[]
                {
                        MetadataProvider.class
                }, (proxy, method, args) ->
                {
                    if ("getDatasetClass".equals(method.getName()) && args != null
                            && args.length == 3)
                    {
                        return aProvider.getDatasetClass(null, (String) args[1]);
                    }
                    try
                    {
                        return method.invoke(aProvider, args);
                    }
                    catch (InvocationTargetException e)
                    {
                        throw e.getCause();
                    }
                });
    }


    private MetadataProvider memberKeyed()
    {
        return memberKeyed(provider);
    }


    private static @Nullable String classOf(MetadataProvider aProvider, IDataTable aTable,
            DatasetResolver aStudy)
    {
        return ScopeClassLadder.classOf(aProvider, aTable.getMetaData().getName(),
                CdiscDomainResolver.cdiscDomainOf(aTable), aTable, aStudy);
    }


    @Test
    void asShipped_theMemberKeyedLadderAnswersNothing_forTheApDatasetAndItsParent()
    {
        DatasetResolver study = study(LB, APLB);
        assertEquals(FINDINGS, provider.getDatasetClass(null, "LB"), "the map holds LB's class");
        assertNull(classOf(provider, LB, study), "C10: member-keyed calls keep the default");
        assertNull(classOf(provider, APLB, study),
                "the AP-- step reaches LB, whose member-keyed class is the default as well");
    }


    @Test
    void anApDatasetInheritsItsParentsClass()
    {
        assertEquals(FINDINGS, classOf(memberKeyed(), APLB, study(LB, APLB)));
    }


    @Test
    void theApColumnsAreMatchedIgnoringCase()
    {
        IDataTable lower = table("APLB", "APLB", "studyid", "domain", "apid");
        assertEquals(FINDINGS, classOf(memberKeyed(), lower, study(LB, lower)));
    }


    @Test
    void withoutAnApidColumn_nothingIsInherited()
    {
        IDataTable noApid = table("APLB", "APLB", "STUDYID", "DOMAIN", "LBTESTCD");
        assertNull(classOf(memberKeyed(), noApid, study(LB, noApid)));
    }


    @Test
    void withoutADomainColumn_nothingIsInherited()
    {
        IDataTable noDomain = table("APLB", "APLB", "STUDYID", "APID", "LBTESTCD");
        assertEquals("APLB", CdiscDomainResolver.cdiscDomainOf(noDomain).toUpperCase(Locale.ROOT),
                "the domain falls back to the member name");
        assertNull(classOf(memberKeyed(), noDomain, study(LB, noDomain)));
    }


    @Test
    void aParentNotInTheStudyIsClassifiedByItsCode()
    {
        assertEquals(FINDINGS, classOf(memberKeyed(), APLB, study(APLB)),
                "G-610: the code LB, keyed by the map");
    }


    @Test
    void aThreeCharacterApDomainIsNotAnApDataset()
    {
        IDataTable apx = table("APX", "APX", "STUDYID", "DOMAIN", "APID");
        IDataTable x = table("X", "X", "DOMAIN");
        MapBackedLibraryMetadataProvider withX = MapBackedLibraryMetadataProvider.builder()
                .datasetClass("X", FINDINGS).build();
        MetadataProvider keyed = memberKeyed(withX);
        assertNull(classOf(keyed, apx, study(x, apx)), "a domain of 4+ characters only");
    }


    @Test
    void theInheritanceIsSingleLevel()
    {
        IDataTable apap = table("APAPLB", "APAPLB", "STUDYID", "DOMAIN", "APID");
        assertNull(classOf(memberKeyed(), apap, study(LB, APLB, apap)),
                "APAPLB -> APLB, whose own AP-- step does not run again");
    }
}
