package net.cumba.corej.ruletest.cdt.ruletest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import net.cumba.corej.core.exec.MetadataProvider;
import net.cumba.corej.ruletest.cdt.CdtLoader;
import net.cumba.datatable.view.OverlayDataTable;
import org.junit.jupiter.api.Test;

/**
 * The {@code .cdt} declared-tier decorator: its two declared-tier accessors, its static declaration
 * readers, {@link ScenarioDeclaredScopeProvider#install}'s slot choice and refusal, and the
 * delegation contract — every {@link MetadataProvider} method reaches the wrapped provider with the
 * caller's arguments and returns the wrapped provider's answer. The class javadoc names the failure
 * that contract guards against (Fix #368 / #369: an inherited interface default silently disabled
 * the path under test in every scenario).
 */
class ScenarioDeclaredScopeProviderTest
{

    private static final String BDS = "BASIC DATA STRUCTURE";

    private static final String OCCDS = "OCCURRENCE DATA STRUCTURE";

    /**
     * A {@link MetadataProvider} whose every method answers a value unique to that method (and, for
     * a boolean, the configured flag) and records the arguments of the last call.
     */
    private static final class Recorder
    {

        private final boolean flag;

        private Method lastMethod;

        private Object[] lastArgs;

        private Object lastAnswer;

        private final MetadataProvider provider;

        Recorder(boolean aFlag)
        {
            flag = aFlag;
            provider = (MetadataProvider) Proxy
                    .newProxyInstance(MetadataProvider.class.getClassLoader(), new Class<?>[]
                    {
                            MetadataProvider.class
                    }, (proxy, method, args) ->
                    {
                        if (method.getDeclaringClass() == Object.class)
                        {
                            return switch (method.getName())
                            {
                            case "equals" -> proxy == args[0];
                            case "hashCode" -> System.identityHashCode(proxy);
                            default -> "Recorder";
                            };
                        }
                        lastMethod = method;
                        lastArgs = args == null ? new Object[0] : args;
                        lastAnswer = answerFor(method, flag);
                        return lastAnswer;
                    });
        }
    }

    private static Object answerFor(Method aMethod, boolean aFlag)
    {
        Class<?> type = aMethod.getReturnType();
        String tag = "answer of " + aMethod.getName()
                + Arrays.toString(aMethod.getParameterTypes());
        if (type == boolean.class)
        {
            return aFlag;
        }
        if (type == String.class)
        {
            return tag;
        }
        if (type == List.class)
        {
            return new ArrayList<>(List.of(tag));
        }
        if (type == Map.class)
        {
            return new HashMap<>(Map.of("key", tag));
        }
        if (type == Optional.class)
        {
            return Optional.of(tag);
        }
        if (type == net.cumba.corej.core.exec.QualifierLabel.class)
        {
            // G-400 (PLAN-corej-engine-sdtm-increment-gaps): a distinct, tagged answer
            return new net.cumba.corej.core.exec.QualifierLabel.Label(tag);
        }
        if (type == net.cumba.corej.core.exec.QualifierName.class)
        {
            // G-414 (PLAN-engine-model-qualifier-fragment): a distinct, tagged answer
            return new net.cumba.corej.core.exec.QualifierName.Name(tag);
        }
        if (type == net.cumba.corej.core.exec.CodetableAnswer.class)
        {
            // G-350: a distinct, tagged answer
            return new net.cumba.corej.core.exec.CodetableAnswer.Pairings(
                    Map.of(List.of(tag), List.of(tag)));
        }
        if (type == net.cumba.corej.core.exec.CdashScenarioRoster.class)
        {
            // DS-D3: a bound roster of its own, so a decorator answering NONE is seen
            return net.cumba.corej.core.exec.CdashScenarioRoster.of(tag, List.of());
        }
        if (type == net.cumba.corej.core.exec.CdashModel.class)
        {
            // G-513 (PLAN-corej-engine-pack-l-gaps P3): a bound Model of its own, so a decorator
            // answering NONE is seen
            return net.cumba.corej.core.exec.CdashModel.of(tag, Map.of());
        }
        if (type == net.cumba.corej.core.exec.DefineStandardReference.class)
        {
            // EG-FSC-01 (PLAN-corej-engine-pack-l-gaps P4): an answer other than the interface
            // default NOT_SERVED, so a decorator that inherits the default is seen
            return net.cumba.corej.core.exec.DefineStandardReference.NON_STANDARD;
        }
        if (type == net.cumba.corej.core.exec.ReferenceTermsAnswer.class)
        {
            // PLAN-feature-store-iso3166-countries P2: a served answer of its own, never the
            // interface default NO_STORE, so a decorator that inherits the default is seen
            return net.cumba.corej.core.exec.ReferenceTermsAnswer.served(List.of(tag));
        }
        throw new AssertionError("no answer for return type " + type + " of " + aMethod);
    }


