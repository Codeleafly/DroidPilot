package dev.omnipilot.app.ime

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.inputmethodservice.InputMethodService
import android.os.SystemClock
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.ExtractedTextRequest
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import dev.omnipilot.app.R
import dev.omnipilot.app.accessibility.PilotAccessibilityService
import dev.omnipilot.app.security.PausedByUserException
import dev.omnipilot.app.security.SafetyGate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlin.math.roundToLong
import kotlin.random.Random

/**
 * Optional InputMethodService allowing OmniPilot to inject full hardware-equivalent
 * key/modifier combinations (CTRL+W, CTRL+SHIFT+T, F1..F24) and grapheme-by-grapheme
 * commitText across WhatsApp, Chrome, WebViews, Compose fields, and games.
 */
class OmniPilotImeService : InputMethodService() {

    companion object {
        @Volatile
        var instance: OmniPilotImeService? = null
            private set

        private val _isImeActive = MutableStateFlow(false)
        val isImeActive: StateFlow<Boolean> = _isImeActive.asStateFlow()

        internal fun matchesImeEntry(entry: String?, packageName: String, serviceClassName: String): Boolean {
            if (entry.isNullOrBlank()) return false
            val trimmed = entry.trim()
            val full = "$packageName/$serviceClassName"
            val short = if (serviceClassName.startsWith("$packageName.")) {
                "$packageName/.${serviceClassName.removePrefix("$packageName.")}"
            } else {
                full
            }
            return trimmed == full || trimmed == short
        }

        fun isImeEnabled(context: Context): Boolean {
            val pkg = context.packageName
            val cls = OmniPilotImeService::class.java.name
            val rawList = runCatching {
                Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_INPUT_METHODS)
            }.getOrNull()
            if (!rawList.isNullOrBlank()) {
                val found = rawList.split(':').any { matchesImeEntry(it, pkg, cls) }
                if (found) return true
            }
            val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
            return runCatching {
                imm?.enabledInputMethodList?.any {
                    it.packageName == pkg && it.serviceName == cls
                } == true
            }.getOrDefault(false)
        }

        fun isImeSelected(context: Context): Boolean {
            val pkg = context.packageName
            val cls = OmniPilotImeService::class.java.name
            val current = runCatching {
                Settings.Secure.getString(context.contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD)
            }.getOrNull()
            if (!current.isNullOrBlank()) {
                return matchesImeEntry(current, pkg, cls)
            }
            return _isImeActive.value
        }

        fun openImeSettings(context: Context) {
            val intent = Intent(Settings.ACTION_INPUT_METHOD_SETTINGS).apply {
                if (context !is Activity) {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            }
            context.startActivity(intent)
        }

        fun showImePicker(context: Context) {
            val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
            imm?.showInputMethodPicker()
        }
    }

    override fun onCreate() {
        super.onCreate()
        instance = this
        _isImeActive.value = true
    }

    override fun onBindInput() {
        super.onBindInput()
        instance = this
        _isImeActive.value = true
    }

    override fun onStartInput(attribute: EditorInfo?, restarting: Boolean) {
        super.onStartInput(attribute, restarting)
        instance = this
        _isImeActive.value = true
    }

    override fun onDestroy() {
        if (instance === this) {
            instance = null
        }
        _isImeActive.value = false
        super.onDestroy()
    }

    override fun onEvaluateFullscreenMode(): Boolean = false

    override fun onEvaluateInputViewShown(): Boolean {
        super.onEvaluateInputViewShown()
        return true
    }

