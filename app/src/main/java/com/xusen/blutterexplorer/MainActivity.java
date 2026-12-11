package com.xusen.blutterexplorer;

import android.annotation.SuppressLint;
import android.app.AlertDialog;
import android.content.ContentValues;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteStatement;
import android.net.Uri;
import android.os.Bundle;
import android.provider.OpenableColumns;
import android.text.TextUtils;
import android.text.format.DateFormat;
import android.view.KeyEvent;
import android.view.View;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.AutoCompleteTextView;

import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AppCompatActivity;
import androidx.appcompat.widget.AppCompatSpinner;

import com.google.android.material.button.MaterialButton;
import com.google.android.material.textfield.MaterialAutoCompleteTextView;

import java.io.BufferedWriter;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class MainActivity extends AppCompatActivity {
    private static final Pattern HEX_ADDR = Pattern.compile("^0x[0-9a-fA-F]+$");
    private static final Pattern HEX_ANY = Pattern.compile("\\b0x([0-9a-fA-F]+)\\b");
    private static final int PICK = 1;
    private static final int SAVE = 2;
    private static final int HIST_MAX = 20;
    private static final int HL_CAP = 120000;      // сколько символов тела функции подсвечивать
    private static final int TREE_BUDGET = 400;    // максимум узлов в одном дереве вызовов
    private static final int SHARE_CAP = 200000;   // максимум символов при «Поделиться текстом»
    private static final int EXPORT_ROWS = 50000;  // максимум строк на один список в экспорте
    private static final int RANGE_LIMIT = 500;

    // ---- состояние ----
    private SQLiteDatabase db;
    private Indexes idx;
    private Indexes.Item curItem;
    private SharedPreferences prefs;
    private boolean busy;
    private int depth = 1;
    private boolean hl = true;
    private final ArrayList<String> nav = new ArrayList<String>();
    private final ArrayList<String[]> qhist = new ArrayList<String[]>(); // {тип, текст}, новые сверху
    private final HashMap<String, Integer> histType = new HashMap<String, Integer>();
    private final HashMap<Long, Boolean> funcCache = new HashMap<Long, Boolean>();

    // ---- экспорт ----
    private static final class Part {
        String label;
        int kind;     // 0 функции(addr,cls,name,lib) 1 pool(off,value) 2 объекты(body) 3 готовый текст
        String sql;   // без LIMIT
        String[] args;
        String text;
    }

    private static final class Job {
        String title;
        ArrayList<Part> parts;
        boolean bodies;
    }

    private final ArrayList<Part> parts = new ArrayList<Part>();
    private String partsTitle = "";
    private int lastCount;
    private Job pending;

    // ---- виджеты ----
    private MaterialButton open;
    private MaterialButton bookmarksBtn;
    private MaterialButton menuBtn;
    private MaterialButton find;
    private AutoCompleteTextView query;
    private ArrayAdapter<String> histAdapter;
    private AppCompatSpinner type;
    private WebView web;

    @Override
    protected void onCreate(Bundle bundle) {
        super.onCreate(bundle);
        prefs = getSharedPreferences("ui", MODE_PRIVATE);
        depth = Math.max(1, Math.min(3, prefs.getInt("depth", 1)));
        hl = prefs.getBoolean("hl", true);
        loadHistory();
        idx = new Indexes(getApplicationContext());
        curItem = idx.current();
        if (curItem != null) {
            db = new Db(getApplicationContext(), curItem.file).getWritableDatabase();
        }
        updateTitle();

        setContentView(R.layout.activity_main);
        open = (MaterialButton) findViewById(R.id.btn_open);
        bookmarksBtn = (MaterialButton) findViewById(R.id.btn_bookmarks);
        menuBtn = (MaterialButton) findViewById(R.id.btn_menu);
        find = (MaterialButton) findViewById(R.id.btn_find);
        type = (AppCompatSpinner) findViewById(R.id.type);
        web = (WebView) findViewById(R.id.web);

        query = (MaterialAutoCompleteTextView) findViewById(R.id.query);
        query.setThreshold(1);
        histAdapter = new ArrayAdapter<String>(this, android.R.layout.simple_dropdown_item_1line, new ArrayList<String>());
        query.setAdapter(histAdapter);
        refreshHistoryAdapter();

        open.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                i.addCategory(Intent.CATEGORY_OPENABLE);
                i.setType("*/*");
                startActivityForResult(i, PICK);
            }
        });
        bookmarksBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                safe(new Runnable() {
                    @Override
                    public void run() {
                        if (busy) return;
                        if (db == null) {
                            show("Сначала открой out.zip.");
                            return;
                        }
                        nav.clear();
                        go("b:");
                    }
                });
            }
        });
        menuBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                menu();
            }
        });
        find.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                searchClicked(type.getSelectedItemPosition());
            }
        });
        query.setOnEditorActionListener(new TextView.OnEditorActionListener() {
            @Override
            public boolean onEditorAction(TextView v, int actionId, KeyEvent e) {
                query.dismissDropDown();
                searchClicked(type.getSelectedItemPosition());
                return true;
            }
        });
        query.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            @Override
            public void onItemClick(AdapterView<?> p, View v, int pos, long id) {
                String t = (String) p.getItemAtPosition(pos);
                Integer ty = histType.get(t);
                if (ty != null) type.setSelection(ty);
                searchClicked(ty != null ? ty : type.getSelectedItemPosition());
            }
        });
        View.OnClickListener dd = new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showHistory();
            }
        };
        query.setOnClickListener(dd);

        web.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView webView, final String str) {
                safe(new Runnable() {
                    @Override
                    public void run() {
                        if (busy) return;
                        Uri u = Uri.parse(str);
                        if (!"app".equals(u.getScheme())) return;
                        String seg = u.getLastPathSegment();
                        String v = u.getQueryParameter("v");
                        if (seg == null) return;
                        if ("h".equals(seg)) {
                            share(Long.parseLong(v, 16));
                        } else if ("bk".equals(seg)) {
                            toggleBookmark(Long.parseLong(v, 16));
                        } else if ("ex".equals(seg)) {
                            exportFunc(Long.parseLong(v, 16));
                        } else if ("d".equals(seg)) {
                            String[] p = v.split(":");
                            setDepth(Integer.parseInt(p[1]));
                            replaceTop("f:" + p[0]);
                        } else if ("mo".equals(seg)) {
                            Indexes.Item it = idx.byId(v);
                            if (it != null) {
                                openIndex(it);
                                nav.clear();
                                go("m:");
                            }
                        } else if ("md".equals(seg)) {
                            confirmDelete(idx.byId(v));
                        } else {
                            go(seg + ":" + (v == null ? "" : v));
                        }
                    }
                });
                return true;
            }
        });
        showStart();
    }

    // ================= утилиты =================

    private void safe(Runnable r) {
        try {
            r.run();
        } catch (Throwable th) {
            Toast.makeText(this, "Ошибка: " + th, Toast.LENGTH_LONG).show();
        }
    }

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_LONG).show();
    }

    private void updateTitle() {
        setTitle(curItem == null ? "Blutter Explorer" : "Blutter Explorer · " + curItem.name);
    }

    private void showStart() {
        if (curItem == null) show("Выбери out.zip (вывод blutter).");
        else show("Индекс: <b>" + esc(curItem.name) + "</b> (функций " + curItem.funcs
                + "). Ищи, либо открой другой out.zip / переключись через меню ⋮ → Индексы.");
    }

    private void show(String html) {
        web.loadDataWithBaseURL("app://local/",
                "<meta name=viewport content='width=device-width,initial-scale=1'><style>"
                        + "body{background:#111;color:#ddd;font:14px monospace;word-break:break-all}"
                        + "a{color:#6cf}pre{white-space:pre;overflow:auto;word-break:normal}"
                        + "li{margin:8px 0}ul{padding-left:20px}ul ul{margin:0;padding-left:14px}"
                        + ".bar a{display:inline-block;margin-right:14px}.n{color:#888}"
                        + ".ad{color:#82aaff}.bl{color:#ff5370;font-weight:bold}.br{color:#f78c6c}"
                        + ".st{color:#c3e88d}.rg{color:#c792ea}.im{color:#89ddff}.cm{color:#666}"
                        + ".pp{color:#ffcb6b;text-decoration:underline}"
                        + "</style>" + html,
                "text/html", "UTF-8", null);
    }

    private static String esc(String s) {
        return TextUtils.htmlEncode(s == null ? "" : s);
    }

    private static String nz(String s) {
        return s == null ? "" : s;
    }

    private static String clsLink(String s) {
        return "<a href='app://x/c?v=" + Uri.encode(s) + "'>" + esc(s) + "</a>";
    }

    // ================= навигация =================

    private void go(String route) {
        nav.add(route);
        render(route);
    }

    private void replaceTop(String route) {
        if (nav.isEmpty()) nav.add(route);
        else nav.set(nav.size() - 1, route);
        render(route);
    }

    @SuppressLint("GestureBackNavigation")
    @Override
    public void onBackPressed() {
        if (nav.size() > 1) {
            nav.remove(nav.size() - 1);
            render(nav.get(nav.size() - 1));
        } else {
            super.onBackPressed();
        }
    }

    private void setBusy(boolean b) {
        busy = b;
        open.setEnabled(!b);
        find.setEnabled(!b);
    }

    // ================= история поиска =================

    private void loadHistory() {
        qhist.clear();
        String s = prefs.getString("hist", "");
        for (String line : s.split("\n")) {
            int t = line.indexOf('\t');
            if (t > 0 && t < line.length() - 1) {
                qhist.add(new String[]{line.substring(0, t), line.substring(t + 1)});
            }
        }
    }

    private void saveHistory() {
        StringBuilder sb = new StringBuilder();
        for (String[] h : qhist) sb.append(h[0]).append('\t').append(h[1]).append('\n');
        prefs.edit().putString("hist", sb.toString()).apply();
    }

    private void addHistory(int ty, String text) {
        String t = String.valueOf(ty);
        for (int i = qhist.size() - 1; i >= 0; i--) {
            if (qhist.get(i)[0].equals(t) && qhist.get(i)[1].equals(text)) qhist.remove(i);
        }
        qhist.add(0, new String[]{t, text});
        while (qhist.size() > HIST_MAX) qhist.remove(qhist.size() - 1);
        saveHistory();
        refreshHistoryAdapter();
    }

    private void refreshHistoryAdapter() {
        histType.clear();
        ArrayList<String> items = new ArrayList<String>();
        for (String[] h : qhist) {
            if (!histType.containsKey(h[1])) {
                histType.put(h[1], Integer.parseInt(h[0]));
                items.add(h[1]);
            }
        }
        histAdapter.clear();
        histAdapter.addAll(items);
        histAdapter.notifyDataSetChanged();
    }

    private void showHistory() {
        query.post(new Runnable() {
            @Override
            public void run() {
                try {
                    if (histAdapter.getCount() > 0 && query.getText().length() == 0) query.showDropDown();
                } catch (Throwable ignored) {
                }
            }
        });
    }

    // ================= поиск =================

    private void searchClicked(final int ty) {
        safe(new Runnable() {
            @Override
            public void run() {
                doSearch(ty);
            }
        });
    }

    private void doSearch(int ty) {
        if (busy) return;
        if (db == null) {
            show("Сначала открой out.zip.");
            return;
        }
        String q = query.getText().toString().trim();
        nav.clear();
        ArrayList<String> hx = new ArrayList<String>();
        Matcher m = HEX_ANY.matcher(q);
        while (m.find()) hx.add(m.group(1));
        if (hx.size() == 2) {
            go("r:" + hx.get(0) + "-" + hx.get(1) + ":" + rangeFilter(q));
        } else if (HEX_ADDR.matcher(q).matches()) {
            go("f:" + q.substring(2));
        } else {
            go("s:" + ty + ":" + q);
        }
        if (q.length() > 0) addHistory(ty, q);
    }

    /** Текст запроса без адресов и слов-связок («между 0x1 и 0x2 build» → «build»). */
    private static String rangeFilter(String q) {
        String rest = HEX_ANY.matcher(q).replaceAll(" ");
        StringBuilder sb = new StringBuilder();
        for (String w : rest.split("[\\s,;:.\\-–—]+")) {
            String l = w.toLowerCase();
            if (l.length() == 0 || l.equals("между") || l.equals("и") || l.equals("до") || l.equals("от")
                    || l.equals("to") || l.equals("and") || l.equals("between") || l.equals("from")) continue;
            if (sb.length() > 0) sb.append(' ');
            sb.append(w);
        }
        return sb.toString();
    }

    // ================= рендер страниц =================

    private void addPart(String label, int kind, String sql, String[] args) {
        Part p = new Part();
        p.label = label;
        p.kind = kind;
        p.sql = sql;
        p.args = args;
        parts.add(p);
    }

    private void addTextPart(String label, String text) {
        Part p = new Part();
        p.label = label;
        p.kind = 3;
        p.text = text;
        parts.add(p);
    }

    /** Список функций. limit=0 — без ограничения. Количество строк — в lastCount. */
    private String lst(String label, String sql, String[] args, int limit) {
        addPart(label, 0, sql, args);
        Cursor c = db.rawQuery(limit > 0 ? sql + " LIMIT " + limit : sql, args);
        StringBuilder sb = new StringBuilder("<ul>");
        int n = 0;
        while (c.moveToNext()) {
            String hex = Long.toHexString(c.getLong(0));
            sb.append("<li><a href='app://x/f?v=").append(hex).append("'>0x").append(hex).append("</a> ")
                    .append(clsLink(c.getString(1))).append(' ').append(esc(c.getString(2)))
                    .append("<br><small>").append(esc(c.getString(3))).append("</small></li>");
            n++;
        }
        c.close();
        sb.append("</ul>");
        lastCount = n;
        if (limit > 0 && n >= limit) {
            return "<p class=n>Показаны первые " + n + " (в экспорте будут все).</p>" + sb;
        }
        return sb.toString();
    }

    private boolean isBookmarked(long a) {
        Cursor c = db.rawQuery("SELECT 1 FROM bookmark WHERE addr=?", new String[]{String.valueOf(a)});
        boolean r = c.moveToFirst();
        c.close();
        return r;
    }

    private boolean isFunc(long a) {
        Boolean b = funcCache.get(a);
        if (b == null) {
            Cursor c = db.rawQuery("SELECT 1 FROM func WHERE addr=? LIMIT 1", new String[]{String.valueOf(a)});
            b = c.moveToFirst();
            c.close();
            funcCache.put(a, b);
        }
        return b;
    }

    private void toggleBookmark(long a) {
        Cursor c = db.rawQuery("SELECT cls,name,lib FROM func WHERE addr=?", new String[]{String.valueOf(a)});
        if (c.moveToFirst()) {
            if (isBookmarked(a)) {
                db.delete("bookmark", "addr=?", new String[]{String.valueOf(a)});
            } else {
                ContentValues cv = new ContentValues();
                cv.put("addr", a);
                cv.put("cls", c.getString(0));
                cv.put("name", c.getString(1));
                cv.put("lib", c.getString(2));
                db.insertWithOnConflict("bookmark", null, cv, SQLiteDatabase.CONFLICT_REPLACE);
            }
        }
        c.close();
        render("f:" + Long.toHexString(a));
    }

    private void render(String route) {
        parts.clear();
        partsTitle = route;
        String[] sp = route.split(":", 3);
        String k = sp[0];
        StringBuilder sb = new StringBuilder();
        if (k.equals("m")) {
            partsTitle = "Индексы";
            renderIndexes(sb);
            show(sb.toString());
            return;
        }
        if (db == null) {
            show("Сначала открой out.zip.");
            return;
        }
        if (k.equals("f")) {
            renderFunc(sp[1], sb);
        } else if (k.equals("c")) {
            partsTitle = "Класс " + sp[1];
            sb.append("<h3>Класс: ").append(esc(sp[1])).append("</h3>")
                    .append(lst("Класс " + sp[1],
                            "SELECT f.addr,f.cls,f.name,f.lib FROM func f WHERE f.cls=? ORDER BY f.addr",
                            new String[]{sp[1]}, 0));
        } else if (k.equals("b")) {
            partsTitle = "Закладки";
            sb.append("<h3>Закладки</h3>")
                    .append(lst("Закладки", "SELECT addr,cls,name,lib FROM bookmark ORDER BY addr", null, 0));
            if (lastCount == 0) sb.append("Пусто. Открой функцию и нажми «В закладки».");
        } else if (k.equals("p")) {
            renderPool(sp[1], sb);
        } else if (k.equals("r")) {
            renderRange(sp[1], sp.length > 2 ? sp[2] : "", sb);
        } else if (k.equals("s")) {
            if (!renderSearch(Integer.parseInt(sp[1]), sp.length > 2 ? sp[2] : "", sb)) return;
        } else {
            show("Неизвестный раздел: " + esc(k));
            return;
        }
        show(sb.toString());
    }

    private void renderFunc(String hexArg, StringBuilder sb) {
        long addr = Long.parseLong(hexArg, 16);
        String hex = Long.toHexString(addr);
        Cursor c = db.rawQuery("SELECT cls,name,lib,body FROM func WHERE addr=?", new String[]{String.valueOf(addr)});
        if (!c.moveToFirst()) {
            c.close();
            sb.append("Функция 0x").append(hex).append(" не найдена.");
            return;
        }
        String cls = c.getString(0), name = c.getString(1), lib = c.getString(2), body = nz(c.getString(3));
        c.close();
        partsTitle = "Функция 0x" + hex + " " + cls + " " + name;
        sb.append("<h3>").append(clsLink(cls)).append(' ').append(esc(name)).append("</h3>")
                .append(esc(lib))
                .append("<p class=bar>0x").append(hex)
                .append(" <a href='app://x/bk?v=").append(hex).append("'>")
                .append(isBookmarked(addr) ? "★ Убрать из закладок" : "☆ В закладки").append("</a>")
                .append(" <a href='app://x/ex?v=").append(hex).append("'>Экспорт</a>")
                .append(" <a href='app://x/h?v=").append(hex).append("'>Frida: лог вызовов</a></p>");

        sb.append("<p class=bar>Глубина графа: ");
        for (int d = 1; d <= 3; d++) {
            if (d == depth) sb.append("<b>[").append(d).append("]</b> ");
            else sb.append("<a href='app://x/d?v=").append(hex).append(':').append(d).append("'>").append(d).append("</a> ");
        }
        sb.append("</p>");

        StringBuilder txtUp = new StringBuilder();
        StringBuilder txtDown = new StringBuilder();
        String up = tree(addr, true, txtUp);
        String down = tree(addr, false, txtDown);
        sb.append("<h4>Кто вызывает</h4>").append(up)
                .append("<h4>Что вызывает</h4>").append(down);
        addTextPart("Кто вызывает (глубина " + depth + ")", txtUp.toString());
        addTextPart("Что вызывает (глубина " + depth + ")", txtDown.toString());

        sb.append("<pre>");
        if (hl) {
            Highlighter.render(body, HL_CAP, new Highlighter.Linker() {
                @Override
                public boolean isFunc(long a) {
                    return MainActivity.this.isFunc(a);
                }
            }, sb);
        } else {
            sb.append(esc(body));
        }
        sb.append("</pre>");
    }

    // ---- граф вызовов на несколько уровней ----

    private String tree(long root, boolean up, StringBuilder txt) {
        StringBuilder h = new StringBuilder();
        ArrayList<Long> path = new ArrayList<Long>();
        path.add(root);
        HashSet<Long> seen = new HashSet<Long>();
        seen.add(root);
        int[] budget = {TREE_BUDGET};
        if (!level(h, txt, root, up, 0, path, seen, budget)) {
            txt.append("—\n");
            return "—";
        }
        return h.toString();
    }

    /** @return были ли дочерние узлы */
    private boolean level(StringBuilder h, StringBuilder txt, long node, boolean up, int lvl,
                          ArrayList<Long> path, HashSet<Long> seen, int[] budget) {
        int cap = lvl == 0 ? 300 : 25;
        String sql = up
                ? "SELECT DISTINCT f.addr,f.cls,f.name,f.lib FROM call c JOIN func f ON f.addr=c.src WHERE c.dst=? ORDER BY f.addr LIMIT " + (cap + 1)
                : "SELECT DISTINCT f.addr,f.cls,f.name,f.lib FROM call c JOIN func f ON f.addr=c.dst WHERE c.src=? ORDER BY f.addr LIMIT " + (cap + 1);
        ArrayList<Object[]> rows = new ArrayList<Object[]>();
        Cursor c = db.rawQuery(sql, new String[]{String.valueOf(node)});
        while (c.moveToNext()) {
            rows.add(new Object[]{c.getLong(0), c.getString(1), c.getString(2), c.getString(3)});
        }
        c.close();
        if (rows.isEmpty()) return false;
        boolean more = rows.size() > cap;
        h.append("<ul>");
        String pad = "";
        for (int i = 0; i < lvl; i++) pad += "  ";
        int shown = Math.min(rows.size(), cap);
        for (int i = 0; i < shown; i++) {
            if (budget[0]-- <= 0) {
                h.append("<li><small>… лимит ").append(TREE_BUDGET).append(" узлов</small></li>");
                txt.append(pad).append("… лимит узлов\n");
                more = false;
                break;
            }
            Object[] r = rows.get(i);
            long a = (Long) r[0];
            String hex = Long.toHexString(a);
            boolean cyc = path.contains(a);
            h.append("<li><a href='app://x/f?v=").append(hex).append("'>0x").append(hex).append("</a> ")
                    .append(clsLink((String) r[1])).append(' ').append(esc((String) r[2]));
            txt.append(pad).append("0x").append(hex).append(' ').append(nz((String) r[1])).append(' ')
                    .append(nz((String) r[2]));
            if (cyc) {
                h.append(" ↺");
                txt.append(" (цикл)");
            }
            txt.append('\n');
            h.append("<br><small>").append(esc((String) r[3])).append("</small>");
            if (lvl + 1 < depth && !cyc) {
                if (seen.add(a)) {
                    path.add(a);
                    level(h, txt, a, up, lvl + 1, path, seen, budget);
                    path.remove(path.size() - 1);
                } else {
                    h.append(" <small>(раскрыто выше)</small>");
                }
            }
            h.append("</li>");
        }
        if (more) {
            h.append("<li><small>… есть ещё</small></li>");
            txt.append(pad).append("… есть ещё\n");
        }
        h.append("</ul>");
        return true;
    }

    private void setDepth(int d) {
        depth = Math.max(1, Math.min(3, d));
        prefs.edit().putInt("depth", depth).apply();
    }

    // ---- pool / диапазон / поиск ----

    private void renderPool(String hexArg, StringBuilder sb) {
        long off = Long.parseLong(hexArg, 16);
        partsTitle = "pp+0x" + Long.toHexString(off);
        sb.append("<h3>pp+0x").append(Long.toHexString(off)).append("</h3>");
        Cursor c = db.rawQuery("SELECT value FROM pool WHERE off=? LIMIT 1", new String[]{String.valueOf(off)});
        if (c.moveToFirst()) sb.append("<pre>").append(esc(c.getString(0))).append("</pre>");
        c.close();
        sb.append("Используется в").append(lst("Используется в pp+0x" + Long.toHexString(off),
                "SELECT f.addr,f.cls,f.name,f.lib FROM ref x JOIN func f ON f.addr=x.src WHERE x.off=?",
                new String[]{String.valueOf(off)}, 0));
    }

    private void renderRange(String span, String filter, StringBuilder sb) {
        String[] ab = span.split("-");
        long lo = Long.parseLong(ab[0], 16), hi = Long.parseLong(ab[1], 16);
        if (lo > hi) {
            long t = lo;
            lo = hi;
            hi = t;
        }
        String title = "Диапазон 0x" + Long.toHexString(lo) + " – 0x" + Long.toHexString(hi)
                + (filter.length() > 0 ? " + «" + filter + "»" : "");
        partsTitle = title;
        String where = "f.addr BETWEEN ? AND ?";
        String[] args;
        if (filter.length() > 0) {
            where += " AND (f.cls||' '||f.name||' '||f.lib) LIKE ?";
            args = new String[]{String.valueOf(lo), String.valueOf(hi), "%" + filter + "%"};
        } else {
            args = new String[]{String.valueOf(lo), String.valueOf(hi)};
        }
        Cursor c = db.rawQuery("SELECT COUNT(*) FROM func f WHERE " + where, args);
        int total = c.moveToFirst() ? c.getInt(0) : 0;
        c.close();
        sb.append("<h3>").append(esc(title)).append("</h3><p class=n>Найдено функций: ").append(total).append("</p>");
        sb.append(lst(title, "SELECT f.addr,f.cls,f.name,f.lib FROM func f WHERE " + where + " ORDER BY f.addr",
                args, RANGE_LIMIT));
        if (total == 0) sb.append("В этом диапазоне функций нет.");
    }

    /** @return false если страница уже показана (пустой запрос) */
    private boolean renderSearch(int ty, String q, StringBuilder sb) {
        if (q.length() == 0) {
            show("Введи текст для поиска.");
            return false;
        }
        String like = "%" + q + "%";
        partsTitle = "Поиск «" + q + "»";
        if (ty == 1) {
            addPart(partsTitle + " — pool", 1, "SELECT off,value FROM pool WHERE value LIKE ?", new String[]{like});
            Cursor c = db.rawQuery("SELECT off,value FROM pool WHERE value LIKE ? LIMIT 200", new String[]{like});
            int n = 0;
            while (c.moveToNext()) {
                String hex = Long.toHexString(c.getLong(0));
                sb.append("<p><a href='app://x/p?v=").append(hex).append("'>pp+0x").append(hex).append("</a> ")
                        .append(esc(c.getString(1))).append("</p>");
                n++;
            }
            c.close();
            lastCount = n;
        } else if (ty == 3) {
            addPart(partsTitle + " — объекты", 2, "SELECT body FROM obj WHERE body LIKE ?", new String[]{like});
            Cursor c = db.rawQuery("SELECT body FROM obj WHERE body LIKE ? LIMIT 100", new String[]{like});
            int n = 0;
            while (c.moveToNext()) {
                sb.append("<pre>").append(esc(c.getString(0))).append("</pre>");
                n++;
            }
            c.close();
            lastCount = n;
        } else {
            sb.append(lst(partsTitle,
                    "SELECT f.addr,f.cls,f.name,f.lib FROM func f WHERE "
                            + (ty == 2 ? "f.body LIKE ?" : "(f.cls||' '||f.name||' '||f.lib) LIKE ?"),
                    new String[]{like}, 200));
        }
        if (lastCount == 0) sb.append("Ничего не найдено.");
        return true;
    }

    // ================= индексы (несколько out.zip) =================

    private void renderIndexes(StringBuilder sb) {
        ArrayList<Indexes.Item> all = idx.all();
        sb.append("<h3>Индексы</h3>");
        if (all.isEmpty()) {
            sb.append("Пока нет. Нажми «Открыть out.zip».");
            return;
        }
        sb.append("<ul>");
        for (int i = all.size() - 1; i >= 0; i--) {
            Indexes.Item it = all.get(i);
            boolean cur = curItem != null && curItem.id.equals(it.id);
            sb.append("<li>").append(cur ? "<b>★ " + esc(it.name) + "</b> (текущий)" : esc(it.name))
                    .append("<br><small>функций ").append(it.funcs).append(" · ")
                    .append(DateFormat.format("yyyy-MM-dd HH:mm", it.time)).append("</small><br>");
            if (!cur) sb.append("<a href='app://x/mo?v=").append(it.id).append("'>Открыть</a> &nbsp; ");
            sb.append("<a href='app://x/md?v=").append(it.id).append("'>Удалить</a></li>");
        }
        sb.append("</ul><p class=n>У каждого индекса свои закладки.</p>");
    }

    private void openIndex(Indexes.Item it) {
        SQLiteDatabase nd = new Db(getApplicationContext(), it.file).getWritableDatabase();
        switchTo(it, nd);
        idx.setCurrent(it.id);
    }

    private void switchTo(Indexes.Item it, SQLiteDatabase nd) {
        SQLiteDatabase old = db;
        db = nd;
        curItem = it;
        funcCache.clear();
        parts.clear();
        if (old != null) old.close();
        updateTitle();
    }

    private void confirmDelete(final Indexes.Item it) {
        if (it == null) return;
        new AlertDialog.Builder(this)
                .setTitle("Удалить индекс?")
                .setMessage(it.name + "\nЗакладки этого индекса тоже удалятся.")
                .setNegativeButton("Отмена", null)
                .setPositiveButton("Удалить", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int w) {
                        safe(new Runnable() {
                            @Override
                            public void run() {
                                boolean wasCur = curItem != null && curItem.id.equals(it.id);
                                if (wasCur) {
                                    db.close();
                                    db = null;
                                    curItem = null;
                                    funcCache.clear();
                                }
                                idx.remove(it);
                                if (wasCur) {
                                    Indexes.Item n = idx.current();
                                    if (n != null) openIndex(n);
                                    updateTitle();
                                }
                                replaceTop("m:");
                            }
                        });
                    }
                }).show();
    }

    // ================= индексация =================

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (res != RESULT_OK || data == null || data.getData() == null) return;
        final Uri uri = data.getData();
        if (req == PICK) {
            final String name = displayName(uri);
            setBusy(true);
            nav.clear();
            show("Индексирую, подожди...");
            new Thread(new Runnable() {
                @Override
                public void run() {
                    index(uri, name);
                }
            }).start();
        } else if (req == SAVE && pending != null) {
            Job j = pending;
            pending = null;
            runExport(j, uri);
        }
    }

    private String displayName(Uri uri) {
        Cursor c = null;
        try {
            c = getContentResolver().query(uri, null, null, null, null);
            if (c != null && c.moveToFirst()) {
                int i = c.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (i >= 0 && c.getString(i) != null) return c.getString(i);
            }
        } catch (Throwable ignored) {
        } finally {
            if (c != null) c.close();
        }
        return "out.zip";
    }

    private void status(final String s, final boolean done) {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                if (done) setBusy(false);
                show(esc(s));
            }
        });
    }

    private void index(Uri uri, String name) {
        final Indexes.Item it = idx.create(name);
        final SQLiteDatabase nd = new Db(getApplicationContext(), it.file).getWritableDatabase();
        final int[] funcs = {0};
        String msg;
        boolean ok = false;
        nd.beginTransaction();
        final SQLiteStatement fs = nd.compileStatement("INSERT INTO func(addr,size,lib,cls,name,body) VALUES(?,?,?,?,?,?)");
        final SQLiteStatement cs = nd.compileStatement("INSERT INTO call(src,dst) VALUES(?,?)");
        final SQLiteStatement rs = nd.compileStatement("INSERT INTO ref(src,off) VALUES(?,?)");
        final SQLiteStatement ps = nd.compileStatement("INSERT INTO pool(off,value) VALUES(?,?)");
        final SQLiteStatement os = nd.compileStatement("INSERT INTO obj(body) VALUES(?)");
        try {
            InputStream in = getContentResolver().openInputStream(uri);
            int files;
            try {
                files = Parser.parse(in, new Parser.Sink() {
                    @Override
                    public void func(long addr, long size, String lib, String cls, String name, String body) {
                        fs.bindLong(1, addr);
                        fs.bindLong(2, size);
                        fs.bindString(3, nz(lib));
                        fs.bindString(4, nz(cls));
                        fs.bindString(5, nz(name));
                        fs.bindString(6, nz(body));
                        fs.executeInsert();
                        funcs[0]++;
                    }

                    @Override
                    public void call(long src, long dst) {
                        cs.bindLong(1, src);
                        cs.bindLong(2, dst);
                        cs.executeInsert();
                    }

                    @Override
                    public void ref(long src, long off) {
                        rs.bindLong(1, src);
                        rs.bindLong(2, off);
                        rs.executeInsert();
                    }

                    @Override
                    public void pool(long off, String value) {
                        ps.bindLong(1, off);
                        ps.bindString(2, nz(value));
                        ps.executeInsert();
                    }

                    @Override
                    public void obj(String body) {
                        os.bindString(1, nz(body));
                        os.executeInsert();
                    }

                    @Override
                    public void progress(int n) {
                        status("Индексирую: файлов " + n, false);
                    }
                });
            } finally {
                if (in != null) in.close();
            }
            if (files == 0) throw new Exception("в архиве нет asm/*.dart");
            nd.setTransactionSuccessful();
            ok = true;
            msg = "Готово: файлов " + files + ", функций " + funcs[0];
        } catch (Throwable th) {
            msg = "Ошибка: " + th.getMessage();
        } finally {
            fs.close();
            cs.close();
            rs.close();
            ps.close();
            os.close();
            nd.endTransaction();
        }
        if (ok) {
            it.funcs = funcs[0];
            idx.add(it);
            idx.setCurrent(it.id);
            final String m = msg;
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    switchTo(it, nd);
                    setBusy(false);
                    show(esc(m) + "<br>Индекс «" + esc(it.name) + "» открыт. Прошлые индексы сохранены: меню ⋮ → Индексы.");
                }
            });
        } else {
            nd.close();
            deleteDatabase(it.file);
            status(msg, true);
        }
    }

    // ================= меню и экспорт =================

    private void menu() {
        if (busy) return;
        final String[] items = {
                "Индексы (переключить out.zip)",
                "Экспорт: текущий список",
                "Экспорт: все закладки",
                "Экспорт: закладки с кодом",
                hl ? "Подсветка asm: выключить" : "Подсветка asm: включить",
                "Очистить историю поиска"};
        new AlertDialog.Builder(this).setItems(items, new DialogInterface.OnClickListener() {
            @Override
            public void onClick(DialogInterface d, final int which) {
                safe(new Runnable() {
                    @Override
                    public void run() {
                        menuAction(which);
                    }
                });
            }
        }).show();
    }

    private void menuAction(int which) {
        switch (which) {
            case 0:
                nav.clear();
                go("m:");
                break;
            case 1:
                if (parts.isEmpty()) {
                    toast("Нечего экспортировать: сначала открой список или результаты поиска.");
                } else {
                    Job j = new Job();
                    j.title = partsTitle;
                    j.parts = new ArrayList<Part>(parts);
                    askExport(j);
                }
                break;
            case 2:
            case 3:
                exportBookmarks(which == 3);
                break;
            case 4:
                hl = !hl;
                prefs.edit().putBoolean("hl", hl).apply();
                toast(hl ? "Подсветка включена" : "Подсветка выключена");
                if (!nav.isEmpty()) render(nav.get(nav.size() - 1));
                break;
            case 5:
                qhist.clear();
                saveHistory();
                refreshHistoryAdapter();
                toast("История очищена");
                break;
            default:
                break;
        }
    }

    private void exportBookmarks(boolean bodies) {
        if (db == null) {
            toast("Сначала открой out.zip.");
            return;
        }
        Cursor c = db.rawQuery("SELECT COUNT(*) FROM bookmark", null);
        int n = c.moveToFirst() ? c.getInt(0) : 0;
        c.close();
        if (n == 0) {
            toast("Закладок нет.");
            return;
        }
        Job j = new Job();
        j.title = bodies ? "Закладки с кодом" : "Закладки";
        j.bodies = bodies;
        j.parts = new ArrayList<Part>();
        Part p = new Part();
        p.label = "Закладки (" + n + ")";
        p.kind = 0;
        p.sql = "SELECT addr,cls,name,lib FROM bookmark ORDER BY addr";
        j.parts.add(p);
        askExport(j);
    }

    private void askExport(final Job job) {
        new AlertDialog.Builder(this).setTitle("Экспорт: " + job.title)
                .setItems(new String[]{"Сохранить в файл (.txt)", "Поделиться текстом"},
                        new DialogInterface.OnClickListener() {
                            @Override
                            public void onClick(DialogInterface d, int which) {
                                if (which == 0) {
                                    pending = job;
                                    Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT);
                                    i.addCategory(Intent.CATEGORY_OPENABLE);
                                    i.setType("text/plain");
                                    i.putExtra(Intent.EXTRA_TITLE, "blutter_export_"
                                            + DateFormat.format("yyyyMMdd_HHmm", System.currentTimeMillis()) + ".txt");
                                    startActivityForResult(i, SAVE);
                                } else {
                                    runExport(job, null);
                                }
                            }
                        }).show();
    }

    private void runExport(final Job job, final Uri target) {
        setBusy(true);
        new Thread(new Runnable() {
            @Override
            public void run() {
                String err = null;
                String text = null;
                try {
                    if (target != null) {
                        OutputStream os = getContentResolver().openOutputStream(target, "wt");
                        try {
                            Writer w = new BufferedWriter(new OutputStreamWriter(os, "UTF-8"));
                            writeExport(w, job);
                            w.flush();
                        } finally {
                            os.close();
                        }
                    } else {
                        StringBuilder sb = new StringBuilder();
                        writeExport(sb, job);
                        text = sb.toString();
                    }
                } catch (Throwable th) {
                    err = th.toString();
                }
                final String e = err;
                final String t = text;
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        setBusy(false);
                        if (e != null) toast("Ошибка экспорта: " + e);
                        else if (t == null) toast("Сохранено");
                        else shareText(t.length() > SHARE_CAP
                                ? t.substring(0, SHARE_CAP) + "\n… обрезано, для полного списка сохрани в файл"
                                : t, "Поделиться списком");
                    }
                });
            }
        }).start();
    }

    private void writeExport(Appendable out, Job job) throws java.io.IOException {
        out.append("# Blutter Explorer — экспорт\n");
        out.append("# индекс: ").append(curItem == null ? "-" : curItem.name).append('\n');
        out.append("# ").append(job.title).append('\n');
        out.append("# ").append(DateFormat.format("yyyy-MM-dd HH:mm", System.currentTimeMillis())).append("\n\n");
        for (Part p : job.parts) {
            out.append("## ").append(p.label).append('\n');
            if (p.kind == 3) {
                out.append(p.text).append('\n');
                continue;
            }
            Cursor c = db.rawQuery(p.sql + " LIMIT " + EXPORT_ROWS, p.args);
            int n = 0;
            try {
                while (c.moveToNext()) {
                    if (p.kind == 0) {
                        long a = c.getLong(0);
                        out.append("0x").append(Long.toHexString(a)).append('\t').append(nz(c.getString(1)))
                                .append('\t').append(nz(c.getString(2))).append('\t').append(nz(c.getString(3)))
                                .append('\n');
                        if (job.bodies) {
                            Cursor b = db.rawQuery("SELECT body FROM func WHERE addr=?", new String[]{String.valueOf(a)});
                            if (b.moveToFirst()) out.append(nz(b.getString(0))).append('\n');
                            b.close();
                        }
                    } else if (p.kind == 1) {
                        out.append("pp+0x").append(Long.toHexString(c.getLong(0))).append('\t')
                                .append(nz(c.getString(1))).append('\n');
                    } else {
                        out.append(nz(c.getString(0))).append("\n\n");
                    }
                    n++;
                }
            } finally {
                c.close();
            }
            out.append("# всего: ").append(String.valueOf(n)).append("\n\n");
        }
    }

    private void shareText(String text, String chooser) {
        Intent i = new Intent(Intent.ACTION_SEND);
        i.setType("text/plain");
        i.putExtra(Intent.EXTRA_TEXT, text);
        startActivity(Intent.createChooser(i, chooser));
    }

    /** Экспорт одной функции (как раньше). */
    private void exportFunc(long a) {
        Cursor c = db.rawQuery("SELECT cls,name,lib,body FROM func WHERE addr=?", new String[]{String.valueOf(a)});
        if (c.moveToFirst()) {
            shareText(c.getString(0) + " " + c.getString(1) + "\n" + c.getString(2) + "\n0x"
                    + Long.toHexString(a) + "\n\n" + c.getString(3), "Поделиться функцией");
        }
        c.close();
    }

    private void share(long a) {
        String s = "const addr = 0x" + Long.toHexString(a) + ";\n"
                + "function hook() {\n"
                + "    const lib = Process.findModuleByName('libapp.so');\n"
                + "    if (lib === null) { setTimeout(hook, 500); return; }\n"
                + "    Interceptor.attach(lib.base.add(addr), {\n"
                + "        onEnter: function () { console.log('-> 0x' + addr.toString(16)); },\n"
                + "        onLeave: function () { console.log('<- 0x' + addr.toString(16)); }\n"
                + "    });\n"
                + "}\n"
                + "hook();\n";
        shareText(s, "Отправить скрипт");
    }
}
