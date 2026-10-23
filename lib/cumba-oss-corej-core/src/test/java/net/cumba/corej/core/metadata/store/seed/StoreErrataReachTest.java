package net.cumba.corej.core.metadata.store.seed;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.cumba.corej.core.metadata.store.StoredClass;
import net.cumba.corej.core.metadata.store.StoredDataStructure;
import net.cumba.corej.core.metadata.store.StoredDataset;
import net.cumba.corej.core.metadata.store.StoredDomain;
import net.cumba.corej.core.metadata.store.StoredField;
import net.cumba.corej.core.metadata.store.StoredProduct;
import net.cumba.corej.core.metadata.store.StoredVariable;
import net.cumba.corej.core.metadata.store.StoredVariableSet;
import org.junit.jupiter.api.Test;

/**
 * {@link StoreErrata} locator and value-shape branches no other test reaches (CJ-2 W6 lane V): a
 * dataset published in two classes is corrected in both copies when they agree and is stale when
 * they differ, and an entry whose {@code expected} is not a list never applies. CJ-2 W7 lane F adds
 * the found-at-index-0 boundary of every locator and guard: a target that is the FIRST element of
 * its list is found (and an existing first element is a duplicate), never mistaken for absent.
 */
class StoreErrataReachTest
{

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static final String MODEL = "models/sdtm/1-7";

    private static final String ADAM = "standards/adam/adamig-1-3";

    private static StoreErrata register(String aEntriesJson) throws IOException
    {
        return StoreErrata.parse(MAPPER.readTree("{\"entries\": [" + aEntriesJson + "]}"));
    }


    private static StoredVariable var(String aName, String aLabel)
    {
        return StoredVariable.builder().name(aName).ordinal("1").label(aLabel).build();
    }


    /** A model whose RELREC dataset sits in two classes, with the given labels of RDOMAIN. */
    private static StoredProduct twoClassCopies(String aFirstLabel, String aSecondLabel)
    {
        StoredClass first = new StoredClass("Relationship", "Relationship", "1", List.of(),
                List.of(new StoredDataset("RELREC", "Related Records", "1", null,
                        List.of(var("RDOMAIN", aFirstLabel)), null, null)),
                null, List.of(), List.of(), List.of());
        StoredClass second = new StoredClass("Study Reference", "Study Reference", "2", List.of(),
                List.of(new StoredDataset("RELREC", "Related Records", "1", null,
                        List.of(var("RDOMAIN", aSecondLabel)), null, null)),
                null, List.of(), List.of(), List.of());
        return StoredProduct.builder().key(MODEL).classes(List.of(first, second)).build();
    }

    private static final String RELABEL = """
            {"id":"r.1","issue":"#1","product":"models/sdtm/1-7","kind":"set-attribute",
             "where":{"dataset":"RELREC","variable":"RDOMAIN"},"attribute":"label",
             "expected":"Related Domain Abbreviation","corrected":"Related Domain"}
            """;

    @Test
    void agreeingCopiesInTwoClassesAreBothCorrected() throws IOException
    {
        StoreErrata.Outcome out = register(RELABEL).apply(
                Map.of(MODEL,
                        twoClassCopies("Related Domain Abbreviation",
                                "Related Domain Abbreviation")),
                Set.of(), StoreErrata.SOURCE_PICKLE);

        assertEquals(List.of("r.1"), out.applied(), out.stale().toString());
        StoredProduct m = out.products().get(MODEL);
        assertEquals(List.of("Related Domain", "Related Domain"), m.classes().stream()
                .map(c -> c.datasets().get(0).variables().get(0).label()).toList());
    }


    @Test
    void differingCopiesInTwoClassesAreStale() throws IOException
    {
        StoredProduct diverged = twoClassCopies("Related Domain Abbreviation", "RDOMAIN (revised)");
        StoreErrata.Outcome out = register(RELABEL).apply(Map.of(MODEL, diverged), Set.of(),
                StoreErrata.SOURCE_PICKLE);

        assertEquals(List.of(), out.applied());
        assertEquals(1, out.stale().size(), out.stale().toString());
        assertTrue(
                out.stale().get(0).contains("the copies of RELREC.RDOMAIN in " + MODEL + " differ"),
                out.stale().get(0));
        assertEquals(diverged, out.products().get(MODEL));
    }


    /**
     * A remove-set whose {@code expected} variable list is not a list is malformed: it is stale,
     * never applied — not even to an empty set, whose variable list a missing expectation must not
     * match.
     */
    @Test
    void aRemoveSetWhoseExpectedIsNoListNeverApplies() throws IOException
    {
        StoredVariableSet empty = new StoredVariableSet("Empty", "Empty Set", "1", List.of(), null);
        StoredDataStructure bds = new StoredDataStructure("BDS", "Basic Data Structure", "1", "BDS",
                null, List.of(empty), null);
        StoredProduct adam = StoredProduct.builder().key(ADAM).dataStructures(List.of(bds)).build();

        StoreErrata.Outcome out = register("""
                {"id":"x.1","issue":"#2","product":"standards/adam/adamig-1-3","kind":"remove-set",
                 "where":{"structure":"BDS","set":"Empty"},"expected":"none"}
                """).apply(Map.of(ADAM, adam), Set.of(), StoreErrata.SOURCE_PICKLE);

        assertEquals(List.of(), out.applied());
        assertEquals(1, out.stale().size(), out.stale().toString());
        assertEquals(adam, out.products().get(ADAM));
    }

