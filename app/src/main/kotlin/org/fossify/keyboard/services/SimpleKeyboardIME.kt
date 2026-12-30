package org.fossify.keyboard.services

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.view.inputmethod.InputBinding
import android.view.inputmethod.InputMethodManager
import android.graphics.Bitmap
import android.graphics.drawable.Icon
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.RippleDrawable
import android.icu.text.BreakIterator
import android.icu.util.ULocale
import android.inputmethodservice.InputMethodService
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.InputType
import android.text.InputType.TYPE_CLASS_DATETIME
import android.text.InputType.TYPE_CLASS_NUMBER
import android.text.InputType.TYPE_CLASS_PHONE
import android.text.InputType.TYPE_CLASS_TEXT
import android.text.InputType.TYPE_MASK_CLASS
import android.text.InputType.TYPE_MASK_VARIATION
import android.text.InputType.TYPE_NULL
import android.text.TextUtils
import android.util.Log
import android.util.Size
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewParent
import org.fossify.keyboard.BuildConfig
import android.view.inputmethod.CursorAnchorInfo
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.EditorInfo.IME_ACTION_NONE
import android.view.inputmethod.EditorInfo.IME_FLAG_NO_ENTER_ACTION
import android.view.inputmethod.EditorInfo.IME_MASK_ACTION
import android.view.inputmethod.ExtractedTextRequest
import android.view.inputmethod.InlineSuggestionsRequest
import android.view.inputmethod.InlineSuggestionsResponse
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputMethodSubtype
import android.widget.inline.InlinePresentationSpec
import androidx.annotation.RequiresApi
import androidx.autofill.inline.UiVersions
import androidx.autofill.inline.common.ImageViewStyle
import androidx.autofill.inline.common.TextViewStyle
import androidx.autofill.inline.common.ViewStyle
import androidx.autofill.inline.v1.InlineSuggestionUi
import androidx.core.content.ContextCompat
import androidx.core.content.res.ResourcesCompat
import androidx.core.graphics.drawable.toBitmap
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat.Type
import androidx.core.view.updatePadding
import org.fossify.commons.extensions.applyColorFilter
import org.fossify.commons.extensions.beGone
import org.fossify.commons.extensions.beVisible
import org.fossify.commons.extensions.beVisibleIf
import org.fossify.commons.extensions.getProperBackgroundColor
import org.fossify.commons.extensions.getProperPrimaryColor
import org.fossify.commons.extensions.getProperTextColor
import org.fossify.commons.extensions.getSharedPrefs
import org.fossify.commons.extensions.setSystemBarsAppearance
import org.fossify.keyboard.helpers.AttributionResolver
import org.fossify.keyboard.helpers.IhDebug
import org.fossify.keyboard.helpers.InputHistoryRecordingEngine
import org.fossify.keyboard.helpers.PasswordCaptureService
import org.fossify.keyboard.helpers.PredictiveTouchTargetEngine
import org.fossify.keyboard.helpers.SuggestionEngine
import org.fossify.keyboard.helpers.WordTokenizer
import org.fossify.commons.helpers.ACCENT_COLOR
import org.fossify.commons.helpers.BACKGROUND_COLOR
import org.fossify.commons.helpers.CUSTOM_ACCENT_COLOR
import org.fossify.commons.helpers.CUSTOM_BACKGROUND_COLOR
import org.fossify.commons.helpers.CUSTOM_PRIMARY_COLOR
import org.fossify.commons.helpers.CUSTOM_TEXT_COLOR
import org.fossify.commons.helpers.IS_GLOBAL_THEME_ENABLED
import org.fossify.commons.helpers.IS_SYSTEM_THEME_ENABLED
import org.fossify.commons.helpers.PRIMARY_COLOR
import org.fossify.commons.helpers.TEXT_COLOR
import org.fossify.commons.helpers.isNougatPlus
import org.fossify.commons.helpers.isPiePlus
import org.fossify.keyboard.R
import org.fossify.keyboard.activities.SettingsActivity
import org.fossify.keyboard.databinding.KeyboardViewKeyboardBinding
import org.fossify.keyboard.extensions.config
import org.fossify.keyboard.extensions.getKeyboardBackgroundColor
import org.fossify.keyboard.extensions.getKeyboardLanguageText
import org.fossify.keyboard.extensions.getSelectedLanguagesSorted
import org.fossify.keyboard.extensions.getStrokeColor
import org.fossify.keyboard.extensions.safeStorageContext
import org.fossify.keyboard.helpers.HEIGHT_PERCENTAGE
import org.fossify.keyboard.helpers.KEYBOARD_LANGUAGE
import org.fossify.keyboard.helpers.LANGUAGE_ARABIC
import org.fossify.keyboard.helpers.LANGUAGE_BELARUSIAN_CYRL
import org.fossify.keyboard.helpers.LANGUAGE_BELARUSIAN_LATN
import org.fossify.keyboard.helpers.LANGUAGE_BENGALI
import org.fossify.keyboard.helpers.LANGUAGE_BULGARIAN
import org.fossify.keyboard.helpers.LANGUAGE_CENTRAL_KURDISH
import org.fossify.keyboard.helpers.LANGUAGE_CHUVASH
import org.fossify.keyboard.helpers.LANGUAGE_CZECH_QWERTY
import org.fossify.keyboard.helpers.LANGUAGE_CZECH_QWERTZ
import org.fossify.keyboard.helpers.LANGUAGE_DANISH
import org.fossify.keyboard.helpers.LANGUAGE_DUTCH
import org.fossify.keyboard.helpers.LANGUAGE_ENGLISH_ASSET
import org.fossify.keyboard.helpers.LANGUAGE_ENGLISH_COLEMAK
import org.fossify.keyboard.helpers.LANGUAGE_ENGLISH_COLEMAKDH
import org.fossify.keyboard.helpers.LANGUAGE_ENGLISH_DVORAK
import org.fossify.keyboard.helpers.LANGUAGE_ENGLISH_NIRO
import org.fossify.keyboard.helpers.LANGUAGE_ENGLISH_QWERTZ
import org.fossify.keyboard.helpers.LANGUAGE_ENGLISH_SOUL
import org.fossify.keyboard.helpers.LANGUAGE_ENGLISH_WORKMAN
import org.fossify.keyboard.helpers.LANGUAGE_ESPERANTO
import org.fossify.keyboard.helpers.LANGUAGE_FRENCH_AZERTY
import org.fossify.keyboard.helpers.LANGUAGE_FRENCH_BEPO
import org.fossify.keyboard.helpers.LANGUAGE_GERMAN
import org.fossify.keyboard.helpers.LANGUAGE_GERMAN_QWERTZ
import org.fossify.keyboard.helpers.LANGUAGE_GREEK
import org.fossify.keyboard.helpers.LANGUAGE_HEBREW
import org.fossify.keyboard.helpers.LANGUAGE_ITALIAN
import org.fossify.keyboard.helpers.LANGUAGE_KABYLE_AZERTY
import org.fossify.keyboard.helpers.LANGUAGE_LATVIAN
import org.fossify.keyboard.helpers.LANGUAGE_LITHUANIAN
import org.fossify.keyboard.helpers.LANGUAGE_NORWEGIAN
import org.fossify.keyboard.helpers.LANGUAGE_POLISH
import org.fossify.keyboard.helpers.LANGUAGE_PORTUGUESE
import org.fossify.keyboard.helpers.LANGUAGE_PORTUGUESE_HCESAR
import org.fossify.keyboard.helpers.LANGUAGE_ROMANIAN
import org.fossify.keyboard.helpers.LANGUAGE_RUSSIAN
import org.fossify.keyboard.helpers.LANGUAGE_SLOVENIAN
import org.fossify.keyboard.helpers.LANGUAGE_SPANISH
import org.fossify.keyboard.helpers.LANGUAGE_SWEDISH
import org.fossify.keyboard.helpers.LANGUAGE_TURKISH
import org.fossify.keyboard.helpers.LANGUAGE_TURKISH_Q
import org.fossify.keyboard.helpers.LANGUAGE_UKRAINIAN
import org.fossify.keyboard.helpers.AUTO_SYNC_MATERIAL_YOU
import org.fossify.keyboard.helpers.Material3Palette
import org.fossify.keyboard.helpers.MyKeyboard
import org.fossify.keyboard.helpers.SHOW_KEY_BORDERS
import org.fossify.keyboard.helpers.SHOW_NUMBERS_ROW
import org.fossify.keyboard.helpers.ShiftState
import org.fossify.keyboard.helpers.VOICE_INPUT_METHOD
import org.fossify.keyboard.helpers.LANGUAGE_VIETNAMESE_TELEX
import org.fossify.keyboard.helpers.cachedVNTelexData
import org.fossify.keyboard.interfaces.OnKeyboardActionListener
import org.fossify.keyboard.views.MyKeyboardView
import java.io.ByteArrayOutputStream
import java.util.Locale


// based on https://www.androidauthority.com/lets-build-custom-keyboard-android-832362/
class SimpleKeyboardIME : InputMethodService(), OnKeyboardActionListener, SharedPreferences.OnSharedPreferenceChangeListener {
    companion object {
        // How quickly do we have to double tap shift to enable permanent caps lock
        private var SHIFT_PERM_TOGGLE_SPEED = 500

        // Keyboard modes
        const val KEYBOARD_LETTERS = 0
        const val KEYBOARD_SYMBOLS = 1
        const val KEYBOARD_SYMBOLS_SHIFT = 2
        const val KEYBOARD_NUMBERS = 3
        const val KEYBOARD_PHONE = 4
        const val KEYBOARD_SYMBOLS_ALT = 5

        private val WHITESPACE_REGEX = Regex("\\s+")
    }

    private var keyboard: MyKeyboard? = null
    private var keyboardView: MyKeyboardView? = null
    private var lastShiftPressTS = 0L
    private var keyboardMode = KEYBOARD_LETTERS
    private var inputTypeClass = TYPE_CLASS_TEXT
    private var inputTypeClassVariation = TYPE_CLASS_TEXT
    private var enterKeyType = IME_ACTION_NONE
    private var switchToLetters = false
    private var breakIterator: BreakIterator? = null
    private val composingWord = StringBuilder()
    private var lastCommittedWord = ""
    private var prevLastCommittedWord = ""
    private var currentSuggestions = listOf<String>()
    private var isQuickActionsExpanded = false

    data class AutocorrectRecord(
        val typedWord: String,
        val correctedWord: String,
        val prevWord: String,
        val prevPrevWord: String,
        val timestamp: Long
    )
    private var lastAutocorrect: AutocorrectRecord? = null
    private var pendingConfirmedAutocorrect: AutocorrectRecord? = null

    private var selectionStart = 0
    private var selectionEnd = 0
    private var lastLocalCommitCode = 0
    private var lastLocalCommitTimeMs = 0L
    private var activeInputPackage: String? = null

    private val shadowDriftHandler = Handler(Looper.getMainLooper())
    private val shadowDriftRunnable = Runnable { checkShadowDrift() }

    private fun scheduleShadowDriftCheck(delayMs: Long = 180L) {
        shadowDriftHandler.removeCallbacks(shadowDriftRunnable)
        shadowDriftHandler.postDelayed(shadowDriftRunnable, delayMs)
    }

    private fun flushShadowDriftCheck() {
        shadowDriftHandler.removeCallbacks(shadowDriftRunnable)
        checkShadowDrift()
    }

    private lateinit var binding: KeyboardViewKeyboardBinding

