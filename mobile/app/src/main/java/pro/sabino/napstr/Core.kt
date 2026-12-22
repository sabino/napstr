package pro.sabino.napstr

import android.content.Context
import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

data class Song(val raw: JSONObject) {
    val id = raw.optString("fileId")
    val title = raw.optString("title").ifBlank { raw.optString("filename","Untitled") }
    val artist = raw.optString("artist")
    val album = raw.optString("album")
    val format = raw.optString("format")
    val bytes = raw.optLong("size")
    val image = raw.optString("image")
    val podcast = raw.optString("podcast")
    val sources = raw.optJSONArray("sources") ?: JSONArray()
    fun request(op:String):JSONObject {
        val keys = JSONArray()
        for (i in 0 until sources.length()) keys.put(sources.getJSONObject(i).getString("pubkey"))
        return JSONObject().put("op",op).put("id",id).put("sources",keys)
    }
}
fun JSONArray.songs() = (0 until length()).mapNotNull { optJSONObject(it)?.let(::Song) }
fun List<Song>.encode() = JSONArray(map { it.raw }).toString()
fun String.asSongs() = runCatching { JSONArray(this).songs() }.getOrDefault(emptyList())
fun bytes(n:Long):String = when {
    n >= 1048576 -> "%.1f MB".format(n/1048576.0)
    n >= 1024 -> "%.1f KB".format(n/1024.0)
    else -> "$n B"
}
fun clock(ms:Long):String = "%d:%02d".format(ms/60000,ms/1000%60)

object Core {
    private external fun call(root:String, request:String):String?
    private val loaded by lazy { System.loadLibrary("napstr_standalone"); true }
    val main = Handler(Looper.getMainLooper())
    private val workers = Executors.newFixedThreadPool(4)
    val media = Executors.newFixedThreadPool(3)
    private val monitor = Executors.newSingleThreadExecutor()
    val generation = AtomicInteger()
    lateinit var prefs:SharedPreferences
    private lateinit var root:String
    var library = listOf<Song>()
    var trending = listOf<Song>()
    var pending = mutableSetOf<String>()
    var queue = mutableListOf<Song>()
    var index = 0
    var shuffle = false
    var repeat = false
    val current get() = queue.getOrNull(index)
    var onFrame:(()->Unit)? = null
    var onChange:(()->Unit)? = null
    var message:((String)->Unit)? = null
    var network = JSONObject()
    var rate = 0L
    var busy = false
    var stage = ""
    var lastError = ""
    var startup = 0L
    var searchError = ""
    var discovering = false
    private var sampling = false
    private var sampledId = ""
    private var sampledAt = 0L
    private var sampledBytes = 0L
    fun init(context:Context) {
        if (::prefs.isInitialized) return
        prefs=context.getSharedPreferences("napstr-native",Context.MODE_PRIVATE)
        root=File(context.applicationInfo.dataDir,"standalone").path
        trending=collection("catalogue")
        library=collection("offline")
        val last=collection("last")
        if (last.isNotEmpty()) queue.add(last.first())
        refreshLibrary()
        discover()
        async({ request("transfers").getJSONArray("data") }) { jobs ->
            for (i in 0 until jobs.length()) {
                val job=jobs.getJSONObject(i)
                val state=job.optString("status")
                if (!state.startsWith("Failed") && state!="Complete") pending.add(job.getString("fileId"))
            }
        }
    }
    fun request(op:String, query:String="") = request(JSONObject().put("op",op).put("query",query))
    fun request(input:JSONObject):JSONObject {
        check(Looper.myLooper()!=Looper.getMainLooper())
        check(loaded)
        val result=JSONObject(call(root,input.toString()) ?: error("Engine unavailable"))
        if (result.has("error")) error(result.optString("error").take(220))
        return result
    }
    fun <T> async(work:()->T, failure:(String)->Unit={message?.invoke(it)}, success:(T)->Unit) {
        workers.execute {
            val r=runCatching(work)
            main.post { r.fold(success) { failure(it.message?.take(200) ?: "Unavailable") } }
        }
    }
    fun collection(key:String) = prefs.getString(key,"[]").orEmpty().asSongs()
    fun save(key:String,rows:List<Song>) = prefs.edit().putString(key,rows.encode()).apply()
    fun remember(t:Song) {
        save("last",listOf(t))
        save("recent", (listOf(t)+collection("recent")).distinctBy {it.id}.take(32))
    }
    fun refreshLibrary(){
        async({request("library").getJSONArray("data").songs()}) {
            library=it; save("offline",it.take(150));onChange?.invoke()
        }
    }
    fun discover(){
        if (discovering) return
        discovering=true
        async({request("search").getJSONArray("data").songs()}, {
            searchError=it;discovering=false;onChange?.invoke()
        }) {
            discovering=false
            searchError=if(it.isEmpty()) "No active seeders. Tap to retry." else ""
            if(it.isNotEmpty()){trending=it;save("catalogue",it.take(45))}
            onChange?.invoke()
        }
    }
    fun download(t:Song) {
        if (!pending.add(t.id)) return
        val remove=library.any{it.id==t.id}
        onFrame?.invoke()
        async({request(t.request(if(remove)"remove" else "save"))}, {
            pending.remove(t.id);message?.invoke(it);onChange?.invoke()
        }) { result ->
            if(remove || result.optString("data")==t.id) {
                pending.remove(t.id);refreshLibrary()
            }
            message?.invoke(if(remove) "Removed from downloads" else "Saving " + t.title)
            onChange?.invoke()
        }
    }

    // Only one stats call may be in flight. It never opens a relay or starts Tor.
    fun sample() {
        if (sampling) return
        sampling=true
        val key=current?.id.orEmpty()
        val poll = pending.isNotEmpty()
        monitor.execute {
            val result=runCatching {
                val info=request(JSONObject().put("op","stats").put("id",key)).getJSONObject("data")
                info to if(poll) request("transfers").getJSONArray("data") else JSONArray()
            }
            main.post {
                sampling=false
                result.onSuccess { (info,jobs) ->
                    val now=android.os.SystemClock.elapsedRealtime()
                    val got=info.optLong("received")
                    if (key==current?.id.orEmpty()) {
                        rate=if(sampledId==key && info.optString("phase")=="Downloading")
                            (got-sampledBytes).coerceAtLeast(0)*1000/(now-sampledAt).coerceAtLeast(1) else 0
                        sampledId=key;sampledAt=now;sampledBytes=got;network=info
                    }
                    var changed=false
                    for(i in 0 until jobs.length()){
                        val job=jobs.getJSONObject(i)
                        val status=job.optString("status")
                        if((status=="Complete" || status.startsWith("Failed")) && pending.remove(job.optString("fileId"))){
                            if(status.startsWith("Failed"))message?.invoke(status)
                            changed=true
                        }
                    }
                    if(changed)refreshLibrary()
                    onFrame?.invoke()
                }
            }
        }
    }
}
