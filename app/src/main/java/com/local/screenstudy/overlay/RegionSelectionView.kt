package com.local.screenstudy.overlay

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View
import kotlin.math.min

class RegionSelectionView(context: Context, private val bitmap: Bitmap, private val onSelected: (Rect?) -> Unit) : View(context) {
    private val paint=Paint(Paint.ANTI_ALIAS_FLAG)
    private val imageRect=RectF()
    private val selectionRect=RectF()
    private var startX=0f
    private var startY=0f
    private var currentX=0f
    private var currentY=0f
    private var dragging=false
    private var selected: Rect?=null
    init { contentDescription="拖动框选题目，松开后点击识别选区" }
    override fun onDraw(canvas: Canvas) {
        val scale=min(width.toFloat()/bitmap.width,height.toFloat()/bitmap.height)
        val w=bitmap.width*scale;val h=bitmap.height*scale
        imageRect.set((width-w)/2,(height-h)/2,(width+w)/2,(height+h)/2)
        canvas.drawColor(Color.BLACK)
        canvas.drawBitmap(bitmap,null,imageRect,paint)
        paint.color=Color.argb(105,0,0,0);paint.style=Paint.Style.FILL
        canvas.drawRect(imageRect,paint)
        if(dragging || selected != null) {
            val selection=selectionRect.apply {set(minOf(startX,currentX),minOf(startY,currentY),maxOf(startX,currentX),maxOf(startY,currentY))}
            canvas.save();canvas.clipRect(selection);canvas.drawBitmap(bitmap,null,imageRect,null);canvas.restore()
            paint.color=Color.rgb(255,181,107);paint.style=Paint.Style.STROKE;paint.strokeWidth=3f
            canvas.drawRect(selection,paint);paint.style=Paint.Style.FILL
        }
    }
    override fun onTouchEvent(event: MotionEvent): Boolean {
        val x=event.x.coerceIn(imageRect.left,imageRect.right)
        val y=event.y.coerceIn(imageRect.top,imageRect.bottom)
        when(event.actionMasked) {
            MotionEvent.ACTION_DOWN -> { startX=x;startY=y;currentX=x;currentY=y;dragging=true;selected=null;onSelected(null) }
            MotionEvent.ACTION_MOVE -> { currentX=x;currentY=y }
            MotionEvent.ACTION_UP -> {
                currentX=x;currentY=y;dragging=false
                val scale=imageRect.width()/bitmap.width
                if(scale>0 && kotlin.math.abs(currentX-startX)>24 && kotlin.math.abs(currentY-startY)>24) {
                    selected=Rect(((minOf(startX,currentX)-imageRect.left)/scale).toInt().coerceIn(0,bitmap.width-1),
                        ((minOf(startY,currentY)-imageRect.top)/scale).toInt().coerceIn(0,bitmap.height-1),
                        ((maxOf(startX,currentX)-imageRect.left)/scale).toInt().coerceIn(1,bitmap.width),
                        ((maxOf(startY,currentY)-imageRect.top)/scale).toInt().coerceIn(1,bitmap.height))
                    selected?.let(onSelected)
                }
                performClick()
            }
            MotionEvent.ACTION_CANCEL -> { dragging=false;selected=null;onSelected(null) }
        }
        invalidate();return true
    }
    override fun performClick(): Boolean { super.performClick();return true }
}
