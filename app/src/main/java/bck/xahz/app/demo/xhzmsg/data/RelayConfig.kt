package bck.xahz.app.demo.xhzmsg.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * relay 列表的三层来源：
 *
 * 1. res/raw/default_relays.json —— 编译进 APK 的「硬编码」默认值；
 * 2. /sdcard/Android/data/<包名>/files/relays.json —— 用户可编辑的扩展列表；
 * 3. SQLite seeds 表 —— 运行中真的连通过、被记下来的节点。
 *
 * 运行期无法改写 APK，所以「把发现的节点硬编码回包里」= 导出 seeds.json，
 * 下次构建前由 tools/merge-seeds.py 并进第 1 层。
 */
class RelayConfig(private val context: Context, private val store: MessageStore) {

    data class Entry(val url: String, val source: String)

    val externalFile: File
        get() = File(baseDir(), "relays.json")

    val seedFile: File
        get() = File(baseDir(), "seeds.json")

    private fun baseDir(): File =
        context.getExternalFilesDir(null) ?: File(context.filesDir, "external")

    fun ensureExternalFile() {
        val file = externalFile
        if (file.exists()) return
        runCatching {
            file.parentFile?.mkdirs()
            val template = JSONObject().apply {
                put("version", 1)
                put("note", "这里可以自己加 relay，重启 app 后生效；只填 wss:// 地址。")
                put("relays", JSONArray())
            }
            file.writeText(template.toString(2))
        }
    }

    fun defaults(): List<String> = runCatching {
        val text = context.resources.openRawResource(bck.xahz.app.demo.xhzmsg.R.raw.default_relays)
            .bufferedReader().use { it.readText() }
        val array = JSONArray(text)
        (0 until array.length()).mapNotNull { array.optString(it, "").takeIf { url -> url.startsWith("wss://") } }
    }.getOrDefault(emptyList())

    /** 外部 relays.json。既支持 ["wss://a"] 也支持 [{"url":"wss://a"}]。 */
    fun externalRelays(): List<String> = runCatching {
        val file = externalFile
        if (!file.exists()) return emptyList()
        val array = JSONArray(file.readText())
        val result = ArrayList<String>()
        for (i in 0 until array.length()) {
            val item = array.opt(i)
            val url = when (item) {
                is JSONObject -> item.optString("url", "")
                is String -> item
                else -> ""
            }
            if (url.startsWith("wss://")) result.add(url)
        }
        result
    }.getOrDefault(emptyList())

    /** 三层合并去重，顺序：默认 → 外部 → 运行期发现。 */
    fun mergedRelays(): List<Entry> {
        val seen = LinkedHashMap<String, Entry>()
        defaults().forEach { seen.putIfAbsent(normalize(it), Entry(normalize(it), "builtin")) }
        externalRelays().forEach { seen.putIfAbsent(normalize(it), Entry(normalize(it), "external")) }
        store.seeds().forEach { seed ->
            seen.putIfAbsent(normalize(seed.url), Entry(normalize(seed.url), "seed"))
        }
        return seen.values.toList()
    }

    fun normalize(url: String): String {
        var value = url.trim()
        if (!value.startsWith("wss://")) {
            value = value.removePrefix("https://").removePrefix("http://").removePrefix("ws://")
            value = "wss://$value"
        }
        return value.trimEnd('/')
    }

    /** 把「当前可用节点」落盘成 seeds.json，方便导出、也方便下次构建并入。 */
    fun writeSeedFile() {
        runCatching {
            val relays = mergedRelays()
            val array = JSONArray()
            relays.forEach { entry ->
                array.put(JSONObject().apply {
                    put("url", entry.url)
                    put("source", entry.source)
                })
            }
            val root = JSONObject().apply {
                put("app", "xhzmsg")
                put("kind", "relay-seeds")
                put("generated_at", System.currentTimeMillis())
                put("relays", array)
            }
            seedFile.parentFile?.mkdirs()
            seedFile.writeText(root.toString(2))
        }
    }

    fun addExternalRelay(url: String) {
        val normalized = normalize(url)
        if (!normalized.startsWith("wss://")) return
        val current = externalRelays().toMutableSet()
        current.add(normalized)
        val array = JSONArray()
        current.forEach { array.put(it) }
        val root = JSONObject().apply {
            put("version", 1)
            put("relays", array)
        }
        externalFile.parentFile?.mkdirs()
        externalFile.writeText(root.toString(2))
    }
}
