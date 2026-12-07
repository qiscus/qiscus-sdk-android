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
import android.database.Cursor;
import android.database.DatabaseUtils;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteDiskIOException;
import android.database.sqlite.SQLiteException;
import android.os.Handler;
import android.os.Looper;
import android.os.StatFs;
import android.widget.Toast;

import com.qiscus.sdk.chat.core.QiscusCore;
import com.qiscus.sdk.chat.core.data.model.QChatRoom;
import com.qiscus.sdk.chat.core.data.model.QMessage;
import com.qiscus.sdk.chat.core.data.model.QParticipant;
import com.qiscus.sdk.chat.core.data.model.QUser;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.List;

import rx.Emitter;
import rx.Observable;

public class QiscusDataBaseHelper implements QiscusDataStore {

    protected volatile SQLiteDatabase sqLiteReadDatabase;
    protected volatile SQLiteDatabase sqLiteWriteDatabase;
    private final QiscusCore qiscusCore;
    private final QiscusDbOpenHelper dbHelper;
    // one lock per database file, shared by every helper that opens the same file
    private final Object dbLock;
    // while the database is not open, isDatabaseReady() tries to open it again at most this often
    static final long REOPEN_INTERVAL_MS = 30_000L;
    private volatile long lastReopenAttemptMs;

    public QiscusDataBaseHelper(QiscusCore qiscusCore, String localPrefKey) {
        this.qiscusCore = qiscusCore;
        // one open helper (one connection pool) per database file, so a repeated setup of the
        // same app id does not open a second pool on the same file and lock it
        dbHelper = QiscusDbOpenHelper.getInstance(qiscusCore, localPrefKey);
        dbLock = dbHelper.getLock();
        try {
            synchronized (dbLock) {
                sqLiteReadDatabase = dbHelper.getReadableDatabase();
                sqLiteWriteDatabase = dbHelper.getWritableDatabase();
            }
        } catch (SQLiteDiskIOException e) {
            qiscusCore.getErrorLogger().print("QiscusDB", e);
            lastReopenAttemptMs = System.currentTimeMillis();
            handleDiskIOException(qiscusCore.getApps(), e);
        }
    }

    /**
     * The comments table and the "older than" query read the timestamp; a message built by hand
     * without one is stored with the current time instead of crashing.
     */
    private void ensureTimestamp(QMessage qMessage, String caller) {
        if (qMessage.getTimestamp() == null) {
            qMessage.setTimestamp(new Date());
            qiscusCore.getErrorLogger().print("QiscusCore",
                    "call the func getDataStore()." + caller + "() without set timestamp in messageId : "
                            + qMessage.getId() + ", will overwrite with the current date");
        }
    }

    /**
     * @return true when the database is open. When it is not (it failed to open), it is opened
     * again here, at most once per {@link #REOPEN_INTERVAL_MS}, so a temporary failure (full
     * storage, I/O error) does not turn every read and write into a no-op until the process dies.
     */
    private boolean isDatabaseReady() {
        if (sqLiteReadDatabase != null && sqLiteWriteDatabase != null) {
            return true;
        }
        long now = System.currentTimeMillis();
        if (!shouldRetryOpen(now, lastReopenAttemptMs)) {
            return false;
        }
        synchronized (dbLock) {
            if (sqLiteReadDatabase != null && sqLiteWriteDatabase != null) {
                return true;
            }
            if (!shouldRetryOpen(now, lastReopenAttemptMs)) {
                return false;
            }
            lastReopenAttemptMs = now;
            try {
                sqLiteReadDatabase = dbHelper.getReadableDatabase();
                sqLiteWriteDatabase = dbHelper.getWritableDatabase();
            } catch (SQLiteException e) {
                qiscusCore.getErrorLogger().print("QiscusDB", e);
            }
            return sqLiteReadDatabase != null && sqLiteWriteDatabase != null;
        }
    }

    static boolean shouldRetryOpen(long now, long lastAttemptMs) {
        return now - lastAttemptMs >= REOPEN_INTERVAL_MS;
    }

    private void handleDiskIOException(Context context, SQLiteDiskIOException e) {
        File dbDir = context.getDatabasePath(dbHelper.getDatabaseName()).getParentFile();
        File targetDir = (dbDir != null && dbDir.exists()) ? dbDir : context.getFilesDir();
        long bytesAvailable = new StatFs(targetDir.getPath()).getAvailableBytes();
        long minRequiredBytes = 10 * 1024 * 1024;

        if (bytesAvailable < minRequiredBytes) {
            new Handler(Looper.getMainLooper()).post(() ->
                    Toast.makeText(context.getApplicationContext(),
                            "There is not enough storage space. Please clean the storage space.",
                            Toast.LENGTH_LONG).show()
            );
        } else {
            new Handler(Looper.getMainLooper()).postDelayed(() -> {
                try {
                    synchronized (dbLock) {
                        sqLiteReadDatabase = dbHelper.getReadableDatabase();
                        sqLiteWriteDatabase = dbHelper.getWritableDatabase();
                    }
                } catch (SQLiteDiskIOException d) {
                    File dbFile = context.getDatabasePath(dbHelper.getDatabaseName());
                    File walFile = new File(dbFile.getPath() + "-wal");
                    File shmFile = new File(dbFile.getPath() + "-shm");
                    File retryDbDir = dbFile.getParentFile();
                    long freeBytes = (retryDbDir != null && retryDbDir.exists())
                            ? new StatFs(retryDbDir.getPath()).getAvailableBytes() : -1;
                    qiscusCore.getErrorLogger().print("QiscusDB",
                            "DB retry failed after SQLiteDiskIOException"
                                    + " | free=" + (freeBytes / 1024 / 1024) + "MB"
                                    + " | db=" + dbFile.exists() + "/" + (dbFile.length() / 1024) + "KB"
                                    + " | wal=" + walFile.exists() + "/" + (walFile.length() / 1024) + "KB"
                                    + " | shm=" + shmFile.exists() + "/" + (shmFile.length() / 1024) + "KB"
                                    + " | err=" + d.getMessage());
                }
            }, 3000);
        }
    }

    @Override
    public void add(QChatRoom qChatRoom) {
        if (!isDatabaseReady()) return;
        synchronized (dbLock) {
            sqLiteWriteDatabase.beginTransactionNonExclusive();
            try {
                sqLiteWriteDatabase.insertWithOnConflict(QiscusDb.RoomTable.TABLE_NAME, null,
                        QiscusDb.RoomTable.toContentValues(qChatRoom), SQLiteDatabase.CONFLICT_ABORT);
                sqLiteWriteDatabase.setTransactionSuccessful();
            } catch (Exception e) {
                qiscusCore.getErrorLogger().print(e);
            } finally {
                sqLiteWriteDatabase.endTransaction();
            }
        }

        if (qChatRoom.getParticipants() != null) {
            for (QParticipant participant : qChatRoom.getParticipants()) {
                addRoomMember(qChatRoom.getId(), participant);
            }
        }

        QMessage comment = qChatRoom.getLastMessage();
        if (comment != null && comment.getId() > 0) {
            addOrUpdate(comment);
        }
    }

    @Override
    public boolean isContains(QChatRoom qChatRoom) {
        if (!isDatabaseReady()) return false;
        String query = "SELECT * FROM "
                + QiscusDb.RoomTable.TABLE_NAME + " WHERE "
                + QiscusDb.RoomTable.COLUMN_ID + " = " + qChatRoom.getId();

        Cursor cursor = sqLiteReadDatabase.rawQuery(query, null);
        boolean contains = cursor.getCount() > 0;
        cursor.close();
        return contains;
    }

