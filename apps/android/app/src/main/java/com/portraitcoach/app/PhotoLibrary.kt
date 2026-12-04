package com.portraitcoach.app

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.net.Uri
import android.provider.MediaStore

data class LibraryPhoto(val id: Long, val originalUri: Uri, val name: String, val takenAt: Long,
                        val width: Int, val height: Int, val favorite: Boolean)

/** Local catalog: original URI is immutable; future edits must create separate versions. */
class PhotoLibrary(context: Context) : SQLiteOpenHelper(context.applicationContext, "photo_library.db", null, 1) {
    private val resolver = context.applicationContext.contentResolver
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE photos (id INTEGER PRIMARY KEY AUTOINCREMENT, original_uri TEXT NOT NULL UNIQUE, name TEXT NOT NULL, taken_at INTEGER NOT NULL, width INTEGER NOT NULL, height INTEGER NOT NULL, favorite INTEGER NOT NULL DEFAULT 0, available INTEGER NOT NULL DEFAULT 1)")
    }
    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit

    /** Scoped MediaStore exposes app-owned files without requesting full-library permissions. */
    fun refresh(): List<LibraryPhoto> {
        val records = mutableListOf<ContentValues>()
        val columns = arrayOf(MediaStore.Images.Media._ID, MediaStore.Images.Media.DISPLAY_NAME,
            MediaStore.Images.Media.DATE_ADDED, MediaStore.Images.Media.WIDTH, MediaStore.Images.Media.HEIGHT)
        val cursor = resolver.query(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, columns,
            "${MediaStore.Images.Media.RELATIVE_PATH} = ? AND ${MediaStore.Images.Media.IS_PENDING} = 0",
            arrayOf("Pictures/PortraitCoach/"), "${MediaStore.Images.Media.DATE_ADDED} DESC")
            ?: error("照片索引暂不可用")
        cursor.use {
            while (it.moveToNext()) {
                val uri = ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, it.getLong(0))
                records += ContentValues().apply {
                    put("original_uri", uri.toString()); put("name", it.getString(1) ?: "照片")
                    put("taken_at", it.getLong(2) * 1000); put("width", it.getInt(3)); put("height", it.getInt(4))
                    put("available", 1)
                }
            }
        }
        val db = writableDatabase
        db.beginTransaction()
        try {
            db.execSQL("UPDATE photos SET available = 0")
            records.forEach { values ->
                val uri = values.getAsString("original_uri")
                if (db.update("photos", values, "original_uri = ?", arrayOf(uri)) == 0)
                    db.insertOrThrow("photos", null, values)
            }
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
        return list()
    }
    fun list(): List<LibraryPhoto> = buildList {
        readableDatabase.rawQuery("SELECT id, original_uri, name, taken_at, width, height, favorite FROM photos WHERE available = 1 ORDER BY taken_at DESC, id DESC", null).use {
            while (it.moveToNext()) add(LibraryPhoto(it.getLong(0), Uri.parse(it.getString(1)), it.getString(2),
                it.getLong(3), it.getInt(4), it.getInt(5), it.getInt(6) != 0))
        }
    }
    fun favorite(id: Long, value: Boolean) {
        writableDatabase.update("photos", ContentValues().apply { put("favorite", if (value) 1 else 0) },
            "id = ?", arrayOf(id.toString()))
    }
}
