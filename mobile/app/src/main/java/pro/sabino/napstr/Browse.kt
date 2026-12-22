package pro.sabino.napstr

import org.json.JSONObject

/** Small, activity-independent state for rotations and asynchronous responses. */
class Browse {
    companion object {
        val sections=listOf("Guide","Downloads","Liked","Playlists","Recent","Podcasts","Audiobooks")
    }
    var searchId=0
    var query=""
    var draft=""
    var results=emptyList<Song>()
    var status=""
    var selected:Song?=null
    var directoryQuery=""
    var changed:(()->Unit)?=null
    val scroll=mutableMapOf<String,Pair<Int,Int>>()
    val shelves=mutableMapOf<String,Int>()
    val choices=mutableMapOf<String,List<Song>>()
    val loading=mutableSetOf<String>()
    val errors=mutableMapOf<String,String>()

    fun search(term:String){
        val id=++searchId
        query=term;draft=term
        val local=(Core.library+Core.collection("recent")+Core.collection("likes")).distinctBy{it.id}.filter{(it.title+" "+it.artist+" "+it.album+" "+it.raw.optString("filename")).contains(term,true)}
        results=local
        status=if(term.isEmpty())"" else "Searching Nostr…"
        if(term.isEmpty())return
        Core.async({Core.request("search",term).getJSONArray("data").songs()},{
            if(id==searchId){status=it;changed?.invoke()}
        }) { rows->
            if(id==searchId){
                results=(local+rows).distinctBy{it.id}
                status=when(results.size){0->"No matches. Try another artist or title.";1->"1 track";else->"${results.size} tracks"}
                changed?.invoke()
            }
        }
    }

    fun key(section:String):String = when {
        selected!=null->selected!!.id
        section=="Podcasts"->"shows:${Catalog.region}:${directoryQuery}"
        else->"books"
    }

    private fun load(id:String,refresh:Boolean,work:()->List<Song>){
        if(!refresh && (choices.containsKey(id)||errors.containsKey(id)))return
        if(!loading.add(id))return
        errors.remove(id)
        Core.async(work,{
            loading.remove(id)
            errors[id]="Couldn’t load this list. Tap to retry."
            changed?.invoke()
        }){rows->
            loading.remove(id)
            choices[id]=rows
            changed?.invoke()
        }
    }

    fun browse(section:String,refresh:Boolean=false){
        val id=key(section)
        val item=selected
        val region=Catalog.region
        val term=directoryQuery
        if(item!=null) {
            if(item.raw.has("chapters")){
                choices[id]=item.raw.getJSONArray("chapters").songs()
            }else load(id,refresh){episodes(item,region)}
        }else if(section=="Podcasts"){
            load(id,refresh){shows(term,region)}
        }else{
            load("books",refresh){
                val rows=Core.request("books").getJSONArray("data")
                (0 until rows.length()).mapNotNull{i->
                    val row=rows.getJSONObject(i)
                    val chapters=row.getJSONArray("chapters")
                    if(chapters.length()==0)null else Song(JSONObject().put("fileId","book:"+row.getString("audiobookId"))
                        .put("title",row.getString("title")).put("artist",row.optString("author"))
                        .put("format","Napstr · ${chapters.length()} chapters").put("chapters",chapters))
                }
            }
            // A public catalogue remains available when there are no live Napstr book seeders.
            load("librivox",refresh){publicBooks()}
        }
    }

    private fun shows(term:String,region:String):List<Song>{
        val cache="shows-$region"
        if(term.isEmpty() && System.currentTimeMillis()-Core.prefs.getLong("$cache.at",0)<3600000) {
            Core.collection(cache).takeIf{it.isNotEmpty()}?.let{return it}
        }
        val response=if(term.isEmpty()){
            Catalog.json("https://rss.marketingtools.apple.com/api/v2/$region/podcasts/top/25/podcasts.json")
                .getJSONObject("feed").getJSONArray("results")
        }else Catalog.json("https://itunes.apple.com/search?media=podcast&entity=podcast&country=$region&limit=25&term=${Catalog.escape(term)}").getJSONArray("results")
        val rows=(0 until response.length()).mapNotNull{i->
            val row=response.getJSONObject(i)
            val id=row.optString("id",row.optString("collectionId")).toLongOrNull()?:return@mapNotNull null
            Song(JSONObject().put("fileId","show:$id").put("collectionId",id)
                .put("title",row.optString("name",row.optString("collectionName")))
                .put("artist",row.optString("artistName")).put("image",row.optString("artworkUrl100"))
                .put("format",row.optJSONArray("genres")?.optJSONObject(0)?.optString("name").orEmpty()))
        }
        if(term.isEmpty() && rows.isNotEmpty()){
            Core.save(cache,rows)
            Core.prefs.edit().putLong("$cache.at",System.currentTimeMillis()).apply()
        }
        return rows
    }

    private fun episodes(show:Song,region:String):List<Song>{
        val id=show.raw.getLong("collectionId")
        val rows=Catalog.json("https://itunes.apple.com/lookup?id=$id&country=$region&media=podcast&entity=podcastEpisode&limit=50").getJSONArray("results")
        return (0 until rows.length()).mapNotNull{i->
            val r=rows.getJSONObject(i)
            val url=r.optString("episodeUrl")
            if(!url.startsWith("https://"))null else Song(JSONObject().put("fileId","episode:"+r.optLong("trackId"))
                .put("artist",show.title).put("title",r.optString("trackName"))
                .put("image",show.image).put("format","Podcast").put("podcast",url))
        }
    }

    private fun publicBooks():List<Song>{
        val books=Catalog.json("https://librivox.org/api/feed/audiobooks/?format=json&limit=20&extended=1").getJSONArray("books")
        return (0 until books.length()).mapNotNull{i->
            val row=books.getJSONObject(i)
            val author=row.optJSONArray("authors")?.optJSONObject(0)
            val by=author?.let{it.optString("first_name")+" "+it.optString("last_name")}.orEmpty().trim()
            val id=row.getString("id")
            val sections=row.optJSONArray("sections")?:return@mapNotNull null
            val chapters=org.json.JSONArray()
            for(n in 0 until sections.length()){
                val part=sections.getJSONObject(n)
                val url=part.optString("listen_url").replace("https://www.archive.org/","https://archive.org/")
                if(!url.startsWith("https://archive.org/download/"))continue
                chapters.put(JSONObject().put("fileId","lv:$id:$n").put("title",part.optString("title"))
                    .put("artist",row.optString("title")).put("format","LibriVox").put("podcast",url))
            }
            if(chapters.length()==0)null else Song(JSONObject().put("fileId","lv:$id")
                .put("title",row.optString("title")).put("artist",by)
                .put("format","LibriVox · ${chapters.length()} chapters").put("chapters",chapters))
        }
    }
}