    @Override
    public void update(QChatRoom qChatRoom) {
        if (!isDatabaseReady()) return;
        String where = QiscusDb.RoomTable.COLUMN_ID + " = " + qChatRoom.getId();

        synchronized (dbLock) {
            sqLiteWriteDatabase.beginTransactionNonExclusive();
            try {
                sqLiteWriteDatabase.update(QiscusDb.RoomTable.TABLE_NAME, QiscusDb.RoomTable.toContentValues(qChatRoom), where, null);
                sqLiteWriteDatabase.setTransactionSuccessful();
            } catch (Exception e) {
                qiscusCore.getErrorLogger().print(e);
            } finally {
                sqLiteWriteDatabase.endTransaction();
            }
        }

        if (qChatRoom.getParticipants() != null && !qChatRoom.getParticipants().isEmpty()) {
            deleteRoomMembers(qChatRoom.getId());
            for (QParticipant participant : qChatRoom.getParticipants()) {
                addRoomMember(qChatRoom.getId(), participant);
            }
        }

        QMessage comment = qChatRoom.getLastMessage();
        if (comment != null && comment.getId() > 0) {
            addOrUpdate(comment);
        }
    }

    @Override
    public void addOrUpdate(QChatRoom qChatRoom) {
        if (!isDatabaseReady()) return;
        if (!isContains(qChatRoom)) {
            add(qChatRoom);
        } else {
            update(qChatRoom);
        }
    }

    @Override
    public QChatRoom getChatRoom(long id) {
        if (!isDatabaseReady()) return null;
        String query = "SELECT * FROM "
                + QiscusDb.RoomTable.TABLE_NAME + " WHERE "
                + QiscusDb.RoomTable.COLUMN_ID + " = " + id;


        Cursor cursor = null;
        try {
            cursor = sqLiteReadDatabase.rawQuery(query, null);
            if (cursor.moveToNext()) {
                QChatRoom qChatRoom = QiscusDb.RoomTable.parseCursor(cursor);
                qChatRoom.setParticipants(getRoomMembers(id));
                QMessage latestComment = getLatestComment(id);
                if (latestComment != null) {
                    qChatRoom.setLastMessage(latestComment);
                }
                cursor.close();
                return qChatRoom;
            } else {
                cursor.close();
                return null;
            }

        } catch (Exception e) {
            qiscusCore.getErrorLogger().print(e);
            if (cursor != null) {
                cursor.close();
            }
            return null;
        }
    }

    @Override
    public QChatRoom getChatRoom(String email) {
        if (!isDatabaseReady()) return null;
        String query = "SELECT * FROM "
                + QiscusDb.RoomMemberTable.TABLE_NAME + " WHERE "
                + QiscusDb.RoomMemberTable.COLUMN_USER_EMAIL
                + " = " + DatabaseUtils.sqlEscapeString(email);

        Cursor cursor = sqLiteReadDatabase.rawQuery(query, null);

        while (cursor.moveToNext()) {
            QChatRoom qChatRoom = getChatRoom(QiscusDb.RoomMemberTable.getRoomId(cursor));
            if (qChatRoom == null) {
                cursor.close();
                return null;
            }

            if (!qChatRoom.getType().equals("single")) {
                cursor.close();
                return qChatRoom;
            }
        }

        cursor.close();
        return null;
    }

    @Override
    public QChatRoom getChatRoomWithUniqueId(String uniqueId) {
        if (!isDatabaseReady()) return null;
        String query = "SELECT * FROM "
                + QiscusDb.RoomTable.TABLE_NAME + " WHERE "
                + QiscusDb.RoomTable.COLUMN_UNIQUE_ID + " = " + DatabaseUtils.sqlEscapeString(uniqueId);

        Cursor cursor = sqLiteReadDatabase.rawQuery(query, null);

        if (cursor.moveToNext()) {
            QChatRoom qChatRoom = QiscusDb.RoomTable.parseCursor(cursor);
            qChatRoom.setParticipants(getRoomMembers(qChatRoom.getId()));
            QMessage latestComment = getLatestComment(qChatRoom.getId());
            if (latestComment != null) {
                qChatRoom.setLastMessage(latestComment);
            }
            cursor.close();
            return qChatRoom;
        } else {
            cursor.close();
            return null;
        }
    }

    @Override
    public List<QChatRoom> getChatRooms(int limit) {
        if (!isDatabaseReady()) return new ArrayList<>();
        return getChatRooms(limit, -1);
    }

    @Override
    public List<QChatRoom> getChatRooms(int limit, int offset) {
        if (!isDatabaseReady()) return new ArrayList<>();
        String roomTableName = QiscusDb.RoomTable.TABLE_NAME;
        String commentTableName = QiscusDb.CommentTable.TABLE_NAME;
        String query = "SELECT " + roomTableName + ".*" + " FROM "
                + QiscusDb.RoomTable.TABLE_NAME
                + " LEFT JOIN " + commentTableName
                + " ON " + roomTableName + "." + QiscusDb.RoomTable.COLUMN_ID
                + " = " + commentTableName + "." + QiscusDb.CommentTable.COLUMN_ROOM_ID
                + " AND " + commentTableName + "." + QiscusDb.CommentTable.COLUMN_DELETED + " != 1"
                + " AND " + commentTableName + "." + QiscusDb.CommentTable.COLUMN_HARD_DELETED + " != 1"
                + " GROUP BY " + roomTableName + "." + QiscusDb.RoomTable.COLUMN_ID
                + " ORDER BY " + commentTableName + "." + QiscusDb.CommentTable.COLUMN_TIME
                + " DESC "
                + " LIMIT " + limit
                + " OFFSET " + offset;

        Cursor cursor = sqLiteReadDatabase.rawQuery(query, null);
        List<QChatRoom> qChatRooms = new ArrayList<>();
        while (cursor.moveToNext()) {
            QChatRoom qChatRoom = QiscusDb.RoomTable.parseCursor(cursor);
            qChatRoom.setParticipants(getRoomMembers(qChatRoom.getId()));
            QMessage latestComment = getLatestComment(qChatRoom.getId());
            if (latestComment != null) {
                qChatRoom.setLastMessage(latestComment);
            }
            qChatRooms.add(qChatRoom);
        }
        cursor.close();
        return qChatRooms;
    }

    @Override
    public Observable<List<QChatRoom>> getObservableChatRooms(int limit) {
        return getObservableChatRooms(limit, -1);
    }

    @Override
    public Observable<List<QChatRoom>> getObservableChatRooms(int limit, int offset) {
        return Observable.create(subscriber -> {
            subscriber.onNext(getChatRooms(limit, offset));
            subscriber.onCompleted();
        }, Emitter.BackpressureMode.BUFFER);
    }

    @Override
    public List<QChatRoom> getChatRooms(List<Long> roomIds, List<String> uniqueIds) {
        if (!isDatabaseReady()) return new ArrayList<>();
        List<QChatRoom> qChatRooms = new ArrayList<>();
        if (roomIds.isEmpty() && uniqueIds.isEmpty()) {
            return qChatRooms;
        }

        StringBuilder query = new StringBuilder("SELECT * FROM ").append(QiscusDb.RoomTable.TABLE_NAME).append(" WHERE ");
        for (int i = 0; i < roomIds.size(); i++) {
            query.append(QiscusDb.RoomTable.COLUMN_ID).append(" = ").append(roomIds.get(i));
            if (i < roomIds.size() - 1) {
                query.append(" OR ");
            }
        }

        if (!roomIds.isEmpty() && !uniqueIds.isEmpty()) {
            query.append(" OR ");
        }

        for (int i = 0; i < uniqueIds.size(); i++) {
            query.append(QiscusDb.RoomTable.COLUMN_UNIQUE_ID).append(" = ").append(DatabaseUtils.sqlEscapeString(uniqueIds.get(i)));
            if (i < uniqueIds.size() - 1) {
                query.append(" OR ");
            }
        }

        Cursor cursor = sqLiteReadDatabase.rawQuery(query.toString(), null);
        while (cursor.moveToNext()) {
            QChatRoom qChatRoom = QiscusDb.RoomTable.parseCursor(cursor);
            qChatRoom.setParticipants(getRoomMembers(qChatRoom.getId()));
            QMessage latestComment = getLatestComment(qChatRoom.getId());
            if (latestComment != null) {
                qChatRoom.setLastMessage(latestComment);
            }
            qChatRooms.add(qChatRoom);
        }
        cursor.close();
        sortRooms(qChatRooms);
        return qChatRooms;
    }