    private static Object argumentFor(Class<?> aType, int aIndex, OverlayDataTable aTable)
    {
        String tag = "arg" + aIndex;
        if (aType == String.class)
        {
            return tag;
        }
        if (aType == List.class)
        {
            return new ArrayList<>(List.of(tag));
        }
        if (aType == Set.class)
        {
            return Set.of(tag);
        }
        if (aType.isInstance(aTable))
        {
            return aTable;
        }
        if (aType == net.cumba.cdisc.metadata.store.CodetableRole.class)
        {
            // G-350: a role other than the default, so a decorator that drops it is seen
            return net.cumba.cdisc.metadata.store.CodetableRole.UNIT;
        }
        if (aType == net.cumba.corej.core.exec.CdashPlacement.class)
        {
            // PLAN-corej-engine-cdash-scenarios DS-D14: a placement of its own, which the
            // decorator may only pass on
            return net.cumba.corej.core.exec.CdashPlacement.undeclared("X" + aIndex);
        }
        if (aType == net.cumba.corej.core.exec.LibraryRead.class)
        {
            // PLAN-corej-engine-cdash-metadata C-8b: a read other than the first, so a decorator
            // that substitutes one is seen
            return net.cumba.corej.core.exec.LibraryRead.MODEL;
        }
        if (aType.isInterface())
        {
            // DatasetResolver: a sentinel of its own, which the decorator may only pass on.
            return Proxy.newProxyInstance(aType.getClassLoader(), new Class<?>[]
            {
                    aType
            }, (proxy, method, args) ->
            {
                if (method.getDeclaringClass() == Object.class)
                {
                    return switch (method.getName())
                    {
                    case "equals" -> proxy == args[0];
                    case "hashCode" -> System.identityHashCode(proxy);
                    default -> "sentinel " + aType.getSimpleName() + aIndex;
                    };
                }
                throw new AssertionError("the decorator called " + method);
            });
        }
        throw new AssertionError("no argument for parameter type " + aType);
    }


    private static OverlayDataTable table(String aDatasetLine, String... aColumns)
    {
        StringBuilder cdt = new StringBuilder(aDatasetLine).append('\n');
        for (String column : aColumns)
        {
            cdt.append("col ").append(column).append(" type=Char\n");
        }
        cdt.append("---\n");
        cdt.append(String.join(" | ", Collections.nCopies(aColumns.length, "x"))).append('\n');
        return CdtLoader.parse(cdt.toString(), "ScenarioDeclaredScopeProviderTest");
    }


