package com.lovemyshelf.lawplayer

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import java.io.File
import java.io.FileNotFoundException

/**
 * 카메라 앱이 찍은 사진을 쓸 자리를 내주는 작은 제공자.
 *
 * 판례보기의 [그림] 칸에서 '사진 찍기'를 고르면, 카메라 앱이 우리 앱의 캐시 폴더(cache/webcam)에
 * 바로 사진을 써요. 다른 앱에 우리 폴더를 그냥 열어 줄 수는 없어서, 그 한 파일만 빌려 주는 길을
 * 이 제공자가 만들어요(androidx의 FileProvider와 같은 일이에요. 이 앱은 androidx를 쓰지 않아서
 * 여기 필요한 것만 짧게 짰어요).
 *
 * 밖으로 열어 두지 않아요(manifest의 exported="false"). 사진을 찍으라고 보낸 그 한 자리만,
 * 그 한 번만 쓸 수 있어요(Intent에 붙인 빌려주기 표). 새 권한은 받지 않아요.
 */
class ShotProvider : ContentProvider() {

    companion object {
        const val AUTH = BuildConfig.APPLICATION_ID + ".shots"

        fun dir(c: Context): File = File(c.cacheDir, "webcam").apply { mkdirs() }

        fun uriFor(f: File): Uri = Uri.parse("content://$AUTH/" + Uri.encode(f.name))

        /** 주소에 적힌 파일. 폴더를 벗어나는 이름은 받지 않아요. */
        fun fileFor(c: Context, uri: Uri): File? {
            val n = uri.lastPathSegment ?: return null
            if (n.isEmpty() || n.contains('/') || n.contains('\\') || n.contains("..")) return null
            return File(dir(c), n)
        }
    }

    override fun onCreate(): Boolean = true

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        val c = context ?: throw FileNotFoundException(uri.toString())
        val f = fileFor(c, uri) ?: throw FileNotFoundException(uri.toString())
        val m = if (mode.contains("w")) {
            ParcelFileDescriptor.MODE_READ_WRITE or ParcelFileDescriptor.MODE_CREATE or ParcelFileDescriptor.MODE_TRUNCATE
        } else {
            ParcelFileDescriptor.MODE_READ_ONLY
        }
        return ParcelFileDescriptor.open(f, m)
    }

    /** 카메라 앱이 이름과 크기를 물어요. */
    override fun query(uri: Uri, proj: Array<String>?, sel: String?, args: Array<String>?, sort: String?): Cursor? {
        val c = context ?: return null
        val f = fileFor(c, uri) ?: return null
        val want = proj ?: arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
        val cols = ArrayList<String>()
        val vals = ArrayList<Any?>()
        for (k in want) when (k) {
            OpenableColumns.DISPLAY_NAME -> { cols.add(k); vals.add(f.name) }
            OpenableColumns.SIZE -> { cols.add(k); vals.add(f.length()) }
        }
        val cur = MatrixCursor(cols.toTypedArray(), 1)
        cur.addRow(vals.toTypedArray())
        return cur
    }

    override fun getType(uri: Uri): String = "image/jpeg"

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null

    override fun delete(uri: Uri, sel: String?, args: Array<String>?): Int = 0

    override fun update(uri: Uri, values: ContentValues?, sel: String?, args: Array<String>?): Int = 0
}