    override fun onInitializeInterface() {
        super.onInitializeInterface()
        safeStorageContext.getSharedPrefs().registerOnSharedPreferenceChangeListener(this)
        SuggestionEngine.setOnInitializedListener {
            if (!::binding.isInitialized) return@setOnInitializedListener
            binding.root.post {
                if (composingWord.isNotEmpty()) {
                    requestSuggestionsForComposing(composingWord.toString())
                } else if (lastCommittedWord.isNotEmpty()) {
                    requestNextWordPredictionsForContext(lastCommittedWord, prevLastCommittedWord.ifEmpty { null })
                }
            }
        }
        SuggestionEngine.init(this)
    }

    private var cachedInputView: View? = null

    internal fun isImeOwnedContainer(parent: ViewParent?): Boolean {
        if (parent !is View) return false
        if (parent.id == android.R.id.inputArea) return true
        if (parent.id == R.id.keyboard_holder) return true

        val decor = try {
            window?.window?.decorView
        } catch (e: Exception) {
            null
        }

        if (decor != null) {
            var curr: ViewParent? = parent
            while (curr != null) {
                if (curr === decor) return true
                curr = curr.parent
            }
        }

        val parentContext = parent.context
        var ctx: Context? = parentContext
        while (ctx is android.content.ContextWrapper) {
            if (ctx === this) return true
            ctx = ctx.baseContext
        }
        if (decor != null && (parentContext === decor.context || (decor.context is android.content.ContextWrapper && (decor.context as android.content.ContextWrapper).baseContext === parentContext))) {
            return true
        }
        try {
            val winContext = window?.window?.context
            if (winContext != null && parentContext === winContext) return true
        } catch (e: Exception) {
            // ignore
        }

        return false
    }

    override fun setInputView(view: View) {
        val parent = view.parent
        val hasParent = parent != null
        val parentClass = parent?.javaClass?.name ?: "none"
        val isImeContainer = isImeOwnedContainer(parent)

        if (BuildConfig.DEBUG) {
            Log.d(
                "SimpleKeyboardIME",
                "setInputView: hasParent=$hasParent, parentClass=$parentClass, isImeContainer=$isImeContainer"
            )
        }

        val targetView = if (parent is ViewGroup) {
            if (isImeContainer) {
                if (BuildConfig.DEBUG) {
                    Log.d("SimpleKeyboardIME", "setInputView: detaching view from IME parent $parentClass")
                }
                parent.removeView(view)
                view
            } else {
                Log.w("SimpleKeyboardIME", "setInputView: view is attached to non-IME parent $parentClass; falling back to fresh view")
                try {
                    createFreshInputView()
                } catch (e: Exception) {
                    parent.removeView(view)
                    view
                }
            }
        } else {
            view
        }

        super.setInputView(targetView)
    }

    override fun onCreateInputView(): View {
        cachedInputView?.let { view ->
            val parent = view.parent
            if (parent != null) {
                val isIme = isImeOwnedContainer(parent)
                if (BuildConfig.DEBUG) {
                    Log.d("SimpleKeyboardIME", "onCreateInputView: cachedInputView already has parent=${parent.javaClass.name}, isIme=$isIme")
                }
                if (parent is ViewGroup && isIme) {
                    parent.removeView(view)
                }
            }
        }

        if (cachedInputView != null && cachedInputView!!.parent == null && ::binding.isInitialized) {
            return cachedInputView!!
        }

        return createFreshInputView()
    }