    @Test
    void everyProviderMethodIsDelegatedWithItsArgumentsAndAnswer() throws Exception
    {
        OverlayDataTable undeclared = table("dataset DM", "USUBJID");
        Set<String> checked = new TreeSet<>();
        for (boolean flag : new boolean[]
        {
                true, false
        })
        {
            Recorder base = new Recorder(flag);
            MetadataProvider decorator = ScenarioDeclaredScopeProvider.wrap(undeclared,
                    base.provider);
            for (Method method : MetadataProvider.class.getMethods())
            {
                if (Modifier.isStatic(method.getModifiers()))
                {
                    continue;
                }
                Class<?>[] types = method.getParameterTypes();
                Object[] args = new Object[types.length];
                for (int i = 0; i < types.length; i++)
                {
                    args[i] = argumentFor(types[i], i, undeclared);
                }
                base.lastMethod = null;
                Object answer;
                try
                {
                    answer = method.invoke(decorator, args);
                }
                catch (InvocationTargetException e)
                {
                    throw new AssertionError(method + " threw", e.getCause());
                }
                assertEquals(method, base.lastMethod, method + " must reach the wrapped provider");
                assertEquals(Arrays.asList(args), Arrays.asList(base.lastArgs),
                        method + " must pass the caller's arguments on");
                for (int i = 0; i < args.length; i++)
                {
                    assertSame(args[i], base.lastArgs[i], method + " argument " + i);
                }
                assertEquals(base.lastAnswer, answer, method + " must answer the wrapped answer");
                checked.add(method.getName());
            }
        }
        // Sanity: the walk reached the declared-tier pair, abstract leaf reads and the defaults
        // whose omission was Fix #368 / #369 / the getCodelist miss.
        assertTrue(
                checked.containsAll(List.of("getDeclaredDatasetClass", "getDeclaredSubClasses",
                        "getRequiredVariables", "supportsStructureKeyedVariables",
                        "isLibraryUnavailable", "getRequiredVariablesForStructure", "getCodelist",
                        "getCodelistsOfClass", "getDatasetClass", "isCodelistListExtensible",
                        "cdashModel", "getDefineStandardReference", "getBoundCtCodelists")),
                checked.toString());
    }


    @Test
    void declaredClassAnswersForThePrimaryDatasetCaseInsensitively()
    {
        Recorder base = new Recorder(true);
        MetadataProvider decorator = ScenarioDeclaredScopeProvider
                .wrap(table("dataset ADXX class=BDS", "USUBJID"), base.provider);

        assertEquals(BDS, decorator.getDeclaredDatasetClass("adxx"));
        assertNull(base.lastMethod, "the declared answer must not consult the wrapped provider");

        assertEquals("answer of getDeclaredDatasetClass[class java.lang.String]",
                decorator.getDeclaredDatasetClass("ADYY"));
        assertEquals("ADYY", base.lastArgs[0]);
    }


    @Test
    void declaredSubclassesAnswerForThePrimaryDatasetOnly()
    {
        Recorder base = new Recorder(true);
        MetadataProvider decorator = ScenarioDeclaredScopeProvider
                .wrap(table("dataset ADAE subclass=AE", "USUBJID"), base.provider);

        assertEquals(List.of("ADVERSE EVENT"), decorator.getDeclaredSubClasses("adae"));
        assertNull(base.lastMethod);

        assertEquals(List.of("answer of getDeclaredSubClasses[class java.lang.String]"),
                decorator.getDeclaredSubClasses("ADLB"));
        assertEquals("ADLB", base.lastArgs[0]);
        // No structure / class declaration: the class accessor delegates even for the primary.
        assertEquals("answer of getDeclaredDatasetClass[class java.lang.String]",
                decorator.getDeclaredDatasetClass("ADAE"));
    }


    /**
     * J-a fold R4 MED: the define-only subclass accessor answers the primary's {@code subclass=}
     * declaration itself and delegates every other name to the base — the base's own
     * {@code getDefineDeclaredSubClasses}, never the merged {@code getDeclaredSubClasses}. The
     * guard ledger's {@code NOT_YET_ENFORCED} row names this test.
     */
    @Test
    void defineDeclaredSubclassesAnswerForThePrimaryAndDelegateTheRest()
    {
        Recorder base = new Recorder(true);
        MetadataProvider decorator = ScenarioDeclaredScopeProvider
                .wrap(table("dataset ADAE subclass=AE", "USUBJID"), base.provider);
        assertEquals(List.of("ADVERSE EVENT"), decorator.getDefineDeclaredSubClasses("adae"));
        assertNull(base.lastMethod, "the primary's declaration needs no base");
        assertEquals(List.of("answer of getDefineDeclaredSubClasses[class java.lang.String]"),
                decorator.getDefineDeclaredSubClasses("ADLB"));
        assertEquals("getDefineDeclaredSubClasses", base.lastMethod.getName(),
                "delegated to the define-only accessor, not to the merged one");
        assertEquals("ADLB", base.lastArgs[0]);
    }


