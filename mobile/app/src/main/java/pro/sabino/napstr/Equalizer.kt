package pro.sabino.napstr

import android.content.Context
import android.graphics.*
import android.view.*
import android.widget.SeekBar
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import androidx.media3.common.audio.BaseAudioProcessor
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.*

object Tone {
    val bands=intArrayOf(60,170,310,600,1000,3000,6000,12000,14000,16000)
    val labels=listOf("PRE","60","170","310","600","1K","3K","6K","12K","14K","16K")
    val presets=linkedMapOf(
        "Flat" to IntArray(11),
        "Bass" to intArrayOf(-6,6,5,3,1,0,0,0,0,0,0),
        "Vocal" to intArrayOf(-4,-3,-2,0,2,3,4,2,0,-1,-2),
        "Rock" to intArrayOf(-5,4,3,1,-2,-2,1,3,4,4,3))
    @Volatile var gains=IntArray(11)
    @Volatile var enabled=false
    fun load(){
        gains=IntArray(11){Core.prefs.getInt("eq$it",0).coerceIn(-12,12)}
        enabled=Core.prefs.getBoolean("equalizer",false)
    }
    fun save(){
        val e=Core.prefs.edit().putBoolean("equalizer",enabled)
        gains.forEachIndexed{i,g->e.putInt("eq$i",g)}
        e.apply()
    }
}

// Peaking biquads per channel. Recompute only when the immutable settings change.
// Flat/off are byte-preserving, and frequencies beyond Nyquist are bypassed.
class ToneBank(val rate:Int,val channels:Int) {
    private class Band(freq:Int, gain:Int, rate:Int, channels:Int) {
        private val a=10.0.pow(gain/40.0)
        private val w=2*PI*freq/rate
        private val alpha=sin(w)/(2*1.4)
        private val a0=1+alpha/a
        private val b0=(1+alpha*a)/a0
        private val b1=-2*cos(w)/a0
        private val b2=(1-alpha*a)/a0
        private val a2=(1-alpha/a)/a0
        private val z1=DoubleArray(channels)
        private val z2=DoubleArray(channels)
        fun filter(x:Double,ch:Int):Double{
            val y=b0*x+z1[ch]
            z1[ch]=b1*(x-y)+z2[ch]
            z2[ch]=b2*x-a2*y
            return y
        }
    }
    private var filters=emptyArray<Band>()
    private var pre=1.0
    private var settings:IntArray?=null
    fun update(gains:IntArray?) {
        if(settings===gains)return
        settings=gains
        pre=10.0.pow((gains?.get(0)?:0)/20.0)
        filters=if(gains==null)emptyArray() else Tone.bands.indices.filter{
            gains[it+1]!=0 && Tone.bands[it]*2<rate
        }.map{Band(Tone.bands[it],gains[it+1],rate,channels)}.toTypedArray()
    }
    fun apply(input:ByteBuffer,out:ByteBuffer) {
        if(!input.hasRemaining())return
        if(pre==1.0 && filters.isEmpty()){out.put(input);return}
        var ch=0
        while(input.remaining()>=2){
            var x=input.short*pre
            for(filter in filters)x=filter.filter(x,ch)
            out.putShort(x.roundToInt().coerceIn(-32768,32767).toShort())
            if(++ch==channels)ch=0
        }
        if(input.hasRemaining())out.put(input.get())
    }
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class ToneProcessor:BaseAudioProcessor(){
    private var bank:ToneBank?=null
    override fun onConfigure(format:AudioFormat)=if(format.encoding==C.ENCODING_PCM_16BIT)format else AudioFormat.NOT_SET
    override fun onFlush(){
        bank=if(inputAudioFormat.channelCount>0)ToneBank(inputAudioFormat.sampleRate,inputAudioFormat.channelCount) else null
    }
    override fun queueInput(input:ByteBuffer){
        // Media3 can pass its shared EMPTY_BUFFER while draining.
        if(!input.hasRemaining())return
        val output=replaceOutputBuffer(input.remaining()).order(ByteOrder.nativeOrder())
        val current=bank
        if(current!=null){
            current.update(if(Tone.enabled)Tone.gains else null)
            current.apply(input.order(ByteOrder.nativeOrder()),output)
        }else output.put(input)
        output.flip()
    }
}

class Fader(context:Context,private val index:Int,private val skin:Skin):SeekBar(context) {
    private val p=Paint(Paint.ANTI_ALIAS_FLAG)
    init {
        max=24;progress=Tone.gains[index]+12
        contentDescription=if(index==0)"Preamp" else "${Tone.bands[index-1]} Hz"
        thumb=null;progressDrawable=null;background=null
        setOnSeekBarChangeListener(object:OnSeekBarChangeListener{
            override fun onStartTrackingTouch(s:SeekBar){}
            override fun onStopTrackingTouch(s:SeekBar){}
            override fun onProgressChanged(s:SeekBar,v:Int,user:Boolean){
                Tone.gains=Tone.gains.copyOf().also{it[index]=v-12}
                invalidate()
                if(user)Tone.save()
            }
        })
    }
    override fun onTouchEvent(e:MotionEvent):Boolean{
        if(e.actionMasked==MotionEvent.ACTION_DOWN)parent.requestDisallowInterceptTouchEvent(true)
        if(e.actionMasked!=MotionEvent.ACTION_CANCEL){
            val v=(24*(1-(e.y-context.dp(11))/(height-2f*context.dp(11)))).roundToInt().coerceIn(0,24)
            if(progress!=v)progress=v
        }
        if(e.actionMasked==MotionEvent.ACTION_UP || e.actionMasked==MotionEvent.ACTION_CANCEL){
            parent.requestDisallowInterceptTouchEvent(false)
            Tone.save()
            if(e.actionMasked==MotionEvent.ACTION_UP)performClick()
        }
        return true
    }
    override fun performClick():Boolean{super.performClick();return true}
    override fun onDraw(c:Canvas){
        val x=width/2f;val d=resources.displayMetrics.density;val h=height.toFloat()
        val y=11*d+(h-22*d)*(24-progress)/24f
        p.color=color("aaa9ba");c.drawRect(0f,h*.5f,width.toFloat(),h*.5f+d,p)
        p.color=color("171726");c.drawRect(x-5*d,4*d,x+5*d,h-4*d,p)
        p.color=if(Tone.enabled)color("ecca16")else color("977f28");c.drawRect(x-2.5f*d,7*d,x+2.5f*d,h-7*d,p)
        p.color=color("fff16b");c.drawRect(x-2*d,8*d,x-d,h-8*d,p)
        p.color=Color.BLACK;c.drawRect(x-9*d,y-8*d,x+9*d,y+8*d,p)
        p.color=Color.WHITE;c.drawRect(x-7*d,y-6*d,x+7*d,y+6*d,p)
        p.color=skin.metal;c.drawRect(x-5*d,y-4*d,x+7*d,y+6*d,p)
        p.color=skin.ink;c.drawRect(x-3*d,y-2*d,x+4*d,y+2*d,p)
    }
}
