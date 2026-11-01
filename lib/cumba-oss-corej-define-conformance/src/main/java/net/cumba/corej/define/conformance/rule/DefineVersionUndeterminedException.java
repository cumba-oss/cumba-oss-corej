package net.cumba.corej.define.conformance.rule;

/**
 * The Define-XML version of the document could not be determined and the caller stated none — and
 * the version selects the rule package, so the run cannot choose one
 * ({@code PLAN-define-check-version-display} DV4, the engine half).
 *
 * <p>
 * A subtype of {@link DefineRuleSelectionException}, so every existing catch site still sees a
 * selection failure (the CLI keeps its usage-error mapping, exit 2). It has its own type for the
 * same reason as {@link DefineFamilySelectionException}: the corpus is fine, the remedy is the
 * caller's — state the version — and a front end that appends "point {@code COREJ_DEFINE_RULES_DIR}
 * at the packaged rules directory" to a selection failure, or prefixes it "rules could not be
 * loaded", must report this one by the engine's message alone. It is a sibling of
 * {@link DefineFamilySelectionException}, not a subtype: no family was selected wrongly.
 * </p>
 */
public class DefineVersionUndeterminedException extends DefineRuleSelectionException
{

    private static final long serialVersionUID = 1L;

    /**
     * Creates the exception.
     *
     * @param aMessage
     *            the engine's message naming the document and the remedy
     */
    public DefineVersionUndeterminedException(String aMessage)
    {
        super(aMessage);
    }

}
