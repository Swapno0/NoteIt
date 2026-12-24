package com.noteit.app

import android.os.*
import android.view.*
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.lifecycle.lifecycleScope
import com.noteit.app.ink.HandwritingCanvasView
import com.noteit.app.model.*
import com.noteit.app.ui.editor.*
import com.noteit.app.ui.theme.NoteItTheme
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel

class MainActivity: ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val c = (application as NoteItApplication).container
        lifecycleScope.launch {
            val repo = c.noteRepository
            if (intent.getBooleanExtra("roundtrip", false)) {
                verifyRoundTrip(applicationContext)
                finish()
                return@launch
            }
            val nb = repo.createNotebook("Synthetic pen test")
            val pageId = repo.getPages(nb.id).single().id
            val initial = PageContent(strokes=List(1200){ k ->
                InkStroke("test$k",ToolType.BALLPOINT,0xff102340,3f,points=List(12){ j ->
                    StrokePoint(40f+k%30*36+j*2,65f+k/30*34+10*kotlin.math.sin(j.toFloat()),.55f,100L+j*7)
                })
            })
            repo.savePageContent(nb.id,pageId,initial)
            val vm = EditorViewModel(c,nb.id)
            check(!c.driveSyncManager.syncNow(manual = true))
            check(c.driveSyncManager.uiState.value.progressMessage.contains("queued"))
            setContent { NoteItTheme(themeMode=ThemeMode.LIGHT) { EditorScreen(c,vm,{finish()}) } }
            fun canvas(v:View): HandwritingCanvasView? {
                if(v is HandwritingCanvasView) return v
                if(v is ViewGroup) for(i in 0 until v.childCount) canvas(v.getChildAt(i))?.let{return it}
                return null
            }
            while(vm.state.value.pageRead != PageRead.READY || canvas(window.decorView)==null) delay(100)
            delay(2200)
            val v = canvas(window.decorView)!!
            val times = ArrayList<Long>()
            val callback=Window.OnFrameMetricsAvailableListener { _,f,_ ->
                times.add(f.getMetric(FrameMetrics.TOTAL_DURATION))
            }
            window.addOnFrameMetricsAvailableListener(callback,Handler(Looper.getMainLooper()))
            val frame=Channel<Unit>(1)
            var down=0L
            val gaps= mutableListOf<Long>(); var prev=0L;val dispatch=mutableListOf<Long>()
            for(k in 0 until 960) {
                v.postOnAnimation {frame.trySend(Unit)}
                frame.receive()
                val p=k%24
                val tm=System.nanoTime(); if(p>0)gaps.add(tm-prev);prev=tm
                val now=SystemClock.uptimeMillis()
                if(p==0) down=now
                val coords=MotionEvent.PointerCoords().apply {
                    x=v.width*(.42f+p*.006f)
                    y=v.height*(.32f+(k/24%16)*.022f+.012f*kotlin.math.sin(p*.55f))
                    pressure=.55f;size=.02f
                }
                val event=MotionEvent.obtain(down,now,when(p){0->0;23->1;else->2},1,
                    arrayOf(MotionEvent.PointerProperties().apply{id=0;toolType=MotionEvent.TOOL_TYPE_STYLUS}),
                    arrayOf(coords),0,0,1f,1f,0,0,InputDevice.SOURCE_STYLUS,0)
                v.dispatchTouchEvent(event)
                dispatch.add(System.nanoTime()-tm);v.invalidate()
                event.recycle()
                if(k%240==239) delay(600)
            }
            window.removeOnFrameMetricsAvailableListener(callback)
            delay(1100)
            times.sort()
            gaps.sort();dispatch.sort();Log.i("SyncBench","gap95=${gaps[gaps.size*95/100]/1e6} gap99=${gaps[gaps.size*99/100]/1e6} over12ms=${gaps.count{it>12500000}} dispatch95=${dispatch[912]/1e6}")
            val n=times.size
            Log.i("SyncBench","n=$n p50=${times[n/2]/1e6} p95=${times[n*95/100]/1e6} p99=${times[n*99/100]/1e6} over16=${times.count{it>16666667}} hz=${v.display.refreshRate} strokes=${repo.getPages(nb.id).single().strokeCount}")
            val saved = repo.getPages(nb.id).single()
            check(PageContentSerializer.decodeOrNull(saved.contentJson)?.strokes?.size == 1240)
            Log.i("SyncBench", "PASS all 1240 stored strokes decoded")
            finish()
        }
    }
}
