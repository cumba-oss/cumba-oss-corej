package net.cumba.corej.core.model;

/**
 * One id merged into a rule ({@code Rule.getFormerScopes()}, {@code
 * PLAN-bugfix-corej-rule-per-domain-copies} B2): the removed id, its map class and a scope-only
 * rule carrying the removed rule's own {@code Scope} (the scope matcher reads a rule's
 * {@code Scope} and nothing else).
 *
 * @param id
 *            the removed rule id
 * @param mapClass
 *            the map row's class ({@code UNION}, {@code GENERALISED}, …)
 * @param scopeRule
 *            a rule whose only content is the removed rule's {@code Scope}
 */
public record FormerScope(String id, String mapClass, Rule scopeRule)
{
}
