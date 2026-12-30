package mixcarver;

import java.util.*;

/** Minimal JSON parser: returns Map, List, String, Double, Boolean or null. */
public final class Json {
    private final String s;
    private int i;

    private Json(String s) { this.s = s; }

    static Object parse(String text) {
        Json j = new Json(text);
        j.ws();
        Object v = j.value();
        return v;
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> obj(Object o, String key) {
        if (o instanceof Map<?, ?> m) {
            Object v = m.get(key);
            if (v instanceof Map<?, ?>) return (Map<String, Object>) v;
        }
        return Map.of();
    }

    static String str(Object o, String key) {
        if (o instanceof Map<?, ?> m) {
            Object v = m.get(key);
            if (v == null) return null;
            if (v instanceof Double d && d == Math.floor(d)) return String.valueOf(d.longValue());
            return String.valueOf(v);
        }
        return null;
    }

    static boolean bool(Object o, String key) {
        return o instanceof Map<?, ?> m && Boolean.TRUE.equals(m.get(key));
    }

    private void ws() { while (i < s.length() && Character.isWhitespace(s.charAt(i))) i++; }

    private Object value() {
        char c = s.charAt(i);
        switch (c) {
            case '{': return object();
            case '[': return array();
            case '"': return string();
            case 't': i += 4; return Boolean.TRUE;
            case 'f': i += 5; return Boolean.FALSE;
            case 'n': i += 4; return null;
            default: return number();
        }
    }

    private Map<String, Object> object() {
        Map<String, Object> m = new LinkedHashMap<>();
        i++; ws();
        if (s.charAt(i) == '}') { i++; return m; }
        while (true) {
            ws();
            String k = string();
            ws(); i++; /* : */ ws();
            m.put(k, value());
            ws();
            char c = s.charAt(i++);
            if (c == '}') return m;
        }
    }

    private List<Object> array() {
        List<Object> l = new ArrayList<>();
        i++; ws();
        if (s.charAt(i) == ']') { i++; return l; }
        while (true) {
            ws();
            l.add(value());
            ws();
            char c = s.charAt(i++);
            if (c == ']') return l;
        }
    }

    private String string() {
        StringBuilder b = new StringBuilder();
        i++; // opening quote
        while (true) {
            char c = s.charAt(i++);
            if (c == '"') return b.toString();
            if (c == '\\') {
                char e = s.charAt(i++);
                switch (e) {
                    case 'n' -> b.append('\n');
                    case 't' -> b.append('\t');
                    case 'r' -> b.append('\r');
                    case 'b' -> b.append('\b');
                    case 'f' -> b.append('\f');
                    case 'u' -> { b.append((char) Integer.parseInt(s.substring(i, i + 4), 16)); i += 4; }
                    default -> b.append(e);
                }
            } else b.append(c);
        }
    }

    private Double number() {
        int st = i;
        while (i < s.length() && "+-0123456789.eE".indexOf(s.charAt(i)) >= 0) i++;
        return Double.parseDouble(s.substring(st, i));
    }

    /** The other way round. Leaves out what is null. */
    static String write(Object o) { StringBuilder b = new StringBuilder(); write(b, o); return b.toString(); }

    private static void write(StringBuilder b, Object o) {
        if (o instanceof Map<?, ?> m) {
            b.append('{');
            boolean more = false;
            for (var e : m.entrySet()) {
                if (e.getValue() == null) continue;
                if (more) b.append(',');
                more = true;
                text(b, String.valueOf(e.getKey())); b.append(':'); write(b, e.getValue());
            }
            b.append('}');
        } else if (o instanceof List<?> l) {
            b.append('[');
            for (int i = 0; i < l.size(); i++) { if (i > 0) b.append(','); write(b, l.get(i)); }
            b.append(']');
        } else if (o == null || o instanceof Boolean || o instanceof Number) b.append(o);
        else text(b, String.valueOf(o));
    }

    private static void text(StringBuilder b, String s) {
        b.append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '"' || c == '\\') b.append('\\').append(c);
            else if (c < ' ' || Character.isSurrogate(c)) b.append(String.format("\\u%04x", (int) c));
            else b.append(c);
        }
        b.append('"');
    }
}
