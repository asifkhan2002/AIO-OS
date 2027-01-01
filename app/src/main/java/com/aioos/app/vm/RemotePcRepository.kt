package com.aioos.app.vm

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

data class RemotePcProfile(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val host: String,
    val port: Int = 5900,
    val password: String = ""
)

object RemotePcRepository {
    private const val PREFS_NAME = "aio_remote_pcs"
    private const val KEY_LIST = "pcs_json"

    fun listAll(context: Context): List<RemotePcProfile> {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val raw = prefs.getString(KEY_LIST, null) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.getJSONObject(i)
                    add(
                        RemotePcProfile(
                            id = obj.optString("id", UUID.randomUUID().toString()),
                            name = obj.optString("name", "PC"),
                            host = obj.optString("host", ""),
                            port = obj.optInt("port", 5900),
                            password = obj.optString("password", "")
                        )
                    )
                }
            }
        }.getOrDefault(emptyList())
    }

    fun save(context: Context, profile: RemotePcProfile): List<RemotePcProfile> {
        val current = listAll(context).filterNot { it.id == profile.id }.toMutableList()
        current.add(0, profile)
        persist(context, current)
        return current
    }

    fun delete(context: Context, id: String): List<RemotePcProfile> {
        val current = listAll(context).filterNot { it.id == id }
        persist(context, current)
        return current
    }

    private fun persist(context: Context, list: List<RemotePcProfile>) {
        val arr = JSONArray()
        list.forEach { p ->
            arr.put(
                JSONObject().apply {
                    put("id", p.id)
                    put("name", p.name)
                    put("host", p.host)
                    put("port", p.port)
                    put("password", p.password)
                }
            )
        }
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_LIST, arr.toString())
            .apply()
    }
}
