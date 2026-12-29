package com.control.bt7.phone

import android.content.Context
import android.util.AttributeSet
import android.view.KeyEvent
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputConnectionWrapper
import androidx.appcompat.widget.AppCompatEditText

/**
 * Custom EditText supporting true Live TV Typing:
 * When liveMode is ON, every keystroke, backspace, and enter is intercepted at the
 * InputConnection layer and sent straight to the TV without displaying text in the phone box.
 */
class TvLiveEditText @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = androidx.appcompat.R.attr.editTextStyle
) : AppCompatEditText(context, attrs, defStyleAttr) {

    var liveMode: Boolean = false
    var onLiveText: ((String) -> Unit)? = null
    var onLiveBackspace: (() -> Unit)? = null
    var onLiveEnter: (() -> Unit)? = null

    override fun onCreateInputConnection(outAttrs: EditorInfo): InputConnection? {
        val base = super.onCreateInputConnection(outAttrs) ?: return null
        return LiveInputConnection(base)
    }

    private inner class LiveInputConnection(target: InputConnection) :
        InputConnectionWrapper(target, true) {

        override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean {
            if (liveMode) {
                val str = text?.toString().orEmpty()
                if (str.isNotEmpty()) {
                    onLiveText?.invoke(str)
                }
                return true
            }
            return super.commitText(text, newCursorPosition)
        }

        override fun setComposingText(text: CharSequence?, newCursorPosition: Int): Boolean {
            if (liveMode) {
                val str = text?.toString().orEmpty()
                if (str.isNotEmpty()) {
                    onLiveText?.invoke(str)
                }
                finishComposingText()
                return true
            }
            return super.setComposingText(text, newCursorPosition)
        }

        override fun deleteSurroundingText(beforeLength: Int, afterLength: Int): Boolean {
            if (liveMode) {
                if (beforeLength > 0) {
                    repeat(beforeLength.coerceIn(1, 3)) {
                        onLiveBackspace?.invoke()
                    }
                }
                return true
            }
            return super.deleteSurroundingText(beforeLength, afterLength)
        }

        override fun deleteSurroundingTextInCodePoints(beforeLength: Int, afterLength: Int): Boolean {
            if (liveMode) {
                if (beforeLength > 0) {
                    repeat(beforeLength.coerceIn(1, 3)) {
                        onLiveBackspace?.invoke()
                    }
                }
                return true
            }
            return super.deleteSurroundingTextInCodePoints(beforeLength, afterLength)
        }

        override fun sendKeyEvent(event: KeyEvent): Boolean {
            if (liveMode) {
                if (event.action == KeyEvent.ACTION_DOWN) {
                    when (event.keyCode) {
                        KeyEvent.KEYCODE_DEL -> {
                            onLiveBackspace?.invoke()
                            return true
                        }
                        KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                            onLiveEnter?.invoke()
                            return true
                        }
                        else -> {
                            val ch = event.unicodeChar
                            if (ch > 0) {
                                onLiveText?.invoke(ch.toChar().toString())
                                return true
                            }
                        }
                    }
                }
                return true
            }
            return super.sendKeyEvent(event)
        }

        override fun performEditorAction(editorAction: Int): Boolean {
            if (liveMode) {
                onLiveEnter?.invoke()
                return true
            }
            return super.performEditorAction(editorAction)
        }
    }
}
