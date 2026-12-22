package pro.sabino.napstr

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.*
import org.junit.Assert.*
import org.junit.Test

class ToneBankTest {
    private fun samples(hz:Int, amplitude:Int=3000) =
        ShortArray(48000) { if(it%2==1) 0 else (amplitude*sin(PI*it*hz/48000)).roundToInt().toShort() }
    private fun filter(xs:ShortArray,gains:IntArray?):ShortArray {
        val bank=ToneBank(48000,2)
        bank.update(gains)
        val src=ByteBuffer.allocate(2*xs.size).order(ByteOrder.nativeOrder())
        val dest=ByteBuffer.allocate(2*xs.size).order(ByteOrder.nativeOrder())
        src.asShortBuffer().put(xs)
        bank.apply(src,dest)
        dest.flip()
        return ShortArray(xs.size).also {dest.asShortBuffer().get(it)}
    }
    @Test fun sharedEmptyBufferDoesNotSelfCopy(){
        val empty=ByteBuffer.allocateDirect(0)
        ToneBank(44100,2).apply(empty,empty)
        assertEquals(0,empty.position())
    }
    @Test fun flatAndBypassAreExact(){
        val input=samples(1000)
        assertArrayEquals(input,filter(input,null))
        assertArrayEquals(input,filter(input,IntArray(11)))
    }
    @Test fun everyBandAppliesItsGainWithoutCrossfeed(){
        for ((index,hz) in Tone.bands.withIndex()){
            val input=samples(hz)
            for(db in listOf(6,-6)){
                val output=filter(input,IntArray(11).apply{this[index+1]=db})
                var before=0.0; var after=0.0
                for(i in 24000 until input.size step 2){
                    before+=input[i]*input[i]
                    after+=output[i]*output[i]
                    assertEquals(0,output[i+1].toInt())
                }
                assertEquals("$hz Hz",db.toDouble(),10*log10(after/before),0.1)
            }
        }
    }
    @Test fun preampSaturatesRatherThanWrapping(){
        val audio=filter(samples(1000,30000),IntArray(11).apply{this[0]=12})
        assertEquals(32767,audio[24].toInt())
        assertEquals(-32768,audio[72].toInt())
    }
}