    @Override
    public void deleteChatRoom(long roomId) {
        if (!isDatabaseReady()) return;
        String where = QiscusDb.RoomTable.COLUMN_ID + " = " + roomId;

        synchronized (dbLock) {
            sqLiteWriteDatabase.beginTransactionNonExclusive();
            try {
                sqLiteWriteDatabase.delete(QiscusDb.RoomTable.TABLE_NAME, where, null);
                sqLiteWriteDatabase.setTransactionSuccessful();
            } catch (Exception e) {
                qiscusCore.getErrorLogger().print(e);
            } finally {
                sqLiteWriteDatabase.endTransaction();
            }
        }
    }

    @Override
    public void addRoomMember(long roomId, QParticipant qParticipant) {
        if (!isDatabaseReady()) return;
        synchronized (dbLock) {
            sqLiteWriteDatabase.beginTransactionNonExclusive();
            try {
                sqLiteWriteDatabase.insertWithOnConflict(QiscusDb.RoomMemberTable.TABLE_NAME, null,
                        QiscusDb.RoomMemberTable.toContentValues(roomId, qParticipant), SQLiteDatabase.CONFLICT_ABORT);
                sqLiteWriteDatabase.setTransactionSuccessful();
            } catch (Exception e) {
                qiscusCore.getErrorLogger().print(e);
            } finally {
                sqLiteWriteDatabase.endTransaction();
            }
        }
        addOrUpdate(qParticipant);
    }

    @Override
    public boolean isContainsRoomMember(long roomId, String email) {
        if (!isDatabaseReady()) return false;
        String query = "SELECT * FROM "
                + QiscusDb.RoomMemberTable.TABLE_NAME + " WHERE "
                + QiscusDb.RoomMemberTable.COLUMN_ROOM_ID + " = " + roomId
                + " AND " + QiscusDb.RoomMemberTable.COLUMN_USER_EMAIL
                + " = " + DatabaseUtils.sqlEscapeString(email);

        Cursor cursor = sqLiteReadDatabase.rawQuery(query, null);
        boolean contains = cursor.getCount() > 0;
        cursor.close();
        return contains;
    }

    @Override
    public void updateRoomMember(long roomId, QParticipant qParticipant) {
        if (!isDatabaseReady()) return;
        String where = QiscusDb.RoomMemberTable.COLUMN_ROOM_ID + " = " + roomId + " AND "
                + QiscusDb.RoomMemberTable.COLUMN_USER_EMAIL + " = " + DatabaseUtils.sqlEscapeString(qParticipant.getId());

        synchronized (dbLock) {
            sqLiteWriteDatabase.beginTransactionNonExclusive();
            try {
                sqLiteWriteDatabase.update(QiscusDb.RoomMemberTable.TABLE_NAME,
                        QiscusDb.RoomMemberTable.toContentValues(roomId, qParticipant), where, null);
                sqLiteWriteDatabase.setTransactionSuccessful();
            } catch (Exception e) {
                qiscusCore.getErrorLogger().print(e);
            } finally {
                sqLiteWriteDatabase.endTransaction();
            }
        }

        addOrUpdate(qParticipant);
    }

    @Override
    public void addOrUpdateRoomMember(long roomId, QParticipant qParticipant) {
        if (!isDatabaseReady()) return;
        synchronized (dbLock) {
            sqLiteWriteDatabase.beginTransactionNonExclusive();
            try {
                sqLiteWriteDatabase.insertWithOnConflict(QiscusDb.RoomMemberTable.TABLE_NAME, null,
                        QiscusDb.RoomMemberTable.toContentValues(roomId, qParticipant), SQLiteDatabase.CONFLICT_REPLACE);
                sqLiteWriteDatabase.setTransactionSuccessful();
            } catch (Exception e) {
                qiscusCore.getErrorLogger().print(e);
            } finally {
                sqLiteWriteDatabase.endTransaction();
            }
        }

        addOrUpdate(qParticipant);
    }

    @Override
    public List<QParticipant> getRoomMembers(long roomId) {
        if (!isDatabaseReady()) return new ArrayList<>();
        String query = "SELECT * FROM "
                + QiscusDb.RoomMemberTable.TABLE_NAME + " WHERE "
                + QiscusDb.RoomMemberTable.COLUMN_ROOM_ID + " = " + roomId;

        Cursor cursor = sqLiteReadDatabase.rawQuery(query, null);
        List<QParticipant> members = new ArrayList<>();
        while (cursor.moveToNext()) {
            QParticipant participant = getMember(QiscusDb.RoomMemberTable.getUserEmail(cursor));
            if (participant != null) {
                participant.setLastMessageDeliveredId(QiscusDb.RoomMemberTable.getLastDeliveredCommentId(cursor));
                participant.setLastMessageReadId(QiscusDb.RoomMemberTable.getLastReadCommentId(cursor));
                members.add(participant);
            }
        }
        cursor.close();
        return members;
    }

    @Override
    public void deleteRoomMember(long roomId, String email) {
        if (!isDatabaseReady()) return;
        String where = QiscusDb.RoomMemberTable.COLUMN_ROOM_ID + " = " + roomId
                + " AND " + QiscusDb.RoomMemberTable.COLUMN_USER_EMAIL + " = " + DatabaseUtils.sqlEscapeString(email);

        synchronized (dbLock) {
            sqLiteWriteDatabase.beginTransactionNonExclusive();
            try {
                sqLiteWriteDatabase.delete(QiscusDb.RoomMemberTable.TABLE_NAME, where, null);
                sqLiteWriteDatabase.setTransactionSuccessful();
            } catch (Exception e) {
                qiscusCore.getErrorLogger().print(e);
            } finally {
                sqLiteWriteDatabase.endTransaction();
            }
        }
    }

    @Override
    public void deleteRoomMembers(long roomId) {
        if (!isDatabaseReady()) return;
        String where = QiscusDb.RoomMemberTable.COLUMN_ROOM_ID + " = " + roomId;

        synchronized (dbLock) {
            sqLiteWriteDatabase.beginTransactionNonExclusive();
            try {
                sqLiteWriteDatabase.delete(QiscusDb.RoomMemberTable.TABLE_NAME, where, null);
                sqLiteWriteDatabase.setTransactionSuccessful();
            } catch (Exception e) {
                qiscusCore.getErrorLogger().print(e);
            } finally {
                sqLiteWriteDatabase.endTransaction();
            }
        }
    }

    @Override
    public void add(QParticipant qParticipant) {
        if (!isDatabaseReady()) return;
        synchronized (dbLock) {
            sqLiteWriteDatabase.beginTransactionNonExclusive();
            try {
                sqLiteWriteDatabase.insertWithOnConflict(QiscusDb.MemberTable.TABLE_NAME, null,
                        QiscusDb.MemberTable.toContentValues(qParticipant), SQLiteDatabase.CONFLICT_ABORT);
                sqLiteWriteDatabase.setTransactionSuccessful();
            } catch (Exception e) {
                qiscusCore.getErrorLogger().print(e);
            } finally {
                sqLiteWriteDatabase.endTransaction();
            }
        }
    }

    @Override
    public boolean isContains(QParticipant qParticipant) {
        if (!isDatabaseReady()) return false;
        String query = "SELECT * FROM "
                + QiscusDb.MemberTable.TABLE_NAME + " WHERE "
                + QiscusDb.MemberTable.COLUMN_USER_EMAIL + " = " + DatabaseUtils.sqlEscapeString(qParticipant.getId());

        Cursor cursor = sqLiteReadDatabase.rawQuery(query, null);
        boolean contains = cursor.getCount() > 0;
        cursor.close();
        return contains;
    }

