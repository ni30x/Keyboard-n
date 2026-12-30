package org.fossify.keyboard.views

import android.animation.AnimatorSet
import android.animation.ObjectAnimator
import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Paint.Align
import android.graphics.PorterDuff
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.util.AttributeSet
import android.util.TypedValue
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.animation.AccelerateInterpolator
import android.view.inputmethod.EditorInfo
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.TextView
import android.widget.inline.InlineContentView
import androidx.annotation.RequiresApi
import androidx.core.animation.doOnEnd
import androidx.core.animation.doOnStart
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.children
import androidx.core.view.updateMarginsRelative
import androidx.emoji2.text.EmojiCompat
import androidx.emoji2.text.EmojiCompat.EMOJI_SUPPORTED
import androidx.recyclerview.widget.GridLayoutManager.SpanSizeLookup
import org.fossify.commons.extensions.adjustAlpha
import org.fossify.commons.extensions.applyColorFilter
import org.fossify.commons.extensions.beGone
import org.fossify.commons.extensions.beGoneIf
import org.fossify.commons.extensions.beInvisibleIf
import org.fossify.commons.extensions.beVisible
import org.fossify.commons.extensions.beVisibleIf
import org.fossify.commons.extensions.darkenColor
import org.fossify.commons.extensions.getContrastColor
import org.fossify.commons.extensions.getProperBackgroundColor
import org.fossify.commons.extensions.getProperPrimaryColor
import org.fossify.commons.extensions.getProperTextColor
import org.fossify.commons.extensions.isDynamicTheme
import org.fossify.commons.extensions.lightenColor
import org.fossify.commons.extensions.removeUnderlines
import org.fossify.commons.extensions.toast
import org.fossify.commons.helpers.FontHelper
import org.fossify.commons.helpers.HIGHER_ALPHA
import org.fossify.commons.helpers.ensureBackgroundThread
import org.fossify.commons.helpers.isPiePlus
import org.fossify.keyboard.R
import org.fossify.keyboard.activities.ManageClipboardItemsActivity
import org.fossify.keyboard.activities.SettingsActivity
import org.fossify.keyboard.adapters.ClipsKeyboardAdapter
import org.fossify.keyboard.adapters.EmojiSearchResultsAdapter
import org.fossify.keyboard.adapters.EmojisAdapter
import org.fossify.keyboard.databinding.ItemEmojiCategoryBinding
import org.fossify.keyboard.databinding.KeyboardKeyPreviewBinding
import org.fossify.keyboard.databinding.KeyboardPopupKeyboardBinding
import org.fossify.keyboard.databinding.KeyboardViewKeyboardBinding
import org.fossify.keyboard.dialogs.SwitchLanguageDialog
import org.fossify.keyboard.extensions.clipsDB
import org.fossify.keyboard.extensions.config
import org.fossify.keyboard.extensions.getCurrentClip
import org.fossify.keyboard.extensions.getCurrentVoiceInputMethod
import org.fossify.keyboard.extensions.getKeyboardBackgroundColor
import org.fossify.keyboard.extensions.getKeyboardLanguagesRadioItems
import org.fossify.keyboard.extensions.getStrokeColor
import org.fossify.keyboard.extensions.isDeviceLocked
import org.fossify.keyboard.extensions.onScroll
import org.fossify.keyboard.extensions.safeStorageContext
import org.fossify.keyboard.helpers.AccessHelper
import org.fossify.keyboard.helpers.Material3Palette
import org.fossify.keyboard.helpers.EMOJI_SPEC_FILE_PATH
import org.fossify.keyboard.helpers.EmojiData
import org.fossify.keyboard.helpers.KeyboardFeedbackManager
import org.fossify.keyboard.helpers.LANGUAGE_TURKISH_Q
import org.fossify.keyboard.helpers.LANGUAGE_VIETNAMESE_TELEX
import org.fossify.keyboard.helpers.LANGUAGE_VN_TELEX
import org.fossify.keyboard.helpers.MAX_KEYS_PER_MINI_ROW
import org.fossify.keyboard.helpers.MyKeyboard
import org.fossify.keyboard.helpers.MyKeyboard.Companion.KEYCODE_DELETE
import org.fossify.keyboard.helpers.MyKeyboard.Companion.KEYCODE_EMOJI_OR_LANGUAGE
import org.fossify.keyboard.helpers.MyKeyboard.Companion.KEYCODE_ENTER
import org.fossify.keyboard.helpers.MyKeyboard.Companion.KEYCODE_MODE_CHANGE
import org.fossify.keyboard.helpers.MyKeyboard.Companion.KEYCODE_POPUP_EMOJI
import org.fossify.keyboard.helpers.MyKeyboard.Companion.KEYCODE_POPUP_SETTINGS
import org.fossify.keyboard.helpers.MyKeyboard.Companion.KEYCODE_SHIFT
import org.fossify.keyboard.helpers.MyKeyboard.Companion.KEYCODE_SPACE
import org.fossify.keyboard.helpers.MyKeyboard.Companion.KEYCODE_SYMBOLS_MODE_CHANGE
import org.fossify.keyboard.helpers.PredictiveTouchTargetEngine
import org.fossify.keyboard.helpers.RECENTLY_USED_EMOJIS
import org.fossify.keyboard.helpers.ShiftState
import org.fossify.keyboard.helpers.cachedVNTelexData
import org.fossify.keyboard.helpers.FeedbackManager
import org.fossify.keyboard.helpers.GlideTraceTracker
import org.fossify.keyboard.helpers.SettingsCache
import org.fossify.keyboard.helpers.TouchPersonalizationManager
import org.fossify.keyboard.helpers.getCategoryIconRes
import org.fossify.keyboard.helpers.parseRawEmojiSpecsFile
import org.fossify.keyboard.helpers.parseRawJsonSpecsFile
import org.fossify.keyboard.helpers.searchEmojis
import org.fossify.keyboard.interfaces.OnKeyboardActionListener
import org.fossify.keyboard.interfaces.RefreshClipsListener
import org.fossify.keyboard.models.Clip
import org.fossify.keyboard.models.ClipsSectionLabel
import org.fossify.keyboard.models.ListItem
import java.util.Arrays
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger

