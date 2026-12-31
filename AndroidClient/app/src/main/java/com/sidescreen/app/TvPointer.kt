package com.sidescreen.app

import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.drawable.GradientDrawable
import android.view.KeyEvent
import android.view.View

/**
 * Maneja el Mac con el mando de una tele. Dibuja un puntero que se mueve con las flechas y convierte
 * los botones en los mismos toques que haría un dedo, que es lo que entiende el Mac:
 *
 * - OK: clic. Mantenido: clic derecho al soltar, o arrastrar si se mueve.
 * - Avanzar y rebobinar: scroll.
 * - Menú: teclado. Reproducir: espacio.
 *
 * @param sendTouch posición (de 0 a 1) y acción del toque.
 */
@SuppressLint("ViewConstructor")
class TvPointer(
    context: Context,
    private val sendTouch: (x: Float, y: Float, action: Int) -> Unit,
    private val openKeyboard: () -> Unit,
    private val sendSpace: () -> Unit,
) : View(context) {
    /** Altura del puntero, de 0 a 1. */
    var pointerY = 0.5f
        private set
    private var pointerX = 0.5f

    private val arrows = mutableSetOf<Int>()
    private var movingSince = 0L
    private var lastStep = 0L

    private var press = Press.NONE
    private var releasePending = false
    private var scrolling = false

    private enum class Press {
        NONE,

        /** OK pulsado, aún puede ser un clic. */
        PRESSED,

        /** El dedo ya está apoyado en el Mac, que espera a que pase su tiempo de pulsación larga. */
        HOLDING,

        /** El Mac ya la ha dado por larga: moverse arrastra y soltar es clic derecho. */
        HELD,
    }

    private val density = resources.displayMetrics.density
    private val shape =
        Path().apply {
            moveTo(0f, 0f)
            lineTo(0f, 24f)
            lineTo(6f, 18.5f)
            lineTo(10f, 27f)
            lineTo(14f, 25f)
            lineTo(10f, 17f)
            lineTo(18f, 17f)
            close()
        }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val outline =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 2f
            strokeJoin = Paint.Join.ROUND
            color = Color.BLACK
        }

    private val step = Runnable { moveStep() }
    private val startHold = Runnable { beginHold() }
    private val holdReady = Runnable { finishHold() }
    private val hide = Runnable { alpha = 0f }

    fun setActive(active: Boolean) {
        listOf(step, startHold, holdReady, hide).forEach(::removeCallbacks)
        arrows.clear()
        press = Press.NONE
        scrolling = false
        visibility = if (active) VISIBLE else GONE
        if (active) wake()
    }

    /** true si la tecla es del mando y ya está atendida. */
    fun handleKey(event: KeyEvent): Boolean {
        val down = event.action == KeyEvent.ACTION_DOWN
        val firstDown = down && event.repeatCount == 0
        when (event.keyCode) {
            in ARROWS -> if (down) startMoving(event.keyCode) else arrows -= event.keyCode
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_BUTTON_A ->
                if (firstDown) {
                    pressOk()
                } else if (!down) {
                    releaseOk()
                }
            KeyEvent.KEYCODE_MEDIA_FAST_FORWARD, KeyEvent.KEYCODE_PAGE_DOWN -> if (down) scroll(-1)
            KeyEvent.KEYCODE_MEDIA_REWIND, KeyEvent.KEYCODE_PAGE_UP -> if (down) scroll(1)
            KeyEvent.KEYCODE_MENU -> if (firstDown) openKeyboard()
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> if (firstDown) sendSpace()
            else -> return false
        }
        wake()
        return true
    }

    // ==================== Movimiento ====================

    private fun startMoving(keyCode: Int) {
        if (!arrows.add(keyCode) || arrows.size > 1) return
        movingSince = System.nanoTime()
        lastStep = movingSince
        postOnAnimation(step)
    }

    private fun moveStep() {
        if (arrows.isEmpty()) return
        val now = System.nanoTime()
        val seconds = (now - lastStep) / 1e9f
        lastStep = now
        // Despacio al principio, para apuntar bien, y rápido si se mantiene.
        val progress = ((now - movingSince) / 1e9f / ACCELERATION_SECONDS).coerceAtMost(1f)
        val distance = (MIN_SPEED + (MAX_SPEED - MIN_SPEED) * progress * progress) * seconds
        if (press != Press.HOLDING && !scrolling) {
            val aspect = if (height > 0) width.toFloat() / height else 1f
            val horizontal = arrow(KeyEvent.KEYCODE_DPAD_RIGHT) - arrow(KeyEvent.KEYCODE_DPAD_LEFT)
            val vertical = arrow(KeyEvent.KEYCODE_DPAD_DOWN) - arrow(KeyEvent.KEYCODE_DPAD_UP)
            pointerX = (pointerX + horizontal * distance).coerceIn(0f, 1f)
            pointerY = (pointerY + vertical * distance * aspect).coerceIn(0f, 1f)
            if (press == Press.HELD) sendTouch(pointerX, pointerY, MOVE)
            invalidate()
        }
        wake()
        postOnAnimation(step)
    }

    private fun arrow(keyCode: Int) = if (keyCode in arrows) 1 else 0

    // ==================== Clic ====================

    private fun pressOk() {
        if (press != Press.NONE || scrolling) return
        press = Press.PRESSED
        releasePending = false
        postDelayed(startHold, CLICK_MAX_MS)
    }

    private fun beginHold() {
        press = Press.HOLDING
        sendTouch(pointerX, pointerY, DOWN)
        postDelayed(holdReady, MAC_LONG_PRESS_MS)
    }

    private fun finishHold() {
        press = Press.HELD
        invalidate()
        if (releasePending) endHold()
    }

    private fun releaseOk() {
        when (press) {
            Press.NONE -> {
                return
            }

            // Un clic del mando dura más que un toque: se manda uno corto al soltar.
            Press.PRESSED -> {
                removeCallbacks(startHold)
                press = Press.NONE
                val x = pointerX
                val y = pointerY
                sendTouch(x, y, DOWN)
                postDelayed({ sendTouch(x, y, UP) }, TAP_MS)
            }

            Press.HOLDING -> {
                releasePending = true
            }

            Press.HELD -> {
                endHold()
            }
        }
    }

    private fun endHold() {
        press = Press.NONE
        sendTouch(pointerX, pointerY, UP)
        invalidate()
    }

    // ==================== Scroll ====================

    /** Como deslizar un dedo: hacia arriba ([direction] -1) baja la página. */
    private fun scroll(direction: Int) {
        if (scrolling || press != Press.NONE) return
        scrolling = true
        val x = pointerX
        val start =
            if (direction < 0) {
                pointerY.coerceAtLeast(
                    SCROLL_DISTANCE,
                )
            } else {
                pointerY.coerceAtMost(1 - SCROLL_DISTANCE)
            }
        sendTouch(x, start, DOWN)
        for (i in 1..SCROLL_STEPS) {
            val y = start + direction * SCROLL_DISTANCE * i / SCROLL_STEPS
            postDelayed({ if (scrolling) sendTouch(x, y, MOVE) }, i * SCROLL_STEP_MS)
        }
        postDelayed({
            if (scrolling) sendTouch(x, start + direction * SCROLL_DISTANCE, UP)
            scrolling = false
        }, (SCROLL_STEPS + 1) * SCROLL_STEP_MS)
    }

    // ==================== Dibujo ====================

    /** Muestra el puntero, que se esconde solo para no molestar al ver un vídeo. */
    private fun wake() {
        alpha = 1f
        removeCallbacks(hide)
        postDelayed(hide, HIDE_AFTER_MS)
    }

    override fun onDraw(canvas: Canvas) {
        fill.color = if (press == Press.HELD) HELD_COLOR else Color.WHITE
        canvas.save()
        canvas.translate(pointerX * width, pointerY * height)
        canvas.scale(density, density)
        canvas.drawPath(shape, fill)
        canvas.drawPath(shape, outline)
        canvas.restore()
    }

    companion object {
        private const val DOWN = 0
        private const val MOVE = 1
        private const val UP = 2

        private const val CLICK_MAX_MS = 350L
        private const val TAP_MS = 50L

        /** El Mac pide 500 ms sin moverse; el margen es para la red. */
        private const val MAC_LONG_PRESS_MS = 650L

        private const val MIN_SPEED = 0.08f // anchos de pantalla por segundo
        private const val MAX_SPEED = 0.75f
        private const val ACCELERATION_SECONDS = 1.2f

        private const val SCROLL_DISTANCE = 0.25f
        private const val SCROLL_STEPS = 8
        private const val SCROLL_STEP_MS = 16L

        private const val HIDE_AFTER_MS = 5_000L
        private val HELD_COLOR = Color.rgb(0x00, 0x7A, 0xFF)
        private val ARROWS =
            setOf(
                KeyEvent.KEYCODE_DPAD_LEFT,
                KeyEvent.KEYCODE_DPAD_RIGHT,
                KeyEvent.KEYCODE_DPAD_UP,
                KeyEvent.KEYCODE_DPAD_DOWN,
            )

        fun isTv(context: Context): Boolean {
            val features = context.packageManager
            return features.hasSystemFeature(PackageManager.FEATURE_LEANBACK) ||
                features.hasSystemFeature("amazon.hardware.fire_tv")
        }

        /** Marca bien qué botón está elegido: desde el sofá, el aviso normal no se ve. */
        fun highlightFocus(root: View) {
            root.viewTreeObserver.addOnGlobalFocusChangeListener { old, new ->
                old?.foreground = null
                new?.foreground =
                    GradientDrawable().apply {
                        setStroke((3 * root.resources.displayMetrics.density).toInt(), Color.WHITE)
                        cornerRadius = 12 * root.resources.displayMetrics.density
                    }
            }
        }
    }
}