    // ------------------------------------------------------------------ CJ-2 W7: index 0 is found


    private static StoredField field(String aName, String aLabel)
    {
        return StoredField.builder().name(aName).ordinal("1").label(aLabel).build();
    }


    private static StoredVariable var(String aName, String aOrdinal, String aLabel)
    {
        return StoredVariable.builder().name(aName).ordinal(aOrdinal).label(aLabel).build();
    }


    private static StoreErrata.Outcome applyTo(StoredProduct aProduct, String aEntriesJson)
        throws IOException
    {
        return register(aEntriesJson).apply(Map.of(aProduct.key(), aProduct), Set.of(),
                StoreErrata.SOURCE_PICKLE);
    }


    /** An ADaM-shaped product: BDS with the sets Flag (first) and Population Indicators. */
    private static StoredProduct bds()
    {
        StoredVariableSet flags = new StoredVariableSet("Flag", "Flag Variables", "1",
                List.of(var("ABLFL", "1", "Baseline Record Flag")), null);
        StoredVariableSet pop = new StoredVariableSet("Population Indicators", "Population", "2",
                List.of(var("ITTRFL", "1", "ITT Record Flag"),
                        var("SAFRFL", "2", "Safety Record Flag")),
                null);
        return StoredProduct
                .builder().key(ADAM).dataStructures(List.of(new StoredDataStructure("BDS",
                        "Basic Data Structure", "1", "BDS", null, List.of(flags, pop), null)))
                .build();
    }


    /** A CDASH-model-shaped product: class Findings (--OBJ first) and the domains given. */
    private static StoredProduct cdashModel(List<StoredDomain> aDomains)
    {
        StoredDomain ae = new StoredDomain("AE", "Adverse Events", "1", null,
                List.of(field("AETERM", "Adverse Event Term"), field("AESEV", "Severity")));
        StoredClass findings = new StoredClass("Findings", "Findings", "1", List.of(), List.of(),
                null, List.of(ae), List.of(),
                List.of(field("--OBJ", "Object of the Observation"), field("--ORRES", "Result")));
        return StoredProduct.builder().key("models/cdash/1-0").classes(List.of(findings))
                .domains(aDomains).build();
    }


    private static StoredProduct cdashModel()
    {
        return cdashModel(List.of(new StoredDomain("DM", "Demographics", "1", null,
                List.of(field("SITEID", "Site")))));
    }


    @Test
    void addVariableAfterTheFirstClassVariableInsertsSecond() throws IOException
    {
        StoredClass events = new StoredClass("Events", "Events", "1",
                List.of(var("--TERM", "1", "Reported Term"), var("--CAT", "2", "Category")),
                List.of(), null, List.of(), List.of(), List.of());
        StoredProduct model = StoredProduct.builder().key(MODEL).classes(List.of(events)).build();

        StoreErrata.Outcome out = applyTo(model, """
                {"id":"a.9","issue":"#3","product":"models/sdtm/1-7","kind":"add-variable",
                 "where":{"class":"Events"},"after":"--TERM","variable":{"name":"--NEW"}}
                """);

        assertEquals(List.of("a.9"), out.applied(), out.stale().toString());
        List<StoredVariable> vars = out.products().get(MODEL).classes().get(0).classVariables();
        assertEquals(List.of("--TERM:1", "--NEW:2", "--CAT:3"),
                vars.stream().map(v -> v.name() + ":" + v.ordinal()).toList());
    }


    @Test
    void addFieldNamingTheFirstExistingFieldIsStale() throws IOException
    {
        StoredProduct product = cdashModel();
        StoreErrata.Outcome out = applyTo(product, """
                {"id":"f.9","issue":"#4","product":"models/cdash/1-0","kind":"add-field",
                 "where":{"class":"Findings","domain":"AE"},"field":{"name":"AETERM"}}
                """);

        assertEquals(List.of(), out.applied());
        assertEquals(1, out.stale().size(), out.stale().toString());
        assertTrue(out.stale().get(0).contains("AETERM is already a field of domain AE"),
                out.stale().get(0));
        assertEquals(product, out.products().get("models/cdash/1-0"));
    }


