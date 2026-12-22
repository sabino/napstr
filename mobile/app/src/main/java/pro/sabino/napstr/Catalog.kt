package pro.sabino.napstr

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import android.widget.ImageView
import org.json.JSONArray
import org.json.JSONObject
import java.lang.ref.WeakReference
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.Executors
import javax.net.ssl.HttpsURLConnection

object Catalog {
    val regions=linkedMapOf("br" to "Brasil","us" to "United States","gb" to "United Kingdom","pt" to "Portugal",
        "mx" to "México","ar" to "Argentina","fr" to "France","ca" to "Canada","au" to "Australia",
        "de" to "Deutschland","jp" to "Japan","in" to "India","es" to "España","kr" to "Korea")
    val region get()=Core.prefs.getString("country","br")?:"br"
    val artPool=Executors.newFixedThreadPool(3)
    private val metadata=Executors.newFixedThreadPool(2)
    private val bitmaps=object:LruCache<String,Bitmap>(16*1024*1024) {
        override fun sizeOf(key:String,value:Bitmap)=value.allocationByteCount
    }
    private val pending=mutableMapOf<String,MutableList<WeakReference<ImageView>>>()
    private val missed=LruCache<String,Long>(300)
    private val inFlight=mutableSetOf<String>()
    fun escape(s:String)=URLEncoder.encode(s,"UTF-8")
    private fun get(url:String,limit:Int=2*1024*1024):ByteArray {
        val c=URL(url).openConnection() as HttpsURLConnection
        try {
            c.setRequestProperty("User-Agent","NapstrAndroid/0.3 (https://github.com/sabino/napstr)")
            c.connectTimeout=7000;c.readTimeout=14000
            require(c.responseCode==200){"Directory unavailable"}
            val bytes=java.io.ByteArrayOutputStream()
            c.inputStream.use { input ->
                val buf=ByteArray(16384)
                while(true) {
                    val n=input.read(buf)
                    if(n<=0)break
                    require(bytes.size()+n<=limit)
                    bytes.write(buf,0,n)
                }
            }
            return bytes.toByteArray()
        } finally {c.disconnect()}
    }
    fun json(url:String)=JSONObject(String(get(url),Charsets.UTF_8))
    fun charts(code:String) {
        val key="chart-$code"
        val now=System.currentTimeMillis()
        if(now-Core.prefs.getLong("$key.at",0)<3600000 || !inFlight.add(code))return
        metadata.execute {
            val data=runCatching {
                val global=code=="global"
                val rows=if(global)json("https://api.listenbrainz.org/1/stats/sitewide/recordings?range=week&count=20")
                    .getJSONObject("payload").getJSONArray("recordings")
                else json("https://rss.marketingtools.apple.com/api/v2/$code/music/most-played/25/songs.json")
                    .getJSONObject("feed").getJSONArray("results")
                (0 until rows.length()).map { i ->
                    val r=rows.getJSONObject(i)
                    val mbid=r.optString("caa_release_mbid")
                    val image=if(global) {
                        if(mbid.length==36)"https://coverartarchive.org/release/$mbid/front-250" else ""
                    } else r.optString("artworkUrl100")
                    Song(JSONObject().put("fileId","chart:$code:$i:$now")
                        .put("title",r.optString(if(global)"track_name" else "name"))
                        .put("artist",r.optString(if(global)"artist_name" else "artistName"))
                        .put("album",if(global)"%,d listens".format(r.optLong("listen_count")) else r.optJSONArray("genres")?.optJSONObject(0)?.optString("name").orEmpty())
                        .put("image",image))
                }
            }
            Core.main.post {
                inFlight.remove(code)
                data.onSuccess { rows ->
                    Core.save(key,rows);Core.prefs.edit().putLong("$key.at",now).apply()
                    Core.onChange?.invoke()
                }
            }
        }
    }

    private fun lookup(t:Song):String {
        if(t.image.startsWith("https://"))return t.image
        if(t.artist.isBlank() || t.id.startsWith("chart:"))return ""
        val key="art:"+t.id
        Core.prefs.getString(key,null)?.let{return it}
        // The fallback only uses public album metadata. Never send paths, keys or hashes.
        val term=escape(t.artist+" "+t.album.ifEmpty { t.raw.optString("title") })
        val songs=json("https://itunes.apple.com/search?entity=song&limit=6&term=$term").getJSONArray("results")
        for (i in 0 until songs.length()) {
            val row=songs.getJSONObject(i)
            if(!row.optString("artistName").equals(t.artist,true))continue
            if(!row.optString("trackName").equals(t.title,true) &&
                (t.album.isBlank()||!row.optString("collectionName").equals(t.album,true)))continue
            val url=row.optString("artworkUrl100").replace("100x100bb","300x300bb")
            if(url.startsWith("https://")){Core.prefs.edit().putString(key,url).apply();return url}
        }
        return ""
    }
    fun art(view:ImageView,t:Song) {
        val key=t.id
        fun assign(v:ImageView,image:Bitmap){
            if(v.tag==key){v.scaleType=ImageView.ScaleType.CENTER_CROP;v.setImageBitmap(image)}
        }
        bitmaps.get(key)?.let{assign(view,it);return}
        if((missed.get(key)?:0L)>System.currentTimeMillis())return
        pending[key]?.let{it.add(WeakReference(view));return}
        if(pending.size>=40)return
        pending[key]=mutableListOf(WeakReference(view))
        artPool.execute {
            val img=runCatching {
                val url=lookup(t)
                if(url.isEmpty())return@runCatching null
                val b=get(url)
                val o=BitmapFactory.Options().apply{inJustDecodeBounds=true}
                BitmapFactory.decodeByteArray(b,0,b.size,o)
                if(o.outWidth !in 1..6000 || o.outHeight !in 1..6000) return@runCatching null
                o.inJustDecodeBounds=false
                while(maxOf(o.outWidth,o.outHeight)/o.inSampleSize.coerceAtLeast(1)>600)o.inSampleSize=o.inSampleSize.coerceAtLeast(1)*2
                BitmapFactory.decodeByteArray(b,0,b.size,o)
            }.getOrNull()
            Core.main.post {
                val views=pending.remove(key)
                if(img!=null){
                    bitmaps.put(key,img)
                    views?.forEach { it.get()?.let{v->assign(v,img)} }
                } else missed.put(key,System.currentTimeMillis()+120000)
            }
        }
    }
}
