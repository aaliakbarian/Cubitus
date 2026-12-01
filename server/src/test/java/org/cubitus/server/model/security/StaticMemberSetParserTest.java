package org.cubitus.server.model.security;

import java.util.List;
import org.cubitus.server.ddl.AsslParseException;
import org.junit.Test;
import static org.junit.Assert.*;

public class StaticMemberSetParserTest {
    @Test public void acceptsOnlyExplicitBracketedMembersAndRetainsExactIdentity() {
        assertEquals(List.of("[Customer].[Name].&[A]]B]", "[Customer].[Name].[ Exact ]", "[D].[H].&[x]&[y]"),
            StaticMemberSetParser.parse(" { [Customer].[Name].&[A]]B], [Customer].[Name].[ Exact ], [D].[H].&[x]&[y] } "));
        assertEquals(List.of(), StaticMemberSetParser.parse("{}"));
        assertThrows(UnsupportedOperationException.class,
            () -> StaticMemberSetParser.parse("{[D].[H].[M]}").add("x"));
    }
    @Test public void rejectsDynamicCalculatedMalformedAndDuplicateMembers() {
        for (String expression : new String[] {null, "", "[D].[H].[M]", "{CurrentMember}",
            "{[D].[H].Members}", "StrToSet(UserName())", "{[D].[H].[M]:[D].[H].[N]}",
            "{[D].[H].[M] + [D].[H].[N]}", "{([D].[H].[M])}", "{[D].[H].[M],}",
            "{[D].[H].[M],[D].[H].[M]}", "{[D].[H].[M]} garbage", "{[D].[H].&[x]&}"}) {
            AsslParseException fault = assertThrows(expression, AsslParseException.class,
                () -> StaticMemberSetParser.parse(expression));
            assertEquals(AsslParseException.Category.UNSUPPORTED_FEATURE, fault.category());
        }
    }
}
