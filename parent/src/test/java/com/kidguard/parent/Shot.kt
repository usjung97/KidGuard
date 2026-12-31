package com.kidguard.parent

import android.app.Activity
import android.app.Dialog
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.ScrollView
import org.robolectric.Shadows.shadowOf
import java.io.File

/** 화면을 PNG로 저장한다 (스크롤되는 내용까지 전부). 문서용으로 절반 크기로 줄여 저장. */
object Shot {
    private const val W = 1233   // 411dp × xxhdpi
    private const val H = 2673   // 891dp
    private val dir = File(System.getProperty("shotDir") ?: "build/shots").apply { mkdirs() }

    fun screen(activity: Activity, name: String) {
        shadowOf(Looper.getMainLooper()).idle()
        val decor = activity.window.decorView
        layout(decor, H)
        val scroll = find(decor)
        val total = if (scroll != null && scroll.childCount > 0) H - scroll.height + maxOf(scroll.height, scroll.getChildAt(0).height) else H
        layout(decor, total)
        save(decor, W, total, name)
    }

    fun dialog(dialog: Dialog, name: String) {
        shadowOf(Looper.getMainLooper()).idle()
        val v = dialog.window!!.decorView
        v.measure(View.MeasureSpec.makeMeasureSpec(1100, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        v.layout(0, 0, 1100, v.measuredHeight)
        save(v, 1100, v.measuredHeight, name, Color.rgb(90, 94, 104))
    }

    private fun layout(v: View, h: Int) {
        v.measure(View.MeasureSpec.makeMeasureSpec(W, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        v.layout(0, 0, W, h)
    }

    private fun find(v: View): ScrollView? {
        if (v is ScrollView) return v
        if (v is ViewGroup) for (i in 0 until v.childCount) find(v.getChildAt(i))?.let { return it }
        return null
    }

    private fun save(v: View, w: Int, h: Int, name: String, background: Int? = null) {
        val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        background?.let { c.drawColor(it) }
        v.draw(c)
        val small = Bitmap.createScaledBitmap(b, w / 2, h / 2, true)
        File(dir, "$name.png").outputStream().use { small.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}