    @Override
    public void update(QParticipant qParticipant) {
        if (!isDatabaseReady()) return;
        String where = QiscusDb.MemberTable.COLUMN_USER_EMAIL + " = " + DatabaseUtils.sqlEscapeString(qParticipant.getId());

        synchronized (dbLock) {
            sqLiteWriteDatabase.beginTransactionNonExclusive();
            try {
                sqLiteWriteDatabase.update(QiscusDb.MemberTable.TABLE_NAME,
                        QiscusDb.MemberTable.toContentValues(qParticipant), where, null);
                sqLiteWriteDatabase.setTransactionSuccessful();
            } catch (Exception e) {
                qiscusCore.getErrorLogger().print(e);
            } finally {
                sqLiteWriteDatabase.endTransaction();
            }
        }
    }

    @Override
    public void addOrUpdate(QParticipant qParticipant) {
        if (!isDatabaseReady()) return;
        synchronized (dbLock) {
            sqLiteWriteDatabase.beginTransactionNonExclusive();
            try {
                sqLiteWriteDatabase.insertWithOnConflict(QiscusDb.MemberTable.TABLE_NAME, null,
                        QiscusDb.MemberTable.toContentValues(qParticipant), SQLiteDatabase.CONFLICT_REPLACE);
                sqLiteWriteDatabase.setTransactionSuccessful();
            } catch (Exception e) {
                qiscusCore.getErrorLogger().print(e);
            } finally {
                sqLiteWriteDatabase.endTransaction();
            }
        }
    }

    @Override
    public QParticipant getMember(String email) {
        if (!isDatabaseReady()) return null;
        String query = "SELECT * FROM "
                + QiscusDb.MemberTable.TABLE_NAME + " WHERE "
                + QiscusDb.MemberTable.COLUMN_USER_EMAIL + " = " + DatabaseUtils.sqlEscapeString(email);

        Cursor cursor = sqLiteReadDatabase.rawQuery(query, null);
        try {
            if (cursor.moveToNext()) {
                return QiscusDb.MemberTable.getMember(cursor);
            }
            return null;
        } catch (Exception e) {
            qiscusCore.getErrorLogger().print(e);
            return null;
        } finally {
            cursor.close();
        }
    }

    @Override
    public void add(QMessage qiscusMessage) {
        if (!isDatabaseReady()) return;
        ensureTimestamp(qiscusMessage, "add");
        synchronized (dbLock) {
            sqLiteWriteDatabase.beginTransactionNonExclusive();
            try {
                sqLiteWriteDatabase.insertWithOnConflict(QiscusDb.CommentTable.TABLE_NAME, null,
                        QiscusDb.CommentTable.toContentValues(qiscusMessage), SQLiteDatabase.CONFLICT_ABORT);
                sqLiteWriteDatabase.setTransactionSuccessful();
            } catch (Exception e) {
                qiscusCore.getErrorLogger().print(e);
            } finally {
                sqLiteWriteDatabase.endTransaction();
            }
        }
    }

    @Override
    public void saveLocalPath(long roomId, long commentId, String localPath) {
        if (!isDatabaseReady()) return;
        synchronized (dbLock) {
            sqLiteWriteDatabase.beginTransactionNonExclusive();
            try {
                sqLiteWriteDatabase.insertWithOnConflict(QiscusDb.FilesTable.TABLE_NAME, null,
                        QiscusDb.FilesTable.toContentValues(roomId, commentId, localPath), SQLiteDatabase.CONFLICT_ABORT);
                sqLiteWriteDatabase.setTransactionSuccessful();
            } catch (Exception e) {
                qiscusCore.getErrorLogger().print(e);
            } finally {
                sqLiteWriteDatabase.endTransaction();
            }
        }
    }

    @Override
    public boolean isContains(QMessage qiscusMessage) {
        if (!isDatabaseReady()) return false;
        String query = "SELECT * FROM "
                + QiscusDb.CommentTable.TABLE_NAME + " WHERE "
                + QiscusDb.CommentTable.COLUMN_UNIQUE_ID + " = " + DatabaseUtils.sqlEscapeString(qiscusMessage.getUniqueId());

        Cursor cursor = sqLiteReadDatabase.rawQuery(query, null);
        boolean contains = cursor.getCount() > 0;
        cursor.close();
        return contains;
    }

    @Override
    public boolean isContainsFileOfComment(long commentId) {
        if (!isDatabaseReady()) return false;
        String query = "SELECT * FROM "
                + QiscusDb.FilesTable.TABLE_NAME + " WHERE "
                + QiscusDb.FilesTable.COLUMN_COMMENT_ID + " = " + commentId;

        Cursor cursor = sqLiteReadDatabase.rawQuery(query, null);
        boolean contains = cursor.getCount() > 0;
        cursor.close();
        return contains;
    }

    @Override
    public void update(QMessage qiscusMessage) {
        if (!isDatabaseReady()) return;
        ensureTimestamp(qiscusMessage, "update");
        String where = QiscusDb.CommentTable.COLUMN_UNIQUE_ID + " = " + DatabaseUtils.sqlEscapeString(qiscusMessage.getUniqueId());

        synchronized (dbLock) {
            sqLiteWriteDatabase.beginTransactionNonExclusive();
            try {
                sqLiteWriteDatabase.update(QiscusDb.CommentTable.TABLE_NAME, QiscusDb.CommentTable.toContentValues(qiscusMessage), where, null);
                sqLiteWriteDatabase.setTransactionSuccessful();
            } catch (Exception e) {
                qiscusCore.getErrorLogger().print(e);
            } finally {
                sqLiteWriteDatabase.endTransaction();
            }
        }
    }

    @Override
    public void updateLocalPath(long roomId, long commentId, String localPath) {
        if (!isDatabaseReady()) return;
        String where = QiscusDb.FilesTable.COLUMN_COMMENT_ID + " = " + commentId;

        synchronized (dbLock) {
            sqLiteWriteDatabase.beginTransactionNonExclusive();
            try {
                sqLiteWriteDatabase.update(QiscusDb.FilesTable.TABLE_NAME,
                        QiscusDb.FilesTable.toContentValues(roomId, commentId, localPath), where, null);
                sqLiteWriteDatabase.setTransactionSuccessful();
            } catch (Exception e) {
                qiscusCore.getErrorLogger().print(e);
            } finally {
                sqLiteWriteDatabase.endTransaction();
            }
        }
    }

    @Override
    public void addOrUpdate(QMessage qiscusMessage) {
        if (!isDatabaseReady()) return;
        ensureTimestamp(qiscusMessage, "addOrUpdate");
        synchronized (dbLock) {
            sqLiteWriteDatabase.beginTransactionNonExclusive();
            try {
                sqLiteWriteDatabase.insertWithOnConflict(QiscusDb.CommentTable.TABLE_NAME, null,
                        QiscusDb.CommentTable.toContentValues(qiscusMessage), SQLiteDatabase.CONFLICT_REPLACE);
                sqLiteWriteDatabase.setTransactionSuccessful();
            } catch (Exception e) {
                qiscusCore.getErrorLogger().print(e);
            } finally {
                sqLiteWriteDatabase.endTransaction();
            }
        }
    }

    @Override
    public void addOrUpdateLocalPath(long roomId, long commentId, String localPath) {
        if (!isDatabaseReady()) return;
        synchronized (dbLock) {
            sqLiteWriteDatabase.beginTransactionNonExclusive();
            try {
                sqLiteWriteDatabase.insertWithOnConflict(QiscusDb.FilesTable.TABLE_NAME, null,
                        QiscusDb.FilesTable.toContentValues(roomId, commentId, localPath), SQLiteDatabase.CONFLICT_REPLACE);
                sqLiteWriteDatabase.setTransactionSuccessful();
            } catch (Exception e) {
                qiscusCore.getErrorLogger().print(e);
            } finally {
                sqLiteWriteDatabase.endTransaction();
            }
        }
    }