    @Test
    void anUndeclaredPrimaryDelegatesBothDeclaredTierAccessors()
    {
        Recorder base = new Recorder(true);
        MetadataProvider decorator = ScenarioDeclaredScopeProvider
                .wrap(table("dataset ADXX class=BDS", "USUBJID"), base.provider);
        // Declared class, no subclass: the subclass accessor delegates for the primary itself.
        assertEquals(List.of("answer of getDeclaredSubClasses[class java.lang.String]"),
                decorator.getDeclaredSubClasses("ADXX"));
    }


    @Test
    void effectiveDeclaredStructurePrefersTheExplicitStructureOverTheClass()
    {
        assertEquals(OCCDS, ScenarioDeclaredScopeProvider
                .effectiveDeclaredStructure(table("dataset ADXX structure=OCCDS class=BDS", "A")));
        assertEquals(BDS, ScenarioDeclaredScopeProvider
                .effectiveDeclaredStructure(table("dataset ADXX class=BDS", "A")));
        assertNull(ScenarioDeclaredScopeProvider
                .effectiveDeclaredStructure(table("dataset LB class=FINDINGS", "A")));
        assertNull(
                ScenarioDeclaredScopeProvider.effectiveDeclaredStructure(table("dataset LB", "A")));
    }


    @Test
    void declarationReaders()
    {
        OverlayDataTable both = table("dataset ADAE structure=OCCDS subclass=AE", "A");
        assertEquals(OCCDS, ScenarioDeclaredScopeProvider.declaredStructure(both));
        assertEquals(List.of("ADVERSE EVENT"),
                ScenarioDeclaredScopeProvider.declaredSubclasses(both));
        assertTrue(ScenarioDeclaredScopeProvider.declaresAdamScope(both));

        OverlayDataTable subclassOnly = table("dataset ADAE subclass=AE", "A");
        assertNull(ScenarioDeclaredScopeProvider.declaredStructure(subclassOnly));
        assertTrue(ScenarioDeclaredScopeProvider.declaresAdamScope(subclassOnly));

        OverlayDataTable classOnly = table("dataset ADXX class=BDS", "A");
        assertEquals(List.of(), ScenarioDeclaredScopeProvider.declaredSubclasses(classOnly));
        assertFalse(ScenarioDeclaredScopeProvider.declaresAdamScope(classOnly));
    }


    @Test
    void aClassDerivedStructureNeedsDeliveryOnlyWhenScopedObservableAndNotRedundant()
    {
        // ADXX with no structural column: the columns alone say ADAM OTHER, the class says BDS.
        OverlayDataTable contradicting = table("dataset ADXX class=BDS", "USUBJID", "STUDYID");
        assertTrue(ScenarioDeclaredScopeProvider.needsClassDerivedDelivery(contradicting, true));
        assertFalse(ScenarioDeclaredScopeProvider.needsClassDerivedDelivery(contradicting, false),
                "a rule without Data_Structures / Subclasses scope never reads the declared tier");

        // PARAMCD makes the columns say BDS already: the declaration is redundant.
        OverlayDataTable redundant = table("dataset ADXX class=BDS", "USUBJID", "PARAMCD");
        assertFalse(ScenarioDeclaredScopeProvider.needsClassDerivedDelivery(redundant, true));
        // The redundancy test reads every column, the last one included.
        OverlayDataTable redundantLast = table("dataset ADXX class=BDS", "USUBJID", "STUDYID",
                "AVAL");
        assertFalse(ScenarioDeclaredScopeProvider.needsClassDerivedDelivery(redundantLast, true));

        // An explicit structure= is delivered by the declared-scope route, not this one.
        assertFalse(ScenarioDeclaredScopeProvider.needsClassDerivedDelivery(
                table("dataset ADXX structure=BDS class=BDS", "USUBJID"), true));
        // A class that is no ADaM structure derives nothing.
        assertFalse(ScenarioDeclaredScopeProvider
                .needsClassDerivedDelivery(table("dataset LB class=FINDINGS", "USUBJID"), true));
    }