    override fun onCreateInputView(): View {
        val density = resources.displayMetrics.density
        fun dp(value: Int): Int = (value * density).toInt()

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.parseColor("#0B0F17"))
            setPadding(dp(12), dp(8), dp(12), dp(8))
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            )
        }

        val card = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(6), dp(8), dp(6))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#131A26"))
                cornerRadius = dp(12).toFloat()
                setStroke(dp(1), Color.parseColor("#1C2536"))
            }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            )
        }

        val statusDot = View(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#22C55E"))
            }
            layoutParams = LinearLayout.LayoutParams(dp(8), dp(8)).apply {
                marginEnd = dp(10)
            }
        }

        val label = TextView(this).apply {
            text = getString(R.string.ime_bar_active)
            setTextColor(Color.parseColor("#F1F5F9"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }

        val switchBtn = Button(this).apply {
            text = getString(R.string.ime_switch_keyboard)
            isAllCaps = false
            setTextColor(Color.parseColor("#38BDF8"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            minHeight = dp(40)
            minimumHeight = dp(40)
            setPadding(dp(12), dp(6), dp(12), dp(6))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#1C2536"))
                cornerRadius = dp(8).toFloat()
                setStroke(dp(1), Color.parseColor("#38BDF8"))
            }
            setOnClickListener {
                showImePicker(this@OmniPilotImeService)
            }
        }

        card.addView(statusDot)
        card.addView(label)
        card.addView(switchBtn)
        root.addView(card)
        return root
    }

    suspend fun hasInputConnection(): Boolean = withContext(Dispatchers.Main) {
        currentInputConnection != null
    }

    suspend fun sendKeyCombo(
        combo: KeyCodeMapper.ParsedKeyCombo,
        action: String = "press",
        repeat: Int = 1,
        human: Boolean = false,
    ): Boolean {
        if (SafetyGate.isPaused.value) throw PausedByUserException()
        val events = KeyCodeMapper.buildKeyEventSequence(combo, action)
        if (events.isEmpty()) return false

        val splitIndex = if (human && action == "press") {
            events.indexOfFirst { it.action == KeyEvent.ACTION_UP }
        } else {
            -1
        }

        for (r in 0 until repeat) {
            if (SafetyGate.isPaused.value) throw PausedByUserException()
            val downTime = SystemClock.uptimeMillis()

            if (splitIndex > 0) {
                val downBatch = events.subList(0, splitIndex)
                val upBatch = events.subList(splitIndex, events.size)
                val downOk = withContext(Dispatchers.Main) {
                    val ic = currentInputConnection ?: return@withContext false
                    sendPlannedEvents(ic, downBatch, downTime)
                }
                if (!downOk) return false
                val holdMs = Random.nextLong(12L, 35L)
                if (!SafetyGate.awaitDelayUnlessPaused(holdMs)) throw PausedByUserException()
                val upOk = withContext(Dispatchers.Main) {
                    val ic = currentInputConnection ?: return@withContext false
                    sendPlannedEvents(ic, upBatch, downTime)
                }
                if (!upOk) return false
            } else {
                val ok = withContext(Dispatchers.Main) {
                    val ic = currentInputConnection ?: return@withContext false
                    sendPlannedEvents(ic, events, downTime)
                }
                if (!ok) return false
            }

            if (r < repeat - 1) {
                val gapMs = if (human) Random.nextLong(25L, 65L) else 40L
                if (!SafetyGate.awaitDelayUnlessPaused(gapMs)) throw PausedByUserException()
            }
        }
        return true
    }

    suspend fun typeTextViaIme(
        text: String,
        clear: Boolean,
        submit: Boolean,
        mode: String = "auto",
        delayMs: Long = 0L,
        human: Boolean = false,
    ): Boolean {
        if (SafetyGate.isPaused.value) throw PausedByUserException()
        if (!hasInputConnection()) return false

        if (clear) {
            val cleared = withContext(Dispatchers.Main) {
                val ic = currentInputConnection ?: return@withContext false
                clearCurrentEditor(ic)
            }
            if (!cleared) return false
            if (SafetyGate.isPaused.value) throw PausedByUserException()
        }

        val normalizedMode = mode.lowercase()
        val typedOk = when {
            text.isEmpty() -> true
            normalizedMode == "step" || delayMs > 0L -> {
                val graphemes = PilotAccessibilityService.splitUnicodeGraphemes(text)
                var allOk = true
                for ((idx, ch) in graphemes.withIndex()) {
                    if (SafetyGate.isPaused.value) throw PausedByUserException()
                    val stepOk = withContext(Dispatchers.Main) {
                        currentInputConnection?.commitText(ch, 1) ?: false
                    }
                    if (!stepOk) {
                        allOk = false
                        break
                    }
                    if (idx < graphemes.lastIndex) {
                        val stepDelay = computeStepDelay(delayMs, human)
                        if (stepDelay > 0L && !SafetyGate.awaitDelayUnlessPaused(stepDelay)) {
                            throw PausedByUserException()
                        }
                    }
                }
                allOk
            }
            else -> {
                withContext(Dispatchers.Main) {
                    currentInputConnection?.commitText(text, 1) ?: false
                }
            }
        }

        if (!typedOk) return false

        if (submit) {
            if (!SafetyGate.awaitDelayUnlessPaused(30L)) throw PausedByUserException()
            return withContext(Dispatchers.Main) {
                val ic = currentInputConnection ?: return@withContext false
                submitCurrentEditor(ic)
            }
        }
        return true
    }

    private fun computeStepDelay(baseDelayMs: Long, human: Boolean): Long {
        if (baseDelayMs <= 0L) {
            return if (human) Random.nextLong(20L, 60L) else 0L
        }
        if (!human) return baseDelayMs.coerceIn(0L, 2_000L)
        val low = (baseDelayMs * 0.7).roundToLong().coerceAtLeast(10L)
        val high = (baseDelayMs * 1.4).roundToLong().coerceIn(low, 2_000L)
        return if (high <= low) low else Random.nextLong(low, high + 1L)
    }

    private fun sendPlannedEvents(
        ic: InputConnection,
        events: List<KeyCodeMapper.PlannedKeyEvent>,
        downTime: Long,
    ): Boolean {
        for (ev in events) {
            val eventTime = SystemClock.uptimeMillis()
            val keyEvent = KeyEvent(
                downTime,
                eventTime,
                ev.action,
                ev.keyCode,
                0,
                ev.metaState,
                KeyCharacterMap.VIRTUAL_KEYBOARD,
                0,
                KeyEvent.FLAG_SOFT_KEYBOARD or KeyEvent.FLAG_KEEP_TOUCH_MODE,
            )
            if (!ic.sendKeyEvent(keyEvent)) return false
        }
        return true
    }

    private fun clearCurrentEditor(ic: InputConnection): Boolean {
        var selectedAll = false
        var needsKeyFallback = false
        ic.beginBatchEdit()
        try {
            selectedAll = ic.performContextMenuAction(android.R.id.selectAll)
            if (selectedAll) {
                ic.commitText("", 1)
            }
            val extracted = ic.getExtractedText(ExtractedTextRequest(), 0)
            if (extracted == null && !selectedAll) {
                needsKeyFallback = true
            } else {
                val remaining = extracted?.text
                if (!remaining.isNullOrEmpty()) {
                    ic.setSelection(0, remaining.length)
                    ic.commitText("", 1)
                }
                val after = ic.getExtractedText(ExtractedTextRequest(), 0)?.text
                if (!after.isNullOrEmpty()) {
                    ic.deleteSurroundingText(after.length, after.length)
                    if (!ic.getExtractedText(ExtractedTextRequest(), 0)?.text.isNullOrEmpty()) {
                        needsKeyFallback = true
                    }
                }
            }
        } finally {
            ic.endBatchEdit()
        }
        if (needsKeyFallback) {
            val selectAll = KeyCodeMapper.parseKeyCombo("CTRL+A")
            sendPlannedEvents(ic, KeyCodeMapper.buildKeyEventSequence(selectAll, "press"), SystemClock.uptimeMillis())
            val backspace = KeyCodeMapper.parseKeyCombo("BACKSPACE")
            sendPlannedEvents(ic, KeyCodeMapper.buildKeyEventSequence(backspace, "press"), SystemClock.uptimeMillis())
        }
        return true
    }

    private fun submitCurrentEditor(ic: InputConnection): Boolean {
        val imeOptions = currentInputEditorInfo?.imeOptions ?: 0
        val actionId = imeOptions and EditorInfo.IME_MASK_ACTION
        val noEnter = (imeOptions and EditorInfo.IME_FLAG_NO_ENTER_ACTION) != 0

        if (!noEnter && actionId != EditorInfo.IME_ACTION_NONE && actionId != EditorInfo.IME_ACTION_UNSPECIFIED) {
            if (ic.performEditorAction(actionId)) return true
        }
        if (actionId != EditorInfo.IME_ACTION_SEND && ic.performEditorAction(EditorInfo.IME_ACTION_SEND)) {
            return true
        }
        val enter = KeyCodeMapper.parseKeyCombo("ENTER")
        return sendPlannedEvents(ic, KeyCodeMapper.buildKeyEventSequence(enter, "press"), SystemClock.uptimeMillis())
    }
}
