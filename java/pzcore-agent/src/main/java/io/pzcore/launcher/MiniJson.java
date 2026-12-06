package io.pzcore.launcher;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Minimal JSON parser/serializer for launcher config/state files (java.base only). */
final class MiniJson {
    private final String s;
    private int i;

    private MiniJson(String s) { this.s = s; }

    static Object parse(String s) {
        MiniJson p = new MiniJson(s);
        Object v = p.readValue();
        p.ws();
        if (p.i != p.s.length()) throw new IllegalArgumentException("trailing JSON at " + p.i);
        return v;
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> obj(Object v) { return (Map<String, Object>) v; }
    @SuppressWarnings("unchecked")
    static List<Object> arr(Object v) { return (List<Object>) v; }
    static String str(Object v) { return v == null ? null : String.valueOf(v); }

    static String stringify(Object v) {
        StringBuilder b = new StringBuilder();
        write(v, b, 0);
        return b.toString();
    }

    static String pretty(Object v) {
        StringBuilder b = new StringBuilder();
        write(v, b, 0);
        b.append('\n');
        return b.toString();
    }

    private void ws() { while (i < s.length()) { char c = s.charAt(i); if (c==' '||c=='\n'||c=='\r'||c=='\t') i++; else break; } }

    private Object readValue() {
        ws();
        if (i >= s.length()) throw err("unexpected end");
        char c = s.charAt(i);
        if (c == '{') return readObj();
        if (c == '[') return readArr();
        if (c == '"') return readStr();
        if (c == 't') return readLit("true", Boolean.TRUE);
        if (c == 'f') return readLit("false", Boolean.FALSE);
        if (c == 'n') return readLit("null", null);
        if (c == '-' || (c >= '0' && c <= '9')) return readNum();
        throw err("unexpected char '" + c + "'");
    }

    private Map<String, Object> readObj() {
        LinkedHashMap<String, Object> m = new LinkedHashMap<>();
        i++; ws();
        if (peek('}')) { i++; return m; }
        while (true) {
            ws();
            String k = readStr();
            ws(); expect(':');
            Object v = readValue();
            m.put(k, v);
            ws();
            if (peek('}')) { i++; return m; }
            expect(',');
        }
    }

    private List<Object> readArr() {
        ArrayList<Object> a = new ArrayList<>();
        i++; ws();
        if (peek(']')) { i++; return a; }
        while (true) {
            a.add(readValue());
            ws();
            if (peek(']')) { i++; return a; }
            expect(',');
        }
    }

    private String readStr() {
        expect('"');
        StringBuilder b = new StringBuilder();
        while (i < s.length()) {
            char c = s.charAt(i++);
            if (c == '"') return b.toString();
            if (c == '\\') {
                if (i >= s.length()) throw err("bad escape");
                char e = s.charAt(i++);
                switch (e) {
                    case '"': b.append('"'); break;
                    case '\\': b.append('\\'); break;
                    case '/': b.append('/'); break;
                    case 'b': b.append('\b'); break;
                    case 'f': b.append('\f'); break;
                    case 'n': b.append('\n'); break;
                    case 'r': b.append('\r'); break;
                    case 't': b.append('\t'); break;
                    case 'u':
                        if (i + 4 > s.length()) throw err("bad unicode escape");
                        b.append((char) Integer.parseInt(s.substring(i, i + 4), 16));
                        i += 4; break;
                    default: throw err("bad escape \\" + e);
                }
            } else {
                b.append(c);
            }
        }
        throw err("unterminated string");
    }

    private Number readNum() {
        int start = i;
        if (peek('-')) i++;
        while (i < s.length() && Character.isDigit(s.charAt(i))) i++;
        boolean frac = false;
        if (i < s.length() && s.charAt(i) == '.') { frac = true; i++; while (i < s.length() && Character.isDigit(s.charAt(i))) i++; }
        if (i < s.length() && (s.charAt(i) == 'e' || s.charAt(i) == 'E')) { frac = true; i++; if (i < s.length() && (s.charAt(i)=='+'||s.charAt(i)=='-')) i++; while (i < s.length() && Character.isDigit(s.charAt(i))) i++; }
        String n = s.substring(start, i);
        try {
            if (frac) return Double.parseDouble(n);
            long v = Long.parseLong(n);
            if (v >= Integer.MIN_VALUE && v <= Integer.MAX_VALUE) return Integer.valueOf((int) v);
            return Long.valueOf(v);
        } catch (NumberFormatException e) { throw err("bad number"); }
    }

    private Object readLit(String lit, Object val) {
        if (s.regionMatches(i, lit, 0, lit.length())) { i += lit.length(); return val; }
        throw err("expected " + lit);
    }

    private boolean peek(char c) { return i < s.length() && s.charAt(i) == c; }
    private void expect(char c) { ws(); if (!peek(c)) throw err("expected '" + c + "'"); i++; }
    private IllegalArgumentException err(String msg) { return new IllegalArgumentException(msg + " at " + i); }

    @SuppressWarnings("unchecked")
    private static void write(Object v, StringBuilder b, int indent) {
        if (v == null) { b.append("null"); return; }
        if (v instanceof String) { writeStr((String) v, b); return; }
        if (v instanceof Number || v instanceof Boolean) { b.append(v.toString()); return; }
        if (v instanceof Map) {
            Map<String, Object> m = (Map<String, Object>) v;
            b.append('{');
            boolean first = true;
            for (var e : m.entrySet()) {
                if (!first) b.append(',');
                b.append('\n'); indent(b, indent + 2);
                writeStr(e.getKey(), b); b.append(": "); write(e.getValue(), b, indent + 2);
                first = false;
            }
            if (!first) { b.append('\n'); indent(b, indent); }
            b.append('}'); return;
        }
        if (v instanceof List) {
            List<Object> a = (List<Object>) v;
            b.append('[');
            boolean first = true;
            for (Object item : a) {
                if (!first) b.append(',');
                b.append('\n'); indent(b, indent + 2);
                write(item, b, indent + 2);
                first = false;
            }
            if (!first) { b.append('\n'); indent(b, indent); }
            b.append(']'); return;
        }
        writeStr(String.valueOf(v), b);
    }

    private static void indent(StringBuilder b, int n) { for (int k = 0; k < n; k++) b.append(' '); }

    private static void writeStr(String s, StringBuilder b) {
        b.append('"');
        for (int j = 0; j < s.length(); j++) {
            char c = s.charAt(j);
            switch (c) {
                case '"': b.append("\\\""); break;
                case '\\': b.append("\\\\"); break;
                case '\b': b.append("\\b"); break;
                case '\f': b.append("\\f"); break;
                case '\n': b.append("\\n"); break;
                case '\r': b.append("\\r"); break;
                case '\t': b.append("\\t"); break;
                default:
                    if (c < 0x20) b.append(String.format("\\u%04x", (int) c));
                    else b.append(c);
            }
        }
        b.append('"');
    }
}
