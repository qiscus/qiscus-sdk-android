/*
 * Copyright (c) 2016 Qiscus.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *    http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.qiscus.sdk.chat.core.data.local;

import android.content.Context;
import android.content.res.AssetManager;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import android.text.TextUtils;
import android.util.Log;

import com.qiscus.sdk.chat.core.QiscusCore;
import com.qiscus.sdk.chat.core.util.QiscusLogger;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

class QiscusDbOpenHelper extends SQLiteOpenHelper {

    private static final String TAG = "Qiscus";
    // one helper per database file (the name includes the app id), so every QiscusCore instance
    // of the same app id shares one connection pool and one write lock
    private static final Map<String, QiscusDbOpenHelper> INSTANCES = new HashMap<>();

    private final Context context;
    private final Object lock = new Object();

    static QiscusDbOpenHelper getInstance(QiscusCore qiscusCore, String localPrefKey) {
        String databaseName = qiscusCore.getAppId() + "_" + localPrefKey + "+" + QiscusDb.DATABASE_NAME;
        synchronized (INSTANCES) {
            QiscusDbOpenHelper helper = INSTANCES.get(databaseName);
            if (helper == null) {
                helper = new QiscusDbOpenHelper(qiscusCore.getApps().getApplicationContext(), databaseName);
                INSTANCES.put(databaseName, helper);
            }
            return helper;
        }
    }

    private QiscusDbOpenHelper(Context context, String databaseName) {
        super(context, databaseName, null, QiscusDb.DATABASE_VERSION);
        this.context = context;
    }

    Object getLock() {
        return lock;
    }

    @Override
    public void onConfigure(SQLiteDatabase db) {
        super.onConfigure(db);
        // WAL must be enabled while configuring, not in onOpen (no transaction may be active then)
        if (!db.isReadOnly()) {
            try {
                db.enableWriteAheadLogging();
            } catch (RuntimeException e) {
                Log.d(TAG, "Failed enable write ahead logging : " + e.getMessage());
            }
        }
    }

    @Override
    public void onCreate(SQLiteDatabase db) {
        db.beginTransaction();
        try {
            db.execSQL(QiscusDb.RoomTable.CREATE);
            db.execSQL(QiscusDb.MemberTable.CREATE);
            db.execSQL(QiscusDb.RoomMemberTable.CREATE);
            db.execSQL(QiscusDb.CommentTable.CREATE);
            db.execSQL(QiscusDb.FilesTable.CREATE);
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
    }

    @Override
    public void onOpen(SQLiteDatabase db) {
        super.onOpen(db);
        Log.d(TAG, "Opening database.. ");
        ensureCommentUserExtrasColumn(db);
    }

    @Override
    public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
        Log.d(TAG, "Upgrade database from : " + oldVersion + " to : " + newVersion);

        // Before version 14, we just clear old data
        if (oldVersion < 14) {
            clearOldData(db);
            onCreate(db);
            return;
        }

        /* Upgrade DB using SQL scripts place at assets directory
         * format filename : qiscus.db_from_{oldVersion}_to_{newVersion}.sql
         * example : qiscus.db_from_14_to_15.sql
         */
        try {
            for (int i = oldVersion; i < newVersion; i++) {
                if (i == 19) {
                    // 19 -> 20: comments.user_extras. Idempotent (the column may already exist,
                    // see ensureCommentUserExtrasColumn), so it can never fail on a duplicate
                    // column and roll back the steps after it
                    ensureCommentUserExtrasColumn(db);
                    continue;
                }
                String migrationName = String.format("qiscus.db_from_%d_to_%d.sql", i, (i + 1));
                Log.d(TAG, "Looking for migration file : " + migrationName);
                readAndExecSQL(db, migrationName);
            }

        } catch (Exception e) {
            Log.d(TAG, "Exception running upgrade scripts : " + e.getMessage());
        }
    }

    /**
     * Adds comments.user_extras (database version 20) when it is missing; does nothing when it is
     * there. Run by the 19 -> 20 upgrade step and on every open: onUpgrade catches a failing step,
     * and the failed nested transaction then rolls the whole upgrade back (version included), so
     * without this the comment reads and writes of that run would miss the column.
     */
    private void ensureCommentUserExtrasColumn(SQLiteDatabase db) {
        if (db.isReadOnly()) {
            return;
        }
        Cursor cursor = null;
        try {
            cursor = db.rawQuery("PRAGMA table_info(" + QiscusDb.CommentTable.TABLE_NAME + ")", null);
            while (cursor.moveToNext()) {
                if (QiscusDb.CommentTable.COLUMN_USER_EXTRAS.equals(cursor.getString(cursor.getColumnIndexOrThrow("name")))) {
                    return;
                }
            }
            cursor.close();
            cursor = null;
            db.execSQL("ALTER TABLE " + QiscusDb.CommentTable.TABLE_NAME + " ADD COLUMN "
                    + QiscusDb.CommentTable.COLUMN_USER_EXTRAS + " TEXT");
        } catch (RuntimeException e) {
            Log.d(TAG, "Failed to check comments.user_extras : " + e.getMessage());
        } finally {
            if (cursor != null) {
                cursor.close();
            }
        }
    }

    private void readAndExecSQL(SQLiteDatabase db, String migrationName) {
        if (TextUtils.isEmpty(migrationName)) {
            Log.d(TAG, "SQL Script migration name is empty...");
            return;
        }

        Log.d(TAG, "SQL Script found...");
        AssetManager assets = context.getAssets();
        BufferedReader reader = null;

        try {
            InputStream inputStream = assets.open(migrationName);
            InputStreamReader inputStreamReader = new InputStreamReader(inputStream);
            reader = new BufferedReader(inputStreamReader);
            execSQLScript(db, reader);
        } catch (IOException e) {
            Log.d(TAG, "Failed read SQL Script : " + e.getMessage());
        } finally {
            if (reader != null) {
                try {
                    reader.close();
                } catch (IOException e) {
                    Log.d(TAG, "Failed close reader : " + e.getMessage());
                }
            }
        }
    }

    private void execSQLScript(SQLiteDatabase db, BufferedReader reader) throws IOException {
        db.beginTransaction();
        try {
            String line;
            StringBuilder statement = new StringBuilder();
            while ((line = reader.readLine()) != null) {
                statement.append(line);
                statement.append(System.getProperty("line.separator"));
                if (line.endsWith(";")) {
                    String sql = statement.toString().trim();
                    // the journal mode is owned by onConfigure (WAL); a migration must not change it
                    if (!sql.toUpperCase(Locale.US).contains("PRAGMA JOURNAL_MODE")) {
                        db.execSQL(sql);
                    } else {
                        Log.d(TAG, "Skipping journal mode change: " + sql);
                    }
                    statement = new StringBuilder();
                }
            }
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
    }

    private void clearOldData(SQLiteDatabase db) {
        db.beginTransaction();
        try {
            db.execSQL("DROP TABLE IF EXISTS " + QiscusDb.RoomTable.TABLE_NAME);
            db.execSQL("DROP TABLE IF EXISTS " + QiscusDb.MemberTable.TABLE_NAME);
            db.execSQL("DROP TABLE IF EXISTS " + QiscusDb.RoomMemberTable.TABLE_NAME);
            db.execSQL("DROP TABLE IF EXISTS " + QiscusDb.CommentTable.TABLE_NAME);
            db.execSQL("DROP TABLE IF EXISTS " + QiscusDb.FilesTable.TABLE_NAME);
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
    }
}
