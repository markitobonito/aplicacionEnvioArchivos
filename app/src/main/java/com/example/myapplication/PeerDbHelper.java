package com.example.myapplication;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.SQLException;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;

import java.util.ArrayList;
import java.util.List;

public class PeerDbHelper extends SQLiteOpenHelper {
    private static final String DB_NAME = "peers.db";
    private static final int DB_VERSION = 1;

    private static final String TABLE = "peers";
    private static final String COL_IP = "ip";
    private static final String COL_LAST = "last_seen";

    public PeerDbHelper(Context ctx) {
        super(ctx, DB_NAME, null, DB_VERSION);
    }

    @Override
    public void onCreate(SQLiteDatabase db) {
        String sql = "CREATE TABLE " + TABLE + " (" + COL_IP + " TEXT PRIMARY KEY, " + COL_LAST + " INTEGER)";
        db.execSQL(sql);
    }

    @Override
    public void onUpgrade(SQLiteDatabase db, int oldV, int newV) {
        db.execSQL("DROP TABLE IF EXISTS " + TABLE);
        onCreate(db);
    }

    public void upsertPeer(String ip, long lastSeen) throws SQLException {
        SQLiteDatabase db = getWritableDatabase();
        ContentValues v = new ContentValues();
        v.put(COL_IP, ip);
        v.put(COL_LAST, lastSeen);
        long rows = db.update(TABLE, v, COL_IP + "=?", new String[]{ip});
        if (rows == 0) db.insert(TABLE, null, v);
    }

    public List<String> getAllPeers() {
        List<String> ret = new ArrayList<>();
        SQLiteDatabase db = getReadableDatabase();
        Cursor c = db.query(TABLE, new String[]{COL_IP}, null, null, null, null, COL_LAST + " DESC");
        while (c.moveToNext()) {
            ret.add(c.getString(0));
        }
        c.close();
        return ret;
    }

    public void clearAll() {
        SQLiteDatabase db = getWritableDatabase();
        db.delete(TABLE, null, null);
    }
}
