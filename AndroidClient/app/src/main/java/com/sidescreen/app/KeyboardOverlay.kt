package com.sidescreen.app

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.text.InputType
import android.view.Gravity
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowInsets
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputMethodManager
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.hypot

/**
 * Floating button that opens the Android keyboard over the stream and types on the Mac, plus a
 * strip with the keys Android keyboards lack. The empty part lets touches through to the video.
 *
 * @param shiftVideo moves the video up by that many pixels, so the keyboard does not cover the
 *   spot that was tapped last ([lastTouchY]).
 */
@SuppressLint("ViewConstructor", "SetTextI18n")
class KeyboardOverlay(
    context: Context,
    private val sendText: (text: String, modifiers: Int) -> Unit,
    private val sendKey: (keyCode: Int, modifiers: Int) -> Unit,
    private val shiftVideo: (Float) -> Unit,
    private val loadPosition: () -> Pair<Float, Float>,
    private val savePosition: (Float, Float) -> Unit,
    private val openOptions: () -> Unit,
    /** En una tele el teclado se abre con el mando. */
    showButton: Boolean = true,
) : FrameLayout(context) {
    /** Vertical position of the last touch on the video, in video-view pixels. */
    var lastTouchY = 0f

    private val density = resources.displayMetrics.density
    private val inputManager = context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
    private val input = InputView(context)
    private val button = createButton()
    private val strip = createStrip()
    private val modifierKeys = mutableMapOf<Int, TextView>()
    private var modifiers = 0
    private var deadKey = 0
    private var imeHeight = 0
    private var imeVisible = false

    /** La barra está abierta para manejarla con un mando, sin teclado. */
    var toolsOpen = false
        private set
    private val tools = mutableListOf<TextView>()
    private val composer =
        ImeTextComposer(
            sendText = ::typeText,
            sendBackspace = { pressKey(KeyboardWire.KEY_BACKSPACE) },
        )

    init {
        // Invisible, but it must be laid out to take the focus.
        addView(input, LayoutParams(1, 1))
        addView(strip, LayoutParams(LayoutParams.MATCH_PARENT, dp(STRIP_HEIGHT_DP), Gravity.BOTTOM))
        addView(button, LayoutParams(dp(BUTTON_SIZE_DP), dp(BUTTON_SIZE_DP)))
        fillStrip()
        updateStrip()
        visibility = View.GONE
        if (!showButton) button.visibility = View.GONE
    }

    /** Show the button while streaming; hide everything otherwise. */
    fun setActive(active: Boolean) {
        if (!active) {
            closeTools()
            closeKeyboard()
        }
        visibility = if (active) View.VISIBLE else View.GONE
        if (active) post { placeButton() }
    }

    override fun onLayout(
        changed: Boolean,
        left: Int,
        top: Int,
        right: Int,
        bottom: Int,
    ) {
        super.onLayout(changed, left, top, right, bottom)
        if (changed) placeButton()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        // Listen at the top of the window: the views in between may consume the insets.
        rootView.setOnApplyWindowInsetsListener { root, insets ->
            readKeyboardInsets(insets)
            root.onApplyWindowInsets(insets)
        }
    }

    override fun onDetachedFromWindow() {
        rootView.setOnApplyWindowInsetsListener(null)
        super.onDetachedFromWindow()
    }

    private fun readKeyboardInsets(insets: WindowInsets) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val visible = insets.isVisible(WindowInsets.Type.ime())
            val height = insets.getInsets(WindowInsets.Type.ime()).bottom
            if (visible != imeVisible || height != imeHeight) {
                val opening = visible && !imeVisible
                imeVisible = visible
                imeHeight = height
                onKeyboardChanged(opening)
            }
        }
    }

    /** Abre la barra para recorrerla con un mando: teclas, teclado y opciones. */
    fun openTools() {
        toolsOpen = true
        updateStrip()
        tools.first().requestFocus()
    }

    fun closeTools() {
        toolsOpen = false
        updateStrip()
    }

    private fun updateStrip() {
        strip.visibility = if (imeVisible || toolsOpen) View.VISIBLE else View.GONE
        tools.forEach { it.isFocusable = toolsOpen }
        // Con el dedo ya hay botones para esto.
        tools.take(TOOLS_ONLY).forEach { it.visibility = if (toolsOpen) View.VISIBLE else View.GONE }
    }

    private fun onKeyboardChanged(opening: Boolean) {
        updateStrip()
        strip.translationY = -imeHeight.toFloat()
        if (imeVisible) {
            val covered = (imeHeight + dp(STRIP_HEIGHT_DP)).toFloat()
            val free = height - covered
            // Bring the tapped spot to the middle of what stays visible.
            if (opening) {
                val shift = if (lastTouchY > free * COMFORT_ZONE) lastTouchY - free / 2 else 0f
                shiftVideo(shift.coerceIn(0f, covered))
            }
        } else {
            shiftVideo(0f)
            composer.finish()
            setModifiers(0)
        }
        placeButton()
    }

    // ==================== Opening and closing ====================

    fun toggleKeyboard() {
        if (imeVisible) {
            closeKeyboard()
        } else {
            closeTools()
            input.requestFocus()
            inputManager.showSoftInput(input, 0)
        }
    }

    private fun closeKeyboard() {
        inputManager.hideSoftInputFromWindow(windowToken, 0)
        input.clearFocus()
    }

    // ==================== Typing ====================

    private fun typeText(text: String) {
        val active = modifiers
        var pending = StringBuilder()

        fun flush() {
            if (pending.isNotEmpty()) sendText(pending.toString(), active)
            pending = StringBuilder()
        }
        for (c in text) {
            when (c) {
                '\n' -> {
                    flush()
                    sendKey(KeyboardWire.KEY_RETURN, active)
                }

                '\t' -> {
                    flush()
                    sendKey(KeyboardWire.KEY_TAB, active)
                }

                else -> {
                    pending.append(c)
                }
            }
        }
        flush()
        if (active != 0) {
            // A shortcut leaves no text behind: make the keyboard forget the letter.
            setModifiers(0)
            post {
                composer.finish()
                inputManager.restartInput(input)
            }
        }
    }

    private fun pressKey(
        keyCode: Int,
        extraModifiers: Int = 0,
    ) {
        sendKey(keyCode, modifiers or extraModifiers)
        setModifiers(0)
    }

    private fun setModifiers(value: Int) {
        modifiers = value
        modifierKeys.forEach { (modifier, view) ->
            view.setBackgroundColor(if (value and modifier != 0) ACTIVE_COLOR else Color.TRANSPARENT)
        }
    }

    /** Keys sent as events: backspace and enter of the soft keyboard, or a physical keyboard. */
    private fun handleKeyDown(event: KeyEvent): Boolean {
        val macKey = MAC_KEYS[event.keyCode]
        var held = 0
        if (event.isCtrlPressed) held = held or KeyboardWire.MOD_CONTROL
        if (event.isMetaPressed) held = held or KeyboardWire.MOD_COMMAND
        if (macKey != null) {
            if (event.isAltPressed) held = held or KeyboardWire.MOD_OPTION
            if (event.isShiftPressed) held = held or KeyboardWire.MOD_SHIFT
            composer.finish()
            pressKey(macKey, held)
            return true
        }

        val shortcutMask = KeyEvent.META_CTRL_MASK or KeyEvent.META_META_MASK
        val printable = event.getUnicodeChar(event.metaState and shortcutMask.inv())
        if (printable == 0) return false
        composer.finish()
        if (printable and KeyCharacterMap.COMBINING_ACCENT != 0) {
            deadKey = printable and KeyCharacterMap.COMBINING_ACCENT_MASK
            return true
        }
        val combined = if (deadKey != 0) KeyCharacterMap.getDeadChar(deadKey, printable) else 0
        deadKey = 0
        if (held != 0) setModifiers(modifiers or held)
        typeText(String(Character.toChars(if (combined != 0) combined else printable)))
        return true
    }

    // ==================== Views ====================

    private fun placeButton() {
        if (width == 0 || height == 0) return
        val (savedX, savedY) = loadPosition()
        val margin = dp(BUTTON_MARGIN_DP).toFloat()
        val size = dp(BUTTON_SIZE_DP)
        // Default: middle of the left edge, away from the settings button and the stats.
        val x = if (savedX >= 0) savedX else margin
        val y = if (savedY >= 0) savedY else (height - size) / 2f
        val usableHeight = if (imeVisible) height - imeHeight - dp(STRIP_HEIGHT_DP) else height
        button.x = OverlayBounds.clamp(x, width, size)
        button.y = OverlayBounds.clamp(y, usableHeight, size)
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun createButton(): TextView {
        val view =
            TextView(context).apply {
                text = "⌨"
                textSize = 24f
                gravity = Gravity.CENTER
                setTextColor(Color.WHITE)
                contentDescription = "Keyboard"
                alpha = 0.8f
                background =
                    GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        setColor(PANEL_COLOR)
                    }
                setOnClickListener { toggleKeyboard() }
            }
        val slop = ViewConfiguration.get(context).scaledTouchSlop
        var startX = 0f
        var startY = 0f
        var offsetX = 0f
        var offsetY = 0f
        var dragging = false
        view.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startX = event.rawX
                    startY = event.rawY
                    offsetX = v.x - event.rawX
                    offsetY = v.y - event.rawY
                    dragging = false
                }

                MotionEvent.ACTION_MOVE -> {
                    if (hypot(event.rawX - startX, event.rawY - startY) > slop) dragging = true
                    if (dragging) {
                        v.x = OverlayBounds.clamp(event.rawX + offsetX, width, v.width)
                        v.y = OverlayBounds.clamp(event.rawY + offsetY, height, v.height)
                    }
                }

                MotionEvent.ACTION_UP -> {
                    if (dragging) savePosition(v.x, v.y) else v.performClick()
                }
            }
            true
        }
        return view
    }

    private fun createStrip(): HorizontalScrollView =
        HorizontalScrollView(context).apply {
            setBackgroundColor(PANEL_COLOR)
            isHorizontalScrollBarEnabled = false
            isFillViewport = true
        }

    private fun fillStrip() {
        val row = LinearLayout(context)
        strip.addView(row, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

        fun add(
            label: String,
            onTap: () -> Unit,
        ): TextView {
            val key =
                TextView(context).apply {
                    text = label
                    textSize = 16f
                    gravity = Gravity.CENTER
                    minWidth = dp(KEY_MIN_WIDTH_DP)
                    setTextColor(Color.WHITE)
                    setOnClickListener { onTap() }
                }
            tools += key
            row.addView(key, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT, 1f))
            return key
        }

        fun addKey(
            label: String,
            keyCode: Int,
        ) = add(label) {
            composer.finish()
            pressKey(keyCode)
            inputManager.restartInput(input)
        }

        fun addModifier(
            label: String,
            modifier: Int,
        ) {
            modifierKeys[modifier] = add(label) { setModifiers(modifiers xor modifier) }
        }

        add("⌨") { toggleKeyboard() }
        add("⚙") { openOptions() }
        addKey("esc", KeyboardWire.KEY_ESCAPE)
        addKey("tab", KeyboardWire.KEY_TAB)
        addModifier("⇧", KeyboardWire.MOD_SHIFT)
        addModifier("⌃", KeyboardWire.MOD_CONTROL)
        addModifier("⌥", KeyboardWire.MOD_OPTION)
        addModifier("⌘", KeyboardWire.MOD_COMMAND)
        addKey("←", KeyboardWire.KEY_LEFT)
        addKey("↓", KeyboardWire.KEY_DOWN)
        addKey("↑", KeyboardWire.KEY_UP)
        addKey("→", KeyboardWire.KEY_RIGHT)
    }

    private fun dp(value: Int): Int = (value * density).toInt()

    /** Takes the keyboard focus; it draws nothing and holds no text. */
    private inner class InputView(
        context: Context,
    ) : View(context) {
        init {
            isFocusable = true
            isFocusableInTouchMode = true
        }

        override fun onCheckIsTextEditor() = true

        override fun onCreateInputConnection(outAttrs: EditorInfo): InputConnection {
            // No autocorrect: it would rewrite commands, code and passwords.
            outAttrs.inputType =
                InputType.TYPE_CLASS_TEXT or
                InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS or
                InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
            outAttrs.imeOptions =
                EditorInfo.IME_FLAG_NO_FULLSCREEN or
                EditorInfo.IME_FLAG_NO_EXTRACT_UI or
                EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING or
                EditorInfo.IME_ACTION_NONE
            composer.finish()
            return MacInputConnection(this)
        }

        override fun onKeyDown(
            keyCode: Int,
            event: KeyEvent,
        ): Boolean = handleKeyDown(event) || super.onKeyDown(keyCode, event)
    }

    private inner class MacInputConnection(
        view: View,
    ) : BaseInputConnection(view, false) {
        override fun setComposingText(
            text: CharSequence,
            newCursorPosition: Int,
        ): Boolean {
            composer.setComposing(text.toString())
            return true
        }

        override fun commitText(
            text: CharSequence,
            newCursorPosition: Int,
        ): Boolean {
            composer.commit(text.toString())
            return true
        }

        override fun finishComposingText(): Boolean {
            composer.finish()
            return true
        }

        // The text lives on the Mac, so there is nothing here to compose again.
        override fun setComposingRegion(
            start: Int,
            end: Int,
        ) = false

        override fun getTextBeforeCursor(
            length: Int,
            flags: Int,
        ): CharSequence = ""

        override fun getTextAfterCursor(
            length: Int,
            flags: Int,
        ): CharSequence = ""

        override fun deleteSurroundingText(
            beforeLength: Int,
            afterLength: Int,
        ): Boolean {
            composer.deleteBefore(beforeLength)
            repeat(afterLength) { pressKey(KeyboardWire.KEY_FORWARD_DELETE) }
            return true
        }

        override fun deleteSurroundingTextInCodePoints(
            beforeLength: Int,
            afterLength: Int,
        ) = deleteSurroundingText(beforeLength, afterLength)

        override fun performEditorAction(actionCode: Int): Boolean {
            composer.finish()
            pressKey(KeyboardWire.KEY_RETURN)
            return true
        }

        override fun sendKeyEvent(event: KeyEvent): Boolean {
            if (event.action == KeyEvent.ACTION_DOWN && handleKeyDown(event)) return true
            return event.action == KeyEvent.ACTION_UP || super.sendKeyEvent(event)
        }
    }

    private companion object {
        const val BUTTON_SIZE_DP = 56
        const val BUTTON_MARGIN_DP = 24
        const val STRIP_HEIGHT_DP = 48

        /** Los primeros botones de la barra, que solo salen con un mando. */
        const val TOOLS_ONLY = 2
        const val KEY_MIN_WIDTH_DP = 52
        const val COMFORT_ZONE = 0.8f
        val PANEL_COLOR = Color.argb(0xE6, 0x1C, 0x1C, 0x1E)
        val ACTIVE_COLOR = Color.rgb(0x00, 0x7A, 0xFF)

        val MAC_KEYS =
            mapOf(
                KeyEvent.KEYCODE_ENTER to KeyboardWire.KEY_RETURN,
                KeyEvent.KEYCODE_NUMPAD_ENTER to KeyboardWire.KEY_RETURN,
                KeyEvent.KEYCODE_TAB to KeyboardWire.KEY_TAB,
                KeyEvent.KEYCODE_DEL to KeyboardWire.KEY_BACKSPACE,
                KeyEvent.KEYCODE_FORWARD_DEL to KeyboardWire.KEY_FORWARD_DELETE,
                KeyEvent.KEYCODE_ESCAPE to KeyboardWire.KEY_ESCAPE,
                KeyEvent.KEYCODE_DPAD_LEFT to KeyboardWire.KEY_LEFT,
                KeyEvent.KEYCODE_DPAD_RIGHT to KeyboardWire.KEY_RIGHT,
                KeyEvent.KEYCODE_DPAD_DOWN to KeyboardWire.KEY_DOWN,
                KeyEvent.KEYCODE_DPAD_UP to KeyboardWire.KEY_UP,
            )
    }
}