    @Override
    public void delete(QMessage qiscusMessage) {
        if (!isDatabaseReady()) return;
        String where = QiscusDb.CommentTable.COLUMN_UNIQUE_ID + " = " + DatabaseUtils.sqlEscapeString(qiscusMessage.getUniqueId());

        synchronized (dbLock) {
            sqLiteWriteDatabase.beginTransactionNonExclusive();
            try {
                sqLiteWriteDatabase.delete(QiscusDb.CommentTable.TABLE_NAME, where, null);
                sqLiteWriteDatabase.setTransactionSuccessful();
            } catch (Exception e) {
                qiscusCore.getErrorLogger().print(e);
            } finally {
                sqLiteWriteDatabase.endTransaction();
            }
        }
        deleteLocalPath(qiscusMessage.getId());
    }

    @Override
    public boolean deleteCommentsByRoomId(long roomId) {
        if (!isDatabaseReady()) return false;
        List<QMessage> comments = getComments(roomId);

        if (comments.isEmpty()) {
            return false;
        }

        for (QMessage comment : comments) {
            deleteLocalPath(comment.getId());
        }

        String where = QiscusDb.CommentTable.COLUMN_ROOM_ID + " = " + roomId;
        synchronized (dbLock) {
            sqLiteWriteDatabase.beginTransactionNonExclusive();
            try {
                sqLiteWriteDatabase.delete(QiscusDb.CommentTable.TABLE_NAME, where, null);
                sqLiteWriteDatabase.setTransactionSuccessful();
            } catch (Exception e) {
                qiscusCore.getErrorLogger().print(e);
            } finally {
                sqLiteWriteDatabase.endTransaction();
            }
        }

        return true;
    }

    @Override
    public boolean deleteCommentsByRoomId(long roomId, long timestampOffset) {
        if (!isDatabaseReady()) return false;
        List<QMessage> comments = getComments(roomId, timestampOffset);

        if (comments.isEmpty()) {
            return false;
        }

        for (QMessage comment : comments) {
            deleteLocalPath(comment.getId());
        }

        String where = QiscusDb.CommentTable.COLUMN_ROOM_ID + " = " + roomId + " AND "
                + QiscusDb.CommentTable.COLUMN_TIME + " <= " + timestampOffset;

        synchronized (dbLock) {
            sqLiteWriteDatabase.beginTransactionNonExclusive();
            try {
                sqLiteWriteDatabase.delete(QiscusDb.CommentTable.TABLE_NAME, where, null);
                sqLiteWriteDatabase.setTransactionSuccessful();
            } catch (Exception e) {
                qiscusCore.getErrorLogger().print(e);
            } finally {
                sqLiteWriteDatabase.endTransaction();
            }
        }

        return true;
    }

    @Override
    public void updateLastDeliveredComment(long roomId, long commentId) {
        if (!isDatabaseReady()) return;
        String sql = "UPDATE " + QiscusDb.CommentTable.TABLE_NAME
                + " SET " + QiscusDb.CommentTable.COLUMN_STATE + " = " + QMessage.STATE_DELIVERED
                + " WHERE " + QiscusDb.CommentTable.COLUMN_ROOM_ID + " = " + roomId
                + " AND " + QiscusDb.CommentTable.COLUMN_ID + " <= " + commentId
                + " AND " + QiscusDb.CommentTable.COLUMN_ID + " != -1"
                + " AND " + QiscusDb.CommentTable.COLUMN_STATE + " < " + QMessage.STATE_DELIVERED;

        synchronized (dbLock) {
            sqLiteWriteDatabase.beginTransactionNonExclusive();
            try {
                sqLiteWriteDatabase.execSQL(sql);
                sqLiteWriteDatabase.setTransactionSuccessful();
            } catch (Exception e) {
                qiscusCore.getErrorLogger().print(e);
            } finally {
                sqLiteWriteDatabase.endTransaction();
            }
        }
    }

    @Override
    public void updateLastReadComment(long roomId, long commentId) {
        if (!isDatabaseReady()) return;
        String sql = "UPDATE " + QiscusDb.CommentTable.TABLE_NAME
                + " SET " + QiscusDb.CommentTable.COLUMN_STATE + " = " + QMessage.STATE_READ
                + " WHERE " + QiscusDb.CommentTable.COLUMN_ROOM_ID + " = " + roomId
                + " AND " + QiscusDb.CommentTable.COLUMN_ID + " <= " + commentId
                + " AND " + QiscusDb.CommentTable.COLUMN_ID + " != -1"
                + " AND " + QiscusDb.CommentTable.COLUMN_STATE + " < " + QMessage.STATE_READ;

        synchronized (dbLock) {
            sqLiteWriteDatabase.beginTransactionNonExclusive();
            try {
                sqLiteWriteDatabase.execSQL(sql);
                sqLiteWriteDatabase.setTransactionSuccessful();
            } catch (Exception e) {
                qiscusCore.getErrorLogger().print(e);
            } finally {
                sqLiteWriteDatabase.endTransaction();
            }
        }
    }

    @Override
    public File getLocalPath(long commentId) {
        if (!isDatabaseReady()) return null;
        String query = "SELECT * FROM "
                + QiscusDb.FilesTable.TABLE_NAME + " WHERE "
                + QiscusDb.FilesTable.COLUMN_COMMENT_ID + " = " + commentId;

        Cursor cursor = sqLiteReadDatabase.rawQuery(query, null);
        if (cursor.moveToNext()) {
            File file = new File(QiscusDb.FilesTable.parseCursor(cursor));
            cursor.close();
            if (file.exists()) {
                return file;
            }
            return null;
        } else {
            cursor.close();
            return null;
        }
    }

    @Override
    public void deleteLocalPath(long commentId) {
        if (!isDatabaseReady()) return;
        File file = getLocalPath(commentId);
        if (file != null) {
            file.delete();
        }

        synchronized (dbLock) {
            sqLiteWriteDatabase.beginTransactionNonExclusive();
            try {
                String where = QiscusDb.FilesTable.COLUMN_COMMENT_ID + " = " + commentId;
                sqLiteWriteDatabase.delete(QiscusDb.FilesTable.TABLE_NAME, where, null);
                sqLiteWriteDatabase.setTransactionSuccessful();
            } catch (Exception e) {
                qiscusCore.getErrorLogger().print(e);
            } finally {
                sqLiteWriteDatabase.endTransaction();
            }
        }
    }

    @Override
    public QMessage getComment(String uniqueId) {
        if (!isDatabaseReady()) return null;
        String query = "SELECT * FROM "
                + QiscusDb.CommentTable.TABLE_NAME + " WHERE "
                + QiscusDb.CommentTable.COLUMN_UNIQUE_ID + " = " + DatabaseUtils.sqlEscapeString(uniqueId);

        Cursor cursor = sqLiteReadDatabase.rawQuery(query, null);
        if (cursor.moveToNext()) {
            QMessage qiscusMessage = QiscusDb.CommentTable.parseCursor(cursor);
            QParticipant qParticipant = getMember(qiscusMessage.getSender().getId());
            if (qParticipant != null) {
                QUser qUser = new QUser();
                qUser.setId(qParticipant.getId());
                qUser.setName(qParticipant.getName());
                qUser.setExtras(qParticipant.getExtras());
                qUser.setAvatarUrl(qParticipant.getAvatarUrl());
                qiscusMessage.setSender(qUser);
                qiscusMessage.getSender().setAvatarUrl(qParticipant.getAvatarUrl());
            }
            cursor.close();
            return qiscusMessage;
        } else {
            cursor.close();
            return null;
        }
    }

