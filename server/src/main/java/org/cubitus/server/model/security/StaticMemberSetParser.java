package org.cubitus.server.model.security;

import java.util.*;

/** A bounded set-literal grammar, not an MDX evaluator. Bracket escapes and composite keys are supported. */
public final class StaticMemberSetParser {
    private final String input; private int cursor;
    private StaticMemberSetParser(String input) { this.input = input; }
    public static List<String> parse(String expression) {
        if (expression == null || expression.length() > 65536) throw ManagedRole.invalid();
        return new StaticMemberSetParser(expression).set();
    }
    private List<String> set() {
        take('{'); List<String> members = new ArrayList<>(); Set<String> unique = new HashSet<>();
        if (!peek('}')) {
            do {
                String name = identifier(); if (!unique.add(name) || members.size() >= 10000) throw ManagedRole.invalid();
                members.add(name); if (!peek(',')) break; take(',');
            } while (true);
        }
        take('}'); space(); if (cursor != input.length()) throw ManagedRole.invalid(); return List.copyOf(members);
    }
    private String identifier() {
        StringBuilder name = new StringBuilder(bracket()); int segments = 1;
        while (peek('.')) {
            take('.'); name.append('.'); segments++;
            if (peek('&')) {
                do { take('&'); name.append('&').append(bracket()); } while (peek('&'));
            } else name.append(bracket());
        }
        if (segments < 2) throw ManagedRole.invalid();
        return name.toString();
    }
    private String bracket() {
        space(); int start = cursor; take('['); boolean content = false;
        while (cursor < input.length()) {
            char next = input.charAt(cursor++);
            if (Character.isISOControl(next)) throw ManagedRole.invalid();
            if (next == ']') {
                if (cursor < input.length() && input.charAt(cursor) == ']') { cursor++; content = true; }
                else { if (!content) throw ManagedRole.invalid(); return input.substring(start, cursor); }
            } else content = true;
        }
        throw ManagedRole.invalid();
    }
    private void space() { while (cursor < input.length() && Character.isWhitespace(input.charAt(cursor))) cursor++; }
    private boolean peek(char expected) { space(); return cursor < input.length() && input.charAt(cursor) == expected; }
    private void take(char expected) { if (!peek(expected)) throw ManagedRole.invalid(); cursor++; }
}
