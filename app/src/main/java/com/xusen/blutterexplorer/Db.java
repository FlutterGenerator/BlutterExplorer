package com.xusen.blutterexplorer;

import android.content.Context;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;

class Db extends SQLiteOpenHelper {
    Db(Context context, String file) {
        super(context, file, null, 2);
    }

    @Override
    public void onCreate(SQLiteDatabase d) {
        d.execSQL("CREATE TABLE func(addr INTEGER,size INTEGER,lib TEXT,cls TEXT,name TEXT,body TEXT)");
        d.execSQL("CREATE TABLE call(src INTEGER,dst INTEGER)");
        d.execSQL("CREATE TABLE ref(src INTEGER,off INTEGER)");
        d.execSQL("CREATE TABLE pool(off INTEGER,value TEXT)");
        d.execSQL("CREATE TABLE obj(body TEXT)");
        d.execSQL("CREATE TABLE bookmark(addr INTEGER PRIMARY KEY,cls TEXT,name TEXT,lib TEXT)");
        d.execSQL("CREATE INDEX i1 ON func(addr)");
        d.execSQL("CREATE INDEX i2 ON call(dst)");
        d.execSQL("CREATE INDEX i3 ON call(src)");
        d.execSQL("CREATE INDEX i4 ON ref(off)");
        d.execSQL("CREATE INDEX i5 ON pool(off)");
        d.execSQL("CREATE INDEX i6 ON func(cls)");
    }

    @Override
    public void onUpgrade(SQLiteDatabase d, int oldV, int newV) {
        d.execSQL("DROP TABLE IF EXISTS bookmark");
        d.execSQL("CREATE TABLE bookmark(addr INTEGER PRIMARY KEY,cls TEXT,name TEXT,lib TEXT)");
        try {
            d.execSQL("CREATE INDEX i6 ON func(cls)");
        } catch (Exception e) {
        }
    }
}