    private QMessage getComment(long id) {
        if (!isDatabaseReady()) return null;
        String query = "SELECT * FROM "
                + QiscusDb.CommentTable.TABLE_NAME + " WHERE "
                + QiscusDb.CommentTable.COLUMN_ID + " = " + id;

        Cursor cursor = sqLiteReadDatabase.rawQuery(query, null);
        if (cursor.moveToNext()) {
            QMessage qiscusMessage = QiscusDb.CommentTable.parseCursor(cursor);
            QParticipant qParticipant = getMember(qiscusMessage.getSender().getId());
            if (qParticipant != null) {
                QUser qUser = new QUser();
                qUser.setId(qParticipant.getId());
                qUser.setName(qParticipant.getName());
                qUser.setExtras(qParticipant.getExtras());
                qUser.setAvatarUrl(qParticipant.getAvatarUrl());
                qiscusMessage.setSender(qUser);
                qiscusMessage.getSender().setAvatarUrl(qParticipant.getAvatarUrl());
            }
            cursor.close();
            return qiscusMessage;
        } else {
            cursor.close();
            return null;
        }
    }

    @Override
    public QMessage getCommentByBeforeId(long beforeId) {
        if (!isDatabaseReady()) return null;
        String query = "SELECT * FROM "
                + QiscusDb.CommentTable.TABLE_NAME + " WHERE "
                + QiscusDb.CommentTable.COLUMN_COMMENT_BEFORE_ID + " = " + beforeId;

        Cursor cursor = sqLiteReadDatabase.rawQuery(query, null);
        if (cursor.moveToNext()) {
            QMessage qiscusMessage = QiscusDb.CommentTable.parseCursor(cursor);
            QParticipant qParticipant = getMember(qiscusMessage.getSender().getId());
            if (qParticipant != null) {
                QUser qUser = new QUser();
                qUser.setId(qParticipant.getId());
                qUser.setName(qParticipant.getName());
                qUser.setExtras(qParticipant.getExtras());
                qUser.setAvatarUrl(qParticipant.getAvatarUrl());
                qiscusMessage.setSender(qUser);
                qiscusMessage.getSender().setAvatarUrl(qParticipant.getAvatarUrl());
            }
            cursor.close();
            return qiscusMessage;
        } else {
            cursor.close();
            return null;
        }
    }

    @Override
    public List<QMessage> getComments(long roomId) {
        if (!isDatabaseReady()) return new ArrayList<>();
        String query = "SELECT * FROM "
                + QiscusDb.CommentTable.TABLE_NAME + " WHERE "
                + QiscusDb.CommentTable.COLUMN_ROOM_ID + " = " + roomId + " AND "
                + QiscusDb.CommentTable.COLUMN_HARD_DELETED + " = " + 0
                + " ORDER BY " + QiscusDb.CommentTable.COLUMN_TIME + " DESC";

        Cursor cursor = sqLiteReadDatabase.rawQuery(query, null);
        List<QMessage> qiscusMessages = new ArrayList<>();
        while (cursor.moveToNext()) {
            QMessage qiscusMessage = QiscusDb.CommentTable.parseCursor(cursor);
            QParticipant qParticipant = getMember(qiscusMessage.getSender().getId());
            if (qParticipant != null) {
                QUser qUser = new QUser();
                qUser.setId(qParticipant.getId());
                qUser.setName(qParticipant.getName());
                qUser.setExtras(qParticipant.getExtras());
                qUser.setAvatarUrl(qParticipant.getAvatarUrl());
                qiscusMessage.setSender(qUser);
                qiscusMessage.getSender().setAvatarUrl(qParticipant.getAvatarUrl());
            }
            qiscusMessages.add(qiscusMessage);
        }
        cursor.close();
        return qiscusMessages;
    }

    @Override
    public List<QMessage> getComments(long roomId, int limit) {
        if (!isDatabaseReady()) return new ArrayList<>();
        String query = "SELECT * FROM "
                + QiscusDb.CommentTable.TABLE_NAME + " WHERE "
                + QiscusDb.CommentTable.COLUMN_ROOM_ID + " = " + roomId + " AND "
                + QiscusDb.CommentTable.COLUMN_HARD_DELETED + " = " + 0
                + " ORDER BY " + QiscusDb.CommentTable.COLUMN_TIME + " DESC"
                + " LIMIT " + limit;

        Cursor cursor = sqLiteReadDatabase.rawQuery(query, null);
        List<QMessage> qiscusMessages = new ArrayList<>();
        while (cursor.moveToNext()) {
            QMessage qiscusMessage = QiscusDb.CommentTable.parseCursor(cursor);
            QParticipant qParticipant = getMember(qiscusMessage.getSender().getId());
            if (qParticipant != null) {
                QUser qUser = new QUser();
                qUser.setId(qParticipant.getId());
                qUser.setName(qParticipant.getName());
                qUser.setExtras(qParticipant.getExtras());
                qUser.setAvatarUrl(qParticipant.getAvatarUrl());
                qiscusMessage.setSender(qUser);
                qiscusMessage.getSender().setAvatarUrl(qParticipant.getAvatarUrl());
            }
            qiscusMessages.add(qiscusMessage);
        }
        cursor.close();
        return qiscusMessages;
    }

    @Override
    public List<QMessage> getComments(long roomId, long timestampOffset) {
        if (!isDatabaseReady()) return new ArrayList<>();
        String query = "SELECT * FROM "
                + QiscusDb.CommentTable.TABLE_NAME + " WHERE "
                + QiscusDb.CommentTable.COLUMN_ROOM_ID + " = " + roomId + " AND "
                + QiscusDb.CommentTable.COLUMN_TIME + " <= " + timestampOffset + " AND "
                + QiscusDb.CommentTable.COLUMN_HARD_DELETED + " = " + 0
                + " ORDER BY " + QiscusDb.CommentTable.COLUMN_TIME + " DESC";

        Cursor cursor = sqLiteReadDatabase.rawQuery(query, null);
        List<QMessage> qiscusMessages = new ArrayList<>();
        while (cursor.moveToNext()) {
            QMessage qiscusMessage = QiscusDb.CommentTable.parseCursor(cursor);
            QParticipant qParticipant = getMember(qiscusMessage.getSender().getId());
            if (qParticipant != null) {
                QUser qUser = new QUser();
                qUser.setId(qParticipant.getId());
                qUser.setName(qParticipant.getName());
                qUser.setExtras(qParticipant.getExtras());
                qUser.setAvatarUrl(qParticipant.getAvatarUrl());
                qiscusMessage.setSender(qUser);
                qiscusMessage.getSender().setAvatarUrl(qParticipant.getAvatarUrl());
            }
            qiscusMessages.add(qiscusMessage);
        }
        cursor.close();
        return qiscusMessages;
    }

    @Override
    public Observable<List<QMessage>> getObservableComments(final long roomId) {
        return Observable.create(subscriber -> {
            subscriber.onNext(getComments(roomId));
            subscriber.onCompleted();
        }, Emitter.BackpressureMode.BUFFER);
    }

    @Override
    public Observable<List<QMessage>> getObservableComments(final long roomId, final int limit) {
        return Observable.create(subscriber -> {
            subscriber.onNext(getComments(roomId, limit));
            subscriber.onCompleted();
        }, Emitter.BackpressureMode.BUFFER);
    }