@SuppressLint("UseCompatLoadingForDrawables", "ClickableViewAccessibility")
class MyKeyboardView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet?,
    defStyleRes: Int = 0
) : View(context, attrs, defStyleRes), PointerTrackerDelegate {

    override fun dispatchHoverEvent(event: MotionEvent): Boolean {
        return if (accessHelper?.dispatchHoverEvent(event) == true) {
            true
        } else {
            super.dispatchHoverEvent(event)
        }
    }

    private val mPointerTrackerPool = PointerTrackerPool(this)
    private var mSpaceAccumulatedDeltaX = 0f

    private var keyboardPopupBinding: KeyboardPopupKeyboardBinding? = null
    private var keyboardViewBinding: KeyboardViewKeyboardBinding? = null

    private var accessHelper: AccessHelper? = null
    private val feedbackManager by lazy { FeedbackManager(context) }
    private val settingsCache by lazy { SettingsCache.getInstance(context) }
    private val touchPersonalizationManager by lazy { TouchPersonalizationManager.getInstance(context) }
    override val glideTraceTracker by lazy {
        GlideTraceTracker().apply {
            onTraceCompletedListener = { decodedText, _ ->
                if (decodedText.isNotEmpty()) {
                    mOnKeyboardActionListener?.onText(decodedText)
                }
                invalidate()
            }
        }
    }
    private val mGlideDirtyRect = Rect()

    private var mKeyboard: MyKeyboard? = null
    private var mCurrentKeyIndex: Int = NOT_A_KEY

    private var mLabelTextSize = 0
    private var mKeyTextSize = 0
    private var mSpaceBarTextSize = 0

    private var mTextColor = 0
    private var mBackgroundColor = 0
    private var mKeyboardBackgroundColor = 0
    private var mPrimaryColor = 0
    private var mStrokeColor = 0
    private var mKeyColor = 0
    private var mKeyColorPressed = 0

    private var mPreviewText: TextView? = null
    private val mPreviewPopup: PopupWindow
    private var mPreviewTextSizeLarge = 0
    private var mPreviewHeight = 0

    private val mCoordinates = IntArray(2)
    private val mPopupKeyboard: PopupWindow
    private var mMiniKeyboardContainer: View? = null
    private var mMiniKeyboard: MyKeyboardView? = null
    private var mMiniKeyboardOnScreen = false
    private var mPopupParent: View
    private var mMiniKeyboardOffsetX = 0
    private var mMiniKeyboardOffsetY = 0
    private val mMiniKeyboardCache: MutableMap<MyKeyboard.Key, View?>
    private var mKeys = ArrayList<MyKeyboard.Key>()
    private var mKeyDetector: KeyDetector? = null
    override fun getKeyDetector(): KeyDetector? = mKeyDetector
    val keyboardRenderer by lazy { KeyboardRenderer(context, this) }
    var isDebugLatencyOverlayEnabled: Boolean
        get() = keyboardRenderer.isDebugOverlayEnabled
        set(value) {
            keyboardRenderer.isDebugOverlayEnabled = value
            invalidate()
        }
    private var mMiniKeyboardSelectedKeyIndex = -1

    var mOnKeyboardActionListener: OnKeyboardActionListener? = null
    private var mVerticalCorrection = 0
    private var mProximityThreshold = 0
    private var mPopupPreviewX = 0
    private var mPopupPreviewY = 0
    private var mLastX = 0
    private var mLastY = 0

    private val mPaint: Paint
    private var mDownTime = 0L
    private var mLastMoveTime = 0L
    private var mLastKey = 0
    private var mLastCodeX = 0
    private var mLastCodeY = 0
    private var mLastKeyPressedCode = 0
    private var mCurrentKey: Int = NOT_A_KEY
    private var mLastKeyTime = 0L
    private var mCurrentKeyTime = 0L
    private val mKeyIndices = IntArray(12)
    private var mPopupX = 0
    private var mPopupY = 0
    private var mRepeatKeyIndex = NOT_A_KEY
    private var mPopupLayout = 0
    private var mAbortKey = false
    private var mCursorControlActive = false
    private var mLastSpaceMoveX = 0
    private var mPopupMaxMoveDistance = 0f
    private var mTopSmallNumberSize = 0f
    private var mTopSmallNumberMarginWidth = 0f
    private var mTopSmallNumberMarginHeight = 0f
    private val mSpaceMoveThreshold: Int
    private val mPointerKeyMap = HashMap<Int, Int>()
    private var mLastCharacterSentOnDown: Int? = null

    private var mKeyBackground: Drawable? = null
    private var mShowKeyBorders: Boolean = false
    private var mUsingSystemTheme: Boolean = true
    private var mVoiceInputMethod: String = ""

    private var mToolbarHolder: View? = null
    private var mClipboardManagerHolder: View? = null
    private var mEmojiPaletteHolder: View? = null
    private var mBottomSystemInsetPx: Int = 0
    private var mIsDarkPalette: Boolean = true
    private var emojiCompatMetadataVersion = 0
    private val mEmojiLoadGeneration = AtomicInteger(0)
    var isEmojiSearchMode: Boolean = false
        private set
    private var mLoadedEmojis: List<EmojiData> = emptyList()
    private var mEmojiSearchQuery: String = ""
    private var mEmojiSearchResultsAdapter: EmojiSearchResultsAdapter? = null

    // For multi-tap
    private var mLastTapTime = 0L

    /** Whether the keyboard bitmap needs to be redrawn before it's blitted.  */
    private var mDrawPending = false

    /** The dirty region in the keyboard bitmap  */
    private val mDirtyRect = Rect()

    /** The keyboard bitmap for faster updates  */
    private var mBuffer: Bitmap? = null

    /** Notes if the keyboard just changed, so that we could possibly reallocate the mBuffer.  */
    private var mKeyboardChanged = false

    /** The canvas for the above mutable keyboard bitmap  */
    private var mCanvas: Canvas? = null

    private var mHandler: Handler? = null

    companion object {
        private const val NOT_A_KEY = -1
        private val LONG_PRESSABLE_STATE_SET = intArrayOf(R.attr.state_long_pressable)
        private const val MSG_REMOVE_PREVIEW = 1
        private const val MSG_REPEAT = 2
        private const val MSG_LONGPRESS = 3
        private const val DELAY_AFTER_PREVIEW = 0
        private const val REPEAT_INTERVAL = 50 // ~20 keys per second
        private const val REPEAT_START_DELAY = 400
        internal const val EMOJI_GRID_SPAN_COUNT = 8
        internal const val EMOJI_PANEL_FADE_DURATION_MS = 120L
        private const val EMOJI_PANEL_MAX_SCREEN_RATIO = 0.65f
        private val LONGPRESS_TIMEOUT = ViewConfiguration.getLongPressTimeout()
        private val DIGIT_REGEX = Regex("\\d")

        internal fun computeExpandedEmojiPanelHeightPx(
            targetTotalHeightPx: Int,
            bottomNavInsetPx: Int,
            screenHeightPx: Int,
            minHeightPx: Int
        ): Int {
            val safeMin = minHeightPx.coerceAtLeast(1)
            val desiredContentHeight = (targetTotalHeightPx - bottomNavInsetPx.coerceAtLeast(0))
                .coerceAtLeast(safeMin)
            val maxResponsiveHeight = if (screenHeightPx > 0) {
                (screenHeightPx * EMOJI_PANEL_MAX_SCREEN_RATIO).toInt().coerceAtLeast(safeMin)
            } else {
                desiredContentHeight
            }
            return desiredContentHeight.coerceAtMost(maxResponsiveHeight)
        }
    }

    init {
        val attributes =
            context.obtainStyledAttributes(attrs, R.styleable.MyKeyboardView, 0, defStyleRes)
        val inflater = context.getSystemService(Context.LAYOUT_INFLATER_SERVICE) as LayoutInflater
        val keyTextSize = 0
        val indexCnt = attributes.indexCount

        try {
            for (i in 0 until indexCnt) {
                when (val attr = attributes.getIndex(i)) {
                    R.styleable.MyKeyboardView_keyTextSize -> mKeyTextSize =
                        attributes.getDimensionPixelSize(attr, 18)
                }
            }
        } finally {
            attributes.recycle()
        }

        mPopupLayout = R.layout.keyboard_popup_keyboard
        mKeyBackground = resources.getDrawable(R.drawable.keyboard_key_selector, context.theme)
        mVerticalCorrection = resources.getDimension(R.dimen.vertical_correction).toInt()
        mLabelTextSize = resources.getDimension(R.dimen.label_text_size).toInt()
        mSpaceBarTextSize = resources.getDimension(R.dimen.space_bar_text_size).toInt()
        mPreviewHeight = resources.getDimension(R.dimen.key_height).toInt()
        mSpaceMoveThreshold = resources.getDimension(R.dimen.medium_margin).toInt()

        with(safeStorageContext) {
            mTextColor = getProperTextColor()
            mBackgroundColor = getProperBackgroundColor()
            mKeyboardBackgroundColor = getKeyboardBackgroundColor()
            mPrimaryColor = getProperPrimaryColor()
            mStrokeColor = getStrokeColor()
        }

        mPreviewPopup = PopupWindow(context)
        mPreviewText = KeyboardKeyPreviewBinding.inflate(inflater).root
        mPreviewTextSizeLarge = context.resources.getDimension(R.dimen.preview_text_size).toInt()
        mPreviewPopup.contentView = mPreviewText
        mPreviewPopup.setBackgroundDrawable(null)

        mPreviewPopup.isTouchable = false
        mPopupKeyboard = PopupWindow(context)
        mPopupKeyboard.setBackgroundDrawable(null)
        mPopupParent = this
        mPaint = Paint()
        mPaint.isAntiAlias = true
        mPaint.textSize = keyTextSize.toFloat()
        mPaint.textAlign = Align.CENTER
        mPaint.alpha = 255
        mMiniKeyboardCache = HashMap()
        mPopupMaxMoveDistance = resources.getDimension(R.dimen.popup_max_move_distance)
        mTopSmallNumberSize = resources.getDimension(R.dimen.small_text_size)
        mTopSmallNumberMarginWidth = resources.getDimension(R.dimen.top_small_number_margin_width)
        mTopSmallNumberMarginHeight = resources.getDimension(R.dimen.top_small_number_margin_height)
        setLayerType(LAYER_TYPE_HARDWARE, null)
    }

    @SuppressLint("HandlerLeak")
    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (mHandler == null) {
            mHandler = object : Handler(Looper.getMainLooper()) {
                override fun handleMessage(msg: Message) {
                    when (msg.what) {
                        MSG_REMOVE_PREVIEW -> mPreviewText!!.visibility = INVISIBLE
                        MSG_REPEAT -> if (repeatKey()) {
                            val repeat = Message.obtain(this, MSG_REPEAT)
                            sendMessageDelayed(repeat, REPEAT_INTERVAL.toLong())
                        }

                        MSG_LONGPRESS -> openPopupIfRequired(msg.obj as MotionEvent)
                    }
                }
            }
        }
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        closeClipboardManager()
        closeEmojiPalette()

        if (visibility == VISIBLE) {
            setupKeyboard(changedView)
            handleClipboard()
        }
    }

    /**
     * Attaches a keyboard to this view. The keyboard can be switched at any time and the view will re-layout itself to accommodate the keyboard.
     * @param keyboard the keyboard to display in this view
     */
    fun setKeyboard(keyboard: MyKeyboard) {
        if (mKeyboard != null) {
            showPreview(NOT_A_KEY)
        }

        closeClipboardManager()
        removeMessages()
        mKeyboard = keyboard
        val keys = mKeyboard!!.mKeys
        mKeys = keys!!.toMutableList() as ArrayList<MyKeyboard.Key>
        rebuildKeyDetector()
        requestLayout()
        mKeyboardChanged = true
        invalidateAllKeys()
        computeProximityThreshold(keyboard)
        mMiniKeyboardCache.clear()
        mToolbarHolder?.beInvisibleIf(context.isDeviceLocked)

        accessHelper = AccessHelper(this, mKeyboard?.mKeys.orEmpty())
        ViewCompat.setAccessibilityDelegate(this, accessHelper)

        // Not really necessary to do every time, but will free up views
        // Switching to a different keyboard should abort any pending keys so that the key up
        // doesn't get delivered to the old or new keyboard
        mAbortKey = true // Until the next ACTION_DOWN
    }

    fun rebuildKeyDetector() {
        val w = if (width > 0) width else mKeyboard?.mMinWidth ?: 0
        val h = if (height > 0) height else mKeyboard?.mHeight ?: 0
        if (mKeys.isNotEmpty() && w > 0 && h > 0) {
            val detector = KeyDetector(mKeys, w, h)
            val orientation = resources.configuration.orientation
            val layoutId = "lang_${context.config.keyboardLanguage}"
            touchPersonalizationManager.applyOffsetsToDetector(detector, orientation, layoutId)
            mKeyDetector = detector
            keyboardRenderer.precompute(mKeys, mKeyboard, w, h, isShifted())
        }
    }

    /** Sets the top row above the keyboard containing a couple buttons and the clipboard **/
    fun setKeyboardHolder(binding: KeyboardViewKeyboardBinding) {
        keyboardViewBinding = binding.apply {
            mToolbarHolder = toolbarHolder
            mClipboardManagerHolder = clipboardManagerHolder
            mEmojiPaletteHolder = emojiPaletteHolder

            voiceInputButton.setOnLongClickListener { context.toast(R.string.switch_to_voice_typing); true }
            voiceInputButton.setOnClickListener {
                val inputMethod = context.getCurrentVoiceInputMethod()
                if (inputMethod == null) {
                    context.toast(R.string.no_app_found)
                    return@setOnClickListener
                }

                val (im, type) = inputMethod
                mOnKeyboardActionListener?.changeInputMethod(im.id, type)
            }

            settingsCog.setOnLongClickListener { context.toast(R.string.settings); true; }
            settingsCog.setOnClickListener {
                vibrateIfNeeded()
                Intent(context, SettingsActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    context.startActivity(this)
                }
            }

            pinnedClipboardItems.setOnLongClickListener { context.toast(R.string.clipboard); true; }
            pinnedClipboardItems.setOnClickListener {
                vibrateIfNeeded()
                openClipboardManager()
            }

            toolbarEmojiButton.setOnLongClickListener { context.toast(R.string.emojis); true }
            toolbarEmojiButton.setOnClickListener {
                vibrateIfNeeded()
                openEmojiPalette()
            }

            clipboardClear.setOnLongClickListener { context.toast(R.string.clear_clipboard_data); true; }
            clipboardClear.setOnClickListener {
                vibrateIfNeeded()
                clearClipboardContent()
                toggleClipboardVisibility(false)
            }

            suggestionsHolder.addOnLayoutChangeListener(object : OnLayoutChangeListener {
                override fun onLayoutChange(
                    v: View?,
                    left: Int,
                    top: Int,
                    right: Int,
                    bottom: Int,
                    oldLeft: Int,
                    oldTop: Int,
                    oldRight: Int,
                    oldBottom: Int
                ) {
                    updateSuggestionsToolbarLayout()
                    binding.suggestionsHolder.removeOnLayoutChangeListener(this)
                }
            })
        }

        val clipboardManager =
            (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager)
        clipboardManager.addPrimaryClipChangedListener {
            val clipboardContent = clipboardManager.primaryClip?.getItemAt(0)?.text?.trim()
            if (clipboardContent?.isNotEmpty() == true) {
                handleClipboard()
            }
            setupStoredClips()
        }

        binding.apply {
            clipboardManagerClose.setOnClickListener {
                vibrateIfNeeded()
                closeClipboardManager()
            }

            clipboardManagerManage.setOnLongClickListener { context.toast(R.string.manage_clipboard_items); true; }
            clipboardManagerManage.setOnClickListener {
                Intent(context, ManageClipboardItemsActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    context.startActivity(this)
                }
            }

            emojiPaletteClose.setOnClickListener {
                vibrateIfNeeded()
                closeEmojiPalette()
            }
        }
    }

    fun setEditorInfo(editorInfo: EditorInfo) {
        emojiCompatMetadataVersion =
            editorInfo.extras?.getInt(EmojiCompat.EDITOR_INFO_METAVERSION_KEY, 0) ?: 0
    }

    fun setupKeyboard(changedView: View? = null) {
        val palette = Material3Palette.resolve(context)
        with(safeStorageContext) {
            mTextColor = palette.textColor
            mBackgroundColor = palette.backgroundColor
            mKeyboardBackgroundColor = palette.backgroundColor
            mPrimaryColor = palette.accentColor
            mStrokeColor = palette.strokeColor

            mShowKeyBorders = config.showKeyBorders
            mUsingSystemTheme = config.autoSyncMaterialYou || isDynamicTheme()
            mVoiceInputMethod = config.voiceInputMethod
        }

        val isMainKeyboard = changedView == null || changedView.id != R.id.mini_keyboard_view
        mKeyColor = palette.letterKeyColor
        mKeyColorPressed = palette.letterKeyColorPressed
        mKeyBackground = resources.getDrawable(R.drawable.keyboard_key_selector_outlined, context.theme)

        if (!isMainKeyboard) {
            val previewBackground = background as LayerDrawable
            previewBackground.findDrawableByLayerId(R.id.button_background_shape)
                .applyColorFilter(mBackgroundColor)
            previewBackground.findDrawableByLayerId(R.id.button_background_stroke)
                .applyColorFilter(mStrokeColor)
            background = previewBackground
        } else {
            background.applyColorFilter(mKeyboardBackgroundColor)
        }

        val wasDarkened = mBackgroundColor != mBackgroundColor.darkenColor()
        keyboardViewBinding?.apply {
            topKeyboardDivider.beGoneIf(wasDarkened)
            topKeyboardDivider.background = ColorDrawable(mStrokeColor)
            mToolbarHolder?.background = ColorDrawable(mKeyboardBackgroundColor)

            clipboardValue.apply {
                background =
                    resources.getDrawable(R.drawable.clipboard_background, context.theme).apply {
                        val layerDrawable = (this as RippleDrawable)
                            .findDrawableByLayerId(R.id.clipboard_background_holder) as LayerDrawable
                        layerDrawable.findDrawableByLayerId(R.id.clipboard_background_stroke)
                            .applyColorFilter(mStrokeColor)
                        layerDrawable.findDrawableByLayerId(R.id.clipboard_background_shape)
                            .applyColorFilter(palette.pillColor)
                    }

                setTextColor(mTextColor)
                setLinkTextColor(mTextColor)
            }

            settingsCog.applyColorFilter(mTextColor)
            toolbarEmojiButton.applyColorFilter(mTextColor)
            pinnedClipboardItems.applyColorFilter(mTextColor)
            clipboardClear.applyColorFilter(mTextColor)
            voiceInputButton.applyColorFilter(mTextColor)
            voiceInputButton.beGoneIf(mVoiceInputMethod.isEmpty())

            mToolbarHolder?.beInvisibleIf(context.isDeviceLocked)

            topClipboardDivider.beGoneIf(wasDarkened)
            topClipboardDivider.background = ColorDrawable(mStrokeColor)
            clipboardManagerTopBar.background = ColorDrawable(mKeyboardBackgroundColor)
            clipboardManagerHolder.background = ColorDrawable(mBackgroundColor)

            clipboardManagerClose.applyColorFilter(mTextColor)
            clipboardManagerManage.applyColorFilter(mTextColor)

            clipboardManagerLabel.setTextColor(mTextColor)
            clipboardContentPlaceholder1.setTextColor(mTextColor)
            clipboardContentPlaceholder2.setTextColor(mTextColor)
        }

        mIsDarkPalette = palette.isDark
        setupEmojiPalette(
            toolbarColor = mKeyboardBackgroundColor,
            backgroundColor = mBackgroundColor,
            textColor = mTextColor,
            isDark = palette.isDark
        )
        syncToolbarSlotDistribution()
        if (context.config.keyboardLanguage == LANGUAGE_VIETNAMESE_TELEX) {
            setupLanguageTelex()
        } else {
            cachedVNTelexData.clear()
        }
        setupStoredClips()

        keyboardRenderer.updateTheme(
            textColor = mTextColor,
            backgroundColor = mBackgroundColor,
            keyboardBackgroundColor = mKeyboardBackgroundColor,
            primaryColor = mPrimaryColor,
            keyColor = mKeyColor,
            keyColorPressed = mKeyColorPressed,
            showKeyBorders = mShowKeyBorders,
            keyBackground = mKeyBackground,
            keyTextSize = mKeyTextSize.toFloat(),
            labelTextSize = mLabelTextSize.toFloat(),
            spaceBarTextSize = mSpaceBarTextSize.toFloat(),
            topSmallNumberSize = mTopSmallNumberSize,
            topSmallNumberMarginWidth = mTopSmallNumberMarginWidth,
            topSmallNumberMarginHeight = mTopSmallNumberMarginHeight,
            palette = palette
        )
    }

    fun vibrateIfNeeded() {
        feedbackManager.performHaptic(this)
    }

    fun performKeypressFeedback(keyCode: Int) {
        feedbackManager.performKeypressFeedback(this, keyCode)
    }

    fun performHapticHandleMove() {
        feedbackManager.performHapticHandleMove(this)
    }

    fun refreshFeedbackSystemState() {
        feedbackManager.refreshSystemState()
    }

    /**
     * Sets the state of the shift key of the keyboard, if any.
     * @param shifted whether or not to enable the state of the shift key
     * @return true if the shift key state changed, false if there was no change
     */
    private fun setShifted(shiftState: ShiftState) {
        if (mKeyboard?.setShifted(shiftState) == true) {
            invalidateAllKeys()
        }
    }

    /**
     * Returns the state of the shift key of the keyboard, if any.
     * @return true if the shift is in a pressed state, false otherwise
     */
    private fun isShifted(): Boolean {
        return (mKeyboard?.mShiftState ?: ShiftState.OFF) > ShiftState.OFF
    }

    private fun setPopupOffset(x: Int, y: Int) {
        mMiniKeyboardOffsetX = x
        mMiniKeyboardOffsetY = y
        if (mPreviewPopup.isShowing) {
            mPreviewPopup.dismiss()
        }
    }

    private fun adjustCase(label: CharSequence): CharSequence? {
        var newLabel: CharSequence? = label
        if (
            !newLabel.isNullOrEmpty()
            && mKeyboard!!.mShiftState != ShiftState.OFF
            && newLabel.length < 3
            && Character.isLowerCase(newLabel[0])
        ) {
            if (context.config.keyboardLanguage == LANGUAGE_TURKISH_Q) {
                newLabel = newLabel.toString().uppercase(Locale.forLanguageTag("tr"))
            } else {
                newLabel = newLabel.toString().uppercase(Locale.getDefault())
            }
        }
        return newLabel
    }

    public override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        if (mKeyboard == null) {
            setMeasuredDimension(0, 0)
        } else {
            var width = mKeyboard!!.mMinWidth
            if (MeasureSpec.getSize(widthMeasureSpec) < width + 10) {
                width = MeasureSpec.getSize(widthMeasureSpec)
            }
            setMeasuredDimension(width, mKeyboard!!.mHeight)
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        rebuildKeyDetector()
    }

    /**
     * Compute the average distance between adjacent keys (horizontally and vertically) and square it to get the proximity threshold. We use a square here and
     * in computing the touch distance from a key's center to avoid taking a square root.
     * @param keyboard
     */
    private fun computeProximityThreshold(keyboard: MyKeyboard?) {
        if (keyboard == null) {
            return
        }

        val keys = mKeys
        val length = keys.size
        var dimensionSum = 0
        for (i in 0 until length) {
            val key = keys[i]
            dimensionSum += Math.min(key.width, key.height) + key.gap
        }

        if (dimensionSum < 0 || length == 0) {
            return
        }

        mProximityThreshold = (dimensionSum * 1.4f / length).toInt()
        mProximityThreshold *= mProximityThreshold // Square it
    }

    public override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        keyboardRenderer.drawKeyboard(canvas, width, height, mMiniKeyboardOnScreen)
    }

    @SuppressLint("UseCompatLoadingForDrawables")
    private fun onBufferDraw() {
        if (mBuffer == null || mKeyboardChanged) {
            if (mBuffer == null || mKeyboardChanged && (mBuffer!!.width != width || mBuffer!!.height != height)) {
                // Make sure our bitmap is at least 1x1
                val width = Math.max(1, width)
                val height = Math.max(1, height)
                mBuffer = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                mCanvas = Canvas(mBuffer!!)
            }
            invalidateAllKeys()
            mKeyboardChanged = false
        }

        if (mKeyboard == null) {
            return
        }

        mCanvas!!.save()
        val canvas = mCanvas
        canvas!!.clipRect(mDirtyRect)
        val paint = mPaint
        val keys = mKeys
        paint.color = mTextColor
        val customTypeface = FontHelper.getTypeface(context)
        val smallLetterPaint = Paint().apply {
            set(paint)
            color = paint.color.adjustAlpha(0.8f)
            textSize = mTopSmallNumberSize
            typeface = customTypeface
        }

        canvas.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)

        val keyCount = keys.size
        for (i in 0 until keyCount) {
            val key = keys[i]
            if (key.x + key.width < mDirtyRect.left || key.x > mDirtyRect.right ||
                key.y + key.height < mDirtyRect.top || key.y > mDirtyRect.bottom) {
                continue
            }
            val code = key.code
            val label = adjustCase(key.label)?.toString()

            setupKeyBackground(key, code, canvas)
            val textColor = when {
                code == KEYCODE_ENTER -> Color.parseColor("#001D35")
                key.pressed -> mTextColor.adjustAlpha(0.7f)
                code == KEYCODE_SPACE && label.orEmpty().length > 1 -> mTextColor.adjustAlpha(HIGHER_ALPHA)
                else -> mTextColor
            }

            // Switch the character to uppercase if shift is pressed
            if (label?.isNotEmpty() == true) {
                val sublabel = key.keySublabel
                val isNumPad = mKeyboard?.isNumberPad == true

                if (sublabel.isNotEmpty()) {
                    paint.textSize = 24f * resources.displayMetrics.scaledDensity
                    paint.color = textColor
                    paint.typeface = Typeface.create(customTypeface, Typeface.NORMAL)

                    smallLetterPaint.textSize = 10.5f * resources.displayMetrics.scaledDensity
                    smallLetterPaint.color = textColor.adjustAlpha(0.7f)
                    smallLetterPaint.typeface = Typeface.create(customTypeface, Typeface.NORMAL)

                    val numWidth = paint.measureText(label)
                    val subWidth = smallLetterPaint.measureText(sublabel)
                    val gap = 8f * (resources.displayMetrics.widthPixels / 1080f)
                    val totalW = numWidth + gap + subWidth
                    val startX = (key.width - totalW) / 2f

                    val numBaseline = (key.height / 2f) + ((paint.textSize - paint.descent()) / 2f)
                    val subBaseline = (key.height / 2f) + ((smallLetterPaint.textSize - smallLetterPaint.descent()) / 2f)

                    canvas.drawText(label, startX + numWidth / 2f, numBaseline, paint)
                    canvas.drawText(sublabel, startX + numWidth + gap + subWidth / 2f, subBaseline, smallLetterPaint)
                } else {
                    // For characters, use large font. For labels like "Done", use small font.
                    if (code == KEYCODE_SPACE && key.label.length > 1) {
                        // Use smaller font size for current language label on space bar
                        paint.textSize = mSpaceBarTextSize.toFloat()
                        paint.typeface = customTypeface
                    } else if (label.length > 1) {
                        paint.textSize = mLabelTextSize.toFloat()
                        paint.typeface = Typeface.create(customTypeface, Typeface.BOLD)
                    } else if (isNumPad) {
                        paint.textSize = 24f * resources.displayMetrics.scaledDensity
                        paint.typeface = customTypeface
                    } else {
                        paint.textSize = mKeyTextSize.toFloat()
                        paint.typeface = customTypeface
                    }

                    paint.color = textColor

                    val rows = label.split("\n")
                    val textSize = paint.textSize
                    val startY =
                        (key.height / 2f) + ((textSize - paint.descent()) / 2f) - ((textSize / 2f) * (rows.size - 1))
                    rows.forEachIndexed { index, row ->
                        canvas.drawText(row, key.width / 2f, startY + textSize * index, paint)
                    }
                }

                if (
                    key.topSmallNumber.isNotEmpty()
                    && !(context.config.showNumbersRow && DIGIT_REGEX.matches(key.topSmallNumber))
                ) {
                    val bounds = Rect().also {
                        smallLetterPaint.getTextBounds(
                            key.topSmallNumber,
                            0,
                            key.topSmallNumber.length,
                            it
                        )
                    }

                    smallLetterPaint.color = if (key.pressed) {
                        textColor
                    } else {
                        mTextColor.adjustAlpha(0.65f)
                    }

                    canvas.drawText(
                        key.topSmallNumber,
                        key.width - bounds.width() / 2f - mTopSmallNumberMarginWidth,
                        mTopSmallNumberSize + mTopSmallNumberMarginHeight,
                        smallLetterPaint
                    )
                }

                // Draw secondary icons for label-based keys
                drawSecondaryIcon(key, canvas, textColor)

                // Turn off drop shadow
                paint.setShadowLayer(0f, 0f, 0f, 0)
            } else if (key.icon != null && mKeyboard != null) {
                if (code == KEYCODE_SHIFT) {
                    val drawableId = when (mKeyboard!!.mShiftState) {
                        ShiftState.OFF -> R.drawable.ic_caps_outline_vector
                        ShiftState.ON_ONE_CHAR -> R.drawable.ic_caps_vector
                        else -> R.drawable.ic_caps_underlined_vector
                    }
                    key.icon = resources.getDrawable(drawableId)
                }

                val isNumPad = mKeyboard?.isNumberPad == true
                if (code == KEYCODE_ENTER) {
                    val darkIconColor = Color.parseColor("#001D35")
                    key.icon!!.applyColorFilter(if (key.pressed) darkIconColor.adjustAlpha(0.7f) else darkIconColor)
                    key.secondaryIcon?.applyColorFilter(darkIconColor.adjustAlpha(0.6f))
                } else if (isNumPad && code == KEYCODE_DELETE) {
                    val darkIconColor = Color.parseColor("#2B1218")
                    key.icon!!.applyColorFilter(if (key.pressed) darkIconColor.adjustAlpha(0.7f) else darkIconColor)
                } else if (
                    code in arrayOf(
                        KEYCODE_DELETE,
                        KEYCODE_SHIFT,
                        KEYCODE_EMOJI_OR_LANGUAGE,
                        KEYCODE_POPUP_EMOJI,
                        KEYCODE_POPUP_SETTINGS
                    )
                ) {
                    key.icon!!.applyColorFilter(textColor)
                    key.secondaryIcon?.applyColorFilter(
                        if (key.pressed) {
                            textColor
                        } else {
                            mTextColor.adjustAlpha(0.6f)
                        }
                    )
                }

                val keyIcon = key.icon!!
                val secondaryIcon = key.secondaryIcon
                if (secondaryIcon != null) {
                    // When secondary icon exists, shrink main icon to 90%
                    val keyIconWidth = (keyIcon.intrinsicWidth * 0.9f).toInt()
                    val keyIconHeight = (keyIcon.intrinsicHeight * 0.9f).toInt()

                    val centerX = key.width / 2
                    val centerY = key.height / 2

                    val keyIconLeft = centerX - keyIconWidth / 2
                    val keyIconTop = centerY - keyIconHeight / 2

                    keyIcon.setBounds(
                        keyIconLeft,
                        keyIconTop,
                        keyIconLeft + keyIconWidth,
                        keyIconTop + keyIconHeight
                    )
                    keyIcon.draw(canvas)

                    drawSecondaryIcon(key, canvas, textColor)
                } else {
                    val drawableX = (key.width - keyIcon.intrinsicWidth) / 2
                    val drawableY = (key.height - keyIcon.intrinsicHeight) / 2
                    canvas.translate(drawableX.toFloat(), drawableY.toFloat())
                    keyIcon.setBounds(0, 0, keyIcon.intrinsicWidth, keyIcon.intrinsicHeight)
                    keyIcon.draw(canvas)
                    canvas.translate(-drawableX.toFloat(), -drawableY.toFloat())
                }
            }
            canvas.translate(-key.x.toFloat(), -key.y.toFloat())
        }

        // Overlay a dark rectangle to dim the keyboard
        if (mMiniKeyboardOnScreen) {
            paint.color = mKeyboardBackgroundColor.adjustAlpha(0.6f)
            canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), paint)
        }

        mCanvas!!.restore()
        mDrawPending = false
        mDirtyRect.setEmpty()
    }

    private fun setupKeyBackground(key: MyKeyboard.Key, keyCode: Int, canvas: Canvas) {
        val isNumPad = mKeyboard?.isNumberPad == true
        val keyBackground = when {
            keyCode == KEYCODE_ENTER -> getNumpadEnterBackground()
            isNumPad && keyCode == KEYCODE_DELETE -> getNumpadBackspaceBackground()
            isNumPad -> getPillKeyBackground()
            keyCode == KEYCODE_SPACE && key.label.length > 1 -> getSpaceKeyBackground()
            keyCode == MyKeyboard.KEYCODE_MODE_CHANGE -> getPillKeyBackground()
            else -> mKeyBackground
        }

        val bounds = keyBackground!!.bounds
        if (key.width != bounds.right || key.height != bounds.bottom) {
            keyBackground.setBounds(0, 0, key.width, key.height)
        }

        keyBackground.state = when {
            key.pressed -> intArrayOf(android.R.attr.state_pressed)
            key.focused -> intArrayOf(android.R.attr.state_focused)
            else -> intArrayOf()
        }

        if (keyCode == KEYCODE_ENTER || (isNumPad && keyCode == KEYCODE_DELETE)) {
            // Keep dedicated pastel color pills (blue for enter everywhere, pink for numpad backspace)
            keyBackground.clearColorFilter()
        } else if (key.focused) {
            val keyColor = if (key.pressed) {
                mPrimaryColor.adjustAlpha(0.8f)
            } else {
                mPrimaryColor
            }
            keyBackground.applyColorFilter(keyColor)
        } else {
            val keyColor = if (key.pressed) {
                mKeyColorPressed
            } else {
                mKeyColor
            }

            keyBackground.applyColorFilter(keyColor)
        }

        canvas.translate(key.x.toFloat(), key.y.toFloat())
        keyBackground.draw(canvas)
    }

    private fun getNumpadBackspaceBackground(): Drawable? {
        return resources.getDrawable(R.drawable.keyboard_numpad_backspace_background, context.theme)
    }

    private fun getNumpadEnterBackground(): Drawable? {
        return resources.getDrawable(R.drawable.keyboard_numpad_enter_background, context.theme)
    }

    private fun getSpaceKeyBackground(): Drawable? {
        if (mShowKeyBorders) {
            return mKeyBackground
        }

        val drawableId = if (mUsingSystemTheme) {
            R.drawable.keyboard_space_background_material
        } else {
            R.drawable.keyboard_space_background
        }

        return resources.getDrawable(drawableId, context.theme)
    }

    private fun getEnterKeyBackground(): Drawable? {
        val drawableId = if (mShowKeyBorders) {
            R.drawable.keyboard_enter_background_outlined
        } else {
            R.drawable.keyboard_enter_background
        }
        return resources.getDrawable(drawableId, context.theme)
    }

    private fun getPillKeyBackground(): Drawable? {
        val drawableId = if (mShowKeyBorders) {
            R.drawable.keyboard_pill_key_background_outlined
        } else {
            R.drawable.keyboard_pill_key_background
        }
        return resources.getDrawable(drawableId, context.theme)
    }

    private fun drawSecondaryIcon(key: MyKeyboard.Key, canvas: Canvas, textColor: Int) {
        val secondaryIcon = key.secondaryIcon ?: return
        secondaryIcon.applyColorFilter(
            if (key.pressed) textColor else mTextColor.adjustAlpha(0.6f)
        )
        val secondaryIconWidth = (secondaryIcon.intrinsicWidth * 0.5f).toInt()
        val secondaryIconHeight = (secondaryIcon.intrinsicHeight * 0.5f).toInt()
        val secondaryIconPaddingRight = 10
        val secondaryIconLeft = key.width - secondaryIconPaddingRight - secondaryIconWidth
        val secondaryIconRight = secondaryIconLeft + secondaryIconWidth
        val secondaryIconTop = 14
        val secondaryIconBottom = secondaryIconTop + secondaryIconHeight

        secondaryIcon.setBounds(
            secondaryIconLeft, secondaryIconTop, secondaryIconRight, secondaryIconBottom
        )
        secondaryIcon.draw(canvas)
    }

    fun hideClipboardPasteChip() {
        hideClipboardViews()
    }

    private fun handleClipboard() {
        if (mToolbarHolder != null && mPopupParent.id != R.id.mini_keyboard_view && context.config.showClipboardContent) {
            val isFieldEmpty = mOnKeyboardActionListener?.isInputFieldEmpty() ?: true
            if (!isFieldEmpty) {
                hideClipboardViews()
                return
            }

            val clipboardContent = context.getCurrentClip()
            if (clipboardContent?.isNotEmpty() == true) {
                keyboardViewBinding?.apply {
                    clipboardValue.apply {
                        text = clipboardContent
                        removeUnderlines()
                        setOnClickListener {
                            mOnKeyboardActionListener!!.onText(clipboardContent.toString())
                            vibrateIfNeeded()
                            hideClipboardViews()
                        }
                    }

                    toggleClipboardVisibility(true)
                }
            } else {
                hideClipboardViews()
            }
        } else {
            hideClipboardViews()
        }
    }

    private fun hideClipboardViews() {
        keyboardViewBinding?.apply {
            if (clipboardValue.visibility == View.GONE && clipboardClear.visibility == View.GONE) {
                return
            }
            clipboardValue.beGone()
            clipboardValue.alpha = 0f
            clipboardClear.beGone()
            clipboardClear.alpha = 0f
            syncToolbarSlotDistribution()
        }
    }

    private fun clearClipboardContent() {
        val clipboardManager =
            (context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager) ?: return
        if (isPiePlus()) {
            clipboardManager.clearPrimaryClip()
        } else {
            val clip = ClipData.newPlainText("", "")
            clipboardManager.setPrimaryClip(clip)
        }
    }

    private fun toggleClipboardVisibility(show: Boolean) {
        if (
            (show && keyboardViewBinding?.clipboardValue!!.alpha == 0f) ||
            (!show && keyboardViewBinding?.clipboardValue!!.alpha == 1f)
        ) {
            val newAlpha = if (show) 1f else 0f
            val animations = ArrayList<ObjectAnimator>()
            val clipboardValueAnimation = ObjectAnimator.ofFloat(
                keyboardViewBinding!!.clipboardValue, "alpha", newAlpha
            )
            animations.add(clipboardValueAnimation)

            val clipboardClearAnimation = ObjectAnimator.ofFloat(
                keyboardViewBinding!!.clipboardClear, "alpha", newAlpha
            )
            animations.add(clipboardClearAnimation)

            val animSet = AnimatorSet()
            animSet.playTogether(*animations.toTypedArray())
            animSet.duration = 150
            animSet.interpolator = AccelerateInterpolator()
            animSet.doOnStart {
                if (show) {
                    keyboardViewBinding?.clipboardValue?.beVisible()
                    keyboardViewBinding?.clipboardClear?.beVisible()
                    syncToolbarSlotDistribution()
                }
            }
            animSet.doOnEnd {
                if (!show) {
                    keyboardViewBinding?.clipboardValue?.beGone()
                    keyboardViewBinding?.clipboardClear?.beGone()
                    syncToolbarSlotDistribution()
                }
            }
            animSet.start()
        }
    }

    private fun getPressedKeyIndex(x: Int, y: Int): Int {
        val detector = mKeyDetector
        if (detector != null && mKeys.isNotEmpty()) {
            val keyIndex = detector.detectBestKeyIndex(x.toFloat(), y.toFloat())
            if (keyIndex != -1) {
                return keyIndex
            }
        }
        return PredictiveTouchTargetEngine.resolvePressedKeyIndex(mKeys, x, y)
    }

    // PointerTrackerDelegate implementation
    override fun getKeyAt(x: Int, y: Int): Int {
        return getPressedKeyIndex(x, y)
    }

    override fun getKey(keyIndex: Int): MyKeyboard.Key? {
        return mKeys.getOrNull(keyIndex)
    }

    override fun onKeyPressFeedback(key: MyKeyboard.Key) {
        mLastKeyPressedCode = key.code
        // Strict Channel Order on DOWN:
        // Channel 1: Visual pressed state (already executed via setKeyPressed + showPreview)
        // Channel 2: Haptic feedback
        feedbackManager.performHaptic(this)
        // Channel 3: Sound feedback
        feedbackManager.performSound(key.code)
        // Non-blocking listener notification
        mOnKeyboardActionListener?.onPress(key.code)
    }

    override fun getActivePointerCount(): Int = mPointerTrackerPool.getActivePointerCount()

    override fun getHysteresisFraction(): Float = PointerTrackerPool.DEFAULT_HYSTERESIS_FRACTION

    override fun getPhantomMoveFraction(): Float = PointerTrackerPool.DEFAULT_PHANTOM_MOVE_FRACTION

    override fun getTouchNoiseTimeThresholdMs(): Long = PointerTrackerPool.DEFAULT_TOUCH_NOISE_TIME_THRESHOLD_MS

    override fun getTouchNoiseDistanceThresholdPx(): Float = PointerTrackerPool.DEFAULT_TOUCH_NOISE_DISTANCE_THRESHOLD_PX

    override fun getLongPressTimeoutMs(): Long {
        return settingsCache.longPressDelayMs
    }

    override fun isGlideTypingEnabled(): Boolean = true

    override fun onKeyCommit(key: MyKeyboard.Key, touchX: Float, touchY: Float) {
        mOnKeyboardActionListener?.onKey(key.code)

        val orientation = resources.configuration.orientation
        val layoutId = "lang_${context.config.keyboardLanguage}"
        val rowHeight = if (key.height > 0) key.height else 1
        val rowIndex = mKeyDetector?.getRowIndex(key) ?: (key.y / rowHeight).coerceAtLeast(0)
        touchPersonalizationManager.onKeyCommitted(
            orientation = orientation,
            layoutId = layoutId,
            key = key,
            rowIndex = rowIndex,
            touchX = touchX,
            touchY = touchY
        )
    }

    override fun onKeyLongPress(key: MyKeyboard.Key, x: Float, y: Float): Boolean {
        if (mPopupLayout == 0) return false
        val handled = onLongPress(key, x)
        if (handled) {
            showPreview(NOT_A_KEY)
        }
        return handled
    }

    override fun onKeyRepeat(key: MyKeyboard.Key) {
        if (key.code != KEYCODE_SPACE) {
            mOnKeyboardActionListener?.onKey(key.code)
        }
    }

    override fun onSpaceSlide(dx: Float) {
        mSpaceAccumulatedDeltaX += dx
        if (mSpaceAccumulatedDeltaX < -mSpaceMoveThreshold) {
            val steps = (-mSpaceAccumulatedDeltaX / mSpaceMoveThreshold).toInt()
            for (i in 0 until steps) {
                mOnKeyboardActionListener?.moveCursorLeft()
            }
            mSpaceAccumulatedDeltaX += steps * mSpaceMoveThreshold
        } else if (mSpaceAccumulatedDeltaX > mSpaceMoveThreshold) {
            val steps = (mSpaceAccumulatedDeltaX / mSpaceMoveThreshold).toInt()
            for (i in 0 until steps) {
                mOnKeyboardActionListener?.moveCursorRight()
            }
            mSpaceAccumulatedDeltaX -= steps * mSpaceMoveThreshold
        }
    }

    override fun setKeyPressed(keyIndex: Int, pressed: Boolean) {
        if (keyIndex in mKeys.indices) {
            val key = mKeys[keyIndex]
            val wasPressed = key.pressed
            key.pressed = pressed
            if (pressed) {
                keyboardRenderer.invalidateKey(keyIndex)
            } else if (wasPressed) {
                keyboardRenderer.onKeyReleased(keyIndex)
            }
        }
    }

    override fun showPreview(keyIndex: Int) {
        if (mPopupParent.id == R.id.mini_keyboard_view && keyIndex != NOT_A_KEY) {
            return
        }

        if (!settingsCache.showPopupOnKeypress) {
            keyboardRenderer.dismissInViewPreview()
            return
        }

        if (keyIndex == NOT_A_KEY) {
            keyboardRenderer.dismissInViewPreview()
        } else {
            val key = getKey(keyIndex)
            if (key != null && (key.code < 0 || key.code == KEYCODE_SPACE || key.code == KEYCODE_ENTER || key.icon != null)) {
                keyboardRenderer.dismissInViewPreview()
                return
            }
            keyboardRenderer.showInViewPreview(keyIndex)
        }
    }

    override fun dismissPreviewForKey(keyIndex: Int) {
        if (keyIndex == NOT_A_KEY || keyboardRenderer.activePreviewKeyIndex != keyIndex) {
            return
        }
        val topActiveIdx = mPointerTrackerPool.getTopActiveKeyIndex()
        if (topActiveIdx != NOT_A_KEY && topActiveIdx != keyIndex) {
            showPreview(topActiveIdx)
        } else {
            keyboardRenderer.dismissInViewPreview()
        }
    }

    private fun detectAndSendKey(index: Int, x: Int, y: Int, eventTime: Long) {
        if (index != NOT_A_KEY && index in mKeys.indices) {
            val key = mKeys[index]
            mOnKeyboardActionListener?.onKey(key.code)
            mLastTapTime = eventTime
        }
    }

    private fun showKey(keyIndex: Int) {
        val previewPopup = mPreviewPopup
        val keys = mKeys
        if (keyIndex < 0 || keyIndex >= mKeys.size) {
            return
        }

        val key = keys[keyIndex]
        if (key.code == KEYCODE_SPACE) return // no popup for the language label
        if (key.icon != null) {
            mPreviewText!!.setCompoundDrawables(null, null, null, key.icon)
        } else {
            val customTypeface = FontHelper.getTypeface(context)
            if (key.label.length > 1) {
                mPreviewText!!.setTextSize(TypedValue.COMPLEX_UNIT_PX, mKeyTextSize.toFloat())
                mPreviewText!!.typeface = Typeface.create(customTypeface, Typeface.BOLD)
            } else {
                mPreviewText!!.setTextSize(
                    TypedValue.COMPLEX_UNIT_PX,
                    mPreviewTextSizeLarge.toFloat()
                )
                mPreviewText!!.typeface = customTypeface
            }

            mPreviewText!!.setCompoundDrawables(null, null, null, null)
            try {
                mPreviewText!!.text = adjustCase(key.label)
            } catch (ignored: Exception) {
            }
        }

        val previewBackground = mPreviewText!!.background as LayerDrawable
        previewBackground.findDrawableByLayerId(R.id.button_background_shape)
            .applyColorFilter(mBackgroundColor)
        previewBackground.findDrawableByLayerId(R.id.button_background_stroke)
            .applyColorFilter(mStrokeColor)
        mPreviewText!!.background = previewBackground

        mPreviewText!!.setTextColor(mTextColor)
        mPreviewText!!.measure(
            MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED),
            MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        )
        val targetWidth = (key.width * 0.78f).toInt().coerceAtLeast(36)
        val popupWidth = Math.max(mPreviewText!!.measuredWidth + 12, targetWidth)
        val popupHeight = (mPreviewHeight * 0.78f).toInt().coerceAtLeast(40)
        val lp = mPreviewText!!.layoutParams
        lp?.width = popupWidth
        lp?.height = popupHeight

        mPopupPreviewX = key.x + (key.width - popupWidth) / 2
        mPopupPreviewY = key.y - popupHeight

        mHandler?.removeMessages(MSG_REMOVE_PREVIEW)
        getLocationInWindow(mCoordinates)
        mCoordinates[0] += mMiniKeyboardOffsetX // Offset may be zero
        mCoordinates[1] += mMiniKeyboardOffsetY // Offset may be zero

        // Set the preview background state
        mPreviewText!!.background.state = if (key.popupResId != 0) {
            LONG_PRESSABLE_STATE_SET
        } else {
            EMPTY_STATE_SET
        }

        mPopupPreviewX += mCoordinates[0]
        mPopupPreviewY += mCoordinates[1]

        // If the popup cannot be shown above the key, put it on the side
        getLocationOnScreen(mCoordinates)
        if (mPopupPreviewY + mCoordinates[1] < 0) {
            // If the key you're pressing is on the left side of the keyboard, show the popup on
            // the right, offset by enough to see at least one key to the left/right.
            if (key.x + key.width <= width / 2) {
                mPopupPreviewX += (key.width * 2.5).toInt()
            } else {
                mPopupPreviewX -= (key.width * 2.5).toInt()
            }
            mPopupPreviewY += popupHeight
        }

        if (
            key.label.isNotEmpty()
            && key.code != KEYCODE_MODE_CHANGE
            && key.code != KEYCODE_SYMBOLS_MODE_CHANGE
            && key.code != KEYCODE_SHIFT
        ) {
            previewPopup.width = popupWidth
            previewPopup.height = popupHeight
            if (previewPopup.isShowing) {
                previewPopup.update(mPopupPreviewX, mPopupPreviewY, popupWidth, popupHeight)
            } else {
                try {
                    previewPopup.showAtLocation(
                        mPopupParent,
                        Gravity.NO_GRAVITY,
                        mPopupPreviewX,
                        mPopupPreviewY
                    )
                } catch (ignored: Exception) {
                }
            }
            mPreviewText!!.visibility = VISIBLE
        } else {
            if (previewPopup.isShowing) {
                try {
                    previewPopup.dismiss()
                } catch (ignored: Exception) {
                }
            }
        }
    }

    /**
     * Requests a redraw of the entire keyboard. Calling [.invalidate] is not sufficient because the keyboard renders the keys to an off-screen buffer and
     * an invalidate() only draws the cached buffer.
     */
    fun invalidateAllKeys() {
        val w = if (width > 0) width else mKeyboard?.mMinWidth ?: 0
        val h = if (height > 0) height else mKeyboard?.mHeight ?: 0
        keyboardRenderer.precompute(mKeys, mKeyboard, w, h, isShifted())
        invalidate()
    }

    /**
     * Invalidates only the dirty rectangle of the specified key.
     */
    fun invalidateKey(keyIndex: Int) {
        if (keyIndex in mKeys.indices) {
            keyboardRenderer.invalidateKey(keyIndex)
        }
    }

    private fun openPopupIfRequired(me: MotionEvent): Boolean {
        // Check if we have a popup layout specified first.
        if (mPopupLayout == 0) {
            return false
        }

        if (mCurrentKey < 0 || mCurrentKey >= mKeys.size) {
            return false
        }

        val popupKey = mKeys[mCurrentKey]
        val result = onLongPress(popupKey, me.x)
        if (result) {
            if (mLastCharacterSentOnDown != null) {
                mOnKeyboardActionListener?.onKey(KEYCODE_DELETE)
                mLastCharacterSentOnDown = null
            }
            mAbortKey = true
            showPreview(NOT_A_KEY)
        }

        return result
    }

    /**
     * Called when a key is long pressed. By default this will open any popup keyboard associated with this key through the attributes
     * popupLayout and popupCharacters.
     * @param popupKey the key that was long pressed
     * @param touchX touch horizontal coordinate
     * @return true if the long press is handled, false otherwise.
     */
    private fun onLongPress(popupKey: MyKeyboard.Key, touchX: Float): Boolean {
        if (popupKey.code == KEYCODE_SPACE) {
            return onSpaceBarLongPressed()
        } else if (popupKey.code == KEYCODE_EMOJI_OR_LANGUAGE) {
            return onEmojiOrLanguageLongPressed()
        } else {
            val popupKeyboardId = popupKey.popupResId
            if (popupKeyboardId != 0) {
                mMiniKeyboardContainer = mMiniKeyboardCache[popupKey]

                // For 'number' and 'phone' keyboards the count of popup keys might be bigger than count of keys in the main keyboard.
                // And therefore the width of the key might be smaller than width declared in MyKeyboard.Key.width for the main keyboard.
                val popupKeyWidth = if (popupKey.popupCharacters != null) {
                    popupKey.calcKeyWidth(containerWidth = mMiniKeyboardContainer?.measuredWidth ?: width)
                } else {
                    popupKey.width
                }

                if (mMiniKeyboardContainer == null) {
                    val inflater =
                        context.getSystemService(Context.LAYOUT_INFLATER_SERVICE) as LayoutInflater
                    keyboardPopupBinding = KeyboardPopupKeyboardBinding.inflate(inflater).apply {
                        mMiniKeyboardContainer = root
                        mMiniKeyboard = miniKeyboardView
                    }

                    val keyboard = if (popupKey.popupCharacters != null) {
                        MyKeyboard(
                            context = context,
                            layoutTemplateResId = popupKeyboardId,
                            characters = popupKey.popupCharacters!!,
                            keyWidth = popupKeyWidth
                        )
                    } else {
                        MyKeyboard(context, popupKeyboardId, 0)
                    }
                    mMiniKeyboard!!.setKeyboard(keyboard)
                    mPopupParent = this
                    mMiniKeyboardContainer!!.measure(
                        MeasureSpec.makeMeasureSpec(width, MeasureSpec.AT_MOST),
                        MeasureSpec.makeMeasureSpec(height, MeasureSpec.AT_MOST)
                    )
                    mMiniKeyboardCache[popupKey] = mMiniKeyboardContainer
                } else {
                    mMiniKeyboard =
                        mMiniKeyboardCache[popupKey]?.let(KeyboardPopupKeyboardBinding::bind)?.miniKeyboardView
                }

                getLocationInWindow(mCoordinates)
                mPopupX = popupKey.x
                mPopupY = popupKey.y

                // Use popupCharacters length if available, otherwise use actual key count from the loaded keyboard
                val popupKeyCount = popupKey.popupCharacters?.length ?: mMiniKeyboard!!.mKeys.size
                val widthToUse = mMiniKeyboardContainer!!.measuredWidth - (popupKeyCount / 2) * popupKeyWidth
                mPopupX = mPopupX + popupKeyWidth - widthToUse
                mPopupY -= mMiniKeyboardContainer!!.measuredHeight
                val x = mPopupX + mCoordinates[0]
                val y = mPopupY + mCoordinates[1]
                val xOffset = Math.max(0, x)
                mMiniKeyboard!!.setPopupOffset(xOffset, y)

                // make sure we highlight the proper key right after long pressing it, before any ACTION_MOVE event occurs
                val miniKeyboardX = if (xOffset + mMiniKeyboard!!.measuredWidth <= measuredWidth) {
                    xOffset
                } else {
                    measuredWidth - mMiniKeyboard!!.measuredWidth
                }

                val keysCnt = mMiniKeyboard!!.mKeys.size
                var selectedKeyIndex =
                    Math.floor((touchX - miniKeyboardX) / popupKeyWidth.toDouble()).toInt()
                if (keysCnt > MAX_KEYS_PER_MINI_ROW) {
                    selectedKeyIndex += MAX_KEYS_PER_MINI_ROW
                }
                selectedKeyIndex = Math.max(0, Math.min(selectedKeyIndex, keysCnt - 1))

                for (i in 0 until keysCnt) {
                    mMiniKeyboard!!.mKeys[i].focused = i == selectedKeyIndex
                }

                mMiniKeyboardSelectedKeyIndex = selectedKeyIndex
                mMiniKeyboard!!.invalidateAllKeys()

                val miniShiftStatus = if (isShifted()) ShiftState.ON_PERMANENT else ShiftState.OFF
                mMiniKeyboard!!.setShifted(miniShiftStatus)
                mPopupKeyboard.contentView = mMiniKeyboardContainer
                mPopupKeyboard.width = mMiniKeyboardContainer!!.measuredWidth
                mPopupKeyboard.height = mMiniKeyboardContainer!!.measuredHeight
                mPopupKeyboard.showAtLocation(this, Gravity.NO_GRAVITY, x, y)
                mMiniKeyboardOnScreen = true
                invalidateAllKeys()
                return true
            }
        }
        return false
    }

    override fun onTouchEvent(me: MotionEvent): Boolean {
        val action = me.actionMasked

        // handle moving between alternative popup characters by swiping
        if (mPopupKeyboard.isShowing) {
            when (action) {
                MotionEvent.ACTION_MOVE -> {
                    if (mMiniKeyboard != null) {
                        val coords = intArrayOf(0, 0)
                        mMiniKeyboard!!.getLocationOnScreen(coords)
                        val keysCnt = mMiniKeyboard!!.mKeys.size
                        val lastRowKeyCount = if (keysCnt > MAX_KEYS_PER_MINI_ROW) {
                            Math.max(keysCnt % MAX_KEYS_PER_MINI_ROW, 1)
                        } else {
                            keysCnt
                        }

                        val widthPerKey = if (keysCnt > MAX_KEYS_PER_MINI_ROW) {
                            mMiniKeyboard!!.width / MAX_KEYS_PER_MINI_ROW
                        } else {
                            mMiniKeyboard!!.width / lastRowKeyCount
                        }

                        var selectedKeyIndex =
                            Math.floor((me.x - coords[0]) / widthPerKey.toDouble()).toInt()
                        if (keysCnt > MAX_KEYS_PER_MINI_ROW) {
                            selectedKeyIndex = Math.max(0, selectedKeyIndex)
                            selectedKeyIndex += MAX_KEYS_PER_MINI_ROW
                        }

                        selectedKeyIndex = Math.max(0, Math.min(selectedKeyIndex, keysCnt - 1))
                        if (selectedKeyIndex != mMiniKeyboardSelectedKeyIndex) {
                            for (i in 0 until keysCnt) {
                                mMiniKeyboard!!.mKeys[i].focused = i == selectedKeyIndex
                            }
                            mMiniKeyboardSelectedKeyIndex = selectedKeyIndex
                            mMiniKeyboard!!.invalidateAllKeys()
                        }

                        if (coords[0] > 0 || coords[1] > 0) {
                            if (coords[0] - me.x > mPopupMaxMoveDistance ||
                                me.x - (coords[0] + mMiniKeyboard!!.measuredWidth) > mPopupMaxMoveDistance
                            ) {
                                dismissPopupKeyboard()
                            }
                        }
                    }
                }

                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    mMiniKeyboard?.mKeys?.firstOrNull { it.focused }?.apply {
                        mOnKeyboardActionListener?.onKey(code)
                    }
                    mMiniKeyboardSelectedKeyIndex = -1
                    dismissPopupKeyboard()
                    mPointerTrackerPool.cancelAll()
                }
            }
            return true
        }

        if (mMiniKeyboardOnScreen && action != MotionEvent.ACTION_CANCEL) {
            return true
        }

        if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_POINTER_DOWN) {
            keyboardRenderer.recordTouchDown(me.eventTime)
        }

        val handled = mPointerTrackerPool.processTouchEvent(me, mVerticalCorrection)

        if (action == MotionEvent.ACTION_UP) {
            mSpaceAccumulatedDeltaX = 0f
            mCursorControlActive = false
            mOnKeyboardActionListener?.onActionUp()
        } else if (action == MotionEvent.ACTION_CANCEL) {
            mSpaceAccumulatedDeltaX = 0f
            mCursorControlActive = false
            dismissPopupKeyboard()
            mOnKeyboardActionListener?.onCancel()
        }

        return handled
    }

    private fun repeatKey(): Boolean {
        val key = mKeys[mRepeatKeyIndex]
        if (key.code != KEYCODE_SPACE) {
            detectAndSendKey(mCurrentKey, key.x, key.y, mLastTapTime)
        }
        return true
    }

    private fun setCurrentKeyPressed(pressed: Boolean) {
        mKeys.getOrNull(mCurrentKey)?.pressed = pressed
        invalidateKey(mCurrentKey)
    }

    fun closeClipboardManager() {
        keyboardViewBinding?.apply {
            clipboardManagerHolder.beGone()
            suggestionsHolder.showAllInlineContentViews()
        }
    }

    private fun openClipboardManager() {
        keyboardViewBinding?.apply {
            clipboardManagerHolder.beVisible()
            suggestionsHolder.hideAllInlineContentViews()
        }
        setupStoredClips()
    }

    private fun onSpaceBarLongPressed(): Boolean {
        if (mCursorControlActive) return false
        val languages = context.getKeyboardLanguagesRadioItems()
        if (languages.size <= 1) return false
        setCurrentKeyPressed(false)
        mRepeatKeyIndex = NOT_A_KEY
        mHandler?.removeMessages(MSG_REPEAT)
        vibrateIfNeeded()
        SwitchLanguageDialog(this) {
            mOnKeyboardActionListener?.reloadKeyboard()
        }
        return true
    }

    private fun onEmojiOrLanguageLongPressed(): Boolean {
        setCurrentKeyPressed(false)
        if (context.config.showEmojiKey) {
            openEmojiPalette()
        } else {
            SwitchLanguageDialog(this) {
                mOnKeyboardActionListener?.reloadKeyboard()
            }
        }

        return true
    }

    private fun setupStoredClips() {
        ensureBackgroundThread {
            val clips = ArrayList<ListItem>()
            val rawClipboard = context.getCurrentClip()?.trim()
            val clipboardContent = if (!rawClipboard.isNullOrEmpty()) rawClipboard else null

            val rawPinnedClips = context.clipsDB.getClips()
            // Deduplicate pinned clips by value, preserving most recent (highest id / order by id desc)
            val seenValues = HashSet<String>()
            val pinnedClips = ArrayList<Clip>()
            for (clip in rawPinnedClips) {
                val cleanVal = clip.value.trim()
                if (cleanVal.isNotEmpty() && seenValues.add(cleanVal)) {
                    pinnedClips.add(clip)
                }
            }

            val isCurrentClipPinnedToo = clipboardContent != null && seenValues.contains(clipboardContent)

            if (!isCurrentClipPinnedToo && clipboardContent != null) {
                val section = ClipsSectionLabel(context.getString(R.string.clipboard_current), true)
                clips.add(section)

                val clip = Clip(-1, clipboardContent)
                clips.add(clip)
            }

            if (pinnedClips.isNotEmpty()) {
                val section = ClipsSectionLabel(context.getString(R.string.clipboard_pinned), false)
                clips.add(section)
                clips.addAll(pinnedClips)
            }

            Handler(Looper.getMainLooper()).post {
                setupClipsAdapter(clips)
            }
        }
    }

    private fun setupClipsAdapter(clips: ArrayList<ListItem>) {
        keyboardViewBinding?.apply {
            clipboardContentPlaceholder1.beVisibleIf(clips.isEmpty())
            clipboardContentPlaceholder2.beVisibleIf(clips.isEmpty())
            clipsList.beVisibleIf(clips.isNotEmpty())
        }

        val refreshClipsListener = object : RefreshClipsListener {
            override fun refreshClips() {
                setupStoredClips()
            }
        }

        val adapter = ClipsKeyboardAdapter(
            context = safeStorageContext,
            items = clips,
            refreshClipsListener = refreshClipsListener
        ) { clip ->
            mOnKeyboardActionListener!!.onText(clip.value)
            vibrateIfNeeded()
        }

        keyboardViewBinding?.clipsList?.adapter = adapter
    }

    fun setBottomSystemInset(bottomInsetPx: Int) {
        mBottomSystemInsetPx = bottomInsetPx.coerceAtLeast(0)
        if (keyboardViewBinding?.emojiPaletteHolder?.visibility == View.VISIBLE) {
            applyExpandedEmojiPanelHeight()
        }
    }

    private fun applyExpandedEmojiPanelHeight() {
        val holder = keyboardViewBinding?.emojiPaletteHolder ?: return
        val targetTotalHeightPx = resources.getDimensionPixelSize(R.dimen.emoji_panel_total_height)
        val minHeightPx = resources.getDimensionPixelSize(R.dimen.keyboard_view_height) +
            resources.getDimensionPixelSize(R.dimen.toolbar_height)
        val screenHeightPx = resources.displayMetrics.heightPixels
        val expandedHeight = computeExpandedEmojiPanelHeightPx(
            targetTotalHeightPx = targetTotalHeightPx,
            bottomNavInsetPx = mBottomSystemInsetPx,
            screenHeightPx = screenHeightPx,
            minHeightPx = minHeightPx
        )
        val params = holder.layoutParams
        if (params != null && params.height != expandedHeight) {
            params.height = expandedHeight
            holder.layoutParams = params
        }
    }

    private fun bindEmojiPaletteControls() {
        keyboardViewBinding?.apply {
            emojiPaletteClose.setOnClickListener {
                vibrateIfNeeded()
                closeEmojiPalette()
            }

            emojiSearchBar.setOnClickListener {
                vibrateIfNeeded()
                openEmojiSearchMode()
            }

            emojiSearchBack.setOnClickListener {
                vibrateIfNeeded()
                closeEmojiSearchMode(reopenPalette = true)
            }

            emojiSearchClear.setOnClickListener {
                vibrateIfNeeded()
                clearEmojiSearchQuery()
            }

            emojiPaletteModeChange.setOnClickListener {
                vibrateIfNeeded()
                closeEmojiPalette()
            }

            emojiPaletteBackspace.setOnTouchListener { view, event ->
                when (event.action) {
                    MotionEvent.ACTION_DOWN -> {
                        view.isPressed = true
                        mRepeatKeyIndex = mKeys.indexOfFirst { it.code == KEYCODE_DELETE }
                        mCurrentKey = mRepeatKeyIndex
                        vibrateIfNeeded()
                        mOnKeyboardActionListener?.onKey(KEYCODE_DELETE)
                        // setup repeating backspace
                        mHandler?.let { handler ->
                            handler.removeMessages(MSG_REPEAT)
                            val msg = handler.obtainMessage(MSG_REPEAT)
                            handler.sendMessageDelayed(msg, REPEAT_START_DELAY.toLong())
                        }
                        true
                    }

                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        mHandler?.removeMessages(MSG_REPEAT)
                        mRepeatKeyIndex = NOT_A_KEY
                        view.isPressed = false
                        false
                    }

                    else -> false
                }
            }
        }
    }

    private fun setupEmojiPalette(toolbarColor: Int, backgroundColor: Int, textColor: Int, isDark: Boolean) {
        val emojiPanelBg = if (isDark) ContextCompat.getColor(context, R.color.emoji_panel_bg) else backgroundColor
        val emojiNavBg = if (isDark) ContextCompat.getColor(context, R.color.emoji_nav_bg) else toolbarColor
        val emojiBackTint = if (isDark) ContextCompat.getColor(context, R.color.emoji_category_unselected_icon) else textColor
        val searchIconTint = if (isDark) ContextCompat.getColor(context, R.color.emoji_section_heading) else textColor.adjustAlpha(0.7f)
        keyboardViewBinding?.apply {
            emojiPaletteTopBar.background = ColorDrawable(emojiNavBg)
            emojiContentHolder.background = ColorDrawable(emojiPanelBg)
            emojiPaletteHolder.background = ColorDrawable(emojiPanelBg)
            emojiPaletteClose.applyColorFilter(emojiBackTint)
            emojiSearchIcon.applyColorFilter(searchIconTint)
            emojiSearchStripIcon.applyColorFilter(searchIconTint)
            emojiSearchBack.applyColorFilter(emojiBackTint)
            emojiSearchClear.applyColorFilter(emojiBackTint)
            emojiSearchStripHolder.background = ColorDrawable(emojiNavBg)
            emojiSearchInputText.setTextColor(if (isDark) ContextCompat.getColor(context, R.color.emoji_category_selected_bg) else textColor)

            emojiPaletteBottomBar.background = ColorDrawable(emojiNavBg)
            emojiPaletteModeChange.setTextColor(textColor)
            emojiPaletteBackspace.applyColorFilter(textColor)
        }
        bindEmojiPaletteControls()
        setupEmojis()
    }

    fun openEmojiPalette() {
        dismissPopupKeyboard()
        isEmojiSearchMode = false
        mEmojiSearchQuery = ""
        bindEmojiPaletteControls()
        keyboardViewBinding?.apply {
            emojiSearchStripHolder.beGone()
            applyExpandedEmojiPanelHeight()
            toolbarHolder.beGone()
            emojiPaletteHolder.animate().cancel()
            emojiPaletteHolder.alpha = 0f
            emojiPaletteHolder.beVisible()
            emojiPaletteHolder.animate()
                .alpha(1f)
                .setDuration(EMOJI_PANEL_FADE_DURATION_MS)
                .start()
            suggestionsHolder.beGone()
        }
        setupEmojis()
    }

    fun openEmojiSearchMode() {
        dismissPopupKeyboard()
        isEmojiSearchMode = true
        mEmojiSearchQuery = ""
        bindEmojiPaletteControls()
        ensureEmojiSearchAdapter()
        keyboardViewBinding?.apply {
            emojiPaletteHolder.animate().cancel()
            emojiPaletteHolder.beGone()
            toolbarHolder.beGone()
            emojiSearchInputText.text = ""
            emojiSearchClear.beGone()
            emojiSearchStripHolder.beVisible()
            suggestionsHolder.beGone()
        }
        if (mLoadedEmojis.isEmpty()) {
            ensureBackgroundThread {
                val fullList = parseRawEmojiSpecsFile(context, EMOJI_SPEC_FILE_PATH)
                val systemFontPaint = Paint().apply { typeface = Typeface.DEFAULT }
                val filtered = fullList.filter { emoji ->
                    systemFontPaint.hasGlyph(emoji.emoji) || isEmojiSupportedByCompat(emoji.emoji)
                }
                Handler(Looper.getMainLooper()).post {
                    mLoadedEmojis = filtered
                    if (isEmojiSearchMode) {
                        updateEmojiSearchResults()
                    }
                }
            }
        } else {
            updateEmojiSearchResults()
        }
    }

    fun closeEmojiSearchMode(reopenPalette: Boolean = true) {
        if (!isEmojiSearchMode && keyboardViewBinding?.emojiSearchStripHolder?.visibility != View.VISIBLE) {
            return
        }
        isEmojiSearchMode = false
        mEmojiSearchQuery = ""
        keyboardViewBinding?.apply {
            emojiSearchStripHolder.beGone()
            emojiSearchInputText.text = ""
            emojiSearchClear.beGone()
        }
        if (reopenPalette) {
            openEmojiPalette()
        } else {
            keyboardViewBinding?.apply {
                if (!context.isDeviceLocked) {
                    toolbarHolder.beVisible()
                }
                syncToolbarSlotDistribution()
            }
        }
    }

    fun appendEmojiSearchChar(ch: Char) {
        if (!isEmojiSearchMode) return
        if (mEmojiSearchQuery.length >= 32) return
        mEmojiSearchQuery += ch
        updateEmojiSearchResults()
    }

    fun deleteEmojiSearchChar() {
        if (!isEmojiSearchMode || mEmojiSearchQuery.isEmpty()) return
        mEmojiSearchQuery = mEmojiSearchQuery.dropLast(1)
        updateEmojiSearchResults()
    }

    fun clearEmojiSearchQuery() {
        mEmojiSearchQuery = ""
        updateEmojiSearchResults()
    }

    fun commitFirstEmojiSearchResult(): Boolean {
        val first = mEmojiSearchResultsAdapter?.items?.firstOrNull() ?: return false
        mOnKeyboardActionListener?.onText(first.emoji)
        vibrateIfNeeded()
        context.config.addRecentEmoji(first.emoji)
        return true
    }

    private fun ensureEmojiSearchAdapter() {
        val list = keyboardViewBinding?.emojiSearchResultsList ?: return
        if (list.layoutManager == null) {
            list.layoutManager = androidx.recyclerview.widget.LinearLayoutManager(
                context,
                androidx.recyclerview.widget.LinearLayoutManager.HORIZONTAL,
                false
            )
        }
        if (mEmojiSearchResultsAdapter == null) {
            mEmojiSearchResultsAdapter = EmojiSearchResultsAdapter(safeStorageContext) { emoji ->
                mOnKeyboardActionListener?.onText(emoji.emoji)
                vibrateIfNeeded()
                context.config.addRecentEmoji(emoji.emoji)
            }
        }
        if (list.adapter !== mEmojiSearchResultsAdapter) {
            list.adapter = mEmojiSearchResultsAdapter
        }
    }

    private fun updateEmojiSearchResults() {
        val binding = keyboardViewBinding ?: return
        ensureEmojiSearchAdapter()
        binding.emojiSearchInputText.text = mEmojiSearchQuery
        binding.emojiSearchClear.beVisibleIf(mEmojiSearchQuery.isNotEmpty())

        val source = if (mLoadedEmojis.isNotEmpty()) mLoadedEmojis else parseRawEmojiSpecsFile(context, EMOJI_SPEC_FILE_PATH)
        val results = if (mEmojiSearchQuery.isBlank()) {
            val recent = context.config.recentlyUsedEmojis.mapNotNull { raw ->
                source.firstOrNull { it.emoji == raw }
            }
            val recentSet = recent.mapTo(HashSet()) { it.emoji }
            (recent + source.filterNot { it.emoji in recentSet }).take(40)
        } else {
            searchEmojis(source, mEmojiSearchQuery, limit = 80)
        }

        mEmojiSearchResultsAdapter?.updateItems(results)
        binding.emojiSearchResultsList.beVisibleIf(results.isNotEmpty())
        binding.emojiSearchEmpty.beVisibleIf(results.isEmpty() && mEmojiSearchQuery.isNotBlank())
        if (results.isNotEmpty()) {
            binding.emojiSearchResultsList.scrollToPosition(0)
        }
    }

    private fun closeEmojiPalette() {
        isEmojiSearchMode = false
        mEmojiSearchQuery = ""
        keyboardViewBinding?.apply {
            emojiPaletteHolder.animate().cancel()
            emojiPaletteHolder.alpha = 1f
            emojiPaletteHolder.beGone()
            emojiSearchStripHolder.beGone()
            if ((emojisList.adapter?.itemCount ?: 0) > 0) {
                emojisList.scrollToPosition(0)
            }
            if (!context.isDeviceLocked) {
                toolbarHolder.beVisible()
            }
            syncToolbarSlotDistribution()
        }
    }

    private fun isEmojiSupportedByCompat(emoji: String): Boolean {
        return try {
            EmojiCompat.isConfigured() &&
                EmojiCompat.get().loadState == EmojiCompat.LOAD_STATE_SUCCEEDED &&
                EmojiCompat.get().getEmojiMatch(emoji, emojiCompatMetadataVersion) == EMOJI_SUPPORTED
        } catch (_: IllegalStateException) {
            false
        }
    }

    private fun setupEmojis() {
        val generation = mEmojiLoadGeneration.incrementAndGet()
        ensureBackgroundThread {
            val fullEmojiList = parseRawEmojiSpecsFile(context, EMOJI_SPEC_FILE_PATH)
            val systemFontPaint = Paint().apply {
                typeface = Typeface.DEFAULT
            }

            val emojis = fullEmojiList.filter { emoji ->
                systemFontPaint.hasGlyph(emoji.emoji) || isEmojiSupportedByCompat(emoji.emoji)
            }

            Handler(Looper.getMainLooper()).post {
                if (generation == mEmojiLoadGeneration.get()) {
                    setupEmojiAdapter(emojis)
                }
            }
        }
    }

    // For Vietnamese - Telex
    private fun setupLanguageTelex() {
        ensureBackgroundThread {
            parseRawJsonSpecsFile(context, LANGUAGE_VN_TELEX)
        }
    }

    private fun prepareEmojiCategories(emojis: List<EmojiData>): Map<String, List<EmojiData>> {
        val recentEmojis = context.config.recentlyUsedEmojis
            .mapNotNull { emoji ->
                val emojiData = emojis.firstOrNull { it.emoji == emoji }
                emojiData?.copy(category = RECENTLY_USED_EMOJIS)
            }

        return (recentEmojis + emojis).groupBy { it.category }
    }

    private fun prepareEmojiItems(categories: Map<String, List<EmojiData>>): List<EmojisAdapter.Item> {
        val emojiItems = mutableListOf<EmojisAdapter.Item>()
        categories.entries.forEach { (category, emojis) ->
            emojiItems.add(EmojisAdapter.Item.Category(category))
            emojiItems.addAll(emojis.map(EmojisAdapter.Item::Emoji))
        }

        return emojiItems
    }

    private fun setupEmojiAdapter(emojis: List<EmojiData>) {
        mLoadedEmojis = emojis
        val binding = keyboardViewBinding ?: return
        val emojiCategories = prepareEmojiCategories(emojis)
        val initialEmojiItems = prepareEmojiItems(emojiCategories)

        val emojiLayoutManager = androidx.recyclerview.widget.GridLayoutManager(
            context,
            EMOJI_GRID_SPAN_COUNT
        ).apply {
            spanSizeLookup = object : androidx.recyclerview.widget.GridLayoutManager.SpanSizeLookup() {
                override fun getSpanSize(position: Int): Int {
                    val currentItems = (binding.emojisList.adapter as? EmojisAdapter)?.items ?: initialEmojiItems
                    return if (currentItems.getOrNull(position) is EmojisAdapter.Item.Category) {
                        spanCount
                    } else {
                        1
                    }
                }
            }
        }

        val emojiCategoryIds = mutableMapOf<Int, String>()
        val selectedIconColor = if (mIsDarkPalette) {
            ContextCompat.getColor(context, R.color.emoji_category_selected_icon)
        } else {
            mPrimaryColor
        }
        val unselectedIconColor = if (mIsDarkPalette) {
            ContextCompat.getColor(context, R.color.emoji_category_unselected_icon)
        } else {
            mTextColor.adjustAlpha(0.75f)
        }
        val touchSize = context.resources.getDimensionPixelSize(R.dimen.emoji_nav_touch_size)

        fun applyCategoryButtonState(button: ImageButton, selected: Boolean) {
            if (selected) {
                button.setBackgroundResource(R.drawable.bg_emoji_category_selected)
                button.applyColorFilter(selectedIconColor)
            } else {
                button.setBackgroundResource(R.drawable.bg_emoji_category_unselected)
                button.applyColorFilter(unselectedIconColor)
            }
        }

        var selectedCategoryId: Int? = null
        binding.emojiCategoriesStrip.apply {
            val strip = this
            removeAllViews()
            var firstButton: ImageButton? = null
            emojiCategories.entries.forEachIndexed { idx, (category, _) ->
                val button = ItemEmojiCategoryBinding.inflate(
                    LayoutInflater.from(context),
                    this,
                    true
                ).root.apply {
                    id = generateViewId()
                    emojiCategoryIds[id] = category
                    setImageResource(getCategoryIconRes(category))
                    layoutParams = LinearLayout.LayoutParams(touchSize, touchSize)
                    setOnClickListener {
                        selectedCategoryId = id
                        strip.children.filterIsInstance<ImageButton>().forEach { other ->
                            applyCategoryButtonState(other, selected = other.id == id)
                        }
                        binding.emojisList.stopScroll()
                        val currentItems = (binding.emojisList.adapter as? EmojisAdapter)?.items ?: initialEmojiItems
                        val targetIndex = currentItems.indexOfFirst { it is EmojisAdapter.Item.Category && it.value == category }
                        val itemCount = binding.emojisList.adapter?.itemCount ?: 0
                        if (targetIndex in 0 until itemCount) {
                            emojiLayoutManager.scrollToPositionWithOffset(targetIndex, 0)
                        }
                    }
                    applyCategoryButtonState(this, selected = idx == 0)
                }
                if (idx == 0) {
                    firstButton = button
                    selectedCategoryId = button.id
                }
            }
            if (firstButton != null) {
                binding.emojiCategoriesScroll.scrollTo(0, 0)
            }
        }

        binding.emojisList.apply {
            layoutManager = emojiLayoutManager
            adapter = EmojisAdapter(
                context = safeStorageContext,
                items = initialEmojiItems,
                isDarkMode = mIsDarkPalette
            ) { emoji ->
                mOnKeyboardActionListener?.onText(emoji.emoji)
                vibrateIfNeeded()

                context.config.addRecentEmoji(emoji.emoji)
                (adapter as? EmojisAdapter)?.apply {
                    updateItems(prepareEmojiItems(prepareEmojiCategories(emojis)))
                }
            }

            clearOnScrollListeners()
            onScroll { offset ->
                binding.emojiPaletteTopBar.elevation = when {
                    offset > 4 -> context.resources.getDimensionPixelSize(R.dimen.one_dp).toFloat()
                    else -> 0f
                }

                val firstVisibleIndex = emojiLayoutManager.findFirstCompletelyVisibleItemPosition()
                if (firstVisibleIndex != androidx.recyclerview.widget.RecyclerView.NO_POSITION) {
                    val currentItems = (adapter as? EmojisAdapter)?.items ?: return@onScroll
                    val activeCategory = currentItems
                        .withIndex()
                        .lastOrNull { it.value is EmojisAdapter.Item.Category && it.index <= firstVisibleIndex }
                    val categoryName = (activeCategory?.value as? EmojisAdapter.Item.Category)?.value
                    val activeId = emojiCategoryIds.entries.firstOrNull { it.value == categoryName }?.key
                    if (activeId != null && activeId != selectedCategoryId) {
                        selectedCategoryId = activeId
                        binding.emojiCategoriesStrip
                            .children
                            .filterIsInstance<ImageButton>()
                            .forEach { button ->
                                applyCategoryButtonState(button, selected = button.id == activeId)
                            }
                    }
                }
            }
        }
    }

    private fun closing() {
        if (mPreviewPopup.isShowing) {
            mPreviewPopup.dismiss()
        }
        removeMessages()
        mPointerTrackerPool.cancelAll()
        dismissPopupKeyboard()
        mBuffer = null
        mCanvas = null
        mMiniKeyboardCache.clear()
    }

    private fun removeMessages() {
        mHandler?.apply {
            removeMessages(MSG_REPEAT)
            removeMessages(MSG_LONGPRESS)
        }
    }

    public override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        closing()
    }

    private fun dismissPopupKeyboard() {
        if (mPopupKeyboard.isShowing) {
            mPopupKeyboard.dismiss()
            mMiniKeyboardOnScreen = false
            setCurrentKeyPressed(false)
            invalidateAllKeys()
        }
    }

    private fun getKeyColor(): Int {
        val backgroundColor = safeStorageContext.getKeyboardBackgroundColor()
        val lighterColor = backgroundColor.lightenColor()
        val keyColor = if (safeStorageContext.isDynamicTheme()) {
            lighterColor
        } else {
            if (backgroundColor == Color.BLACK) {
                backgroundColor.getContrastColor().adjustAlpha(0.1f)
            } else {
                lighterColor
            }
        }
        return keyColor
    }

    @RequiresApi(Build.VERSION_CODES.R)
    fun addToClipboardViews(it: InlineContentView, addToFront: Boolean = false) {
        if (keyboardViewBinding?.autofillSuggestionsHolder != null) {
            val newLayoutParams = LinearLayout.LayoutParams(it.layoutParams)
            newLayoutParams.updateMarginsRelative(start = resources.getDimensionPixelSize(R.dimen.normal_margin))
            it.layoutParams = newLayoutParams
            if (addToFront) {
                keyboardViewBinding?.autofillSuggestionsHolder?.addView(it, 0)
            } else {
                keyboardViewBinding?.autofillSuggestionsHolder?.addView(it)
            }
            updateSuggestionsToolbarLayout()
        }
    }

    @RequiresApi(Build.VERSION_CODES.R)
    fun clearClipboardViews() {
        keyboardViewBinding?.autofillSuggestionsHolder?.removeAllViews()
        updateSuggestionsToolbarLayout()
    }

    internal fun syncToolbarSlotDistribution() {
        val binding = keyboardViewBinding ?: return
        val hasInlineOrClip = (binding.clipboardValue.visibility == View.VISIBLE && binding.clipboardValue.alpha > 0f) || hasInlineViews()
        binding.suggestionsHolder.beVisibleIf(hasInlineOrClip && binding.emojiPaletteHolder.visibility != View.VISIBLE)

        val useEqualSlots = binding.toolbarQuickActionsHolder.visibility == View.VISIBLE &&
            !hasInlineOrClip &&
            binding.clipboardClear.visibility != View.VISIBLE &&
            binding.attributionChip.visibility != View.VISIBLE

        val expandParams = binding.toolbarExpandButton.layoutParams as? androidx.constraintlayout.widget.ConstraintLayout.LayoutParams ?: return
        val actionsParams = binding.toolbarQuickActionsHolder.layoutParams as? androidx.constraintlayout.widget.ConstraintLayout.LayoutParams ?: return

        val isSuggestionMode = binding.wordSuggestionsHolder.visibility == View.VISIBLE
        if (isSuggestionMode) {
            val gridPadV = resources.getDimensionPixelSize(R.dimen.toolbar_grid_icon_padding_v)
            binding.toolbarExpandButton.setPadding(0, gridPadV, 0, gridPadV)
            expandParams.width = 0
            expandParams.horizontalWeight = 0f
            expandParams.startToStart = androidx.constraintlayout.widget.ConstraintLayout.LayoutParams.PARENT_ID
            expandParams.endToStart = R.id.guideline_icon_end
            expandParams.horizontalChainStyle = androidx.constraintlayout.widget.ConstraintLayout.LayoutParams.CHAIN_SPREAD
            actionsParams.width = 0
            actionsParams.horizontalWeight = 0f
            actionsParams.startToEnd = R.id.toolbar_expand_button
            actionsParams.endToEnd = androidx.constraintlayout.widget.ConstraintLayout.LayoutParams.PARENT_ID
        } else if (useEqualSlots) {
            val actionPadV = resources.getDimensionPixelSize(R.dimen.toolbar_action_icon_padding_v)
            binding.toolbarExpandButton.setPadding(0, actionPadV, 0, actionPadV)
            val actionCount = if (binding.voiceInputButton.visibility == View.VISIBLE) 4 else 3
            expandParams.width = 0
            expandParams.horizontalWeight = 1f
            expandParams.startToStart = androidx.constraintlayout.widget.ConstraintLayout.LayoutParams.PARENT_ID
            expandParams.endToStart = R.id.toolbar_quick_actions_holder
            expandParams.horizontalChainStyle = androidx.constraintlayout.widget.ConstraintLayout.LayoutParams.CHAIN_SPREAD
            actionsParams.width = 0
            actionsParams.horizontalWeight = actionCount.toFloat()
            actionsParams.startToEnd = R.id.toolbar_expand_button
            actionsParams.endToEnd = androidx.constraintlayout.widget.ConstraintLayout.LayoutParams.PARENT_ID
        } else {
            val gridPadV = resources.getDimensionPixelSize(R.dimen.toolbar_grid_icon_padding_v)
            binding.toolbarExpandButton.setPadding(0, gridPadV, 0, gridPadV)
            expandParams.width = resources.getDimensionPixelSize(R.dimen.toolbar_touch_target_min)
            expandParams.horizontalWeight = 0f
            expandParams.startToStart = androidx.constraintlayout.widget.ConstraintLayout.LayoutParams.PARENT_ID
            expandParams.endToStart = androidx.constraintlayout.widget.ConstraintLayout.LayoutParams.UNSET
            actionsParams.width = 0
            actionsParams.horizontalWeight = 0f
            actionsParams.startToEnd = R.id.toolbar_expand_button
            actionsParams.endToEnd = androidx.constraintlayout.widget.ConstraintLayout.LayoutParams.PARENT_ID
        }

        binding.toolbarExpandButton.layoutParams = expandParams
        binding.toolbarQuickActionsHolder.layoutParams = actionsParams
    }

    private fun updateSuggestionsToolbarLayout() {
        keyboardViewBinding?.apply {
            if (hasInlineViews()) {
                // make room on suggestion toolbar for inline views
                suggestionsItemsHolder.gravity = Gravity.NO_GRAVITY
                clipboardValue.maxWidth =
                    resources.getDimensionPixelSize(R.dimen.suggestion_max_width)
            } else {
                // restore original clipboard toolbar appearance
                suggestionsItemsHolder.gravity = Gravity.CENTER_HORIZONTAL
                suggestionsHolder.measuredWidth.also { maxWidth ->
                    clipboardValue.maxWidth = maxWidth
                }
            }
        }
        syncToolbarSlotDistribution()
    }

    /**
     * Returns true if there are [InlineContentView]s in [autofill_suggestions_holder]
     */
    private fun hasInlineViews() =
        (keyboardViewBinding?.autofillSuggestionsHolder?.childCount ?: 0) > 0

    /**
     * Returns: Popup Key width depends on popup keys count
     */
    private fun MyKeyboard.Key.calcKeyWidth(containerWidth: Int): Int {
        val popupKeyCount = this.popupCharacters!!.length

        return if (popupKeyCount > containerWidth / this.width) {
            containerWidth / popupKeyCount
        } else {
            this.width
        }
    }
}
