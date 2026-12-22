package pro.sabino.napstr

import android.app.Activity
import android.app.Dialog
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import androidx.core.widget.doAfterTextChanged
import android.view.*
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.*
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import org.json.JSONObject

class MainActivity:Activity() {
    private lateinit var ui:Style
    private val s get()=ui.s
    private var retroPlayer:RetroPlayer?=null
    private val service get()=MediaNotificationService.instance
    private var page=0
    private var category="Guide"
    private lateinit var browser:Browse
    private lateinit var filterHost:LinearLayout
    private var searchHost:LinearLayout?=null
    private var shell:WaveWindow?=null
    private val wide get()=resources.configuration.screenWidthDp>=700
    private val compact get()=resources.configuration.screenHeightDp<520
    private var titleLabel:TextView?=null
    private var renderedKey=""
    private var visibleList:RecyclerView?=null
    private var likes=listOf<Song>()
    private var activeDialog:Dialog?=null
    private var statsText:TextView?=null
    private lateinit var root:LinearLayout
    private lateinit var body:FrameLayout
    private lateinit var network:TextView
    private lateinit var nav:LinearLayout
    private lateinit var dock:LinearLayout
    private var info:TextView?=null
    private var progressBar:SeekBar?=null
    private var timing:TextView?=null
    private var transport:ImageButton?=null
    private var dragging=false
    private var lastId=""
    private var active=false
    private var renderedPlaying:Boolean?=null
    private var toast:Toast?=null
    private val ticker=object:Runnable{
        override fun run(){
            if(!active)return
            Core.sample()
            Core.main.postDelayed(this,if(service!=null || Core.pending.isNotEmpty() || statsText!=null)1000 else 4500)
        }
    }
    override fun onCreate(state:Bundle?){
        super.onCreate(state)
        Core.init(this)
        likes=Core.collection("likes")
        page=state?.getInt("page")?:0
        browser=lastNonConfigurationInstance as? Browse ?: Browse().also{b->
            val term=state?.getString("query").orEmpty()
            if(term.isNotEmpty())b.search(term)
            b.draft=state?.getString("draft")?:term
            b.directoryQuery=state?.getString("directory").orEmpty()
        }
        category=state?.getString("category")?:"Guide"
        if(Build.VERSION.SDK_INT>=33)onBackInvokedDispatcher.registerOnBackInvokedCallback(
            android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT){back()}
        WindowCompat.setDecorFitsSystemWindows(window,false)
        Tone.load()
        val theme=Skin.choices(Core.prefs).firstOrNull {it.name==Core.prefs.getString("skin","MODERN")}?:Skin.MODERN
        applyTheme(theme)
        Catalog.charts("global")
        Catalog.charts(Catalog.region)
    }
    @Deprecated("Retain small navigation state only")
    override fun onRetainNonConfigurationInstance():Any=browser
    @Deprecated("Pre-Android 13 back navigation")
    override fun onBackPressed()=back()
    private fun back(){
        when {
            page==1 && browser.query.isNotEmpty()->find("")
            (page==0||page==2) && browser.selected!=null->browse(category)
            (page==0||page==2) && category !in Browse.sections->browse("Playlists")
            page!=0 || category!="Guide"->navigate(0)
            else->moveTaskToBack(true)
        }
    }
    override fun onSaveInstanceState(state:Bundle){
        rememberScroll()
        state.putString("draft",browser.draft)
        state.putString("directory",browser.directoryQuery)
        state.putInt("page",page);state.putString("query",browser.query);state.putString("category",category)
        super.onSaveInstanceState(state)
    }
    override fun onStart(){
        super.onStart()
        active=true
        browser.changed={
            if(active){
                if(page==1)refreshSearch()
                else if((page==0||page==2) && category in listOf("Podcasts","Audiobooks"))render(true)
            }
        }
        Core.onFrame=::frame
        Core.onChange=::refresh
        Core.message=::note
        ticker.run()
        refresh()
    }
    override fun onStop(){
        active=false;Core.main.removeCallbacks(ticker)
        browser.changed=null
        Core.onFrame=null;Core.onChange=null;Core.message=null
        super.onStop()
    }
    override fun onDestroy(){activeDialog?.dismiss();super.onDestroy()}
    private fun note(msg:String){toast?.cancel();toast=Toast.makeText(this,msg,Toast.LENGTH_SHORT).also{it.show()}}
    private val labels=listOf("Home","Search","Library","Player")
    private fun applyTheme(skin:Skin) {
        if(::body.isInitialized)rememberScroll()
        shell=null;titleLabel=null
        ui=Style(this,skin)
        Core.prefs.edit().putString("skin",skin.name).apply()
        root=ui.col()
        root.background=when {
            s.classic->android.graphics.drawable.ColorDrawable(s.bg)
            s.wave->ui.grad(s.trim,s.bg,s.bg)
            s.amp->ui.grad(s.top,s.bg)
            else->ui.grad(s.top,s.bg,s.bg)
        }
        setContentView(root)
        ViewCompat.setOnApplyWindowInsetsListener(root){view,insets->
            val b=insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout() or WindowInsetsCompat.Type.ime())
            val typing=insets.isVisible(WindowInsetsCompat.Type.ime())
            shell?.keyboard(typing)
            if(::nav.isInitialized && !s.wave){
                nav.visibility=if(typing)View.GONE else View.VISIBLE
                dock.visibility=if(typing || page==3 || Core.current==null)View.GONE else View.VISIBLE
            }
            view.setPadding(b.left,b.top,b.right,b.bottom)
            WindowInsetsCompat.CONSUMED
        }
        WindowCompat.getInsetsController(window,root).isAppearanceLightNavigationBars=s.classic
        ViewCompat.requestApplyInsets(root)
        val top=root.put(ui.row(),MATCH,if(compact)48 else 52)
        top.pad(5,2)
        top.background=when{
            s.classic->ui.grad(color("000080"),color("0d4aa0"),color("1084a6"),across=true)
            s.amp->ui.frame()
            s.wave->WavePanel(s,true)
            else->null
        }
        top.put(ui.icon(R.drawable.ic_menu,"Menu",if(s.classic)s.fg else Color.WHITE,!s.modern){menu()},46,46)
        if(s.wave){
            top.put(ImageView(this).apply{setImageResource(R.drawable.napstr);pad(4)},34,34)
            titleLabel=top.put(ui.text("Napstr",if(wide)18 else 15,true,Color.WHITE).apply{pad(5,0)},0,44,1f)
        }else if(s.modern){
            top.put(ImageView(this).apply{setImageResource(R.drawable.wordmark);pad(6,3);scaleType=ImageView.ScaleType.FIT_CENTER},131,44)
            top.put(View(this),0,1,1f)
        }else if(s.amp){
            top.put(View(this).apply{background=Rails(s)},0,22,1f)
            top.put(ui.text("NAPSTR",15,true,s.fg,true).apply{pad(8,0);letterSpacing=.12f},WRAP,39)
            top.put(View(this).apply{background=Rails(s)},0,22,1f)
        }else{
            top.put(ImageView(this).apply{setImageResource(R.drawable.napstr);pad(4)},36,36)
            top.put(ui.text(if(s.wave)"Napstr Media" else "Napstr 98",18,true,Color.WHITE),0,44,1f)
        }
        network=ui.text("",if(wide)13 else 11,true,if(s.retro)s.accent else s.fg,true)
        network.background=when{ s.retro->ui.frame(true,s.display);s.classic->ui.frame(true);else->null }
        network.pad(5,0)
        network.setOnClickListener{stats()}
        if(wide)top.put(network,if(s.wave)272 else 236,40)
        top.put(ui.icon(R.drawable.ic_activity,"Playback stats",if(s.classic)s.fg else Color.WHITE,!s.modern){stats()},44,44)
        if(!wide)root.put(network,MATCH,40)
        body=FrameLayout(this)
        filterHost=ui.col()
        dock=ui.row()
        nav=ui.row()
        if(s.wave){
            val center=ui.col()
            center.put(filterHost)
            center.put(body,MATCH,0,1f)
            val deck=RetroPlayer(ui,null,{i->play(availableQueue(),i)},
                {Core.current?.let{options(it)}?:menu()},
                {if(Core.current!=null)toggle() else if(availableQueue().isNotEmpty())play(availableQueue(),0) else navigate(1)},
                ::stats,::queue,::navigate,
                {val t=Core.current
                    if(t!=null)saveOrLike(t)else browse("Downloads")})
            shell=WaveWindow(ui,root,center,deck,::navigate,::queue,
                {Core.current?.let{options(it)}?:menu()},::stats)
        }else{
            root.put(filterHost)
            root.put(body,MATCH,0,1f)
            root.put(dock)
            root.put(nav,MATCH,if(compact)50 else 60)
            nav.setBackgroundColor(s.bg)
        }
        setPage()
    }
    private fun availableQueue()=Core.queue.ifEmpty{Core.library.ifEmpty{Core.trending}}
    private fun navigate(n:Int){
        rememberScroll()
        if(n==0 || n==2){
            category=if(n==0)"Guide" else "Downloads"
            browser.selected=null
        }
        page=n
        setPage()
    }
    private fun setPage(){
        getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(root.windowToken,0)
        val n=page
        titleLabel?.text=(if(wide)"Napstr Media   ·   " else "") + when(n){0->if(category=="Guide")"Media Guide" else category;1->"Search";2->"Media Library";else->"Now Playing"}
        filters()
        if(s.wave){shell?.page(n);render();return}
        nav.removeAllViews()
        val icons=listOf(R.drawable.ic_house,R.drawable.ic_search,R.drawable.ic_library_big,R.drawable.ic_audio_lines)
        labels.forEachIndexed{i,name->
            val btn=ui.col().apply{gravity=Gravity.CENTER;contentDescription=name;isSelected=i==n;setOnClickListener{navigate(i)}}
            if(!s.modern)btn.background=ui.button(i==n)
            val tint=when{ s.retro->s.ink;s.classic ->if(i==n)s.accent else s.fg;i==n->s.accent;else->s.dim}
            btn.put(ImageView(this).apply{setImageResource(icons[i]);setColorFilter(tint)},24,25)
            btn.put(ui.text(name,12,i==n,tint,true),MATCH,21)
            nav.put(btn,0,MATCH,1f)
        }
        render()
    }
    private fun refresh(){
        if(!active)return
        shell?.refreshQueue()
        val different=lastId!=Core.current?.id.orEmpty()
        if(page==1 && !different){
            refreshSearch()
            frame()
        } else if(different || page==0 || page==2 || (page==3 && Core.current==null))render(true) else frame()
    }
    private fun rememberScroll(){
        if(renderedKey.isEmpty())return
        val list=visibleList?.layoutManager as? LinearLayoutManager
        if(list!=null){
            val row=list.findFirstVisibleItemPosition()
            if(row>=0)browser.scroll[renderedKey]=row to (list.findViewByPosition(row)?.top?:0)
        }else{
            val scroll=body.getChildAt(0) as? ScrollView
            if(scroll!=null)browser.scroll[renderedKey]=0 to scroll.scrollY
        }
    }
    private fun render(keepScroll:Boolean=false){
        if(keepScroll)rememberScroll()
        renderedKey=when(page){
            0,2->category+":"+browser.key(category)
            1->"search:"+browser.query
            else->"player"
        }
        visibleList=null;searchHost=null
        retroPlayer=null
        body.removeAllViews();dock.removeAllViews()
        transport=null;timing=null;info=null;progressBar=null;renderedPlaying=null;dragging=false
        lastId=Core.current?.id.orEmpty()
        val current=Core.current
        dock.visibility=if(!s.wave && current!=null && page!=3) View.VISIBLE else View.GONE
        if(!s.wave && current!=null && page!=3)mini(current)
        when(page){
            0->if(category=="Guide")home() else library()
            1->search()
            2->library()
            3->if(s.wave){shell?.stage(body)}else if(s.amp){
                val list=Core.queue.ifEmpty{Core.library.ifEmpty{Core.trending}}
                val track=current ?: list.firstOrNull()
                val deck=RetroPlayer(ui,track,{i->play(list,i)},
                    {if(track!=null)options(track)else menu()},
                    {if(current!=null)toggle() else if(list.isNotEmpty()) play(list,0) else navigate(1)},
                    ::stats,::queue,::navigate,
                    {if(track!=null)saveOrLike(track)else browse("Downloads")})
                deck.build(scroll())
                retroPlayer=deck
                frame()
            }else if(current!=null)player(current) else {
                val empty=ui.col().apply{gravity=Gravity.CENTER;pad(18)}
                empty.put(ImageView(this).apply{setImageResource(R.drawable.napstr)},100,100)
                empty.put(ui.text("Choose something to play",20,true,s.fg,true),MATCH,72)
                empty.put(ui.key("Search",true){navigate(1)},190,48)
                body.addView(empty)
            }
        }
        val old=browser.scroll[renderedKey]?.second?:0
        if(old>0)(body.getChildAt(0) as? ScrollView)?.let{v->v.post{v.scrollTo(0,old)}}
        frame()
    }
    private fun scroll():LinearLayout{
        val inner=ui.col()
        body.addView(ScrollView(this).apply{addView(inner);isFillViewport=true})
        inner.pad(if(s.modern)13 else 8,5)
        return inner
    }
    private fun heading(host:LinearLayout,title:String){
        val v=ui.text(title,if(s.modern)22 else 16,true,if(s.classic || s.wave)Color.WHITE else if(s.amp)s.accent else s.fg)
        if(s.classic)v.background=ui.grad(s.accent,color("1084a6"),across=true)
        if(s.amp){
            val row=host.put(ui.row().apply{background=ui.frame();pad(6,0)},MATCH,38)
            row.put(View(this).apply{background=Rails(s)},0,16,1f)
            row.put(ui.text(title.uppercase(),13,true,s.fg,true).apply{pad(9,0)},WRAP,35)
            row.put(View(this).apply{background=Rails(s)},0,16,1f)
            return
        }
        if(s.wave)v.background=ui.grad(s.top,s.bg,across=true)
        v.pad(if(s.modern)0 else 10,5)
        host.put(v,MATCH,if(s.modern)49 else 39)
    }
    private fun strip(host:LinearLayout):LinearLayout{
        val row=ui.row()
        host.put(HorizontalScrollView(this).apply{isHorizontalScrollBarEnabled=false;addView(row)})
        return row
    }
    private fun shelf(host:LinearLayout,label:String,items:List<Song>,chart:Boolean=false){
        if(items.isEmpty())return
        heading(host,label)
        val row=strip(host)
        val scroller=row.parent as HorizontalScrollView
        scroller.setOnScrollChangeListener{_,x,_,_,_->browser.shelves[label]=x}
        val savedX=browser.shelves[label]?:0
        if(savedX>0)scroller.post{scroller.scrollTo(savedX,0)}
        items.take(12).forEachIndexed{i,t->
            val w=when{compact->89;wide->116;s.modern->136;else->110}
            val cell=ui.col().apply{pad(5);if(!s.modern)background=ui.frame()}
            cell.put(ui.cover(t,w),w,w)
            cell.put(ui.text((if(chart)"${i+1}. " else "")+t.title,14,true),w,25)
            cell.put(ui.text(t.artist.ifBlank{t.format},12,false,s.dim),w,18)
            if(chart)cell.put(ui.text(t.album,12,true,s.accent),w,21)
            cell.setOnClickListener{if(chart)find(t.title.substringBefore(" ("))else play(items,i)}
            if(!chart)cell.setOnLongClickListener{options(t);true}
            row.put(cell,w+10)
            if(s.retro)row.put(View(this),s.gap,1)
        }
    }
    private fun home(){
        val c=scroll()
        shelf(c,"Recently played",Core.collection("recent"))
        shelf(c,"Popular on Napstr",Core.trending)
        if(Core.trending.isEmpty()){
            c.put(ui.key(if(Core.discovering)"Searching Nostr…" else "Retry Nostr"){Core.discover();render()})
            c.put(View(this),MATCH,8)
        }
        if(Core.searchError.isNotEmpty())c.put(ui.text(Core.searchError,13,false,s.dim).apply{setOnClickListener{Core.discover();render(true)}},MATCH,44)
        shelf(c,"Global · ListenBrainz",Core.collection("chart-global"),true)
        val country=Catalog.region
        val section=c.put(ui.row().apply{pad(5,5)})
        section.put(ui.text("Regional charts",15,true),0,44,1f)
        section.put(ui.key(Catalog.regions[country]+"  ▾"){regions()},WRAP,46)
        shelf(c,"Top songs · Apple Music",Core.collection("chart-$country"),true)
        heading(c,"Explore genres")
        listOf("Rock","Jazz","Electronic","Folk","Soundtrack","Punk","Metal","Ambient").chunked(if(wide)4 else 2).forEach{pair->
            val r=c.put(ui.row())
            pair.forEachIndexed{i,genre->
                if(i>0 && s.gap>0)r.put(View(this),s.gap,1)
                r.put(ui.key(genre){find(genre)},0,50,1f)
            }
            if(s.gap>0)c.put(View(this),MATCH,s.gap)
        }
        val artists=Core.trending.filter{it.artist.isNotBlank()}.distinctBy{it.artist}
        if(artists.isNotEmpty()){
            heading(c,"Artists")
            val row=strip(c)
            artists.take(12).forEach{t->
                val cell=ui.col().apply{pad(5);setOnClickListener{artist(t)}}
                cell.put(ui.cover(t,97),97,97);cell.put(ui.text(t.artist,13,true),97,32)
                row.put(cell,107)
            }
        }
        shelf(c,"On this device",Core.library)
    }

    private fun filters() {
        val show=page==0 || page==2
        filterHost.visibility=if(show)View.VISIBLE else View.GONE
        if(!show)return
        // The category row belongs to the shell. Its geometry never depends
        // on which category is selected or the length of the current list.
        if(filterHost.childCount==0){
            filterHost.pad(8,5)
            filterHost.addOnLayoutChangeListener { v,l,_,r,_,_,_,_,_ ->
                val cols=if(r-l>=dp(514))6 else 3
                if(v.tag!=cols)buildFilters(cols)
            }
            buildFilters(if(wide)6 else 3)
        }
        markFilter()
    }
    private fun buildFilters(cols:Int) {
        filterHost.removeAllViews()
        filterHost.tag=cols
        val weights=mapOf("Downloads" to 1.26f,"Liked" to .75f,"Playlists" to .99f,
            "Recent" to .82f,"Podcasts" to 1f,"Audiobooks" to 1.32f)
        Browse.sections.drop(1).chunked(cols).forEachIndexed { line,tabs->
            if(line>0)filterHost.put(View(this),MATCH,if(s.classic)0 else 5)
            val row=filterHost.put(ui.row(),MATCH,48)
            tabs.forEachIndexed{i,cat->
                if(i>0)row.put(View(this),if(s.classic)0 else s.gap.coerceAtMost(if(cols==3)8 else 10),1)
                val v=ui.key(cat){browse(cat)}.apply{
                    tag=cat;pad(3,1)
                    androidx.core.widget.TextViewCompat.setAutoSizeTextTypeUniformWithConfiguration(
                        this,10,14,1,android.util.TypedValue.COMPLEX_UNIT_SP)
                }
                row.put(v,0,MATCH,if(cols==3)1f else weights.getValue(cat))
            }
        }
        markFilter()
    }
    private fun markFilter(){
        val current=if(category in Browse.sections)category else "Playlists"
        Browse.sections.drop(1).forEach{cat->
            val v=filterHost.findViewWithTag<TextView>(cat)?:return@forEach
            val selected=cat==current
            v.isSelected=selected
            v.background=ui.button(selected)
            v.setTextColor(when{ s.retro->s.ink;selected && s.modern->s.bg;else->s.fg })
        }
    }
    private fun browse(cat:String){
        rememberScroll()
        browser.selected=null
        category=cat
        if(cat=="Guide")page=0
        if(page !in listOf(0,2))page=2
        setPage()
    }
    private fun find(term:String){
        rememberScroll()
        browser.search(term)
        page=1
        setPage()
    }
    private fun textField(hintText:String,initial:String,submit:(String)->Unit):LinearLayout{
        val row=ui.row().apply{pad(8,5)}
        val input=EditText(this).apply{
            setSingleLine();hint=hintText;setText(initial);setTextColor(Color.BLACK)
            setHintTextColor(color("565665"));textSize=16f;pad(13,0)
            imeOptions=EditorInfo.IME_ACTION_SEARCH or EditorInfo.IME_FLAG_NO_EXTRACT_UI
            background=if(s.classic||s.amp)ui.frame(true,Color.WHITE)
                else ui.grad(Color.WHITE,Color.WHITE,radius=if(s.wave)3 else 8)
            setSelection(text.length)
        }
        fun run(){
            val term=input.text.toString().trim().take(120)
            input.clearFocus()
            getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(input.windowToken,0)
            submit(term)
        }
        input.setOnEditorActionListener{_,action,event->
            if(action==EditorInfo.IME_ACTION_SEARCH || event?.keyCode==KeyEvent.KEYCODE_ENTER){
                if(event==null || event.action==KeyEvent.ACTION_DOWN)run()
                true
            }else false
        }
        row.put(input,0,48,1f)
        if(!s.classic)row.put(View(this),s.gap,1)
        row.put(ui.icon(R.drawable.ic_search,"Submit search",s.fg,true){run()},48,48)
        return row
    }
    private fun search(){
        val c=ui.col();body.addView(c)
        val field=textField("Artist, album or track",browser.draft){find(it)}
        val input=field.getChildAt(0) as EditText
        val clear=ui.icon(R.drawable.ic_x,"Clear search",s.fg,s.retro){find("")}
        field.addView(clear,1,LinearLayout.LayoutParams(dp(44),dp(46)).apply{marginStart=dp(5)})
        clear.visibility=if(browser.draft.isBlank())View.GONE else View.VISIBLE
        input.doAfterTextChanged{
            browser.draft=it.toString()
            clear.visibility=if(browser.draft.isBlank())View.GONE else View.VISIBLE
        }
        c.put(field)
        val results=c.put(ui.col(),MATCH,0,1f)
        searchHost=results
        refreshSearch()
    }
    private fun refreshSearch(){
        val c=searchHost?:return
        c.removeAllViews()
        if(browser.query.isBlank()){
            val genres=strip(c);genres.pad(8,3)
            listOf("Rock","Jazz","Blues","Electronic","Dance","Pop").forEach{g->
                genres.put(ui.key(g){find(g)},WRAP,48);genres.put(View(this),s.gap,1)
            }
            if(Core.trending.isEmpty()){
                val retry=c.put(ui.row().apply{pad(8,5)})
                retry.put(ui.key(if(Core.discovering)"Searching Nostr…" else "Retry catalogue"){Core.discover();refreshSearch()},MATCH,48)
            }
        }else{
            val label=browser.status.ifBlank{"Searching Nostr…"}
            c.put(ui.text(label,13,false,s.dim).apply{pad(13,0);setOnClickListener{find(browser.query)}},MATCH,34)
        }
        if(browser.query.isNotBlank() && browser.results.isEmpty() && browser.status!="Searching Nostr…"){
            val actions=c.put(ui.row().apply{pad(8,3)})
            actions.put(ui.key("Retry"){find(browser.query)},0,48,1f)
            actions.put(View(this),8,1)
            actions.put(ui.key("Browse music"){find("")},0,48,1f)
        }
        val suggestions=(Core.trending+Core.library+Core.collection("recent")).distinctBy{it.id}
        trackList(c,if(browser.query.isBlank())suggestions else browser.results)
    }

    private fun library(){
        val c=ui.col();body.addView(c)
        if(category=="Podcasts" || category=="Audiobooks"){
            directory(c)
            return
        }
        if(category=="Playlists"){
            val choices=ui.col().apply{pad(8,5)}
            c.put(ScrollView(this).apply{addView(choices)},MATCH,0,1f)
            choices.put(ui.key("＋  Create playlist"){createList(null)})
            choices.put(View(this),MATCH,s.gap)
            names().forEach{name->choices.put(ui.key(name){browse(name)});choices.put(View(this),MATCH,s.gap)}
            return
        }
        if(category !in Browse.sections)backRow(c,category){browse("Playlists")}
        val items=when(category){"Downloads"->Core.library;"Liked"->likes;"Recent"->Core.collection("recent");else->Core.collection("list:$category")}
        if(items.isEmpty()){
            c.put(ui.text(if(category=="Downloads")"No downloads yet" else "No tracks here yet",16,true,s.fg,true),MATCH,55)
            c.put(ui.key("Find music"){navigate(1)},MATCH,48)
        }else trackList(c,items)
    }
    private fun backRow(host:LinearLayout,name:String,onBack:()->Unit){
        val row=host.put(ui.row().apply{pad(5,0)},MATCH,48)
        row.put(ui.icon(R.drawable.ic_arrow_left,"Back",s.fg,s.retro,onBack),48,46)
        row.put(ui.text(name,16,true).apply{pad(8,0)},0,MATCH,1f)
    }
    private fun directory(c:LinearLayout){
        val show=browser.selected
        val podcast=category=="Podcasts"
        val key=browser.key(category)
        if(show!=null)backRow(c,show.title){browse(category)}
        else if(podcast){
            val line=c.put(ui.row().apply{pad(8,0)},MATCH,48)
            line.put(ui.text(browser.directoryQuery.ifEmpty{"Top shows · "+Catalog.regions[Catalog.region]},14,true),0,MATCH,1f)
            if(browser.directoryQuery.isNotEmpty())line.put(ui.icon(R.drawable.ic_x,"Clear search",s.fg,s.retro){
                browser.directoryQuery="";browse("Podcasts")
            },48,44)
            line.put(ui.icon(R.drawable.ic_search,"Search podcasts",s.fg,s.retro){
                sheet("Search podcasts"){
                    put(textField("Show name",browser.directoryQuery){q->
                        activeDialog?.dismiss();browser.directoryQuery=q;browse("Podcasts")
                    })
                }
            },48,44)
        }
        browser.browse(category)
        val sources=if(show==null&&!podcast)listOf("books","librivox") else listOf(key)
        val rows=sources.flatMap{browser.choices[it].orEmpty()}
        when {
            sources.any{it in browser.loading} -> c.put(ui.text(if(rows.isEmpty())"Loading $category…" else "Checking for more titles…",13,false,s.dim).apply{pad(13,0)},MATCH,34)
            rows.isEmpty() || sources.any{it in browser.errors} -> c.put(ui.key(if(rows.isEmpty()) "No titles available · Retry" else "Refresh sources"){
                browser.browse(category,true);render(true)
            })
        }
        if(show==null)trackList(c,rows){item->
            rememberScroll()
            browser.selected=item
            render()
        } else trackList(c,rows)
    }

    private inner class Holder(val row:LinearLayout):RecyclerView.ViewHolder(row){
        val image=row.put(ImageView(this@MainActivity),48,48)
        val copy=row.put(ui.col().apply{pad(10,0)},0,WRAP,1f)
        val title=copy.put(ui.text("",15,true),MATCH,24)
        val artist=copy.put(ui.text("",12,false,s.dim),MATCH,21)
        val more=row.put(ui.icon(R.drawable.ic_ellipsis_vertical,"Track menu",s.fg,!s.modern){},46,46)
    }
    private fun trackList(c:LinearLayout,items:List<Song>,open:((Song)->Unit)?=null){
        val list=RecyclerView(this)
        val manager=LinearLayoutManager(this)
        list.layoutManager=manager
        visibleList=list
        list.setHasFixedSize(true)
        list.adapter=object:RecyclerView.Adapter<Holder>(){
            override fun getItemCount()=items.size
            override fun onCreateViewHolder(parent:ViewGroup,type:Int)=Holder(ui.row().apply{
                layoutParams=RecyclerView.LayoutParams(MATCH,dp(66));pad(9,6)
            })
            override fun onBindViewHolder(h:Holder,i:Int){
                val t=items[i]
                with(ui){h.image.bindArt(t)}
                val selected=t.id==Core.current?.id
                h.row.setBackgroundColor(if(s.classic)if(selected)s.accent else Color.WHITE else if(selected)s.panel else Color.TRANSPARENT)
                h.title.text=t.title
                h.title.setTextColor(if(selected&&s.classic) Color.WHITE else if(selected)s.accent else s.fg)
                h.artist.setTextColor(if(selected&&s.classic) Color.WHITE else s.dim)
                h.artist.text=listOf(t.artist,t.format,if(Core.pending.contains(t.id))"Saving…" else if(t.sources.length()>0)"${t.sources.length()} peers" else "").filter{it.isNotEmpty()}.joinToString(" · ")
                h.more.visibility=if(open==null)View.VISIBLE else View.GONE
                h.more.setOnClickListener{options(t)}
                h.row.setOnClickListener{if(open!=null)open(t) else play(items,i)}
                h.row.setOnLongClickListener{if(open==null)options(t) else open(t);true}
            }
        }
        c.put(list,MATCH,0,1f)
        browser.scroll[renderedKey]?.let{(index,y)->if(index in items.indices)manager.scrollToPositionWithOffset(index,y)}
    }

    private fun play(items:List<Song>,i:Int) {
        if(i !in items.indices)return
        val t=items[i]
        Core.queue=items.toMutableList()
        Core.index=i
        Core.save("last",listOf(t))
        Core.lastError=""
        Core.stage="Preparing"
        transport=null
        startSong(i)
        render(true)
    }
    private fun startSong(i:Int) {
        val engine=service
        if(engine!=null){engine.select(i);return}
        try {
            val intent=Intent(this,MediaNotificationService::class.java).setAction("select")
            if(Build.VERSION.SDK_INT>=26)startForegroundService(intent) else startService(intent)
        }catch(e:RuntimeException){
            Core.stage="Stopped";Core.lastError="Could not start audio service"
            note(Core.lastError)
        }
    }
    private fun toggle(){
        val p=service
        if(p==null)startSong(Core.index)
        else p.control(if(p.busy||p.isPlaying)"pause" else "play")
    }
    private fun mini(t:Song){
        dock.background=ui.frame(false,if(s.modern)color("392f63") else s.panel)
        dock.setOnClickListener{navigate(3)}
        dock.pad(8,6)
        dock.put(ui.cover(t,45),45,45)
        val copy=dock.put(ui.col().apply{pad(9,0)},0,WRAP,1f)
        copy.put(ui.text(t.title,14,true),MATCH,23)
        info=copy.put(ui.text("",12,false,if(s.amp)s.accent else s.fg),MATCH,21)
        transport=dock.put(ui.icon(R.drawable.ic_play,"Play",s.fg,!s.modern){toggle()},46,46)
        dock.put(ui.icon(R.drawable.ic_skip_forward,"Next",s.fg,!s.modern){service?.control("next")},46,46)
    }
    private fun player(t:Song) {
        val pageRoot=scroll()
        val columns=if(wide)pageRoot.put(ui.row())else null
        val c=if(columns==null)pageRoot else ui.col()
        val available=resources.configuration.screenHeightDp
        val art=if(wide)minOf(available-168,(resources.configuration.screenWidthDp*.35f).toInt(),360).coerceAtLeast(120)
            else minOf(resources.configuration.screenWidthDp-50,(available*.32f).toInt(),348).coerceAtLeast(100)
        val frame=ui.col().apply{gravity=Gravity.CENTER;pad(5)}
        if(columns!=null){
            columns.put(frame,0,WRAP,.38f)
            columns.put(View(this),13,1)
            columns.put(c,0,WRAP,.62f)
        }else c.put(frame)

        if(s.classic)frame.background=ui.frame(true,s.top)
        frame.put(ui.cover(t,art),art,art)
        val titleRow=c.put(ui.row())
        val desc=titleRow.put(ui.col().apply{pad(6,8)},0,WRAP,1f)
        desc.put(ui.text(t.title,if(s.amp)18 else 21,true),MATCH,30)
        desc.put(ui.text(t.artist.ifBlank{t.format},14,false,s.dim).apply{if(t.artist.isNotBlank())setOnClickListener{artist(t)}},MATCH,25)
        titleRow.put(ui.icon(R.drawable.ic_ellipsis_vertical,"Track menu",s.fg,!s.modern){options(t)},46,46)
        info=c.put(ui.text("",14,true,if(s.amp)s.accent else s.fg,true).apply{
            background=ui.frame(true,if(s.amp)color("050a06")else s.panel)
            setOnClickListener{stats()}
        },MATCH,44)
        progressBar=c.put(SeekBar(this).apply{
            contentDescription="Track position";max=10000
            progressTintList=ColorStateList.valueOf(s.accent)
            thumbTintList=ColorStateList.valueOf(s.accent)
            secondaryProgressTintList=ColorStateList.valueOf(if(s.classic)Color.GRAY else color("65739a"))
            setOnSeekBarChangeListener(object:SeekBar.OnSeekBarChangeListener{
                override fun onStartTrackingTouch(v:SeekBar){dragging=true}
                override fun onStopTrackingTouch(v:SeekBar){service?.let{it.seek(it.length*v.progress/10000)};dragging=false}
                override fun onProgressChanged(v:SeekBar,pos:Int,fromUser:Boolean){
                    if(fromUser)timing?.text=clock((service?.length?:0)*pos/10000)
                }
            })
        },MATCH,42)
        if(!s.amp)timing=c.put(ui.text("",13,true,s.fg,true),MATCH,19)
        val keys=c.put(ui.row(),MATCH,if(compact)70 else 79)
        if(s.classic)keys.background=ui.frame()
        keys.pad(5)
        keys.put(ui.icon(R.drawable.ic_shuffle,"Shuffle",if(Core.shuffle)s.accent else s.dim,!s.modern){
            Core.shuffle=!Core.shuffle;render(true)
        },0,48,1f)
        keys.put(ui.icon(R.drawable.ic_skip_back,"Previous",s.fg,s.classic||s.amp){service?.control("previous")},0,52,1f)
        transport=keys.put(ui.icon(R.drawable.ic_play,"Play",if(s.modern)s.bg else s.fg,true){toggle()}.apply{
            if(s.modern)background=ui.grad(s.accent,s.accent,radius=34)
            pad(15)
        },64,64)
        keys.put(ui.icon(R.drawable.ic_skip_forward,"Next",s.fg,s.classic||s.amp){service?.control("next")},0,52,1f)
        keys.put(ui.icon(R.drawable.ic_repeat_1,"Repeat",if(Core.repeat)s.accent else s.dim,!s.modern){
            Core.repeat=!Core.repeat;service?.control("repeat");render(true)
        },0,48,1f)
        val tools=c.put(ui.row())
        tools.put(ui.icon(R.drawable.ic_heart,"Like",if(likes.any{it.id==t.id})s.accent else s.fg){like(t)},0,48,1f)
        if(t.podcast.isBlank())tools.put(ui.icon(if(saved(t))R.drawable.ic_circle_check else R.drawable.ic_download,
            if(saved(t))"Remove download" else "Download",s.accent){Core.download(t)},0,48,1f)
        tools.put(ui.icon(R.drawable.ic_list_plus,"Add to playlist"){addTo(t)},0,48,1f)
        tools.put(ui.icon(R.drawable.ic_timer,"Sleep timer"){timer()},0,48,1f)
        tools.put(ui.icon(R.drawable.ic_list_music,"Queue"){queue()},0,48,1f)
        if(!wide)c.put(ui.key("Playback stats"){stats()})
        if(Core.lastError.isNotBlank())c.put(ui.text(Core.lastError,14).apply{maxLines=5;pad(8)})
    }
    private fun connection():String {
        val st=Core.network
        val relay=when{st.optInt("connected")>0->"Nostr "+st.optInt("connected")+"/"+st.optInt("relays")
            st.optInt("relays")>0->"Nostr offline";else->"Nostr connecting"}
        val tor=when(st.optString("tor")){"ready"->"Tor connected";"connecting"->"Tor "+st.optInt("bootstrap")+"%";"failed"->"Tor failed";else->"Tor idle"}
        return "$relay   •   $tor"
    }
    private fun feedback():String {
        val st=Core.network
        if(Core.lastError.isNotEmpty())return "Playback failed · tap play to retry"
        if(Core.stage=="Preparing")return when{
            st.optString("tor")=="connecting"->"Connecting to Tor · "+st.optInt("bootstrap")+"%"
            st.optString("phase")=="Requesting Tor seeders"->"Finding peers"
            st.optString("phase")=="Connecting over Tor"->"Connecting to peer"
            st.optString("phase")=="Downloading"->"Buffering"
            else->"Preparing audio"
        }
        val from=when(st.optString("phase")){
            "saved"->"Offline";"cache"->"Cache";"Downloading"->bytes(Core.rate)+"/s";else->Core.current?.format.orEmpty()
        }
        return Core.stage.ifBlank{"Ready"}+if(from.isBlank())"" else " · "+from
    }
    private fun frame(){
        if(!active)return
        val p=service
        val st=Core.network
        val t=Core.current
        network.text=connection()+if(Core.pending.isEmpty())"" else "    ↓ "+Core.pending.size
        info?.text=feedback()
        val showing=p?.let{it.isPlaying||it.busy}?:false
        if(renderedPlaying!=showing){
            transport?.setImageResource(if(showing)R.drawable.ic_pause else R.drawable.ic_play)
            transport?.contentDescription=if(showing)"Pause" else "Play"
            renderedPlaying=showing
        }
        val total=p?.length?:0L
        val pos=p?.elapsed?:0L
        val ahead=p?.buffer?:0L
        retroPlayer?.update(pos,total,showing,feedback())
        shell?.update(pos,total,showing,feedback())
        if(!dragging){
            timing?.text=if(s.amp)clock(pos) else clock(pos)+"    /    "+if(total>0)clock(total) else "–:––"
            progressBar?.apply{
                isEnabled=total>0
                progress=if(total>0)(10000*pos/total).toInt()else 0
                secondaryProgress=if(total>0)(10000*(pos+ahead)/total).toInt()else 0
            }
        }
        statsText?.text=buildString {
            appendLine(connection())
            appendLine(feedback())
            appendLine("Source   "+st.optString("phase").ifBlank{"—"})
            appendLine("Peers    "+(t?.sources?.length()?:0))
            appendLine("Speed    "+bytes(Core.rate)+"/s")
            appendLine("Received "+bytes(st.optLong("received"))+" / "+bytes(st.optLong("size")))
            appendLine("Buffer   "+(ahead/1000.0).let{"%.1f s".format(it)})
            appendLine("Startup  "+if(Core.startup>0)"%.2f s".format(Core.startup/1000.0) else "—")
            appendLine("Engine   Media3")
            appendLine("Codec    "+(p?.format?.sampleMimeType?:t?.format?:"—"))
            p?.format?.let{
                if(it.sampleRate>0)appendLine("Rate     "+it.sampleRate+" Hz")
                if(it.bitrate>0)appendLine("Bitrate  "+it.bitrate/1000+" kbps")
                if(it.channelCount>0)appendLine("Channels "+it.channelCount)
            }
            if(Core.lastError.isNotEmpty())appendLine(Core.lastError)
        }
    }

    private fun sheet(label:String,content:LinearLayout.()->Unit){
        activeDialog?.dismiss()
        val dialog=Dialog(this)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val layout=ui.col().apply{background=ui.frame(false,s.panel);pad(8)}
        val bar=layout.put(ui.row(),MATCH,48)
        if(s.classic)bar.background=ui.grad(s.accent,s.trim,across=true)
        if(s.wave)bar.background=ui.grad(s.top,s.bg,across=true)
        bar.put(ui.text(label,18,true,Color.WHITE).apply{pad(10,0)},0,46,1f)
        bar.put(ui.icon(R.drawable.ic_x,"Close",s.fg,!s.modern){dialog.dismiss()},46,46)
        val list=ui.col()
        list.content()
        val scroll=ScrollView(this).apply{addView(list)}
        layout.put(scroll,MATCH,WRAP,1f)
        dialog.setContentView(layout)
        dialog.setOnDismissListener{if(activeDialog===dialog){activeDialog=null;statsText=null}}
        activeDialog=dialog
        dialog.show()
        dialog.window?.apply{
            setGravity(if(wide)Gravity.CENTER else Gravity.BOTTOM)
            setBackgroundDrawableResource(android.R.color.transparent)
            setLayout(if(wide)dp(420)else MATCH,WRAP)
            setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        }
    }
    private fun LinearLayout.action(label:String,icon:Int=R.drawable.ic_play,block:()->Unit){
        val r=put(ui.row(),MATCH,if(compact)48 else 52)
        r.background=if(s.modern)null else if(s.wave)ui.grad(Color.WHITE,s.metal,across=true)else ui.button()
        if(s.retro)put(View(this@MainActivity),MATCH,if(s.wave)1 else 5)
        r.put(ImageView(this@MainActivity).apply{setImageResource(icon);setColorFilter(if(s.retro)s.ink else s.accent);pad(12)},49,49)
        r.put(ui.text(label,15,false,if(s.retro)s.ink else s.fg),0,50,1f)
        r.setOnClickListener{activeDialog?.dismiss();block()}
    }
    private fun stats(){
        sheet("Playback stats"){
            statsText=put(ui.text("",14,false,if(s.amp)s.accent else s.fg).apply{
                typeface=android.graphics.Typeface.MONOSPACE;maxLines=36
                setLineSpacing(0f,1.45f);pad(13)
                if(s.amp)background=ui.frame(true,Color.BLACK)
            })
        }
        frame();Core.sample()
    }
    private fun themes()=sheet("Themes"){
        action("Import theme",R.drawable.ic_download){themeFile(false)}
        action("Export current theme",R.drawable.ic_list_plus){themeFile(true)}
        if(s.name.startsWith(Skin.PREFIX))action("Delete "+s.label,R.drawable.ic_x){
            Core.prefs.edit().remove(s.name).apply()
            applyTheme(Skin.MODERN)
        }
        Skin.choices(Core.prefs).forEach{choice->
            put(View(this@MainActivity),MATCH,6)
            val style=Style(this@MainActivity,choice)
            val row=put(style.row().apply{background=style.frame()},MATCH,72)
            row.put(style.icon(R.drawable.ic_play,choice.label,choice.accent,true){activeDialog?.dismiss();applyTheme(choice)},54,52)
            row.put(style.text(choice.label,16,true,choice.fg).apply{pad(11,0)},0,60,1f)
            if(s==choice)row.put(style.text("✓",20,true,choice.accent,true),43,48)
            row.setOnClickListener{activeDialog?.dismiss();applyTheme(choice)}
        }
    }
    private fun themeFile(export:Boolean) {
        val i=Intent(if(export)Intent.ACTION_CREATE_DOCUMENT else Intent.ACTION_OPEN_DOCUMENT)
        i.addCategory(Intent.CATEGORY_OPENABLE)
        i.type=if(export)"application/json" else "*/*"
        if(export)i.putExtra(Intent.EXTRA_TITLE,"napstr-theme.json")
        try {startActivityForResult(i,if(export)902 else 901)}
        catch(_:android.content.ActivityNotFoundException){note("Install a document picker to use theme files")}
    }
    @Deprecated("Android document picker")
    override fun onActivityResult(code:Int,result:Int,intent:Intent?) {
        super.onActivityResult(code,result,intent)
        if(result!=RESULT_OK || code !in 901..902)return
        val uri=intent?.data?:return
        if(uri.scheme!="content"){note("Choose a document");return}
        val current=s
        Core.async({
            if(code==902){
                contentResolver.openOutputStream(uri,"wt")!!.bufferedWriter().use{it.write(current.json().toString(2))}
                null
            } else {
                val buf=ByteArray(16385)
                var n=0
                contentResolver.openInputStream(uri)!!.use{input->
                    while(n<buf.size){
                        val count=input.read(buf,n,buf.size-n)
                        if(count<=0)break
                        n+=count
                    }
                }
                require(n<buf.size)
                Skin.parse(String(buf,0,n,Charsets.UTF_8))
            }
        },{note(if(code==901)"Invalid theme. Choose a Napstr JSON file up to 16 KB." else "Could not save theme")}){choice->
            if(isDestroyed || isFinishing)return@async
            if(choice==null)note("Theme exported") else {
                val exists=Core.prefs.contains(choice.name)
                if(!exists && Skin.choices(Core.prefs).size>=36){note("Delete a custom theme before adding another");return@async}
                sheet(choice.label){
                    action(if(exists)"Replace and apply" else "Import and apply",R.drawable.ic_check){
                        Core.prefs.edit().putString(choice.name,choice.json().toString()).apply()
                        applyTheme(choice)
                    }
                }
            }
        }
    }
    private fun menu()=sheet("Napstr"){
        action("Themes",R.drawable.ic_palette){themes()}
        action("Playback stats",R.drawable.ic_activity){stats()}
        action("Queue",R.drawable.ic_list_music){queue()}
        action("Downloads",R.drawable.ic_download){browse("Downloads")}
        action("Region · "+Catalog.regions[Catalog.region],R.drawable.ic_radio){regions()}
        action("Podcasts",R.drawable.ic_headphones){browse("Podcasts")}
        action("Audiobooks",R.drawable.ic_book_open){browse("Audiobooks")}
        action("Refresh catalogue",R.drawable.ic_refresh_cw){Core.discover()}
    }
    private fun regions()=sheet("Chart region"){
        Catalog.regions.forEach{(code,label)->action(label,if(code==Catalog.region)R.drawable.ic_check else R.drawable.ic_radio){
            Core.prefs.edit().putString("country",code).apply();Catalog.charts(code);navigate(0)
        }}
    }
    private fun timer()=sheet("Sleep timer"){
        for(n in listOf(15,30,45,60,0))action(if(n==0)"Turn off" else "$n minutes",R.drawable.ic_timer){
            if(service==null)note("Start playback first") else {service?.timer(n);note(if(n==0)"Timer off" else "Stopping in $n minutes")}
        }
    }
    private fun saveOrLike(t:Song){
        if(t.podcast.isBlank())Core.download(t) else like(t)
    }
    private fun saved(t:Song)=Core.library.any{it.id==t.id}
    private fun like(t:Song){
        likes=if(likes.any{it.id==t.id})likes.filterNot{it.id==t.id} else listOf(t)+likes
        Core.save("likes",likes);render(true)
    }
    private fun options(t:Song)=sheet(t.title){
        action(if(likes.any{it.id==t.id})"Unlike" else "Like",R.drawable.ic_heart){like(t)}
        action("Add to playlist",R.drawable.ic_list_plus){addTo(t)}
        action("Play next",R.drawable.ic_list_music){
            if(service==null)play(listOf(t),0) else{Core.queue.add(Core.index+1,t);Core.shuffle=false;shell?.refreshQueue();note("Added to queue")}
        }
        if(t.podcast.isEmpty())action(if(saved(t))"Remove download" else "Download",R.drawable.ic_download){Core.download(t)}
        if(t.artist.isNotBlank())action("Go to artist",R.drawable.ic_user_round){artist(t)}
        if(t.album.isNotBlank())action("Go to album",R.drawable.ic_disc_3){find(t.album)}
        action("Sleep timer",R.drawable.ic_timer){timer()}
        action("Playback stats",R.drawable.ic_activity){stats()}
    }
    private fun queue()=sheet("Queue"){
        if(Core.queue.isEmpty())put(ui.text("Nothing queued",16,false,s.dim,true),MATCH,72)
        Core.queue.take(200).forEachIndexed{i,t->action(t.title,if(i==Core.index)R.drawable.ic_audio_lines else R.drawable.ic_play){play(Core.queue,i)}}
    }
    private fun names()=Core.prefs.getStringSet("names",emptySet()).orEmpty().sorted()
    private fun addTo(t:Song)=sheet("Add to playlist"){
        action("New playlist",R.drawable.ic_plus){createList(t)}
        names().forEach{name->
            val rows=Core.collection("list:$name")
            val has=rows.any{it.id==t.id}
            action(name,if(has)R.drawable.ic_check else R.drawable.ic_plus){
                Core.save("list:$name",if(has)rows.filterNot{it.id==t.id}else rows+t);render(true)
            }
        }
    }
    private fun createList(t:Song?)=sheet("New playlist"){
        val field=put(EditText(this@MainActivity).apply{hint="Playlist name";setSingleLine();setTextColor(s.fg);setHintTextColor(s.dim)},MATCH,62)
        action("Create",R.drawable.ic_check){
            val name=field.text.toString().trim().take(48)
            if(name.isBlank() || name in names()+Browse.sections)note("Choose a unique name")
            else{
                Core.prefs.edit().putStringSet("names",(names()+name).toSet()).apply()
                if(t!=null)Core.save("list:$name",listOf(t))
                render(true)
            }
        }
    }
    private fun artist(t:Song) {
        sheet(t.artist){
            val data=put(ui.text("MusicBrainz",14,false,s.dim).apply{maxLines=4;pad(10)})
            action("Search on Napstr",R.drawable.ic_search){find(t.artist)}
            val songs=(listOf(t)+Core.trending+Core.library).filter{it.artist.equals(t.artist,true)}.distinctBy{it.id}
            songs.take(25).forEachIndexed{i,song->action(song.title){play(songs,i)}}
            Core.async({
                val q=Catalog.escape("artist:"+JSONObject.quote(t.artist))
                val artists=Catalog.json("https://musicbrainz.org/ws/2/artist/?fmt=json&limit=10&query=$q").getJSONArray("artists")
                val row=(0 until artists.length()).map{artists.getJSONObject(it)}.singleOrNull{it.optString("name").equals(t.artist,true)}
                val tags=row?.optJSONArray("tags")
                val genres=if(tags==null)emptyList()else (0 until tags.length()).map{tags.getJSONObject(it)}.sortedByDescending{it.optInt("count")}.take(5).map{it.optString("name")}
                (listOf(row?.optJSONObject("area")?.optString("name").orEmpty())+genres).filter{it.isNotBlank()}.joinToString(" · ")
            },{data.visibility=View.GONE}) { if(it.isEmpty())data.visibility=View.GONE else data.text="MusicBrainz · $it" }
        }
    }
}
