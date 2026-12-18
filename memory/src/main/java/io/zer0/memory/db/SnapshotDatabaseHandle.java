package io.zer0.memory.db;

import android.content.ContentValues;
import android.database.Cursor;
import android.database.SQLException;
import android.database.sqlite.SQLiteTransactionListener;
import android.os.CancellationSignal;
import android.util.Pair;
import androidx.sqlite.db.SupportSQLiteDatabase;
import androidx.sqlite.db.SupportSQLiteQuery;
import androidx.sqlite.db.SupportSQLiteStatement;
import java.util.List;
import java.util.Locale;

/**
 * Room retains the SupportSQLiteDatabase it obtained when the first DAO ran.
 * Keep that identity stable while the snapshot helper swaps the underlying database.
 * No query may silently open a different file during the replacement interval.
 */
final class SnapshotDatabaseHandle implements SupportSQLiteDatabase {
    private volatile SupportSQLiteDatabase active;

    void bind(SupportSQLiteDatabase database) {
        active = database;
    }

    private SupportSQLiteDatabase connection() {
        SupportSQLiteDatabase db = active;
        if (db == null) throw new IllegalStateException("Database temporarily unavailable during restore");
        return db;
    }

    @Override public void close() throws java.io.IOException {
        SupportSQLiteDatabase db = active;
        if (db != null) db.close();
    }

    @Override public SupportSQLiteStatement compileStatement(String arg0) {
        return connection().compileStatement(arg0);
    }

    @Override public void beginTransaction() {
        connection().beginTransaction();
    }

    @Override public void beginTransactionNonExclusive() {
        connection().beginTransactionNonExclusive();
    }

    @Override public void beginTransactionReadOnly() {
        connection().beginTransactionReadOnly();
    }

    @Override public void beginTransactionWithListener(SQLiteTransactionListener arg0) {
        connection().beginTransactionWithListener(arg0);
    }

    @Override public void beginTransactionWithListenerNonExclusive(SQLiteTransactionListener arg0) {
        connection().beginTransactionWithListenerNonExclusive(arg0);
    }

    @Override public void beginTransactionWithListenerReadOnly(SQLiteTransactionListener arg0) {
        connection().beginTransactionWithListenerReadOnly(arg0);
    }

    @Override public void endTransaction() {
        connection().endTransaction();
    }

    @Override public void setTransactionSuccessful() {
        connection().setTransactionSuccessful();
    }

    @Override public boolean inTransaction() {
        return connection().inTransaction();
    }

    @Override public boolean isDbLockedByCurrentThread() {
        return connection().isDbLockedByCurrentThread();
    }

    @Override public boolean yieldIfContendedSafely() {
        return connection().yieldIfContendedSafely();
    }

    @Override public boolean yieldIfContendedSafely(long arg0) {
        return connection().yieldIfContendedSafely(arg0);
    }

    @Override public boolean isExecPerConnectionSQLSupported() {
        return connection().isExecPerConnectionSQLSupported();
    }

    @Override public void execPerConnectionSQL(String arg0, Object[] arg1) {
        connection().execPerConnectionSQL(arg0, arg1);
    }

    @Override public int getVersion() {
        return connection().getVersion();
    }

    @Override public void setVersion(int arg0) {
        connection().setVersion(arg0);
    }

    @Override public long getMaximumSize() {
        return connection().getMaximumSize();
    }

    @Override public long setMaximumSize(long arg0) {
        return connection().setMaximumSize(arg0);
    }

    @Override public long getPageSize() {
        return connection().getPageSize();
    }

    @Override public void setPageSize(long arg0) {
        connection().setPageSize(arg0);
    }

    @Override public Cursor query(String arg0) {
        return connection().query(arg0);
    }

    @Override public Cursor query(String arg0, Object[] arg1) {
        return connection().query(arg0, arg1);
    }

    @Override public Cursor query(SupportSQLiteQuery arg0) {
        return connection().query(arg0);
    }

    @Override public Cursor query(SupportSQLiteQuery arg0, CancellationSignal arg1) {
        return connection().query(arg0, arg1);
    }

    @Override public long insert(String arg0, int arg1, ContentValues arg2) throws SQLException {
        return connection().insert(arg0, arg1, arg2);
    }

    @Override public int delete(String arg0, String arg1, Object[] arg2) {
        return connection().delete(arg0, arg1, arg2);
    }

    @Override public int update(String arg0, int arg1, ContentValues arg2, String arg3, Object[] arg4) {
        return connection().update(arg0, arg1, arg2, arg3, arg4);
    }

    @Override public void execSQL(String arg0) throws SQLException {
        connection().execSQL(arg0);
    }

    @Override public void execSQL(String arg0, Object[] arg1) throws SQLException {
        connection().execSQL(arg0, arg1);
    }

    @Override public boolean isReadOnly() {
        return connection().isReadOnly();
    }

    @Override public boolean isOpen() {
        SupportSQLiteDatabase db = active;
        return db != null && db.isOpen();
    }

    @Override public boolean needUpgrade(int arg0) {
        return connection().needUpgrade(arg0);
    }

    @Override public String getPath() {
        return connection().getPath();
    }

    @Override public void setLocale(Locale arg0) {
        connection().setLocale(arg0);
    }

    @Override public void setMaxSqlCacheSize(int arg0) {
        connection().setMaxSqlCacheSize(arg0);
    }

    @Override public void setForeignKeyConstraintsEnabled(boolean arg0) {
        connection().setForeignKeyConstraintsEnabled(arg0);
    }

    @Override public boolean enableWriteAheadLogging() {
        return connection().enableWriteAheadLogging();
    }

    @Override public void disableWriteAheadLogging() {
        connection().disableWriteAheadLogging();
    }

    @Override public boolean isWriteAheadLoggingEnabled() {
        return connection().isWriteAheadLoggingEnabled();
    }

    @Override public List<Pair<String, String>> getAttachedDbs() {
        return connection().getAttachedDbs();
    }

    @Override public boolean isDatabaseIntegrityOk() {
        return connection().isDatabaseIntegrityOk();
    }
}
