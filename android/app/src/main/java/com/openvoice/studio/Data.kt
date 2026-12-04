package com.openvoice.studio

import android.content.Context
import androidx.room.*
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit

@Entity(tableName = "items")
data class Item(@PrimaryKey val key: String, val id: String, val kind: String, val name: String, val date: String, val info: String)
@Dao interface ItemsDao {
    @Query("SELECT * FROM items WHERE kind = :kind ORDER BY date DESC") suspend fun list(kind: String): List<Item>
    @Query("DELETE FROM items WHERE kind = :kind") suspend fun clearKind(kind: String)
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun put(items: List<Item>)
    @Query("DELETE FROM items") suspend fun clear()
}
@Database(entities = [Item::class], version = 1, exportSchema = false)
abstract class StudioDb : RoomDatabase() { abstract fun items(): ItemsDao }

class StudioRepository(private val context: Context) {
    private val preferences = EncryptedSharedPreferences.create(context, "connection", MasterKey.Builder(context).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build(), EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV, EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM)
    private val db = Room.databaseBuilder(context, StudioDb::class.java, "studio.db").build()
    private val client = OkHttpClient.Builder().connectTimeout(15, TimeUnit.SECONDS).readTimeout(60, TimeUnit.SECONDS).build()
    var url: String
        get() = preferences.getString("url", "") ?: ""
        set(value) { preferences.edit().putString("url", value.trim().trimEnd('/')).apply() }
    var token: String
        get() = preferences.getString("token", "") ?: ""
        set(value) { preferences.edit().putString("token", value.trim()).apply() }
    private fun endpoint(path: String): String {
        val base = url
        require(base.startsWith("https://", ignoreCase = true)) { "Use an HTTPS backend URL." }
        require(token.isNotBlank()) { "Add your API token in Settings." }
        return base + "/api/v1/" + path
    }
    private fun request(path: String, method: String = "GET", body: RequestBody? = null): Request = Request.Builder().url(endpoint(path)).header("Authorization", "Bearer $token").method(method, body).build()
    private fun response(req: Request): ByteArray = client.newCall(req).execute().use { res ->
        val bytes = res.body?.bytes() ?: byteArrayOf()
        if (!res.isSuccessful) {
            val detail = try { JSONObject(String(bytes)).optString("detail", "Request failed") } catch (_: Exception) { "Request failed" }
            throw IllegalStateException("${res.code}: $detail")
        }
        bytes
    }
    suspend fun json(path: String, method: String = "GET", body: JSONObject? = null): JSONObject = withContext(Dispatchers.IO) {
        JSONObject(String(response(request(path, method, body?.toString()?.toRequestBody("application/json".toMediaType())))))
    }
    suspend fun upload(name: String, file: File) = withContext(Dispatchers.IO) {
        val body = MultipartBody.Builder().setType(MultipartBody.FORM).addFormDataPart("name", name).addFormDataPart("consent", "true").addFormDataPart("file", file.name, file.asRequestBody("application/octet-stream".toMediaType())).build()
        JSONObject(String(response(request("voices", "POST", body))))
    }
    suspend fun sync(kind: String): List<Item> = withContext(Dispatchers.IO) {
        val arr = org.json.JSONArray(String(response(request(kind))))
        val items = (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i); val id = o.getString("id")
            Item("$kind:$id", id, kind, o.getString("name"), o.getString("created_at"), if (kind == "voices") "${o.optDouble("duration").toInt()} sec reference" else o.optString("language"))
        }
        db.items().clearKind(kind); db.items().put(items); items
    }
    suspend fun cached(kind: String) = db.items().list(kind)
    suspend fun download(path: String): File = withContext(Dispatchers.IO) {
        val dir = File(context.cacheDir, "shared").apply { mkdirs() }
        val parts = path.split("/"); val id = parts.getOrNull(1) ?: error("Invalid audio path"); require(id.matches(Regex("[a-f0-9]{32}"))); val file = File(dir, if (parts[0] == "audio") "ai-generated-$id.wav" else "reference-$id.wav")
        file.writeBytes(response(request(path))); file
    }
    fun removeCached(item: Item) { val prefix = if (item.kind == "audio") "ai-generated" else "reference"; File(context.cacheDir, "shared/$prefix-${item.id}.wav").delete() }
    suspend fun clearCache() = withContext(Dispatchers.IO) { db.items().clear(); File(context.cacheDir, "shared").deleteRecursively(); context.cacheDir.listFiles()?.filter { it.name.startsWith("import-") || it.name.startsWith("reference-") }?.forEach { it.delete() } }
}
