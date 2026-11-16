package net.cumba.corej.core.model;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

/** {@link ScenarioScope#of}: the entry carries the domain and the scenario it is made of. */
class ScenarioScopeOfTest
{

    @Test
    void anEntryCarriesItsDomainAndScenario()
    {
        ScenarioScope s = ScenarioScope.of("DM", "Birth date collection using a single date field");
        assertEquals("DM", s.getDomain());
        assertEquals("Birth date collection using a single date field", s.getScenario());
    }
}
