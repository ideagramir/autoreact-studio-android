package com.ideagram.autoreact.engine

import android.content.Context
import android.net.Uri
import com.ideagram.autoreact.model.SavedOutfit
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream

object OutfitStore {
    private const val PREFS = "autoreact_outfits_prefs"
    private const val KEY_LIST = "outfits_json"

    fun listOutfits(context: Context): List<SavedOutfit> {
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_LIST, "[]") ?: "[]"
        val arr = JSONArray(raw)
        val out = mutableListOf<SavedOutfit>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val talkF = File(o.optString("talkFilePath"))
            val listenF = File(o.optString("listenFilePath"))
            if (talkF.exists() && listenF.exists()) {
                out.add(
                    SavedOutfit(
                        id = o.optString("id"),
                        name = o.optString("name"),
                        talkFilePath = talkF.absolutePath,
                        listenFilePath = listenF.absolutePath,
                        totalSizeMb = (talkF.length() + listenF.length()) / 1048576.0
                    )
                )
            }
        }
        return out
    }

    fun saveOutfit(context: Context, name: String, talkUri: Uri, listenUri: Uri): SavedOutfit {
        val id = "outfit_${System.currentTimeMillis()}"
        val dir = File(context.filesDir, "outfits/$id").apply { mkdirs() }
        val talkFile = File(dir, "talk.mp4")
        val listenFile = File(dir, "listen.mp4")
        copyUriToFile(context, talkUri, talkFile)
        copyUriToFile(context, listenUri, listenFile)

        val item = SavedOutfit(
            id = id,
            name = name.ifBlank { "ست جدید" },
            talkFilePath = talkFile.absolutePath,
            listenFilePath = listenFile.absolutePath,
            totalSizeMb = (talkFile.length() + listenFile.length()) / 1048576.0
        )
        val current = listOutfits(context) + item
        persist(context, current)
        return item
    }

    fun deleteOutfit(context: Context, id: String) {
        val current = listOutfits(context)
        current.firstOrNull { it.id == id }?.let {
            File(it.talkFilePath).parentFile?.deleteRecursively()
        }
        persist(context, current.filterNot { it.id == id })
    }

    private fun persist(context: Context, list: List<SavedOutfit>) {
        val arr = JSONArray()
        list.forEach { o ->
            arr.put(JSONObject().apply {
                put("id", o.id)
                put("name", o.name)
                put("talkFilePath", o.talkFilePath)
                put("listenFilePath", o.listenFilePath)
            })
        }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(KEY_LIST, arr.toString()).apply()
    }

    private fun copyUriToFile(context: Context, uri: Uri, dest: File) {
        context.contentResolver.openInputStream(uri)?.use { inp ->
            FileOutputStream(dest).use { out ->
                inp.copyTo(out, 64 * 1024)
            }
        } ?: throw IllegalStateException("خطا در خواندن فایل ویدیوی ست لباس.")
    }
}
