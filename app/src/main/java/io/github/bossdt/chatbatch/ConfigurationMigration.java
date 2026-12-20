package io.github.bossdt.chatbatch;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.net.Uri;
import android.os.Binder;
import android.os.Bundle;

public final class ConfigurationMigration extends ContentProvider {
    static final String OLD_PACKAGE = "io.github.bossdt.chatbatch";
    private static final String NEW_PACKAGE = "com.pine.fuckboss";
    private static final Uri MIGRATION = Uri.parse("content://" + OLD_PACKAGE + ".migration");

    static boolean transfer(Context context, AiProvider destination) {
        if (!NEW_PACKAGE.equals(context.getPackageName()) || !destination.profiles().isEmpty()) {
            return false;
        }
        try {
            if (context.getPackageManager().checkSignatures(OLD_PACKAGE, NEW_PACKAGE)
                    != PackageManager.SIGNATURE_MATCH) return false;
            Bundle profiles = context.getContentResolver().call(MIGRATION, "take", null, null);
            if (profiles == null) return false;
            destination.importFromMigration(profiles);
            return !destination.profiles().isEmpty();
        } catch (RuntimeException failure) {
            return false;
        }
    }

    @Override
    public Bundle call(String method, String arg, Bundle extras) {
        Context context = getContext();
        if (context == null || !OLD_PACKAGE.equals(context.getPackageName())
                || !NEW_PACKAGE.equals(getCallingPackage()) || !"take".equals(method)) {
            throw new SecurityException("Unsupported migration request");
        }
        PackageManager packages = context.getPackageManager();
        try {
            if (packages.getPackageUid(NEW_PACKAGE, 0) != Binder.getCallingUid()
                    || packages.checkSignatures(OLD_PACKAGE, NEW_PACKAGE)
                    != PackageManager.SIGNATURE_MATCH) {
                throw new SecurityException("Unsupported migration caller");
            }
        } catch (PackageManager.NameNotFoundException failure) {
            throw new SecurityException("Unsupported migration caller");
        }
        long identity = Binder.clearCallingIdentity();
        try {
            return new AiProvider(context).exportForMigration();
        } finally {
            Binder.restoreCallingIdentity(identity);
        }
    }

    @Override public boolean onCreate() { return true; }
    @Override public Cursor query(Uri uri, String[] projection, String selection,
            String[] selectionArgs, String sortOrder) { throw new UnsupportedOperationException(); }
    @Override public String getType(Uri uri) { throw new UnsupportedOperationException(); }
    @Override public Uri insert(Uri uri, ContentValues values) { throw new UnsupportedOperationException(); }
    @Override public int delete(Uri uri, String selection, String[] selectionArgs) {
        throw new UnsupportedOperationException();
    }
    @Override public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) {
        throw new UnsupportedOperationException();
    }
}
