package com.xusen.blutterexplorer;

import android.content.Context;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import java.io.File;
import java.util.ArrayList;
import org.json.JSONArray;
import org.json.JSONObject;

/** Реестр проиндексированных out.zip: у каждого свой файл БД (и свои закладки). */
final class Indexes {
    static final class Item {
        String id, name, file;
        int funcs;
        long time;
    }

    private final Context ctx;
    private final SharedPreferences sp;

    Indexes(Context c) {
        ctx = c;
        sp = c.getSharedPreferences("indexes", Context.MODE_PRIVATE);
        migrate();
    }

    /** Старый единственный индекс (index.db) становится первым пунктом списка. */
    private void migrate() {
        if (sp.getBoolean("migrated", false)) return;
        File f = ctx.getDatabasePath("index.db");
        if (f.exists() && all().isEmpty()) {
            int n = count(f);
            if (n > 0) {
                Item it = new Item();
                it.id = "legacy";
                it.name = "Прежний индекс";
                it.file = "index.db";
                it.funcs = n;
                it.time = f.lastModified();
                add(it);
                setCurrent(it.id);
            }
        }
        sp.edit().putBoolean("migrated", true).apply();
    }

    private static int count(File f) {
        SQLiteDatabase d = null;
        try {
            d = SQLiteDatabase.openDatabase(f.getPath(), null, SQLiteDatabase.OPEN_READONLY);
            Cursor c = d.rawQuery("SELECT COUNT(*) FROM func", null);
            int n = c.moveToFirst() ? c.getInt(0) : 0;
            c.close();
            return n;
        } catch (Throwable t) {
            return 0;
        } finally {
            if (d != null) d.close();
        }
    }

    ArrayList<Item> all() {
        ArrayList<Item> r = new ArrayList<Item>();
        try {
            JSONArray a = new JSONArray(sp.getString("list", "[]"));
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.getJSONObject(i);
                Item it = new Item();
                it.id = o.getString("id");
                it.name = o.getString("name");
                it.file = o.getString("file");
                it.funcs = o.optInt("funcs");
                it.time = o.optLong("time");
                r.add(it);
            }
        } catch (Exception e) {
        }
        return r;
    }

    private void save(ArrayList<Item> l) {
        try {
            JSONArray a = new JSONArray();
            for (Item it : l) {
                JSONObject o = new JSONObject();
                o.put("id", it.id);
                o.put("name", it.name);
                o.put("file", it.file);
                o.put("funcs", it.funcs);
                o.put("time", it.time);
                a.put(o);
            }
            sp.edit().putString("list", a.toString()).apply();
        } catch (Exception e) {
        }
    }

    /** Новый пункт (ещё не записан в реестр до успешной индексации). */
    Item create(String name) {
        Item it = new Item();
        it.id = Long.toString(System.currentTimeMillis(), 36);
        it.file = "idx_" + it.id + ".db";
        it.name = name;
        it.time = System.currentTimeMillis();
        return it;
    }

    void add(Item it) {
        ArrayList<Item> l = all();
        l.add(it);
        save(l);
    }

    Item byId(String id) {
        if (id == null) return null;
        for (Item it : all()) if (it.id.equals(id)) return it;
        return null;
    }

    Item current() {
        Item it = byId(sp.getString("cur", null));
        if (it == null) {
            ArrayList<Item> l = all();
            if (!l.isEmpty()) it = l.get(l.size() - 1);
        }
        return it;
    }

    void setCurrent(String id) {
        sp.edit().putString("cur", id).apply();
    }

    void remove(Item it) {
        ctx.deleteDatabase(it.file);
        ArrayList<Item> l = all();
        for (int i = l.size() - 1; i >= 0; i--) if (l.get(i).id.equals(it.id)) l.remove(i);
        save(l);
        if (it.id.equals(sp.getString("cur", null))) sp.edit().remove("cur").apply();
    }
}