    @Test
    void removeSetRemovesTheFirstSet() throws IOException
    {
        StoreErrata.Outcome out = applyTo(bds(), """
                {"id":"o.9","issue":"#5","product":"standards/adam/adamig-1-3","kind":"remove-set",
                 "where":{"structure":"BDS","set":"Flag"},"expected":["ABLFL"]}
                """);

        assertEquals(List.of("o.9"), out.applied(), out.stale().toString());
        assertEquals(List.of("Population Indicators"), out.products().get(ADAM).dataStructures()
                .get(0).variableSets().stream().map(StoredVariableSet::name).toList());
    }


    @Test
    void theFirstSetAndTheFirstVariableOfASetAreLocated() throws IOException
    {
        StoreErrata.Outcome out = applyTo(bds(),
                """
                        {"id":"l.1","issue":"#6","product":"standards/adam/adamig-1-3","kind":"set-attribute",
                         "where":{"structure":"BDS","set":"Flag"},"attribute":"label",
                         "expected":"Flag Variables","corrected":"Flags"},
                        {"id":"l.2","issue":"#6","product":"standards/adam/adamig-1-3","kind":"set-attribute",
                         "where":{"structure":"BDS","set":"Population Indicators","variable":"ITTRFL"},
                         "attribute":"label","expected":"ITT Record Flag","corrected":"Intent-To-Treat Flag"}
                        """);

        assertEquals(List.of("l.1", "l.2"), out.applied(), out.stale().toString());
        List<StoredVariableSet> sets = out.products().get(ADAM).dataStructures().get(0)
                .variableSets();
        assertEquals("Flags", sets.get(0).label());
        assertEquals(List.of("Intent-To-Treat Flag", "Safety Record Flag"),
                sets.get(1).variables().stream().map(StoredVariable::label).toList());
    }


    @Test
    void theFirstFieldOfAClassDomainAndOfTheClassModelFieldsAreLocated() throws IOException
    {
        StoreErrata.Outcome out = applyTo(cdashModel(), """
                {"id":"l.3","issue":"#7","product":"models/cdash/1-0","kind":"set-attribute",
                 "where":{"class":"Findings","domain":"AE","field":"AETERM"},"attribute":"label",
                 "expected":"Adverse Event Term","corrected":"Reported Term"},
                {"id":"l.4","issue":"#7","product":"models/cdash/1-0","kind":"set-attribute",
                 "where":{"class":"Findings","field":"--OBJ"},"attribute":"label",
                 "expected":"Object of the Observation","corrected":"Object"}
                """);

        assertEquals(List.of("l.3", "l.4"), out.applied(), out.stale().toString());
        StoredClass findings = out.products().get("models/cdash/1-0").classes().get(0);
        assertEquals(List.of("Reported Term", "Severity"),
                findings.domains().get(0).fields().stream().map(StoredField::label).toList());
        assertEquals(List.of("Object", "Result"),
                findings.cdashModelFields().stream().map(StoredField::label).toList());
    }


    /**
     * A move into the product's FIRST domain finds it: no create flag is needed, the domain keeps
     * its fields and gains the moved one, and no second copy of it is appended.
     */
    @Test
    void moveFieldIntoTheFirstExistingDomainExtendsIt() throws IOException
    {
        StoreErrata.Outcome out = applyTo(cdashModel(),
                """
                        {"id":"m.9","issue":"#8","product":"models/cdash/1-0","kind":"move-field",
                         "field":"--OBJ","from":{"class":"Findings"},"to":{"domain":"DM"},"createDomain":false},
                        {"id":"m.10","issue":"#8","product":"models/cdash/1-0","kind":"move-field",
                         "field":"--ORRES","from":{"class":"Findings"},"to":{"domain":"DM"},"createDomain":true}
                        """);

        assertEquals(List.of("m.9", "m.10"), out.applied(), out.stale().toString());
        StoredProduct m = out.products().get("models/cdash/1-0");
        assertEquals(List.of("DM"), m.domains().stream().map(StoredDomain::name).toList());
        assertEquals(List.of("SITEID", "--OBJ", "--ORRES"),
                m.domains().get(0).fields().stream().map(StoredField::name).toList());
        assertEquals("Demographics", m.domains().get(0).label());
        assertEquals(List.of(), m.classes().get(0).cdashModelFields());
    }


    @Test
    void moveFieldWhoseNameIsTheTargetDomainsFirstFieldIsStale() throws IOException
    {
        StoredProduct product = cdashModel(List.of(new StoredDomain("FA", "Findings About", "1",
                null, List.of(field("--OBJ", "Object"), field("FATEST", "Test")))));
        StoreErrata.Outcome out = applyTo(product, """
                {"id":"m.11","issue":"#9","product":"models/cdash/1-0","kind":"move-field",
                 "field":"--OBJ","from":{"class":"Findings"},"to":{"domain":"FA"}}
                """);

        assertEquals(List.of(), out.applied());
        assertEquals(1, out.stale().size(), out.stale().toString());
        assertTrue(out.stale().get(0).contains("--OBJ is already a field of domain FA"),
                out.stale().get(0));
        assertEquals(product, out.products().get("models/cdash/1-0"));
    }
}
