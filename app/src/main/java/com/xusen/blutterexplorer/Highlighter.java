package com.xusen.blutterexplorer;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Подсветка asm-вывода blutter в HTML. Без зависимостей от Android. */
final class Highlighter {
    interface Linker {
        boolean isFunc(long addr);
    }

    // 1 строка | 2,3 [pp+0x..] | 4..7 "0xадрес: мнемоника" | 8 #imm | 9 hex | 10 регистр | 11 //
    private static final Pattern TOK = Pattern.compile(
            "(\"(?:[^\"\\\\]|\\\\.)*\")"
            + "|(\\[pp\\+0x([0-9a-fA-F]+)\\])"
            + "|(0x[0-9a-fA-F]+)(:)(\\s+)([a-z][a-z0-9.]*)"
            + "|(#-?0x[0-9a-fA-F]+|#-?[0-9]+)"
            + "|(0x[0-9a-fA-F]+)"
            + "|\\b((?:[xwvdsq](?:[12]?[0-9]|3[01])|sp|SP|CSP|lr|fp|PP|THR|xzr|wzr))\\b"
            + "|(//)");

    private Highlighter() {
    }

    static void esc(String s, int a, int b, StringBuilder o) {
        for (int i = a; i < b; i++) {
            char c = s.charAt(i);
            if (c == '&') o.append("&amp;");
            else if (c == '<') o.append("&lt;");
            else if (c == '>') o.append("&gt;");
            else o.append(c);
        }
    }

    private static void span(StringBuilder o, String cls, String text) {
        o.append("<span class=").append(cls).append('>');
        esc(text, 0, text.length(), o);
        o.append("</span>");
    }

    /** Первые cap символов подсвечиваются, остальное выводится как есть. */
    static void render(String text, int cap, Linker lk, StringBuilder o) {
        int pos = 0, n = text.length();
        while (pos < n) {
            int e = text.indexOf('\n', pos);
            if (e < 0) e = n;
            String line = text.substring(pos, e);
            if (pos < cap) line(line, lk, o);
            else esc(line, 0, line.length(), o);
            o.append('\n');
            pos = e + 1;
        }
    }

    private static String mnemonicClass(String mn) {
        if (mn.equals("bl") || mn.equals("blr")) return "bl";
        if (mn.equals("b") || mn.equals("br") || mn.equals("ret") || mn.equals("cbz")
                || mn.equals("cbnz") || mn.equals("tbz") || mn.equals("tbnz") || mn.startsWith("b.")) {
            return "br";
        }
        return null;
    }

    private static void line(String s, Linker lk, StringBuilder o) {
        Matcher m = TOK.matcher(s);
        int last = 0;
        boolean call = false;
        while (m.find()) {
            esc(s, last, m.start(), o);
            last = m.end();
            String t = m.group();
            boolean nextCall = false;
            if (m.group(1) != null) {
                span(o, "st", t);
            } else if (m.group(2) != null) {
                o.append("<a class=pp href='app://x/p?v=").append(m.group(3).toLowerCase()).append("'>");
                esc(t, 0, t.length(), o);
                o.append("</a>");
            } else if (m.group(4) != null) {
                span(o, "ad", m.group(4));
                o.append(':').append(m.group(6));
                String mn = m.group(7);
                String cls = mnemonicClass(mn);
                if (cls != null) span(o, cls, mn);
                else esc(mn, 0, mn.length(), o);
                nextCall = mn.equals("bl");
            } else if (m.group(8) != null) {
                boolean linked = false;
                if (call && t.startsWith("#0x")) {
                    try {
                        long a = Long.parseLong(t.substring(3), 16);
                        if (lk != null && lk.isFunc(a)) {
                            o.append("<a class=bl href='app://x/f?v=").append(Long.toHexString(a)).append("'>");
                            esc(t, 0, t.length(), o);
                            o.append("</a>");
                            linked = true;
                        }
                    } catch (NumberFormatException ex) {
                    }
                }
                if (!linked) span(o, call ? "bl" : "im", t);
            } else if (m.group(9) != null) {
                span(o, "ad", t);
            } else if (m.group(10) != null) {
                span(o, "rg", t);
            } else {
                span(o, "cm", t);
            }
            call = nextCall;
        }
        esc(s, last, s.length(), o);
    }
}