    @Test
    void installLeavesBothSlotsUntouchedWithoutADeclaration()
    {
        MetadataProvider library = new Recorder(true).provider;
        MetadataProvider define = new Recorder(true).provider;
        ScenarioDeclaredScopeProvider.Slots slots = ScenarioDeclaredScopeProvider
                .install(table("dataset DM", "USUBJID"), library, define, "s.cdt", true);
        assertSame(library, slots.library());
        assertSame(define, slots.define());

        ScenarioDeclaredScopeProvider.Slots empty = ScenarioDeclaredScopeProvider
                .install(table("dataset DM", "USUBJID"), null, null, "s.cdt", true);
        assertNull(empty.library());
        assertNull(empty.define());
    }


    @Test
    void installDecoratesTheDefineSlotFirst()
    {
        Recorder library = new Recorder(true);
        Recorder define = new Recorder(true);
        ScenarioDeclaredScopeProvider.Slots slots = ScenarioDeclaredScopeProvider.install(
                table("dataset ADAE structure=OCCDS", "USUBJID"), library.provider, define.provider,
                "s.cdt", true);
        assertSame(library.provider, slots.library());
        assertNotSame(define.provider, slots.define());
        assertEquals(OCCDS, slots.define().getDeclaredDatasetClass("ADAE"));
        assertEquals(List.of("answer of getColumnOrder[class java.lang.String]"),
                slots.define().getColumnOrder("ADAE"));
        assertEquals("getColumnOrder", define.lastMethod.getName());
        assertNull(library.lastMethod);
    }


    @Test
    void installDecoratesTheLibrarySlotWhenThereIsNoDefine()
    {
        Recorder library = new Recorder(true);
        ScenarioDeclaredScopeProvider.Slots slots = ScenarioDeclaredScopeProvider.install(
                table("dataset ADAE subclass=AE", "USUBJID"), library.provider, null, "s.cdt",
                true);
        assertNull(slots.define());
        assertNotSame(library.provider, slots.library());
        assertEquals(List.of("ADVERSE EVENT"), slots.library().getDeclaredSubClasses("ADAE"));
        assertEquals(List.of("answer of getColumnOrder[class java.lang.String]"),
                slots.library().getColumnOrder("ADAE"));
        assertEquals("getColumnOrder", library.lastMethod.getName());
    }


    @Test
    void installDeliversAContradictingClassDeclarationForAnAdamScopedRule()
    {
        Recorder define = new Recorder(true);
        OverlayDataTable contradicting = table("dataset ADXX class=BDS", "USUBJID");
        ScenarioDeclaredScopeProvider.Slots slots = ScenarioDeclaredScopeProvider
                .install(contradicting, null, define.provider, "s.cdt", true);
        assertEquals(BDS, slots.define().getDeclaredDatasetClass("ADXX"));
        assertNull(define.lastMethod);

        // Not ADaM-scoped: nothing to deliver, and no carrier is demanded.
        ScenarioDeclaredScopeProvider.Slots untouched = ScenarioDeclaredScopeProvider
                .install(contradicting, null, null, "s.cdt", false);
        assertNull(untouched.library());
        assertNull(untouched.define());
    }


    @Test
    void installRefusesADeclarationWithoutACarrierBlock()
    {
        ScenarioDeclaredScopeProvider.MissingCarrierException e = assertThrows(
                ScenarioDeclaredScopeProvider.MissingCarrierException.class,
                () -> ScenarioDeclaredScopeProvider.install(
                        table("dataset ADAE structure=OCCDS", "USUBJID"), null, null, "s.cdt",
                        false));
        assertTrue(e.getMessage().startsWith("s.cdt: dataset ADAE declares structure= / subclass="),
                e.getMessage());
        assertTrue(
                e.getMessage().endsWith(
                        " or '#library …' when the rule needs Library metadata" + " anyway."),
                e.getMessage());
    }
}