    @Override
    public List<QMessage> getOlderCommentsThan(QMessage qiscusMessage, long roomId, int limit) {
        if (!isDatabaseReady()) return new ArrayList<>();
        ensureTimestamp(qiscusMessage, "getOlderCommentsThan");
        String query = "SELECT * FROM "
                + QiscusDb.CommentTable.TABLE_NAME + " WHERE "
                + QiscusDb.CommentTable.COLUMN_ROOM_ID + " = " + roomId + " AND "
                + QiscusDb.CommentTable.COLUMN_TIME + " <= " + qiscusMessage.getTimestamp().getTime() + " AND "
                + QiscusDb.CommentTable.COLUMN_HARD_DELETED + " = " + 0
                + " ORDER BY " + QiscusDb.CommentTable.COLUMN_TIME + " DESC"
                + " LIMIT " + limit;

        Cursor cursor = sqLiteReadDatabase.rawQuery(query, null);
        List<QMessage> qiscusMessages = new ArrayList<>();
        while (cursor.moveToNext()) {
            QMessage comment = QiscusDb.CommentTable.parseCursor(cursor);
            QParticipant qParticipant = getMember(comment.getSender().getId());
            if (qParticipant != null) {
                QUser qUser = new QUser();
                qUser.setId(qParticipant.getId());
                qUser.setName(qParticipant.getName());
                qUser.setExtras(qParticipant.getExtras());
                qUser.setAvatarUrl(qParticipant.getAvatarUrl());
                comment.setSender(qUser);
                comment.getSender().setAvatarUrl(qParticipant.getAvatarUrl());
            }
            qiscusMessages.add(comment);
        }
        cursor.close();
        return qiscusMessages;
    }

    @Override
    public Observable<List<QMessage>> getObservableOlderCommentsThan(QMessage qiscusMessage, long roomId, int limit) {
        return Observable.create(subscriber -> {
            subscriber.onNext(getOlderCommentsThan(qiscusMessage, roomId, limit));
            subscriber.onCompleted();
        }, Emitter.BackpressureMode.BUFFER);
    }

    @Override
    public List<QMessage> getCommentsAfter(QMessage qiscusMessage, long roomId) {
        if (!isDatabaseReady()) return new ArrayList<>();
        QMessage savedComment = getComment(qiscusMessage.getId());
        if (savedComment == null) {
            return new ArrayList<>();
        }

        String query = "SELECT * FROM "
                + QiscusDb.CommentTable.TABLE_NAME + " WHERE "
                + QiscusDb.CommentTable.COLUMN_ROOM_ID + " = " + roomId + " AND ("
                + QiscusDb.CommentTable.COLUMN_TIME + " >= " + savedComment.getTimestamp().getTime() + " OR "
                + QiscusDb.CommentTable.COLUMN_ID + " = -1) " + " AND "
                + QiscusDb.CommentTable.COLUMN_HARD_DELETED + " = " + 0
                + " ORDER BY " + QiscusDb.CommentTable.COLUMN_TIME + " DESC";

        Cursor cursor = sqLiteReadDatabase.rawQuery(query, null);
        List<QMessage> qiscusMessages = new ArrayList<>();
        while (cursor.moveToNext()) {
            QMessage comment = QiscusDb.CommentTable.parseCursor(cursor);
            QParticipant qParticipant = getMember(comment.getSender().getId());
            if (qParticipant != null) {
                QUser qUser = new QUser();
                qUser.setId(qParticipant.getId());
                qUser.setName(qParticipant.getName());
                qUser.setExtras(qParticipant.getExtras());
                qUser.setAvatarUrl(qParticipant.getAvatarUrl());
                comment.setSender(qUser);
                comment.getSender().setAvatarUrl(qParticipant.getAvatarUrl());
            }
            qiscusMessages.add(comment);
        }
        cursor.close();
        return qiscusMessages;
    }

    @Override
    public Observable<List<QMessage>> getObservableCommentsAfter(QMessage qiscusMessage, long roomId) {
        return Observable.create(subscriber -> {
            subscriber.onNext(getCommentsAfter(qiscusMessage, roomId));
            subscriber.onCompleted();
        }, Emitter.BackpressureMode.BUFFER);
    }

    @Override
    public QMessage getLatestComment() {
        if (!isDatabaseReady()) return null;
        String query = "SELECT * FROM "
                + QiscusDb.CommentTable.TABLE_NAME + " WHERE "
                + QiscusDb.CommentTable.COLUMN_ID + " != -1 " + " AND "
                + QiscusDb.CommentTable.COLUMN_HARD_DELETED + " = " + 0
                + " ORDER BY " + QiscusDb.CommentTable.COLUMN_TIME + " DESC "
                + " LIMIT " + 1;

        Cursor cursor = null;
        QMessage qiscusMessage = null;
        try {
            cursor = sqLiteReadDatabase.rawQuery(query, null);

            while (cursor.moveToNext()) {
                qiscusMessage = QiscusDb.CommentTable.parseCursor(cursor);
                QParticipant qParticipant = getMember(qiscusMessage.getSender().getId());
                if (qParticipant != null) {
                    QUser qUser = new QUser();
                    qUser.setId(qParticipant.getId());
                    qUser.setName(qParticipant.getName());
                    qUser.setExtras(qParticipant.getExtras());
                    qUser.setAvatarUrl(qParticipant.getAvatarUrl());
                    qiscusMessage.setSender(qUser);
                    qiscusMessage.getSender().setAvatarUrl(qParticipant.getAvatarUrl());
                }
            }
        } catch (Exception e) {
            return qiscusMessage;
        } finally {
            // this gets called even if there is an exception somewhere above
            if(cursor != null)
                cursor.close();
        }

        return qiscusMessage;
    }

    @Override
    public QMessage getLatestComment(long roomId) {
        if (!isDatabaseReady()) return null;
        String query = "SELECT * FROM "
                + QiscusDb.CommentTable.TABLE_NAME
                + " WHERE " + QiscusDb.CommentTable.COLUMN_ROOM_ID + " = " + roomId + " AND "
                + QiscusDb.CommentTable.COLUMN_HARD_DELETED + " = " + 0
                + " ORDER BY " + QiscusDb.CommentTable.COLUMN_TIME + " DESC"
                + " LIMIT " + 1;

        Cursor cursor = sqLiteReadDatabase.rawQuery(query, null);
        QMessage qiscusMessage = null;
        while (cursor.moveToNext()) {
            qiscusMessage = QiscusDb.CommentTable.parseCursor(cursor);
            QParticipant qParticipant = getMember(qiscusMessage.getSender().getId());
            if (qParticipant != null) {
                QUser qUser = new QUser();
                qUser.setId(qParticipant.getId());
                qUser.setName(qParticipant.getName());
                qUser.setExtras(qParticipant.getExtras());
                qUser.setAvatarUrl(qParticipant.getAvatarUrl());
                qiscusMessage.setSender(qUser);
                qiscusMessage.getSender().setAvatarUrl(qParticipant.getAvatarUrl());
            }
        }
        cursor.close();
        return qiscusMessage;
    }

    @Override
    public QMessage getLatestDeliveredComment(long roomId) {
        if (!isDatabaseReady()) return null;
        String query = "SELECT * FROM "
                + QiscusDb.CommentTable.TABLE_NAME + " WHERE "
                + QiscusDb.CommentTable.COLUMN_ID + " != -1 "
                + " AND " + QiscusDb.CommentTable.COLUMN_ROOM_ID + " = " + roomId
                + " AND " + QiscusDb.CommentTable.COLUMN_STATE + " = " + QMessage.STATE_DELIVERED
                + " ORDER BY " + QiscusDb.CommentTable.COLUMN_TIME + " DESC"
                + " LIMIT " + 1;

        Cursor cursor = sqLiteReadDatabase.rawQuery(query, null);
        QMessage qiscusMessage = null;
        while (cursor.moveToNext()) {
            qiscusMessage = QiscusDb.CommentTable.parseCursor(cursor);
            QParticipant qParticipant = getMember(qiscusMessage.getSender().getId());
            if (qParticipant != null) {
                QUser qUser = new QUser();
                qUser.setId(qParticipant.getId());
                qUser.setName(qParticipant.getName());
                qUser.setExtras(qParticipant.getExtras());
                qUser.setAvatarUrl(qParticipant.getAvatarUrl());
                qiscusMessage.setSender(qUser);
                qiscusMessage.getSender().setAvatarUrl(qParticipant.getAvatarUrl());
            }
        }
        cursor.close();
        return qiscusMessage;
    }

