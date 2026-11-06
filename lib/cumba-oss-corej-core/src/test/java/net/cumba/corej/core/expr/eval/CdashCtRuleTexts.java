package net.cumba.corej.core.expr.eval;

/**
 * G-514 ({@code PLAN-corej-engine-cdash-codelist-synonyms} section 0): the two Check texts of
 * {@code COREJ-CDASH-4254} and its Info twin, <b>verbatim</b>, shared by every engine test that
 * runs them ({@code VarCodelistTermListsAccessorTest}, {@code CodelistTermListsRealStoreTest}) so
 * the tests and the rules round R authors cannot drift apart. The extensibility flag leads in both
 * (review H1): {@code compileAnd} stops at the first conjunct that empties the mask, and the
 * F-corej-ct-02 SKIP of an unresolved codelist is raised only inside the flag read.
 */
public final class CdashCtRuleTexts
{

    /**
     * {@code COREJ-CDASH-4254} (ERROR): not a term of a non-extensible codelist, or a
     * represented-but-not-submission value of an extensible one (EQ-1 (a)).
     */
    public static final String RULE_4254 = "(var_codelist_extensible(\"LIBRARY\") == false"
            + " or value() in var_codelist_term_synonyms(\"LIBRARY\")"
            + " or value() in var_codelist_term_pref_terms(\"LIBRARY\"))"
            + " and not empty(var_codelist_coded_values(\"LIBRARY\"))" + " and not empty(value())"
            + " and value() not in var_codelist_coded_values(\"LIBRARY\")";

    /**
     * The Info twin (INFO): an extensible codelist's field holds a value the codelist does not
     * represent at all.
     */
    public static final String RULE_TWIN = "var_codelist_extensible(\"LIBRARY\") == true"
            + " and not empty(var_codelist_coded_values(\"LIBRARY\"))" + " and not empty(value())"
            + " and value() not in var_codelist_coded_values(\"LIBRARY\")"
            + " and value() not in var_codelist_term_synonyms(\"LIBRARY\")"
            + " and value() not in var_codelist_term_pref_terms(\"LIBRARY\")";

    /** Section 4 row 6b: the 4254 conjuncts with the flag LAST — the hazard the guide documents. */
    public static final String RULE_4254_FLAG_LAST = "not empty(value())"
            + " and not empty(var_codelist_coded_values(\"LIBRARY\"))"
            + " and value() not in var_codelist_coded_values(\"LIBRARY\")"
            + " and (var_codelist_extensible(\"LIBRARY\") == false"
            + " or value() in var_codelist_term_synonyms(\"LIBRARY\")"
            + " or value() in var_codelist_term_pref_terms(\"LIBRARY\"))";

    private CdashCtRuleTexts()
    {
    }
}
