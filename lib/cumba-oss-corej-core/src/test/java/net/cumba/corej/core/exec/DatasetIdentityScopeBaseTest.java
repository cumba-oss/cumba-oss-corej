package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import net.cumba.corej.core.expr.CheckExpressionParser;
import net.cumba.corej.core.expr.eval.ExprCompiler;
import net.cumba.corej.core.expr.eval.Vector;
import net.cumba.corej.core.metadata.CdiscDomainResolver;
import net.cumba.datatable.IDataTable;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/**
 * {@code PLAN-engine-gap-split-domain-family-seq} SDF-T7 (SDF-D15, RV-P57 MED-5):
 * {@link DatasetIdentity#scopeBase} is the one value {@code Scope.Domains} matches against and
 * {@code ds_domain()} answers, so a {@code DOMAIN}-less split member the run's Define declares
 * {@code LB} answers {@code "LB"} in both — before, {@code ds_domain()} read no Define and answered
 * the file name while the scope placed the dataset in LB.
 */
class DatasetIdentityScopeBaseTest
{

    /** An inventory over named tables whose Define declares some members' domains. */
    private record Declaring(Map<String, IDataTable> tables,
            Map<String, String> declared) implements DatasetResolver.WithInventory
    {

        static Declaring of(Map<String, String> aDeclared, IDataTable... aTables)
        {
            Map<String, IDataTable> t = new LinkedHashMap<>();
            for (IDataTable table : aTables)
            {
                t.put(table.getMetaData().getName().toUpperCase(Locale.ROOT), table);
            }
            return new Declaring(t, aDeclared);
        }


        @Override
        public @Nullable IDataTable resolve(String aName)
        {
            return tables.get(aName.toUpperCase(Locale.ROOT));
        }


        @Override
        public Set<String> availableDatasets()
        {
            return tables.keySet();
        }


        @Override
        public @Nullable String declaredDomainOf(String aMemberName)
        {
            return declared.get(aMemberName.toUpperCase(Locale.ROOT));
        }
    }

    private static IDataTable blankDomain(String aName)
    {
        return RealTableFixture.of(aName).str("STUDYID", "S1").str("DOMAIN", "")
                .str("USUBJID", "S1-01").build();
    }


    private static Object dsDomain(String aCall, IDataTable aTable, DatasetResolver aResolver)
    {
        EvaluationContext ctx = EvaluationContext.builder().table(aTable).datasetResolver(aResolver)
                .build();
        Vector v = ExprCompiler.evaluateValueExpression(CheckExpressionParser.parse(aCall), ctx);
        return v.value(0).cell().getValue();
    }


    /** DatasetRuleResolver's inline scope-base logic before SDF-D15, for the equivalence pin. */
    private static String formerInline(IDataTable aTable, DatasetResolver aResolver)
    {
        String base = DatasetIdentity.unsplitNameFromData(aTable);
        String declared = CdiscDomainResolver.cdiscDomainOf(aTable, aResolver);
        return declared.equals(CdiscDomainResolver.cdiscDomainOf(aTable, null)) ? base : declared;
    }


    @Test
    void aDomainlessMemberTheDefineDeclaresIsItsDeclaredDomainInScopeAndInDsDomain()
    {
        IDataTable lbch = blankDomain("LBCH");
        IDataTable l = blankDomain("L");
        Declaring inv = Declaring.of(Map.of("LBCH", "LB", "L", "LB"), lbch, l);
        assertEquals("LB", DatasetIdentity.scopeBase(lbch, inv));
        assertEquals("LB", DatasetIdentity.scopeBase(l, inv));
        // red before the fix: "LBCH" / "L" (unsplitNameFromData, no Define)
        assertEquals("LB", dsDomain("ds_domain()", lbch, inv));
        assertEquals("LB", dsDomain("ds_domain()", l, inv));
    }


    @Test
    void aPopulatedDomainASuppDatasetAndTheNamedFormAreUnchanged()
    {
        IDataTable lbch = RealTableFixture.of("LBCH").str("DOMAIN", "LB").str("USUBJID", "S1")
                .build();
        IDataTable supp = RealTableFixture.of("SUPPLBCH").str("RDOMAIN", "LB").str("USUBJID", "S1")
                .build();
        IDataTable blank = blankDomain("LBHE");
        Declaring inv = Declaring.of(Map.of("LBHE", "LB"), lbch, supp, blank);
        assertEquals("LB", dsDomain("ds_domain()", lbch, inv), "the DOMAIN cell");
        assertEquals(DatasetIdentity.unsplitNameFromData(supp),
                DatasetIdentity.scopeBase(supp, inv),
                "a SUPP data set keeps SUPP + RDOMAIN, never cdiscDomainOf's answer");
        assertEquals(DatasetIdentity.unsplitNameFromData(supp), dsDomain("ds_domain()", supp, inv));
        // the named form keeps the data-driven read of the named dataset
        assertEquals(DatasetIdentity.unsplitNameFromData(blank),
                dsDomain("ds_domain(\"LBHE\", \"DATA\")", lbch, inv));
        assertEquals("LBHE", DatasetIdentity.scopeBase(blank, null), "no resolver, no Define");
        for (IDataTable t : List.of(lbch, supp, blank))
        {
            assertEquals(formerInline(t, inv), DatasetIdentity.scopeBase(t, inv),
                    t.getMetaData().getName());
        }
    }
}
