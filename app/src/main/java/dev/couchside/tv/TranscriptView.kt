package dev.couchside.tv

import android.content.Context
import android.util.AttributeSet
import android.view.KeyEvent
import android.view.MotionEvent
import android.widget.ScrollView

/** A chat transcript that the remote's up and down keys scroll. Down at the end moves on to the composer. */
class TranscriptView(context: Context, attrs: AttributeSet?) : ScrollView(context, attrs) {
    /** True once the viewer has scrolled by hand, so that new text stops moving the page. */
    var userScrolled = false

    init {
        isFocusable = true
        descendantFocusability = FOCUS_BLOCK_DESCENDANTS
    }

    override fun onScrollChanged(l: Int, t: Int, oldl: Int, oldt: Int) {
        super.onScrollChanged(l, t, oldl, oldt)
        if (touching) userScrolled = true
    }

    private var touching = false

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        touching = event.actionMasked != MotionEvent.ACTION_UP && event.actionMasked != MotionEvent.ACTION_CANCEL
        return super.dispatchTouchEvent(event)
    }

    override fun executeKeyEvent(event: KeyEvent): Boolean {
        val direction = when (event.keyCode) {
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_PAGE_UP, KeyEvent.KEYCODE_CHANNEL_UP -> -1
            KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_PAGE_DOWN, KeyEvent.KEYCODE_CHANNEL_DOWN -> 1
            else -> return false
        }
        if (event.action != KeyEvent.ACTION_DOWN) return false
        if (!canScrollVertically(direction)) return direction < 0
        userScrolled = true
        val arrow = event.keyCode == KeyEvent.KEYCODE_DPAD_UP || event.keyCode == KeyEvent.KEYCODE_DPAD_DOWN
        smoothScrollBy(0, direction * (if (arrow) height / 4 else height * 4 / 5))
        return true
    }
}
