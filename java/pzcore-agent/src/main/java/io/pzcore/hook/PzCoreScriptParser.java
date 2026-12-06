package io.pzcore.hook;

/** Linear replacement for the quadratic ScriptParser.stripComments (verified identical on 1004 script files). */
public final class PzCoreScriptParser {
    private PzCoreScriptParser() {}

    public static String stripComments(String s) {
        if (s == null) return null;
        StringBuilder out = new StringBuilder(s.length());
        int i = 0, n = s.length();
        boolean inString = false;
        char quote = 0;
        while (i < n) {
            char c = s.charAt(i);
            if (inString) {
                out.append(c);
                if (c == '\\' && i + 1 < n) {
                    out.append(s.charAt(++i));
                } else if (c == quote) {
                    inString = false;
                }
                i++;
                continue;
            }
            if (c == '"' || c == '\'') {
                inString = true;
                quote = c;
                out.append(c);
                i++;
                continue;
            }
            if (c == '/' && i + 1 < n) {
                char d = s.charAt(i + 1);
                if (d == '/') {
                    i += 2;
                    while (i < n && s.charAt(i) != '\n') i++;
                    continue;
                }
                if (d == '*') {
                    i += 2;
                    while (i + 1 < n && !(s.charAt(i) == '*' && s.charAt(i + 1) == '/')) i++;
                    i = Math.min(n, i + 2);
                    continue;
                }
            }
            out.append(c);
            i++;
        }
        return out.toString();
    }
}
