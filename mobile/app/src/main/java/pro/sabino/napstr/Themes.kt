package pro.sabino.napstr

import android.content.SharedPreferences
import org.json.JSONObject
import java.util.Locale

/** Declarative skins select a native layout. No paths, resources or executable code. */
data class Skin(
    val name:String, val label:String, val base:String, val bg:Int, val panel:Int,
    val fg:Int, val dim:Int, val accent:Int, val top:Int, val ink:Int,
    val metal:Int, val display:Int, val trim:Int, val gap:Int, val radius:Int, val font:String,
    val rail:Int=144, val share:Int=38
){
    val classic get()=base=="classic"
    val amp get()=base=="amp"
    val wave get()=base=="wave"
    val modern get()=base=="modern"
    val retro get()=amp || wave
    fun json():JSONObject {
        fun rgb(c:Int)="#%06X".format(Locale.ROOT,c and 0xffffff)
        return JSONObject().put("version",1).put("name",label).put("base",base)
            .put("rail",rail).put("share",share).put("gap",gap).put("radius",radius).put("font",font)
            .put("colors",JSONObject().put("background",rgb(bg)).put("panel",rgb(panel))
                .put("text",rgb(fg)).put("secondary",rgb(dim)).put("accent",rgb(accent))
                .put("header",rgb(top)).put("buttonText",rgb(ink)).put("metal",rgb(metal))
                .put("display",rgb(display)).put("trim",rgb(trim)))
    }
    companion object {
        private fun stock(key:String,label:String,palette:String,gap:Int,font:String="sans-serif"):Skin {
            val c=palette.split(" ").map(::color)
            return Skin(key.uppercase(Locale.ROOT),label,key,c[0],c[1],c[2],c[3],c[4],c[5],c[6],c[7],c[8],c[9],gap,21,font)
        }
        val MODERN=stock("modern","Napstr","101014 292735 ffffff bdbbc9 bcadff 302550 ffffff 292735 101014 bcadff",10)
        val CLASSIC=stock("classic","Napstr 98","c0c0c0 c0c0c0 101010 353535 000080 008080 101010 c0c0c0 ffffff 1084a6",0)
        val AMP=stock("amp","Winamp","1e1e2f 373757 f4f4ff d4d4e0 00ff00 28283f 26384d cbdce2 000000 efcc77",6)
        val WAVE=stock("wave","Windows Media Player","394472 394472 ffffff dae3ff b0df37 6071c1 27324d c1d1ea 000000 004e98",8)
        val entries=listOf(MODERN,CLASSIC,AMP,WAVE)
        const val PREFIX="import:"
        fun choices(prefs:SharedPreferences):List<Skin> = entries + prefs.all.keys.filter{it.startsWith(PREFIX)}.sorted().mapNotNull{
            runCatching{parse(prefs.getString(it,null)!!)}.getOrNull()
        }
        fun parse(text:String):Skin {
            require(text.length<=16384)
            val o=JSONObject(text)
            require(o.keys().asSequence().all{it in setOf("version","name","base","colors","gap","radius","font","rail","share")})
            require(o.get("version")==1)
            val b=entries.single{it.base==o.get("base")}
            val name=(o.get("name") as String).trim()
            require(name.length in 1..40 && name.none{it.isISOControl() || it in '\u202a'..'\u202e'})
            val c=o.getJSONObject("colors")
            val valid=b.json().getJSONObject("colors")
            require(c.keys().asSequence().all{valid.has(it)})
            fun token(key:String):Int{
                val raw=(if(c.has(key))c.get(key) else valid.get(key)) as String
                require(raw.matches(Regex("#[0-9a-fA-F]{6}")))
                return color(raw.substring(1))
            }
            fun number(key:String,default:Int,range:IntRange):Int{
                val n=if(o.has(key))o.get(key) as Int else default
                require(n in range)
                return n
            }
            val font=if(o.has("font"))o.get("font") as String else b.font
            require(font in listOf("sans-serif","sans-serif-condensed","serif","monospace"))
            return b.copy(name=PREFIX+name,label=name,bg=token("background"),panel=token("panel"),
                fg=token("text"),dim=token("secondary"),accent=token("accent"),top=token("header"),
                ink=token("buttonText"),metal=token("metal"),display=token("display"),trim=token("trim"),
                gap=number("gap",b.gap,0..18),radius=number("radius",b.radius,0..28),font=font,
                rail=number("rail",b.rail,112..178),share=number("share",b.share,24..43))
        }
    }
}