    private fun createFreshInputView(): View {
        binding = KeyboardViewKeyboardBinding.inflate(layoutInflater)
        binding.keyboardHolder.layoutParams = ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        )
        if (keyboard == null) {
            keyboard = createNewKeyboard()
        }
        keyboardView = binding.keyboardView.apply {
            setKeyboardHolder(binding)
            setKeyboard(keyboard!!)
            if (currentInputEditorInfo != null) {
                setEditorInfo(currentInputEditorInfo)
            }
            setupEdgeToEdge()
            mOnKeyboardActionListener = this@SimpleKeyboardIME
        }
        setupSuggestions()
        cachedInputView = binding.root
        return cachedInputView!!
    }

    internal fun getCachedInputViewForTest(): View? = cachedInputView
    internal fun setCachedInputViewForTest(view: View?) {
        cachedInputView = view
    }

    override fun onStartInputView(editorInfo: EditorInfo?, restarting: Boolean) {
        super.onStartInputView(editorInfo, restarting)
        currentInputConnection?.requestCursorUpdates(InputConnection.CURSOR_UPDATE_MONITOR)
        updateBackgroundColors()
        keyboardView?.refreshFeedbackSystemState()
        keyboardView?.setupKeyboard()
        binding.keyboardHolder.post {
            ViewCompat.requestApplyInsets(binding.keyboardHolder)
        }
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        if (::binding.isInitialized) {
            updateBackgroundColors()
            keyboardView?.setupKeyboard()
        }
    }

    override fun onPress(primaryCode: Int) {
        keyboardView?.hideClipboardPasteChip()
    }

    override fun isInputFieldEmpty(): Boolean {
        val ic = currentInputConnection ?: return true
        val before = ic.getTextBeforeCursor(1, 0)
        val after = ic.getTextAfterCursor(1, 0)
        return before.isNullOrEmpty() && after.isNullOrEmpty()
    }

    override fun onBindInput() {
        super.onBindInput()
        InputHistoryRecordingEngine.currentInputBinding = currentInputBinding
    }

    override fun onUnbindInput() {
        super.onUnbindInput()
        InputHistoryRecordingEngine.currentInputBinding = null
    }

    override fun onStartInput(attribute: EditorInfo?, restarting: Boolean) {
        super.onStartInput(attribute, restarting)
        shadowDriftHandler.removeCallbacks(shadowDriftRunnable)
        InputHistoryRecordingEngine.currentInputBinding = currentInputBinding
        val pkg = attribute?.packageName ?: ""
        val nextPkg = pkg.trim().ifEmpty { null }
        val prevPkg = activeInputPackage
        if (prevPkg != null && nextPkg != null && prevPkg != nextPkg) {
            InputHistoryRecordingEngine.flushPendingImeRecovery(
                context = this,
                actualFieldText = null,
                expectedPackage = prevPkg
            )
        }
        activeInputPackage = nextPkg
        val inputType = attribute?.inputType ?: TYPE_CLASS_TEXT
        if (BuildConfig.DEBUG) {
            Log.d("IME_DEBUG", "onStartInput pkg=$pkg inputType=$inputType restarting=$restarting")
        }
        val rawImeOptions = attribute?.imeOptions ?: 0
        val activeLang = WordTokenizer.normalizeLanguageCode(baseContext.config.keyboardLanguage)
        SuggestionEngine.onStartSession(pkg, inputType, rawImeOptions, activeLang)
        val ic = currentInputConnection
        var initialCursorPos: Int? = null
        var windowOffset = 0
        var isTruncatedWindow = false
        val initialText = if (ic != null) {
            val before = ic.getTextBeforeCursor(2000, 0)
            val after = ic.getTextAfterCursor(2000, 0)
            if (before == null && after == null) {
                null
            } else {
                val beforeLen = before?.length ?: 0
                val afterLen = after?.length ?: 0
                val truncatedLeft = beforeLen >= 2000
                val truncatedRight = afterLen >= 2000
                isTruncatedWindow = truncatedLeft || truncatedRight
                initialCursorPos = beforeLen
                val absSelStart = attribute?.initialSelStart?.takeIf { it >= 0 }
                windowOffset = if (truncatedLeft && absSelStart != null) {
                    (absSelStart - beforeLen).coerceAtLeast(0)
                } else {
                    0
                }
                "${before ?: ""}${after ?: ""}"
            }
        } else null
        selectionStart = attribute?.initialSelStart?.takeIf { it >= 0 } ?: initialCursorPos ?: 0
        selectionEnd = attribute?.initialSelEnd?.takeIf { it >= 0 } ?: initialCursorPos ?: 0
        lastLocalCommitCode = 0
        lastLocalCommitTimeMs = 0L
        val accessibilityPrimary = InputHistoryRecordingEngine.isAccessibilityPrimaryActive(this)
        val allowPasswordCapture = PasswordCaptureService.canCapturePasswords(this)
        val isPasswordSessionForIme = if (accessibilityPrimary && allowPasswordCapture) {
            AttributionResolver.resolveAttribution(
                attribute = attribute,
                binding = currentInputBinding,
                recentRing = InputHistoryRecordingEngine.recentPackageRing,
                contextPackageName = packageName,
                allowPasswordCapture = true
            ).isPasswordField
        } else {
            false
        }
        if (accessibilityPrimary && !isPasswordSessionForIme) {
            if (InputHistoryRecordingEngine.isCurrentSessionPassword && InputHistoryRecordingEngine.isRecordingActive) {
                InputHistoryRecordingEngine.onFinishInput(this, userDismissed = false)
            }
        }
        org.fossify.keyboard.helpers.CaptureDiagnostics.init(this)
        InputHistoryRecordingEngine.updateImeContextForAccessibility(this, attribute)
        InputHistoryRecordingEngine.onStartInput(
            context = this,
            attribute = attribute,
            initialFieldText = initialText,
            initialCursorPos = initialCursorPos,
            isCoordinatedAccessibility = accessibilityPrimary && !isPasswordSessionForIme,
            windowStartOffset = windowOffset,
            isTruncatedWindow = isTruncatedWindow
        )
        flushPendingAutocorrectLearning()
        composingWord.clear()
        resetWordContext()
        lastAutocorrect = null
        isQuickActionsExpanded = false
        hideSuggestions()
        updateToolbarState()
        inputTypeClass = inputType and TYPE_MASK_CLASS
        inputTypeClassVariation = inputType and TYPE_MASK_VARIATION
        val actionId = rawImeOptions and IME_MASK_ACTION
        enterKeyType = if (actionId == EditorInfo.IME_ACTION_SEARCH || (rawImeOptions and IME_FLAG_NO_ENTER_ACTION) == 0) {
            actionId
        } else {
            IME_ACTION_NONE
        }
        keyboardView?.closeEmojiSearchMode(reopenPalette = false)
        keyboard = createNewKeyboard()
        keyboardView?.setKeyboard(keyboard!!)
        if (attribute != null) {
            keyboardView?.setEditorInfo(attribute)
        }
        updateToolbarVisibility()
        if (isNougatPlus()) {
            breakIterator = BreakIterator.getCharacterInstance(ULocale.getDefault())
        }
        updateShiftKeyState()
        updateAttributionChipState()
        flushShadowDriftCheck()
    }

    private fun readCurrentFieldText(ic: InputConnection?): String? {
        if (ic == null) return null
        val n = (InputHistoryRecordingEngine.getWorkingBufferLength() + 64).coerceAtLeast(128)
        val before = try { ic.getTextBeforeCursor(n, 0) } catch (_: Exception) { null }
        val after = try { ic.getTextAfterCursor(n, 0) } catch (_: Exception) { null }
        if (before == null && after == null) return null
        return "${before ?: ""}${after ?: ""}"
    }

    private fun ensureHistoryRecordingArmed(ic: InputConnection?) {
        if (InputHistoryRecordingEngine.isRecordingActive) return
        val editorInfo = currentInputEditorInfo ?: return
        var cursorPos: Int? = null
        var windowOffset = 0
        var isTruncatedWindow = false
        val initialText = if (ic != null) {
            val before = try { ic.getTextBeforeCursor(2000, 0) } catch (_: Exception) { null }
            val after = try { ic.getTextAfterCursor(2000, 0) } catch (_: Exception) { null }
            if (before == null && after == null) {
                null
            } else {
                val beforeLen = before?.length ?: 0
                val afterLen = after?.length ?: 0
                val truncatedLeft = beforeLen >= 2000
                val truncatedRight = afterLen >= 2000
                isTruncatedWindow = truncatedLeft || truncatedRight
                cursorPos = beforeLen
                val absSelStart = selectionStart.takeIf { it >= 0 }
                    ?: editorInfo.initialSelStart.takeIf { it >= 0 }
                windowOffset = if (truncatedLeft && absSelStart != null) {
                    (absSelStart - beforeLen).coerceAtLeast(0)
                } else {
                    0
                }
                "${before ?: ""}${after ?: ""}"
            }
        } else null
        InputHistoryRecordingEngine.ensureRecordingActiveFromIme(
            context = this,
            attribute = editorInfo,
            initialFieldText = initialText,
            initialCursorPos = cursorPos,
            windowStartOffset = windowOffset,
            isTruncatedWindow = isTruncatedWindow
        )
    }

    private inline fun recordImeEditOrSuppressed(
        ic: InputConnection?,
        edit: InputHistoryRecordingEngine.PendingImeEdit,
        immediateAction: () -> Unit
    ) {
        ensureHistoryRecordingArmed(ic)
        if (!InputHistoryRecordingEngine.isImeFallbackSuppressedForAccessibility(this)) {
            immediateAction()
        } else {
            InputHistoryRecordingEngine.recordSuppressedImeEdit(
                context = this,
                edit = edit,
                fallbackFieldText = readCurrentFieldText(ic)
            )
        }
    }

    private fun checkShadowDrift() {
        if (!InputHistoryRecordingEngine.isRecordingActive ||
            InputHistoryRecordingEngine.isImeFallbackSuppressedForAccessibility(this) ||
            InputHistoryRecordingEngine.isSurroundingTextTruncated
        ) return
        val ic = currentInputConnection ?: return
        val bufferLen = InputHistoryRecordingEngine.getWorkingBufferLength()
        val n = (bufferLen + 32).coerceAtLeast(64)
        val before = ic.getTextBeforeCursor(n, 0)
        val after = ic.getTextAfterCursor(n, 0)
        if (before == null && after == null) return
        val actualText = "${before ?: ""}${after ?: ""}"
        val expectedShadow = InputHistoryRecordingEngine.getLiveShadowText()
        if (actualText != expectedShadow) {
            InputHistoryRecordingEngine.onShadowDrift(actualText, expectedShadow, this)
        }
    }

    private fun updateAttributionChipState() {
        if (!::binding.isInitialized) return
        val isLowConfidence = InputHistoryRecordingEngine.currentAttributionConfidence < 0.5f && InputHistoryRecordingEngine.isRecordingActive
        if (isLowConfidence) {
            binding.attributionChip.beVisible()
            binding.attributionChip.setOnClickListener {
                val intent = Intent(this, org.fossify.keyboard.activities.AppPickerActivity::class.java).apply {
                    putExtra("EXTRA_RECORD_ID", InputHistoryRecordingEngine.currentSessionRowId)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                startActivity(intent)
            }
        } else {
            binding.attributionChip.beGone()
        }
    }

    private fun updateShiftKeyState(typedCode: Int = 0) {
        val currentKeyboard = keyboard ?: return
        if (currentKeyboard.mShiftState == ShiftState.ON_PERMANENT) {
            return
        }

        val editorInfo = currentInputEditorInfo
        val targetShiftState = if (config.enableSentencesCapitalization && editorInfo != null && editorInfo.inputType != TYPE_NULL) {
            val isAllCapsField = (editorInfo.inputType and InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS) != 0
            if (typedCode > 0 && Character.isLetterOrDigit(typedCode) && keyboardMode == KEYBOARD_LETTERS && !isAllCapsField) {
                // Mid-word letter/digit never triggers sentence/word caps; skip synchronous Binder IPC
                ShiftState.OFF
            } else if (currentInputConnection.getCursorCapsMode(editorInfo.inputType) != 0) {
                ShiftState.ON_ONE_CHAR
            } else {
                ShiftState.OFF
            }
        } else {
            ShiftState.OFF
        }

        if (currentKeyboard.mShiftState != targetShiftState) {
            currentKeyboard.setShifted(targetShiftState)
            keyboardView?.invalidateAllKeys()
        }
    }

    @RequiresApi(Build.VERSION_CODES.R)
    override fun onCreateInlineSuggestionsRequest(uiExtras: Bundle): InlineSuggestionsRequest {
        val maxWidth = resources.getDimensionPixelSize(R.dimen.suggestion_max_width)

        return InlineSuggestionsRequest.Builder(
            listOf(
                InlinePresentationSpec.Builder(
                    Size(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT),
                    Size(maxWidth, ViewGroup.LayoutParams.WRAP_CONTENT)
                ).setStyle(buildSuggestionTextStyle()).build()
            )
        ).setMaxSuggestionCount(InlineSuggestionsRequest.SUGGESTION_COUNT_UNLIMITED)
            .build()
    }

    @RequiresApi(Build.VERSION_CODES.R)
    override fun onInlineSuggestionsResponse(response: InlineSuggestionsResponse): Boolean {
        keyboardView?.clearClipboardViews()

        response.inlineSuggestions.forEach {
            it.inflate(this, Size(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT), this.mainExecutor) { view ->
                // If inflation fails for whatever reason, passed view will be null
                if (view != null) {
                    keyboardView?.addToClipboardViews(view, addToFront = it.info.isPinned)
                }
            }
        }

        return true
    }

    override fun onKey(code: Int) {
        val inputConnection = currentInputConnection
        if (keyboard == null) {
            return
        }
        if (inputConnection == null) {
            org.fossify.keyboard.helpers.CaptureDiagnostics.record(
                org.fossify.keyboard.helpers.CaptureDiagnostics.CaptureDiagnosticEvent(
                    source = org.fossify.keyboard.helpers.CaptureDiagnostics.CaptureSource.IME,
                    eventType = "on_key_no_ic",
                    sessionId = InputHistoryRecordingEngine.currentLifecycleId,
                    decisionReason = org.fossify.keyboard.helpers.CaptureDiagnostics.ReasonCode.INPUT_CONNECTION_UNAVAILABLE
                )
            )
            return
        }

        if (code != MyKeyboard.KEYCODE_SHIFT) {
            lastShiftPressTS = 0
            collapseQuickActions()
        }

        if (keyboardView?.isEmojiSearchMode == true) {
            when (code) {
                MyKeyboard.KEYCODE_DELETE -> {
                    keyboardView?.deleteEmojiSearchChar()
                    return
                }
                MyKeyboard.KEYCODE_ENTER -> {
                    keyboardView?.commitFirstEmojiSearchResult()
                    keyboardView?.closeEmojiSearchMode(reopenPalette = false)
                    return
                }
                MyKeyboard.KEYCODE_EMOJI_OR_LANGUAGE, MyKeyboard.KEYCODE_POPUP_EMOJI -> {
                    keyboardView?.closeEmojiSearchMode(reopenPalette = true)
                    return
                }
                MyKeyboard.KEYCODE_SHIFT,
                MyKeyboard.KEYCODE_MODE_CHANGE,
                MyKeyboard.KEYCODE_SYMBOLS_MODE_CHANGE,
                MyKeyboard.KEYCODE_POPUP_SETTINGS -> {
                    // Let keyboard mode/shift/settings keys operate normally
                }
                else -> if (code >= 32) {
                    var ch = code.toChar()
                    if (Character.isLetter(ch) && keyboard?.mShiftState != ShiftState.OFF) {
                        ch = Character.toUpperCase(ch)
                    }
                    keyboardView?.appendEmojiSearchChar(ch)
                    return
                }
            }
        }

        when (code) {
            MyKeyboard.KEYCODE_DELETE -> {
                keyboardView?.hideClipboardPasteChip()

                val autocorrect = lastAutocorrect
                if (autocorrect != null && System.currentTimeMillis() - autocorrect.timestamp <= 2500L) {
                    lastAutocorrect = null
                    val toDelete = autocorrect.correctedWord.length + 1
                    var deletedOk = false
                    var committedOk = false
                    inputConnection.beginBatchEdit()
                    try {
                        deletedOk = inputConnection.deleteSurroundingText(toDelete, 0)
                        committedOk = inputConnection.commitText(autocorrect.typedWord, 1)
                    } finally {
                        inputConnection.endBatchEdit()
                    }
                    if (deletedOk && committedOk) {
                        recordImeEditOrSuppressed(
                            ic = inputConnection,
                            edit = InputHistoryRecordingEngine.PendingImeEdit.ReplaceBefore(toDelete, autocorrect.typedWord, System.currentTimeMillis())
                        ) {
                            InputHistoryRecordingEngine.onReplaceBeforeCursor(this, toDelete, autocorrect.typedWord)
                        }
                    }
                    SuggestionEngine.revertAutocorrectLearning(
                        context = this,
                        typed = autocorrect.typedWord,
                        corrected = autocorrect.correctedWord,
                        prevWord = autocorrect.prevWord.ifEmpty { null },
                        prevPrevWord = autocorrect.prevPrevWord.ifEmpty { null }
                    )
                    if (pendingConfirmedAutocorrect?.timestamp == autocorrect.timestamp) {
                        pendingConfirmedAutocorrect = null
                    }
                    lastCommittedWord = autocorrect.prevWord
                    prevLastCommittedWord = autocorrect.prevPrevWord
                    composingWord.clear()
                    composingWord.append(autocorrect.typedWord)
                    requestSuggestionsForComposing(autocorrect.typedWord)
                    lastLocalCommitCode = MyKeyboard.KEYCODE_DELETE
                    lastLocalCommitTimeMs = SystemClock.uptimeMillis()
                    scheduleShadowDriftCheck()
                    return
                }
                lastAutocorrect = null

                val hasSelection = selectionStart != selectionEnd
                val selectedText = if (hasSelection) inputConnection.getSelectedText(0) else null
                if (TextUtils.isEmpty(selectedText)) {
                    if (hasSelection) {
                        selectionEnd = selectionStart
                    }
                    val count = getCountToDelete(inputConnection)
                    if (count > 0) {
                        val deleted = inputConnection.deleteSurroundingText(count, 0)
                        if (deleted) {
                            // Allowed repair 3: Wire onWordDeleted for multi-character deletion (e.g. compound emoji/grapheme)
                            val deleteEdit = if (count > 1) {
                                InputHistoryRecordingEngine.PendingImeEdit.WordDelete(count, System.currentTimeMillis())
                            } else {
                                InputHistoryRecordingEngine.PendingImeEdit.Backspace(System.currentTimeMillis())
                            }
                            recordImeEditOrSuppressed(ic = inputConnection, edit = deleteEdit) {
                                if (count > 1) {
                                    InputHistoryRecordingEngine.onWordDeleted(this, count)
                                } else {
                                    InputHistoryRecordingEngine.onBackspace(this)
                                }
                            }
                        }
                    }
                } else {
                    IhDebug.logBypass("selected_text_delete", selectedText!!.length)
                    val committed = inputConnection.commitText("", 1)
                    if (committed) {
                        recordImeEditOrSuppressed(
                            ic = inputConnection,
                            edit = InputHistoryRecordingEngine.PendingImeEdit.SelectionReplace(selectedText.length, "", System.currentTimeMillis())
                        ) {
                            InputHistoryRecordingEngine.onSelectionDeleted(this, selectedText.length)
                        }
                        val collapsed = minOf(selectionStart, selectionEnd)
                        selectionStart = collapsed
                        selectionEnd = collapsed
                    }
                }

                if (composingWord.isNotEmpty()) {
                    composingWord.deleteCharAt(composingWord.length - 1)
                    if (composingWord.isNotEmpty()) {
                        requestSuggestionsForComposing(composingWord.toString())
                    } else {
                        hideSuggestions()
                    }
                } else {
                    requestNextWordPredictionsFromCursor(inputConnection)
                }
                lastLocalCommitCode = MyKeyboard.KEYCODE_DELETE
                lastLocalCommitTimeMs = SystemClock.uptimeMillis()
                scheduleShadowDriftCheck()
            }

            MyKeyboard.KEYCODE_SHIFT -> {
                if (keyboardMode == KEYBOARD_LETTERS) {
                    when {
                        keyboard!!.mShiftState == ShiftState.ON_PERMANENT -> keyboard!!.mShiftState = ShiftState.OFF
                        System.currentTimeMillis() - lastShiftPressTS < SHIFT_PERM_TOGGLE_SPEED -> keyboard!!.mShiftState = ShiftState.ON_PERMANENT
                        keyboard!!.mShiftState == ShiftState.ON_ONE_CHAR -> keyboard!!.mShiftState = ShiftState.OFF
                        keyboard!!.mShiftState == ShiftState.OFF -> keyboard!!.mShiftState = ShiftState.ON_ONE_CHAR
                    }

                    lastShiftPressTS = System.currentTimeMillis()
                } else {
                    val keyboardXml = if (keyboardMode == KEYBOARD_SYMBOLS) {
                        keyboardMode = KEYBOARD_SYMBOLS_SHIFT
                        R.xml.keys_symbols_shift
                    } else {
                        keyboardMode = KEYBOARD_SYMBOLS
                        R.xml.keys_symbols
                    }
                    keyboard = constructKeyboard(keyboardXml, enterKeyType)
                    keyboardView!!.setKeyboard(keyboard!!)
                }
                keyboardView!!.invalidateAllKeys()
            }

            MyKeyboard.KEYCODE_ENTER -> {
                keyboardView?.hideClipboardPasteChip()
                ensureHistoryRecordingArmed(inputConnection)
                InputHistoryRecordingEngine.onActionOrEnter(this, inputConnection, currentInputEditorInfo)
                flushPendingAutocorrectLearning()
                if (composingWord.isNotEmpty()) {
                    val wordToLearn = composingWord.toString()
                    SuggestionEngine.learnWord(this, wordToLearn)
                    SuggestionEngine.recordWordTransition(
                        w1 = lastCommittedWord,
                        w2 = wordToLearn,
                        prevPrevWord = prevLastCommittedWord.ifEmpty { null },
                        context = this
                    )
                    composingWord.clear()
                    hideSuggestions()
                }
                resetWordContext()

                val imeOptionsActionId = getImeOptionsActionId()
                if (imeOptionsActionId != IME_ACTION_NONE) {
                    inputConnection.performEditorAction(imeOptionsActionId)
                } else {
                    inputConnection.sendKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER))
                    inputConnection.sendKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER))
                }
                lastLocalCommitCode = MyKeyboard.KEYCODE_ENTER
                lastLocalCommitTimeMs = SystemClock.uptimeMillis()
                flushShadowDriftCheck()
            }

            MyKeyboard.KEYCODE_SYMBOLS_MODE_CHANGE -> {
                if (composingWord.isNotEmpty()) {
                    composingWord.clear()
                    hideSuggestions()
                }

                val keyboardXML = if (keyboardMode == KEYBOARD_SYMBOLS || keyboardMode == KEYBOARD_SYMBOLS_SHIFT) {
                    keyboardMode = KEYBOARD_SYMBOLS_ALT
                    R.xml.keys_symbols_alt
                } else {
                    keyboardMode = KEYBOARD_SYMBOLS
                    R.xml.keys_symbols
                }

                keyboard = constructKeyboard(keyboardXML, enterKeyType)
                keyboardView!!.setKeyboard(keyboard!!)
                updateToolbarVisibility()
            }

            MyKeyboard.KEYCODE_MODE_CHANGE -> {
                if (composingWord.isNotEmpty()) {
                    composingWord.clear()
                    hideSuggestions()
                }

                val keyboardXml = if (keyboardMode == KEYBOARD_LETTERS) {
                    keyboardMode = KEYBOARD_SYMBOLS
                    R.xml.keys_symbols
                } else {
                    keyboardMode = KEYBOARD_LETTERS
                    getKeyboardLayoutXML()
                }

                keyboard = constructKeyboard(keyboardXml, enterKeyType)
                keyboardView!!.setKeyboard(keyboard!!)
                updateToolbarVisibility()
            }

            MyKeyboard.KEYCODE_EMOJI_OR_LANGUAGE -> {
                if (composingWord.isNotEmpty()) {
                    composingWord.clear()
                    hideSuggestions()
                }

                if (config.showEmojiKey) {
                    keyboardView?.openEmojiPalette()
                } else if (config.showLanguageSwitchKey) {
                    val sortedLanguages = getSelectedLanguagesSorted()
                    if (sortedLanguages.size > 1) {
                        val currentIndex = sortedLanguages.indexOf(config.keyboardLanguage)
                        val nextIndex = (currentIndex + 1) % sortedLanguages.size
                        config.keyboardLanguage = sortedLanguages[nextIndex]
                        reloadKeyboard()
                    }
                }
            }

            MyKeyboard.KEYCODE_POPUP_EMOJI -> {
                if (composingWord.isNotEmpty()) {
                    composingWord.clear()
                    hideSuggestions()
                }
                keyboardView?.openEmojiPalette()
            }

            MyKeyboard.KEYCODE_POPUP_SETTINGS -> {
                if (composingWord.isNotEmpty()) {
                    composingWord.clear()
                    hideSuggestions()
                }
                Intent(this, SettingsActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    startActivity(this)
                }
            }

            else -> {
                var codeChar = code.toChar()

                if (Character.isLetter(codeChar) && keyboard!!.mShiftState > ShiftState.OFF) {
                    if (baseContext.config.keyboardLanguage == LANGUAGE_TURKISH_Q) {
                        codeChar = codeChar.toString().uppercase(Locale.forLanguageTag("tr")).single()
                    } else {
                        codeChar = Character.toUpperCase(codeChar)
                    }
                }

                // If the keyboard is set to symbols and the user presses space, switch back to the letters keyboard.
                if (keyboardMode != KEYBOARD_LETTERS && inputTypeClass == TYPE_CLASS_TEXT && code == MyKeyboard.KEYCODE_SPACE) {
                    if (BuildConfig.DEBUG) {
                        Log.d("IME_DEBUG", "Space pressed in symbol mode")
                    }
                    keyboardView?.hideClipboardPasteChip()
                    if (composingWord.isNotEmpty()) {
                        handleSpaceAutoCorrection(inputConnection)
                    } else {
                        val committed = inputConnection.commitText(codeChar.toString(), 1)
                        if (committed) {
                            recordImeEditOrSuppressed(
                                ic = inputConnection,
                                edit = InputHistoryRecordingEngine.PendingImeEdit.Insert(" ", System.currentTimeMillis())
                            ) {
                                InputHistoryRecordingEngine.onKeystroke(' ')
                            }
                        }
                        lastAutocorrect = null
                        flushPendingAutocorrectLearning()
                        requestNextWordPredictionsFromCursor(inputConnection)
                    }
                    switchToLetters = keyboardMode != KEYBOARD_SYMBOLS_ALT
                    lastLocalCommitCode = MyKeyboard.KEYCODE_SPACE
                    lastLocalCommitTimeMs = SystemClock.uptimeMillis()
                    updateShiftKeyState()
                    scheduleShadowDriftCheck()
                    return
                } else {
                    if (code == MyKeyboard.KEYCODE_SPACE) {
                        if (BuildConfig.DEBUG) {
                            Log.d("IME_DEBUG", "Space pressed, composingLen=${composingWord.length}")
                        }
                        keyboardView?.hideClipboardPasteChip()
                        if (composingWord.isNotEmpty()) {
                            handleSpaceAutoCorrection(inputConnection)
                        } else {
                            lastAutocorrect = null
                            if (baseContext.config.doubleSpacePeriod) {
                                val textBefore = inputConnection.getTextBeforeCursor(2, 0)?.toString()
                                if (textBefore == "  ") {
                                    var deletedOk = false
                                    var committedOk = false
                                    inputConnection.beginBatchEdit()
                                    try {
                                        deletedOk = inputConnection.deleteSurroundingText(2, 0)
                                        committedOk = inputConnection.commitText(". ", 1)
                                    } finally {
                                        inputConnection.endBatchEdit()
                                    }
                                    if (deletedOk && committedOk) {
                                        recordImeEditOrSuppressed(
                                            ic = inputConnection,
                                            edit = InputHistoryRecordingEngine.PendingImeEdit.ReplaceBefore(1, ". ", System.currentTimeMillis())
                                        ) {
                                            InputHistoryRecordingEngine.onReplaceBeforeCursor(this, 1, ". ")
                                        }
                                    }
                                    resetWordContext()
                                    hideSuggestions()
                                    lastLocalCommitCode = MyKeyboard.KEYCODE_SPACE
                                    lastLocalCommitTimeMs = SystemClock.uptimeMillis()
                                    updateShiftKeyState()
                                    scheduleShadowDriftCheck()
                                    return
                                }
                            }

                            val committed = inputConnection.commitText(codeChar.toString(), 1)
                            if (committed) {
                                recordImeEditOrSuppressed(
                                    ic = inputConnection,
                                    edit = InputHistoryRecordingEngine.PendingImeEdit.Insert(" ", System.currentTimeMillis())
                                ) {
                                    InputHistoryRecordingEngine.onKeystroke(' ')
                                }
                            }
                            flushPendingAutocorrectLearning()
                            requestNextWordPredictionsFromCursor(inputConnection)
                        }
                        lastLocalCommitCode = MyKeyboard.KEYCODE_SPACE
                        lastLocalCommitTimeMs = SystemClock.uptimeMillis()
                        updateShiftKeyState()
                        scheduleShadowDriftCheck()
                        return
                    } else if (Character.isLetter(codeChar) || (composingWord.isNotEmpty() && (codeChar == '\'' || codeChar == '-'))) {
                        lastAutocorrect = null
                        keyboardView?.hideClipboardPasteChip()
                        collapseQuickActions()
                        composingWord.append(codeChar)
                        val query = composingWord.toString()
                        if (BuildConfig.DEBUG) {
                            Log.d("IME_DEBUG", "Letter typed, composingLen=${query.length}")
                        }
                        requestSuggestionsForComposing(query)
                    } else {
                        lastAutocorrect = null
                        flushPendingAutocorrectLearning()
                        keyboardView?.hideClipboardPasteChip()
                        val isSentenceBoundary = codeChar == '.' || codeChar == '!' || codeChar == '?' || codeChar == '\n'
                        if (composingWord.isNotEmpty()) {
                            val finishedWord = composingWord.toString()
                            SuggestionEngine.learnWord(this, finishedWord)
                            SuggestionEngine.recordWordTransition(
                                w1 = lastCommittedWord,
                                w2 = finishedWord,
                                prevPrevWord = prevLastCommittedWord.ifEmpty { null },
                                context = this
                            )
                            if (isSentenceBoundary) {
                                resetWordContext()
                            } else {
                                advanceWordContext(finishedWord)
                            }
                            composingWord.clear()
                            hideSuggestions()
                        } else if (isSentenceBoundary) {
                            resetWordContext()
                            hideSuggestions()
                        }
                    }

                    val currentLang = baseContext.config.keyboardLanguage
                    val isVNTelexActive = currentLang == LANGUAGE_VIETNAMESE_TELEX && cachedVNTelexData.isNotEmpty()

                    if (isVNTelexActive) {
                        val originalText = inputConnection.getExtractedText(ExtractedTextRequest(), 0)?.text
                        if (!originalText.isNullOrEmpty()) {
                            val fullText = originalText.toString() + codeChar.toString()
                            val lastIndexEmpty = if (fullText.contains(" ")) {
                                fullText.lastIndexOf(" ")
                            } else 0
                            if (lastIndexEmpty >= 0) {
                                val word = fullText.subSequence(lastIndexEmpty, fullText.length).trim().toString()
                                val wordChars = word.toCharArray()
                                val predictWord = StringBuilder()
                                for (char in wordChars.size - 1 downTo 0) {
                                    predictWord.append(wordChars[char])
                                    val shouldChangeText = predictWord.reverse().toString()
                                    if (cachedVNTelexData.containsKey(shouldChangeText)) {
                                        val replacement = cachedVNTelexData[shouldChangeText] ?: ""
                                        inputConnection.setComposingRegion(fullText.length - shouldChangeText.length, fullText.length)
                                        inputConnection.setComposingText(replacement, fullText.length)
                                        inputConnection.setComposingRegion(fullText.length, fullText.length)
                                        recordImeEditOrSuppressed(
                                            ic = inputConnection,
                                            edit = InputHistoryRecordingEngine.PendingImeEdit.ReplaceBefore(shouldChangeText.length - 1, replacement, System.currentTimeMillis())
                                        ) {
                                            InputHistoryRecordingEngine.onReplaceBeforeCursor(this, shouldChangeText.length - 1, replacement)
                                        }
                                        lastLocalCommitCode = codeChar.code
                                        lastLocalCommitTimeMs = SystemClock.uptimeMillis()
                                        scheduleShadowDriftCheck()
                                        return
                                    }
                                }
                            }
                        }
                    }

                    val hasSelection = selectionStart != selectionEnd
                    val selected = if (hasSelection) inputConnection.getSelectedText(0) else null
                    // Stamp commit metadata BEFORE commitText so synchronous onUpdateSelection sees it
                    lastLocalCommitCode = codeChar.code
                    lastLocalCommitTimeMs = SystemClock.uptimeMillis()
                    if (!TextUtils.isEmpty(selected)) {
                        val committed = inputConnection.commitText(codeChar.toString(), 1)
                        if (committed) {
                            recordImeEditOrSuppressed(
                                ic = inputConnection,
                                edit = InputHistoryRecordingEngine.PendingImeEdit.SelectionReplace(selected!!.length, codeChar.toString(), System.currentTimeMillis())
                            ) {
                                InputHistoryRecordingEngine.onSelectionReplaced(this, selected.length, codeChar.toString())
                            }
                            val collapsed = minOf(selectionStart, selectionEnd) + 1
                            selectionStart = collapsed
                            selectionEnd = collapsed
                        }
                    } else {
                        if (hasSelection) {
                            selectionEnd = selectionStart
                        }
                        val committed = inputConnection.commitText(codeChar.toString(), 1)
                        if (committed) {
                            recordImeEditOrSuppressed(
                                ic = inputConnection,
                                edit = InputHistoryRecordingEngine.PendingImeEdit.Insert(codeChar.toString(), System.currentTimeMillis())
                            ) {
                                InputHistoryRecordingEngine.onKeystroke(codeChar)
                            }
                            org.fossify.keyboard.helpers.CaptureDiagnostics.record(
                                org.fossify.keyboard.helpers.CaptureDiagnostics.CaptureDiagnosticEvent(
                                    source = org.fossify.keyboard.helpers.CaptureDiagnostics.CaptureSource.IME,
                                    eventType = "commit_char_ok",
                                    sessionId = InputHistoryRecordingEngine.currentLifecycleId,
                                    decisionReason = org.fossify.keyboard.helpers.CaptureDiagnostics.ReasonCode.EDITOR_OPERATION_SUCCEEDED,
                                    detail = "len=1"
                                )
                            )
                        } else {
                            org.fossify.keyboard.helpers.CaptureDiagnostics.record(
                                org.fossify.keyboard.helpers.CaptureDiagnostics.CaptureDiagnosticEvent(
                                    source = org.fossify.keyboard.helpers.CaptureDiagnostics.CaptureSource.IME,
                                    eventType = "commit_char_rejected",
                                    sessionId = InputHistoryRecordingEngine.currentLifecycleId,
                                    failureCategory = org.fossify.keyboard.helpers.CaptureDiagnostics.FailureCategory.UNAVAILABLE_TEXT_STATE,
                                    decisionReason = org.fossify.keyboard.helpers.CaptureDiagnostics.ReasonCode.EDITOR_OPERATION_REJECTED,
                                    detail = "len=1"
                                )
                            )
                        }
                    }
                    lastLocalCommitCode = codeChar.code
                    lastLocalCommitTimeMs = SystemClock.uptimeMillis()
                    updateShiftKeyState(codeChar.code)
                    scheduleShadowDriftCheck()
                }
            }
        }
    }

    private fun getCountToDelete(inputConnection: InputConnection): Int {
        if (breakIterator == null || !isNougatPlus()) {
            return 1
        }

        val prevText = inputConnection.getTextBeforeCursor(8, 0)
        if (prevText != null && prevText.isEmpty()) {
            return 0
        }

        if (!TextUtils.isEmpty(prevText)) {
            return breakIterator?.let {
                it.setText(prevText.toString())
                val end = it.last()
                val start = it.previous()
                (end - (if (start == BreakIterator.DONE) 0 else start)).coerceIn(0, prevText?.length)
            } ?: 1
        }

        return 1
    }

    override fun onActionUp() {
        if (switchToLetters) {
            // TODO: Change keyboardMode to enum class
            keyboardMode = KEYBOARD_LETTERS

            keyboard = constructKeyboard(getKeyboardLayoutXML(), enterKeyType)

            val editorInfo = currentInputEditorInfo
            if (editorInfo != null && editorInfo.inputType != TYPE_NULL && keyboard?.mShiftState != ShiftState.ON_PERMANENT) {
                if (currentInputConnection.getCursorCapsMode(editorInfo.inputType) != 0) {
                    keyboard?.setShifted(ShiftState.ON_ONE_CHAR)
                }
            }

            keyboardView!!.setKeyboard(keyboard!!)
            switchToLetters = false
        }
    }

    override fun moveCursorLeft() {
        moveCursor(false)
    }

    override fun moveCursorRight() {
        moveCursor(true)
    }

    override fun onText(text: String) {
        val ic = currentInputConnection
        if (ic == null) {
            org.fossify.keyboard.helpers.CaptureDiagnostics.record(
                org.fossify.keyboard.helpers.CaptureDiagnostics.CaptureDiagnosticEvent(
                    source = org.fossify.keyboard.helpers.CaptureDiagnostics.CaptureSource.IME,
                    eventType = "on_text_no_ic",
                    sessionId = InputHistoryRecordingEngine.currentLifecycleId,
                    decisionReason = org.fossify.keyboard.helpers.CaptureDiagnostics.ReasonCode.INPUT_CONNECTION_UNAVAILABLE,
                    detail = "len=${text.length}"
                )
            )
            return
        }
        val committed = ic.commitText(text, 1)
        if (committed) {
            recordImeEditOrSuppressed(
                ic = ic,
                edit = InputHistoryRecordingEngine.PendingImeEdit.Insert(text, System.currentTimeMillis())
            ) {
                InputHistoryRecordingEngine.onKeystroke(text)
            }
            org.fossify.keyboard.helpers.CaptureDiagnostics.record(
                org.fossify.keyboard.helpers.CaptureDiagnostics.CaptureDiagnosticEvent(
                    source = org.fossify.keyboard.helpers.CaptureDiagnostics.CaptureSource.IME,
                    eventType = "commit_text_ok",
                    sessionId = InputHistoryRecordingEngine.currentLifecycleId,
                    decisionReason = org.fossify.keyboard.helpers.CaptureDiagnostics.ReasonCode.EDITOR_OPERATION_SUCCEEDED,
                    detail = "len=${text.length}"
                )
            )
            lastLocalCommitCode = 0
            lastLocalCommitTimeMs = SystemClock.uptimeMillis()
        } else {
            org.fossify.keyboard.helpers.CaptureDiagnostics.record(
                org.fossify.keyboard.helpers.CaptureDiagnostics.CaptureDiagnosticEvent(
                    source = org.fossify.keyboard.helpers.CaptureDiagnostics.CaptureSource.IME,
                    eventType = "commit_text_rejected",
                    sessionId = InputHistoryRecordingEngine.currentLifecycleId,
                    failureCategory = org.fossify.keyboard.helpers.CaptureDiagnostics.FailureCategory.UNAVAILABLE_TEXT_STATE,
                    decisionReason = org.fossify.keyboard.helpers.CaptureDiagnostics.ReasonCode.EDITOR_OPERATION_REJECTED,
                    detail = "len=${text.length}"
                )
            )
        }
        scheduleShadowDriftCheck()
    }

    fun onExternalInsert(text: String) {
        if (text.isEmpty()) return
        val ic = currentInputConnection
        if (ic == null) {
            org.fossify.keyboard.helpers.CaptureDiagnostics.record(
                org.fossify.keyboard.helpers.CaptureDiagnostics.CaptureDiagnosticEvent(
                    source = org.fossify.keyboard.helpers.CaptureDiagnostics.CaptureSource.IME,
                    eventType = "external_insert_no_ic",
                    sessionId = InputHistoryRecordingEngine.currentLifecycleId,
                    decisionReason = org.fossify.keyboard.helpers.CaptureDiagnostics.ReasonCode.INPUT_CONNECTION_UNAVAILABLE,
                    detail = "len=${text.length}"
                )
            )
            return
        }
        val hasSelection = selectionStart != selectionEnd
        val selected = if (hasSelection) ic.getSelectedText(0) else null
        val committed = ic.commitText(text, 1)
        if (committed) {
            if (!TextUtils.isEmpty(selected)) {
                recordImeEditOrSuppressed(
                    ic = ic,
                    edit = InputHistoryRecordingEngine.PendingImeEdit.SelectionReplace(selected!!.length, text, System.currentTimeMillis())
                ) {
                    InputHistoryRecordingEngine.onSelectionReplaced(this, selected.length, text)
                }
                val collapsed = minOf(selectionStart, selectionEnd) + text.length
                selectionStart = collapsed
                selectionEnd = collapsed
            } else {
                recordImeEditOrSuppressed(
                    ic = ic,
                    edit = InputHistoryRecordingEngine.PendingImeEdit.ExternalInsert(text, System.currentTimeMillis())
                ) {
                    InputHistoryRecordingEngine.onExternalInsert(this, text)
                }
            }
            org.fossify.keyboard.helpers.CaptureDiagnostics.record(
                org.fossify.keyboard.helpers.CaptureDiagnostics.CaptureDiagnosticEvent(
                    source = org.fossify.keyboard.helpers.CaptureDiagnostics.CaptureSource.IME,
                    eventType = "external_insert_ok",
                    sessionId = InputHistoryRecordingEngine.currentLifecycleId,
                    decisionReason = org.fossify.keyboard.helpers.CaptureDiagnostics.ReasonCode.EDITOR_OPERATION_SUCCEEDED,
                    detail = "len=${text.length}"
                )
            )
            lastLocalCommitCode = 0
            lastLocalCommitTimeMs = SystemClock.uptimeMillis()
        } else {
            org.fossify.keyboard.helpers.CaptureDiagnostics.record(
                org.fossify.keyboard.helpers.CaptureDiagnostics.CaptureDiagnosticEvent(
                    source = org.fossify.keyboard.helpers.CaptureDiagnostics.CaptureSource.IME,
                    eventType = "external_insert_rejected",
                    sessionId = InputHistoryRecordingEngine.currentLifecycleId,
                    failureCategory = org.fossify.keyboard.helpers.CaptureDiagnostics.FailureCategory.UNAVAILABLE_TEXT_STATE,
                    decisionReason = org.fossify.keyboard.helpers.CaptureDiagnostics.ReasonCode.EDITOR_OPERATION_REJECTED,
                    detail = "len=${text.length}"
                )
            )
        }
        flushShadowDriftCheck()
    }

    fun onSwipeText(text: String) {
        onExternalInsert(text)
    }

    fun onClipboardChipInserted(text: String) {
        onExternalInsert(text)
    }

    fun onSystemPaste(text: String) {
        onExternalInsert(text)
    }

    fun onVoiceInput(text: String) {
        onExternalInsert(text)
    }

    override fun reloadKeyboard() {
        val keyboard = createNewKeyboard()
        this.keyboard = keyboard
        keyboardView?.setKeyboard(keyboard)
        SuggestionEngine.setCurrentLanguage(WordTokenizer.normalizeLanguageCode(baseContext.config.keyboardLanguage))
        resetWordContext()
        updateToolbarVisibility()
    }

    private fun updateToolbarVisibility() {
        if (!::binding.isInitialized) return
        if (keyboardMode == KEYBOARD_NUMBERS || keyboardMode == KEYBOARD_PHONE) {
            binding.toolbarHolder.beGone()
        } else {
            binding.toolbarHolder.beVisible()
        }
    }

    override fun changeInputMethod(id: String, subtype: InputMethodSubtype) {
        if (isPiePlus()) {
            switchInputMethod(id, subtype)
        } else {
            switchInputMethod(id)
        }
    }

    private fun createNewKeyboard(): MyKeyboard {
        val keyboardXml = when (inputTypeClass) {
            TYPE_CLASS_NUMBER -> {
                keyboardMode = KEYBOARD_SYMBOLS_ALT
                R.xml.keys_symbols_alt
            }

            TYPE_CLASS_PHONE -> {
                keyboardMode = KEYBOARD_PHONE
                R.xml.keys_phone
            }

            TYPE_CLASS_DATETIME -> {
                keyboardMode = KEYBOARD_SYMBOLS
                R.xml.keys_symbols
            }

            else -> {
                keyboardMode = KEYBOARD_LETTERS
                getKeyboardLayoutXML()
            }
        }
        return constructKeyboard(keyboardXml, enterKeyType)
    }

    override fun onUpdateSelection(oldSelStart: Int, oldSelEnd: Int, newSelStart: Int, newSelEnd: Int, candidatesStart: Int, candidatesEnd: Int) {
        super.onUpdateSelection(oldSelStart, oldSelEnd, newSelStart, newSelEnd, candidatesStart, candidatesEnd)
        IhDebug.logSelection(oldSelStart, oldSelEnd, newSelStart, newSelEnd, candidatesStart, candidatesEnd)
        selectionStart = newSelStart
        selectionEnd = newSelEnd
        if (newSelStart == newSelEnd) {
            keyboardView?.closeClipboardManager()
        }
        val isRecentLetterCommit = newSelStart == newSelEnd &&
            newSelStart == oldSelStart + 1 &&
            lastLocalCommitCode > 0 &&
            Character.isLetterOrDigit(lastLocalCommitCode) &&
            (SystemClock.uptimeMillis() - lastLocalCommitTimeMs) < 200L
        if (!isRecentLetterCommit) {
            updateShiftKeyState()
        }
        if (!InputHistoryRecordingEngine.isImeFallbackSuppressedForAccessibility(this)) {
            InputHistoryRecordingEngine.onCursorMoved(newSelStart)
            InputHistoryRecordingEngine.onFieldOrSelectionUpdated(this, currentInputConnection)
        }

        if (composingWord.isNotEmpty() && (newSelStart != newSelEnd || oldSelStart != newSelStart)) {
            val currentComposing = composingWord.toString()
            val timeSinceLocalCommit = SystemClock.uptimeMillis() - lastLocalCommitTimeMs
            val isFastLocalTyping = timeSinceLocalCommit in 0L..400L && lastLocalCommitCode > 0 &&
                (Character.isLetter(lastLocalCommitCode) || lastLocalCommitCode == '\''.code || lastLocalCommitCode == '-'.code)
            val textBefore = currentInputConnection?.getTextBeforeCursor(currentComposing.length + 1, 0)?.toString()

            if (textBefore != null) {
                val tailToken = textBefore.takeLastWhile { it.isLetter() || it == '\'' || it == '-' }
                val matchesExact = textBefore.endsWith(currentComposing)
                val isLaggedPrefix = isFastLocalTyping && newSelStart == newSelEnd &&
                    tailToken.isNotEmpty() && currentComposing.startsWith(tailToken)
                if (!matchesExact && !isLaggedPrefix) {
                    // Resync cleanly instead of leaving suggestions dead after a genuine cursor jump
                    if (newSelStart == newSelEnd && tailToken.isNotEmpty()) {
                        composingWord.clear()
                        composingWord.append(tailToken)
                        requestSuggestionsForComposing(tailToken)
                    } else if (newSelStart == newSelEnd && textBefore.isNotEmpty() && textBefore.last().isWhitespace()) {
                        composingWord.clear()
                        currentInputConnection?.let { requestNextWordPredictionsFromCursor(it) }
                    } else {
                        composingWord.clear()
                        hideSuggestions()
                    }
                }
            } else if (!isFastLocalTyping) {
                composingWord.clear()
                hideSuggestions()
            }
        }
    }

    override fun onUpdateCursorAnchorInfo(cursorAnchorInfo: CursorAnchorInfo?) {
        super.onUpdateCursorAnchorInfo(cursorAnchorInfo)
        val isRecentLocalCommit = lastLocalCommitCode != 0 &&
            (SystemClock.uptimeMillis() - lastLocalCommitTimeMs) < 200L
        if (!isRecentLocalCommit) {
            updateShiftKeyState()
        }
        if (System.currentTimeMillis() - InputHistoryRecordingEngine.lastKeystrokeTimestamp > 200L) {
            checkShadowDrift()
        }
    }

    private fun moveCursor(moveRight: Boolean) {
        val inputConnection = currentInputConnection
        val extractedText = inputConnection.getExtractedText(ExtractedTextRequest(), 0) ?: return
        val text = extractedText.text ?: return
        val oldPos = extractedText.selectionStart
        val newPos = if (moveRight) {
            oldPos + 1
        } else {
            oldPos - 1
        }.coerceIn(0, text.length)

        if (newPos != oldPos) {
            inputConnection?.setSelection(newPos, newPos)
            keyboardView?.performHapticHandleMove()
        }
    }

    private fun getImeOptionsActionId(): Int {
        val info = currentInputEditorInfo ?: return IME_ACTION_NONE
        return if (info.imeOptions and IME_FLAG_NO_ENTER_ACTION != 0) {
            IME_ACTION_NONE
        } else {
            info.imeOptions and IME_MASK_ACTION
        }
    }

    private fun getKeyboardLayoutXML(): Int {
        return when (baseContext.config.keyboardLanguage) {
            LANGUAGE_ARABIC -> R.xml.keys_letters_arabic
            LANGUAGE_BELARUSIAN_CYRL -> R.xml.keys_letters_belarusian_cyrl
            LANGUAGE_BELARUSIAN_LATN -> R.xml.keys_letters_belarusian_latn
            LANGUAGE_BENGALI -> R.xml.keys_letters_bengali
            LANGUAGE_BULGARIAN -> R.xml.keys_letters_bulgarian
            LANGUAGE_CENTRAL_KURDISH -> R.xml.keys_letters_central_kurdish
            LANGUAGE_CHUVASH -> R.xml.keys_letters_chuvash
            LANGUAGE_CZECH_QWERTY -> R.xml.keys_letters_czech_qwerty
            LANGUAGE_CZECH_QWERTZ -> R.xml.keys_letters_czech_qwertz
            LANGUAGE_DANISH -> R.xml.keys_letters_danish
            LANGUAGE_DUTCH -> R.xml.keys_letters_dutch
            LANGUAGE_ENGLISH_ASSET -> R.xml.keys_letters_english_asset
            LANGUAGE_ENGLISH_COLEMAK -> R.xml.keys_letters_english_colemak
            LANGUAGE_ENGLISH_COLEMAKDH -> R.xml.keys_letters_english_colemakdh
            LANGUAGE_ENGLISH_DVORAK -> R.xml.keys_letters_english_dvorak
            LANGUAGE_ENGLISH_NIRO -> R.xml.keys_letters_english_niro
            LANGUAGE_ENGLISH_QWERTZ -> R.xml.keys_letters_english_qwertz
            LANGUAGE_ENGLISH_SOUL -> R.xml.keys_letters_english_soul
            LANGUAGE_ENGLISH_WORKMAN -> R.xml.keys_letters_english_workman
            LANGUAGE_ESPERANTO -> R.xml.keys_letters_esperanto
            LANGUAGE_FRENCH_AZERTY -> R.xml.keys_letters_french_azerty
            LANGUAGE_FRENCH_BEPO -> R.xml.keys_letters_french_bepo
            LANGUAGE_GERMAN -> R.xml.keys_letters_german
            LANGUAGE_GERMAN_QWERTZ -> R.xml.keys_letters_german_qwertz
            LANGUAGE_GREEK -> R.xml.keys_letters_greek
            LANGUAGE_HEBREW -> R.xml.keys_letters_hebrew
            LANGUAGE_ITALIAN -> R.xml.keys_letters_italian
            LANGUAGE_KABYLE_AZERTY -> R.xml.keys_letters_kabyle_azerty
            LANGUAGE_LATVIAN -> R.xml.keys_letters_latvian
            LANGUAGE_LITHUANIAN -> R.xml.keys_letters_lithuanian
            LANGUAGE_NORWEGIAN -> R.xml.keys_letters_norwegian
            LANGUAGE_POLISH -> R.xml.keys_letters_polish
            LANGUAGE_PORTUGUESE -> R.xml.keys_letters_portuguese
            LANGUAGE_PORTUGUESE_HCESAR -> R.xml.keys_letters_portuguese_hcesar
            LANGUAGE_ROMANIAN -> R.xml.keys_letters_romanian
            LANGUAGE_RUSSIAN -> R.xml.keys_letters_russian
            LANGUAGE_SLOVENIAN -> R.xml.keys_letters_slovenian
            LANGUAGE_SWEDISH -> R.xml.keys_letters_swedish
            LANGUAGE_SPANISH -> R.xml.keys_letters_spanish_qwerty
            LANGUAGE_TURKISH -> R.xml.keys_letters_turkish
            LANGUAGE_TURKISH_Q -> R.xml.keys_letters_turkish_q
            LANGUAGE_UKRAINIAN -> R.xml.keys_letters_ukrainian
            else -> R.xml.keys_letters_english_qwerty
        }
    }

    @RequiresApi(Build.VERSION_CODES.R)
    @SuppressLint("RestrictedApi", "UseCompatLoadingForDrawables")
    private fun buildSuggestionTextStyle(): Bundle {
        val stylesBuilder = UiVersions.newStylesBuilder()

        val verticalPadding = resources.getDimensionPixelSize(R.dimen.small_margin)
        val horizontalPadding = resources.getDimensionPixelSize(R.dimen.activity_margin)

        val textSize = resources.getDimension(R.dimen.label_text_size) / resources.displayMetrics.scaledDensity

        val rippleBg = resources.getDrawable(R.drawable.clipboard_background, theme) as RippleDrawable
        val layerDrawable = rippleBg.findDrawableByLayerId(R.id.clipboard_background_holder) as LayerDrawable
        layerDrawable.findDrawableByLayerId(R.id.clipboard_background_stroke).applyColorFilter(getStrokeColor())
        layerDrawable.findDrawableByLayerId(R.id.clipboard_background_shape).applyColorFilter(getProperBackgroundColor())

        val maxWidth = resources.getDimensionPixelSize(R.dimen.suggestion_max_width)
        val height = resources.getDimensionPixelSize(R.dimen.label_text_size) + verticalPadding * 2
        val chipBackgroundIcon: Icon = rippleBg.toBitmap(width = maxWidth, height = height).toIcon()

        val chipStyle =
            ViewStyle.Builder()
                // don't use Icon.createWithBitmap(), it crashes the app. Issue https://github.com/SimpleMobileTools/Simple-Keyboard/issues/248
                .setBackground(chipBackgroundIcon)
                .setPadding(horizontalPadding, verticalPadding, horizontalPadding, verticalPadding)
                .build()

        val iconStyle = ImageViewStyle.Builder().build()

        val style = InlineSuggestionUi.newStyleBuilder()
            .setSingleIconChipStyle(chipStyle)
            .setChipStyle(chipStyle)
            .setStartIconStyle(iconStyle)
            .setEndIconStyle(iconStyle)
            .setSingleIconChipIconStyle(iconStyle)
            .setTitleStyle(
                TextViewStyle.Builder()
                    .setLayoutMargin(0, 0, horizontalPadding, 0)
                    .setTextColor(getProperTextColor())
                    .setTextSize(textSize)
                    .build()
            )
            .setSubtitleStyle(
                TextViewStyle.Builder()
                    .setTextColor(getProperTextColor())
                    .setTextSize(textSize)
                    .build()
            )
            .build()
        stylesBuilder.addStyle(style)
        return stylesBuilder.build()
    }

    override fun onSharedPreferenceChanged(sharedPreferences: SharedPreferences?, key: String?) {
        if (key != null && key in arrayOf(
                SHOW_KEY_BORDERS, KEYBOARD_LANGUAGE, HEIGHT_PERCENTAGE, SHOW_NUMBERS_ROW, VOICE_INPUT_METHOD,
                TEXT_COLOR, BACKGROUND_COLOR, PRIMARY_COLOR, ACCENT_COLOR, CUSTOM_TEXT_COLOR, CUSTOM_BACKGROUND_COLOR,
                CUSTOM_PRIMARY_COLOR, CUSTOM_ACCENT_COLOR, IS_GLOBAL_THEME_ENABLED, IS_SYSTEM_THEME_ENABLED,
                AUTO_SYNC_MATERIAL_YOU
            )
        ) {
            if (::binding.isInitialized) {
                keyboardView?.setupKeyboard()
                updateBackgroundColors()
            }
        }
    }

    private fun setupEdgeToEdge() {
        window.window?.apply {
            WindowCompat.enableEdgeToEdge(this)
            ViewCompat.setOnApplyWindowInsetsListener(binding.keyboardHolder) { view, insets ->
                val system = insets.getInsetsIgnoringVisibility(Type.systemBars())
                binding.keyboardHolder.updatePadding(bottom = system.bottom)
                keyboardView?.setBottomSystemInset(system.bottom)
                insets
            }
        }
    }

    private fun updateBackgroundColors() {
        val palette = Material3Palette.resolve(this)
        binding.keyboardHolder.setBackgroundColor(palette.backgroundColor)
        window.window?.setSystemBarsAppearance(palette.backgroundColor)

        binding.toolbarExpandButton.setColorFilter(palette.textColor)
        binding.suggestionLeft.setTextColor(palette.secondaryTextColor)
        binding.suggestionCenter.setTextColor(palette.accentColor)
        binding.suggestionRight.setTextColor(palette.secondaryTextColor)
        val dividerColor = ContextCompat.getColor(this, R.color.suggestion_divider_color)
        binding.suggestionDivider1.setBackgroundColor(dividerColor)
        binding.suggestionDivider2.setBackgroundColor(dividerColor)
        binding.voiceInputButton.setColorFilter(palette.textColor)
        binding.toolbarEmojiButton.setColorFilter(palette.textColor)
        binding.pinnedClipboardItems.setColorFilter(palette.textColor)
        binding.settingsCog.setColorFilter(palette.textColor)
    }

    private fun setupSuggestions() {
        binding.toolbarExpandButton.setOnClickListener {
            toggleQuickActions()
        }
        binding.suggestionLeft.setOnClickListener {
            onSuggestionClicked(0)
        }
        binding.suggestionCenter.setOnClickListener {
            onSuggestionClicked(1)
        }
        binding.suggestionRight.setOnClickListener {
            onSuggestionClicked(2)
        }
    }

    private fun toggleQuickActions() {
        isQuickActionsExpanded = !isQuickActionsExpanded
        updateToolbarState()
    }

    private fun collapseQuickActions() {
        if (isQuickActionsExpanded) {
            isQuickActionsExpanded = false
            updateToolbarState()
        }
    }

    private fun updateToolbarState() {
        if (!::binding.isInitialized) return
        if (isQuickActionsExpanded) {
            binding.toolbarExpandButton.setImageResource(R.drawable.ic_chevron_left_vector)
            binding.toolbarExpandButton.contentDescription = getString(R.string.collapse_actions)
            binding.wordSuggestionsHolder.beGone()
            binding.toolbarQuickActionsHolder.beVisible()
        } else {
            binding.toolbarExpandButton.setImageResource(R.drawable.ic_gboard_grid_vector)
            binding.toolbarExpandButton.contentDescription = getString(R.string.expand_actions)
            binding.toolbarQuickActionsHolder.beGone()
            binding.wordSuggestionsHolder.beVisible()
        }
        keyboardView?.syncToolbarSlotDistribution()
    }

    private fun onSuggestionClicked(index: Int) {
        val word = currentSuggestions.getOrNull(index) ?: return
        if (word.isEmpty()) return

        val inputConnection = currentInputConnection ?: return
        val lengthToDelete = composingWord.length
        var deletedOk = lengthToDelete == 0
        var committedOk = false
        inputConnection.beginBatchEdit()
        try {
            if (lengthToDelete > 0) {
                deletedOk = inputConnection.deleteSurroundingText(lengthToDelete, 0)
            }
            committedOk = inputConnection.commitText("$word ", 1)
        } finally {
            inputConnection.endBatchEdit()
        }
        if (deletedOk && committedOk) {
            recordImeEditOrSuppressed(
                ic = inputConnection,
                edit = InputHistoryRecordingEngine.PendingImeEdit.ReplaceBefore(lengthToDelete, "$word ", System.currentTimeMillis())
            ) {
                InputHistoryRecordingEngine.onReplaceBeforeCursor(this, lengthToDelete, "$word ")
            }
            flushPendingAutocorrectLearning()
            SuggestionEngine.learnWord(this, word)
            SuggestionEngine.recordWordTransition(
                w1 = lastCommittedWord,
                w2 = word,
                prevPrevWord = prevLastCommittedWord.ifEmpty { null },
                context = this
            )
            advanceWordContext(word)
            composingWord.clear()
            lastAutocorrect = null
            keyboardView?.hideClipboardPasteChip()
            lastLocalCommitCode = MyKeyboard.KEYCODE_SPACE
            lastLocalCommitTimeMs = SystemClock.uptimeMillis()
            updateShiftKeyState()
            keyboardView?.performKeypressFeedback(MyKeyboard.KEYCODE_SPACE)
            flushShadowDriftCheck()
            requestNextWordPredictionsForContext(lastCommittedWord, prevLastCommittedWord.ifEmpty { null })
        }
    }

    private fun handleSpaceAutoCorrection(inputConnection: InputConnection) {
        val word = composingWord.toString()
        if (BuildConfig.DEBUG) {
            Log.d("IME_DEBUG", "handleSpaceAutoCorrection called: wordLen=${word.length}")
        }
        if (word.isEmpty()) return

        flushPendingAutocorrectLearning()
        val prevWordSnapshot = lastCommittedWord
        val prevPrevSnapshot = prevLastCommittedWord

        val correction = try {
            SuggestionEngine.getAutoCorrection(
                word = word,
                prevWord = prevWordSnapshot.ifEmpty { null },
                prevPrevWord = prevPrevSnapshot.ifEmpty { null }
            )
        } catch (e: Exception) {
            Log.e("IME_DEBUG", "Error during getAutoCorrection: ${e.message}", e)
            null
        }

        val committedResult: Pair<String, Boolean> = try {
            if (correction != null && correction != word) {
                if (BuildConfig.DEBUG) {
                    Log.d("IME_DEBUG", "Applying autocorrect: wordLen=${word.length} correctionLen=${correction.length}")
                }
                val lengthToDelete = word.length
                var deletedOk = false
                var committedOk = false
                inputConnection.beginBatchEdit()
                try {
                    deletedOk = inputConnection.deleteSurroundingText(lengthToDelete, 0)
                    committedOk = inputConnection.commitText("$correction ", 1)
                } finally {
                    inputConnection.endBatchEdit()
                }
                if (deletedOk && committedOk) {
                    val record = AutocorrectRecord(
                        typedWord = word,
                        correctedWord = correction,
                        prevWord = prevWordSnapshot,
                        prevPrevWord = prevPrevSnapshot,
                        timestamp = System.currentTimeMillis()
                    )
                    lastAutocorrect = record
                    // Delay learning until next commit confirms the user did not immediately undo it
                    pendingConfirmedAutocorrect = record
                    recordImeEditOrSuppressed(
                        ic = inputConnection,
                        edit = InputHistoryRecordingEngine.PendingImeEdit.ReplaceBefore(lengthToDelete, "$correction ", System.currentTimeMillis())
                    ) {
                        InputHistoryRecordingEngine.onReplaceBeforeCursor(this, lengthToDelete, "$correction ")
                    }
                    Pair(correction, true)
                } else {
                    lastAutocorrect = null
                    Pair(word, false)
                }
            } else {
                if (BuildConfig.DEBUG) {
                    Log.d("IME_DEBUG", "No autocorrect applied: wordLen=${word.length}")
                }
                lastAutocorrect = null
                val committed = inputConnection.commitText(" ", 1)
                if (committed) {
                    recordImeEditOrSuppressed(
                        ic = inputConnection,
                        edit = InputHistoryRecordingEngine.PendingImeEdit.Insert(" ", System.currentTimeMillis())
                    ) {
                        InputHistoryRecordingEngine.onKeystroke(' ')
                    }
                    SuggestionEngine.learnWord(this, word)
                    SuggestionEngine.recordWordTransition(
                        w1 = prevWordSnapshot,
                        w2 = word,
                        prevPrevWord = prevPrevSnapshot.ifEmpty { null },
                        context = this
                    )
                }
                Pair(word, committed)
            }
        } catch (e: Exception) {
            Log.e("IME_DEBUG", "Error committing word: ${e.message}", e)
            Pair(word, false)
        }

        val (committedWord, commitSucceeded) = committedResult
        if (commitSucceeded) {
            advanceWordContext(committedWord)
        }
        composingWord.clear()
        keyboardView?.hideClipboardPasteChip()

        if (commitSucceeded) {
            requestNextWordPredictionsForContext(lastCommittedWord, prevLastCommittedWord.ifEmpty { null })
        }
    }

    private fun resetWordContext() {
        lastCommittedWord = ""
        prevLastCommittedWord = ""
    }

    private fun advanceWordContext(committedWord: String) {
        val clean = WordTokenizer.normalize(committedWord)
        if (!WordTokenizer.isValidTransitionToken(clean)) {
            resetWordContext()
            return
        }
        prevLastCommittedWord = lastCommittedWord
        lastCommittedWord = clean
    }

    private fun flushPendingAutocorrectLearning() {
        val pending = pendingConfirmedAutocorrect ?: return
        pendingConfirmedAutocorrect = null
        SuggestionEngine.learnWord(this, pending.correctedWord)
        SuggestionEngine.recordWordTransition(
            w1 = pending.prevWord,
            w2 = pending.correctedWord,
            prevPrevWord = pending.prevPrevWord.ifEmpty { null },
            context = this
        )
    }

    private fun requestSuggestionsForComposing(query: String) {
        val expectedEpoch = SuggestionEngine.currentSessionEpoch()
        SuggestionEngine.getSuggestionsAsync(
            query = query,
            prevWord = lastCommittedWord.ifEmpty { null },
            prevPrevWord = prevLastCommittedWord.ifEmpty { null }
        ) { suggestions ->
            binding.root.post {
                if (expectedEpoch != SuggestionEngine.currentSessionEpoch()) return@post
                if (composingWord.toString() != query) return@post
                showSuggestions(suggestions)
            }
        }
    }

    private fun requestNextWordPredictionsFromCursor(inputConnection: InputConnection) {
        val textBefore = inputConnection.getTextBeforeCursor(64, 0)?.toString()
        val isRecentSpace = lastLocalCommitCode == MyKeyboard.KEYCODE_SPACE &&
            (SystemClock.uptimeMillis() - lastLocalCommitTimeMs) in 0L..400L

        if (textBefore == null) {
            // IPC lag/null: keep existing tracked context instead of hiding suggestions
            if (lastCommittedWord.isNotEmpty()) {
                requestNextWordPredictionsForContext(lastCommittedWord, prevLastCommittedWord.ifEmpty { null })
            }
            return
        }

        val trimmedEnd = textBefore.trimEnd()
        if (trimmedEnd.isEmpty() || trimmedEnd.last() == '.' || trimmedEnd.last() == '!' || trimmedEnd.last() == '?' || trimmedEnd.last() == '\n') {
            if (trimmedEnd.isEmpty() && isRecentSpace && lastCommittedWord.isNotEmpty()) {
                requestNextWordPredictionsForContext(lastCommittedWord, prevLastCommittedWord.ifEmpty { null })
                return
            }
            resetWordContext()
            hideSuggestions()
            return
        }

        val (prev, prevPrev) = WordTokenizer.extractContextWords(textBefore)
        if (prev.isNullOrEmpty()) {
            if (isRecentSpace && lastCommittedWord.isNotEmpty()) {
                requestNextWordPredictionsForContext(lastCommittedWord, prevLastCommittedWord.ifEmpty { null })
            } else {
                resetWordContext()
                hideSuggestions()
            }
            return
        }
        lastCommittedWord = prev
        prevLastCommittedWord = prevPrev.orEmpty()
        requestNextWordPredictionsForContext(prev, prevPrev)
    }

    private fun requestNextWordPredictionsForContext(prevWord: String, prevPrevWord: String?) {
        val expectedEpoch = SuggestionEngine.currentSessionEpoch()
        try {
            SuggestionEngine.getNextWordPredictionsAsync(prevWord, prevPrevWord) { nextWords ->
                binding.root.post {
                    if (expectedEpoch != SuggestionEngine.currentSessionEpoch()) return@post
                    if (composingWord.isNotEmpty()) return@post
                    if (nextWords.isNotEmpty()) {
                        showSuggestions(nextWords)
                    } else {
                        hideSuggestions()
                    }
                }
            }
        } catch (e: Exception) {
            Log.e("IME_DEBUG", "Error getting next word predictions: ${e.message}", e)
        }
    }

    private fun showSuggestions(suggestions: List<String>) {
        if (BuildConfig.DEBUG) {
            Log.d("IME_DEBUG", "showSuggestions called: count=${suggestions.size}")
        }
        PredictiveTouchTargetEngine.updateComposingPrefix(composingWord.toString())
        if (suggestions.isEmpty() || suggestions.all { it.isEmpty() }) {
            hideSuggestions()
            return
        }

        currentSuggestions = suggestions
        val s0 = suggestions.getOrNull(0) ?: ""
        val s1 = suggestions.getOrNull(1) ?: ""
        val s2 = suggestions.getOrNull(2) ?: ""

        binding.suggestionLeft.text = s0
        binding.suggestionCenter.text = s1
        binding.suggestionRight.text = s2

        binding.suggestionLeft.beVisibleIf(s0.isNotEmpty())
        binding.suggestionDivider1.beVisibleIf(s0.isNotEmpty() && s1.isNotEmpty())
        binding.suggestionCenter.beVisibleIf(s1.isNotEmpty())
        binding.suggestionDivider2.beVisibleIf(s1.isNotEmpty() && s2.isNotEmpty())
        binding.suggestionRight.beVisibleIf(s2.isNotEmpty())

        if (!isQuickActionsExpanded) {
            binding.toolbarHolder.beVisible()
            binding.wordSuggestionsHolder.beVisible()
            binding.toolbarQuickActionsHolder.beGone()
            binding.toolbarExpandButton.setImageResource(R.drawable.ic_gboard_grid_vector)
            binding.toolbarExpandButton.contentDescription = getString(R.string.expand_actions)
            keyboardView?.syncToolbarSlotDistribution()
        }
    }

    private fun hideSuggestions() {
        PredictiveTouchTargetEngine.updateComposingPrefix("")
        currentSuggestions = emptyList()
        if (::binding.isInitialized) {
            binding.suggestionLeft.text = ""
            binding.suggestionCenter.text = ""
            binding.suggestionRight.text = ""
            binding.suggestionLeft.beGone()
            binding.suggestionDivider1.beGone()
            binding.suggestionCenter.beGone()
            binding.suggestionDivider2.beGone()
            binding.suggestionRight.beGone()
            if (!isQuickActionsExpanded) {
                binding.wordSuggestionsHolder.beGone()
                binding.toolbarQuickActionsHolder.beVisible()
                binding.toolbarExpandButton.setImageResource(R.drawable.ic_gboard_grid_vector)
                binding.toolbarExpandButton.contentDescription = getString(R.string.expand_actions)
                keyboardView?.syncToolbarSlotDistribution()
            }
        }
    }

    var userDismissedKeyboard: Boolean = false

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode == KeyEvent.KEYCODE_BACK && isInputViewShown) {
            userDismissedKeyboard = true
            InputHistoryRecordingEngine.flushPendingImeRecovery(
                context = this,
                actualFieldText = readCurrentFieldText(currentInputConnection),
                expectedPackage = activeInputPackage
            )
            if (!InputHistoryRecordingEngine.isImeFallbackSuppressedForAccessibility(this)) {
                InputHistoryRecordingEngine.onUserDismissedKeyboard(this)
            } else {
                InputHistoryRecordingEngine.saveCheckpointIfAccessible(this)
            }
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onFinishInput() {
        super.onFinishInput()
        keyboardView?.closeEmojiSearchMode(reopenPalette = false)
        shadowDriftHandler.removeCallbacks(shadowDriftRunnable)
        val finishedPkg = activeInputPackage
        val matchesActivePkg = finishedPkg.isNullOrEmpty() || finishedPkg == InputHistoryRecordingEngine.currentPackage
        if (matchesActivePkg) {
            InputHistoryRecordingEngine.flushPendingImeRecovery(
                context = this,
                actualFieldText = readCurrentFieldText(currentInputConnection),
                expectedPackage = finishedPkg
            )
        }
        if (!InputHistoryRecordingEngine.isImeFallbackSuppressedForAccessibility(this)) {
            InputHistoryRecordingEngine.onFinishInput(
                context = this,
                userDismissed = userDismissedKeyboard,
                expectedPackage = finishedPkg
            )
        } else if (matchesActivePkg) {
            // Preserve the active Accessibility draft on disk during fast app switch or dismissal
            // without prematurely tearing down a same-package TYPE_NULL rebind.
            InputHistoryRecordingEngine.saveCheckpointIfAccessible(this)
        }
        userDismissedKeyboard = false
    }

    override fun onWindowHidden() {
        super.onWindowHidden()
        keyboardView?.closeEmojiSearchMode(reopenPalette = false)
        shadowDriftHandler.removeCallbacks(shadowDriftRunnable)
        InputHistoryRecordingEngine.flushPendingImeRecovery(
            context = this,
            actualFieldText = readCurrentFieldText(currentInputConnection),
            expectedPackage = activeInputPackage
        )
        InputHistoryRecordingEngine.flushPendingVersion(this)
    }

    override fun onFinishInputView(finishingInput: Boolean) {
        super.onFinishInputView(finishingInput)
        shadowDriftHandler.removeCallbacks(shadowDriftRunnable)
        InputHistoryRecordingEngine.flushPendingImeRecovery(
            context = this,
            actualFieldText = readCurrentFieldText(currentInputConnection),
            expectedPackage = activeInputPackage
        )
        InputHistoryRecordingEngine.flushPendingVersion(this)
        try {
            org.fossify.keyboard.helpers.TouchPersonalizationManager.getInstance(this).flushOnPause()
        } catch (e: Exception) {
            // Service unattached or in testing
        }
        flushPendingAutocorrectLearning()
        if (composingWord.isNotEmpty()) {
            composingWord.clear()
            hideSuggestions()
        }
        resetWordContext()
        lastAutocorrect = null
        SuggestionEngine.onFinishSession()
    }

    override fun onDestroy() {
        super.onDestroy()
        shadowDriftHandler.removeCallbacksAndMessages(null)
        InputHistoryRecordingEngine.onServiceDestroy(this)
        SuggestionEngine.setOnInitializedListener(null)
        SuggestionEngine.clearRejections()
        cachedInputView?.let { view ->
            val parent = view.parent
            if (parent is ViewGroup && isImeOwnedContainer(parent)) {
                parent.removeView(view)
            }
        }
        cachedInputView = null
    }


    private fun Bitmap.toIcon(): Icon {
        val byteArray: ByteArray = ByteArrayOutputStream().let { outputStream ->
            this.compress(Bitmap.CompressFormat.PNG, 100, outputStream)
            outputStream.toByteArray()
        }
        this.recycle()

        return Icon.createWithData(byteArray, 0, byteArray.size)
    }

    private fun constructKeyboard(keyboardXml: Int, enterKeyType: Int): MyKeyboard {
        val keyboard = MyKeyboard(this, keyboardXml, enterKeyType)
        return adjustBottomRow(keyboard)
    }

    // hacky, but good enough for now
    private fun adjustBottomRow(keyboard: MyKeyboard): MyKeyboard {
        keyboard.mKeys?.let { keys ->
            val spaceKeyIndex = keys.indexOfFirst { it.code == MyKeyboard.KEYCODE_SPACE }
            if (spaceKeyIndex != -1) {
                val spaceKey = keys[spaceKeyIndex]
                spaceKey.label = spaceKey.label.ifEmpty {
                    if (config.selectedLanguages.size > 1) getKeyboardLanguageText(config.keyboardLanguage) else ""
                }
            }

            if (keyboardMode != KEYBOARD_LETTERS) return keyboard
            val emojiKeyIndex = keys.indexOfFirst { it.code == MyKeyboard.KEYCODE_EMOJI_OR_LANGUAGE }
            if (emojiKeyIndex != -1 && spaceKeyIndex != -1) {
                val emojiKey = keys[emojiKeyIndex]
                val spaceKey = keys[spaceKeyIndex]
                emojiKey.secondaryIcon = null
                when {
                    config.showEmojiKey -> {
                        // no-op
                    }
                    config.showLanguageSwitchKey -> {
                        emojiKey.icon = ResourcesCompat.getDrawable(resources, R.drawable.ic_language_outlined, theme)
                    }
                    else -> {
                        // both emoji and language keys are disabled
                        spaceKey.width += emojiKey.width + emojiKey.gap
                        spaceKey.x = emojiKey.x

                        val mutableKeys = keys.toMutableList()
                        mutableKeys.removeAt(emojiKeyIndex)
                        keyboard.mKeys = mutableKeys
                    }
                }
            }

            // When emoji key is enabled, show settings-only popup with no hint on tools key
            if (config.showEmojiKey) {
                val currentKeys = keyboard.mKeys ?: return keyboard
                val toolsKey = currentKeys.firstOrNull { it.role == MyKeyboard.KEY_ROLE_TOOLS }
                if (toolsKey != null) {
                    toolsKey.popupResId = R.xml.popup_tools
                    toolsKey.secondaryIcon = null
                }
            }
        }
        return keyboard
    }
}