    @Override
    public QMessage getLatestReadComment(long roomId) {
        if (!isDatabaseReady()) return null;
        String query = "SELECT * FROM "
                + QiscusDb.CommentTable.TABLE_NAME + " WHERE "
                + QiscusDb.CommentTable.COLUMN_ID + " != -1 "
                + " AND " + QiscusDb.CommentTable.COLUMN_ROOM_ID + " = " + roomId
                + " AND " + QiscusDb.CommentTable.COLUMN_STATE + " = " + QMessage.STATE_READ
                + " ORDER BY " + QiscusDb.CommentTable.COLUMN_TIME + " DESC"
                + " LIMIT " + 1;

        Cursor cursor = sqLiteReadDatabase.rawQuery(query, null);
        QMessage qiscusMessage = null;
        while (cursor.moveToNext()) {
            qiscusMessage = QiscusDb.CommentTable.parseCursor(cursor);
            QParticipant qParticipant = getMember(qiscusMessage.getSender().getId());
            if (qParticipant != null) {
                QUser qUser = new QUser();
                qUser.setId(qParticipant.getId());
                qUser.setName(qParticipant.getName());
                qUser.setExtras(qParticipant.getExtras());
                qUser.setAvatarUrl(qParticipant.getAvatarUrl());
                qiscusMessage.setSender(qUser);
                qiscusMessage.getSender().setAvatarUrl(qParticipant.getAvatarUrl());
            }
        }
        cursor.close();
        return qiscusMessage;
    }

    @Override
    public List<QMessage> getPendingComments() {
        if (!isDatabaseReady()) return new ArrayList<>();
        String query = "SELECT * FROM "
                + QiscusDb.CommentTable.TABLE_NAME + " WHERE "
                + QiscusDb.CommentTable.COLUMN_STATE + " = " + QMessage.STATE_PENDING
                + " ORDER BY " + QiscusDb.CommentTable.COLUMN_TIME + " ASC";

        Cursor cursor = null;

        List<QMessage> qiscusMessages = new ArrayList<>();
        try {
            cursor = sqLiteReadDatabase.rawQuery(query, null);
            while (cursor.moveToNext()) {
                QMessage qiscusMessage = QiscusDb.CommentTable.parseCursor(cursor);
                QParticipant qParticipant = getMember(qiscusMessage.getSender().getId());
                if (qParticipant != null) {
                    QUser qUser = new QUser();
                    qUser.setId(qParticipant.getId());
                    qUser.setName(qParticipant.getName());
                    qUser.setExtras(qParticipant.getExtras());
                    qUser.setAvatarUrl(qParticipant.getAvatarUrl());
                    qiscusMessage.setSender(qUser);
                    qiscusMessage.getSender().setAvatarUrl(qParticipant.getAvatarUrl());
                }
                qiscusMessages.add(qiscusMessage);
            }
        } catch (Exception e) {
            return qiscusMessages;
        } finally {
            cursor.close();
        }
        return qiscusMessages;
    }

    @Override
    public Observable<List<QMessage>> getObservablePendingComments() {
        return Observable.create(subscriber -> {
            subscriber.onNext(getPendingComments());
            subscriber.onCompleted();
        }, Emitter.BackpressureMode.BUFFER);
    }

    @Override
    public List<QMessage> searchComments(String query, long roomId, int limit, int offset) {
        if (!isDatabaseReady()) return new ArrayList<>();
        String sql = "SELECT * FROM "
                + QiscusDb.CommentTable.TABLE_NAME + " WHERE "
                + QiscusDb.CommentTable.COLUMN_ROOM_ID + " = " + roomId + " AND "
                + QiscusDb.CommentTable.COLUMN_MESSAGE + " LIKE '%" + query + "%' " + " AND "
                + QiscusDb.CommentTable.COLUMN_HARD_DELETED + " = " + 0
                + " ORDER BY " + QiscusDb.CommentTable.COLUMN_TIME + " DESC "
                + " LIMIT " + limit + " OFFSET " + offset;

        Cursor cursor = sqLiteReadDatabase.rawQuery(sql, null);
        List<QMessage> qiscusMessages = new ArrayList<>();
        while (cursor.moveToNext()) {
            QMessage qiscusMessage = QiscusDb.CommentTable.parseCursor(cursor);
            QParticipant qParticipant = getMember(qiscusMessage.getSender().getId());
            if (qParticipant != null) {
                QUser qUser = new QUser();
                qUser.setId(qParticipant.getId());
                qUser.setName(qParticipant.getName());
                qUser.setExtras(qParticipant.getExtras());
                qUser.setAvatarUrl(qParticipant.getAvatarUrl());
                qiscusMessage.setSender(qUser);
                qiscusMessage.getSender().setAvatarUrl(qParticipant.getAvatarUrl());
            }
            qiscusMessages.add(qiscusMessage);
        }
        cursor.close();
        return qiscusMessages;
    }

    @Override
    public List<QMessage> searchComments(String query, int limit, int offset) {
        if (!isDatabaseReady()) return new ArrayList<>();
        String sql = "SELECT * FROM "
                + QiscusDb.CommentTable.TABLE_NAME + " WHERE "
                + QiscusDb.CommentTable.COLUMN_MESSAGE + " LIKE '%" + query + "%' " + " AND "
                + QiscusDb.CommentTable.COLUMN_HARD_DELETED + " = " + 0
                + " ORDER BY " + QiscusDb.CommentTable.COLUMN_TIME + " DESC "
                + " LIMIT " + limit + " OFFSET " + offset;

        Cursor cursor = sqLiteReadDatabase.rawQuery(sql, null);
        List<QMessage> qiscusMessages = new ArrayList<>();
        while (cursor.moveToNext()) {
            QMessage qiscusMessage = QiscusDb.CommentTable.parseCursor(cursor);
            QParticipant qParticipant = getMember(qiscusMessage.getSender().getId());
            if (qParticipant != null) {
                QUser qUser = new QUser();
                qUser.setId(qParticipant.getId());
                qUser.setName(qParticipant.getName());
                qUser.setExtras(qParticipant.getExtras());
                qUser.setAvatarUrl(qParticipant.getAvatarUrl());
                qiscusMessage.setSender(qUser);
                qiscusMessage.getSender().setAvatarUrl(qParticipant.getAvatarUrl());
            }
            qiscusMessages.add(qiscusMessage);
        }
        cursor.close();
        return qiscusMessages;
    }

    @Override
    public void clear() {
        if (!isDatabaseReady()) return;
        synchronized (dbLock) {
            sqLiteWriteDatabase.beginTransaction();
            try {
                sqLiteWriteDatabase.delete(QiscusDb.RoomTable.TABLE_NAME, null, null);
                sqLiteWriteDatabase.delete(QiscusDb.MemberTable.TABLE_NAME, null, null);
                sqLiteWriteDatabase.delete(QiscusDb.RoomMemberTable.TABLE_NAME, null, null);
                sqLiteWriteDatabase.delete(QiscusDb.FilesTable.TABLE_NAME, null, null);
                sqLiteWriteDatabase.delete(QiscusDb.CommentTable.TABLE_NAME, null, null);
                sqLiteWriteDatabase.setTransactionSuccessful();
            } catch (Exception e) {
                qiscusCore.getErrorLogger().print(e);
            } finally {
                sqLiteWriteDatabase.endTransaction();
            }
        }
    }

    private void sortRooms(List<QChatRoom> qChatRooms) {
        Collections.sort(qChatRooms, (room1, room2) -> {
            if (room1.getLastMessage() != null && room2.getLastMessage() != null) {
                return room2.getLastMessage().getTimestamp().compareTo(room1.getLastMessage().getTimestamp());
            } else if (room1.getLastMessage() == null && room2.getLastMessage() != null) {
                return 1;
            } else if (room1.getLastMessage() != null && room2.getLastMessage() == null) {
                return -1;
            }
            return 0;
        });
    }
}
