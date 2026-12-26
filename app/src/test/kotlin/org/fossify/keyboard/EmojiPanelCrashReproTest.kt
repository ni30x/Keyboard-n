package org.fossify.keyboard

import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodSubtype
import android.widget.ImageButton
import androidx.emoji2.bundled.BundledEmojiCompatConfig
import androidx.emoji2.text.EmojiCompat
import androidx.recyclerview.widget.GridLayoutManager
import androidx.test.core.app.ApplicationProvider
import org.fossify.keyboard.databinding.KeyboardViewKeyboardBinding
import org.fossify.keyboard.extensions.config
import org.fossify.keyboard.helpers.EMOJI_SPEC_FILE_PATH
import org.fossify.keyboard.helpers.EmojiData
import org.fossify.keyboard.helpers.MyKeyboard
import org.fossify.keyboard.helpers.parseRawEmojiSpecsFile
import org.fossify.keyboard.interfaces.OnKeyboardActionListener
import org.fossify.keyboard.services.SimpleKeyboardIME
import org.fossify.keyboard.views.MyKeyboardView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w360dp-h800dp-xxhdpi")
class EmojiPanelCrashReproTest {

    private lateinit var baseContext: Context
    private val insertedTexts = mutableListOf<String>()

    private val listener = object : OnKeyboardActionListener {
        override fun onPress(primaryCode: Int) {}
        override fun onRelease(primaryCode: Int) {}
        override fun onKey(code: Int) {}
        override fun onText(text: String) {
            insertedTexts.add(text)
        }
        override fun moveCursorLeft() {}
        override fun moveCursorRight() {}
        override fun onActionUp() {}
        override fun reloadKeyboard() {}
        override fun changeInputMethod(id: String, subtype: InputMethodSubtype) {}
        override fun isInputFieldEmpty(): Boolean = true
    }

    @Before
    fun setUp() {
        baseContext = ApplicationProvider.getApplicationContext()
        try {
            EmojiCompat.init(BundledEmojiCompatConfig(baseContext))
        } catch (_: Throwable) {
        }
        insertedTexts.clear()
    }

    private fun invokeSetupEmojiAdapter(view: MyKeyboardView, emojis: List<EmojiData>) {
        val method = MyKeyboardView::class.java.getDeclaredMethod("setupEmojiAdapter", List::class.java)
        method.isAccessible = true
        method.invoke(view, emojis)
    }

    @Test
    fun simpleKeyboardIME_fullLifecycle_openEmojiPanel_andInteractions() {
        baseContext.config.recentlyUsedEmojis = emptyList()
        val serviceController = Robolectric.buildService(SimpleKeyboardIME::class.java).create()
        val ime = serviceController.get()
        ime.onInitializeInterface()
        val inputView = ime.onCreateInputView()
        ime.onStartInputView(EditorInfo(), false)

        val keyboardView = inputView.findViewById<MyKeyboardView>(R.id.keyboard_view)
        val emojiBtn = inputView.findViewById<View>(R.id.toolbar_emoji_button)
        val emojiHolder = inputView.findViewById<View>(R.id.emoji_palette_holder)
        val toolbarHolder = inputView.findViewById<View>(R.id.toolbar_holder)
        val strip = inputView.findViewById<android.widget.LinearLayout>(R.id.emoji_categories_strip)
        val list = inputView.findViewById<androidx.recyclerview.widget.RecyclerView>(R.id.emojis_list)
        val abcBtn = inputView.findViewById<View>(R.id.emoji_palette_mode_change)
        val closeBtn = inputView.findViewById<View>(R.id.emoji_palette_close)

        keyboardView.mOnKeyboardActionListener = listener
        emojiBtn.performClick()

        val allEmojis = parseRawEmojiSpecsFile(baseContext, EMOJI_SPEC_FILE_PATH)
        assertTrue("Emoji spec list must be non-empty", allEmojis.isNotEmpty())
        invokeSetupEmojiAdapter(keyboardView, allEmojis)

        val wSpec = View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY)
        val hSpec = View.MeasureSpec.makeMeasureSpec(2400, View.MeasureSpec.AT_MOST)
        inputView.measure(wSpec, hSpec)
        inputView.layout(0, 0, inputView.measuredWidth, inputView.measuredHeight)
        val bmp = Bitmap.createBitmap(1080, inputView.measuredHeight.coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        inputView.draw(Canvas(bmp))

        println("DEBUG emojiHolder h=${emojiHolder.height} target=${baseContext.resources.getDimensionPixelSize(R.dimen.emoji_panel_total_height)} list h=${list.height} children=${list.childCount} adapterCount=${list.adapter?.itemCount} stripChildren=${strip.childCount} emojiCompatLoadState=${EmojiCompat.get().loadState}")

        assertEquals(View.VISIBLE, emojiHolder.visibility)
        assertEquals(View.GONE, toolbarHolder.visibility)
        assertEquals(8, (list.layoutManager as GridLayoutManager).spanCount)
        assertTrue("Category strip must have tabs", strip.childCount >= 9)

        // Click first emoji while at top of list
        val topEmojiView = (0 until list.childCount)
            .map { list.getChildAt(it) }
            .firstOrNull { it.id == R.id.emoji_value }
        assertNotNull("Must render at least one emoji cell", topEmojiView)
        topEmojiView!!.performClick()
        assertTrue("Emoji click must insert text", insertedTexts.isNotEmpty())

        // Click every category button
        for (i in 0 until strip.childCount) {
            (strip.getChildAt(i) as ImageButton).performClick()
            inputView.measure(wSpec, hSpec)
            inputView.layout(0, 0, inputView.measuredWidth, inputView.measuredHeight)
        }

        // Scroll
        list.scrollBy(0, 500)
        shadowOf(Looper.getMainLooper()).idle()

        // Close with ABC and reopen
        abcBtn.performClick()
        assertEquals(View.GONE, emojiHolder.visibility)
        assertEquals(View.VISIBLE, toolbarHolder.visibility)

        emojiBtn.performClick()
        invokeSetupEmojiAdapter(keyboardView, allEmojis)
        inputView.measure(wSpec, hSpec)
        inputView.layout(0, 0, inputView.measuredWidth, inputView.measuredHeight)
        assertEquals(View.VISIBLE, emojiHolder.visibility)

        // Close with back arrow
        closeBtn.performClick()
        assertEquals(View.GONE, emojiHolder.visibility)
        assertEquals(View.VISIBLE, toolbarHolder.visibility)

        // Re-open via keyboard key KEYCODE_EMOJI_OR_LANGUAGE
        val fakeIc = android.view.inputmethod.BaseInputConnection(inputView, true)
        for (fieldName in listOf("mInputConnection", "mStartedInputConnection")) {
            try {
                val f = android.inputmethodservice.InputMethodService::class.java.getDeclaredField(fieldName)
                f.isAccessible = true
                f.set(ime, fakeIc)
            } catch (_: NoSuchFieldException) {
            }
        }
        ime.onKey(MyKeyboard.KEYCODE_EMOJI_OR_LANGUAGE)
        invokeSetupEmojiAdapter(keyboardView, allEmojis)
        inputView.measure(wSpec, hSpec)
        inputView.layout(0, 0, inputView.measuredWidth, inputView.measuredHeight)
        assertEquals(View.VISIBLE, emojiHolder.visibility)

        // Click every category button again AFTER a recent emoji was added
        for (i in 0 until strip.childCount) {
            (strip.getChildAt(i) as ImageButton).performClick()
            inputView.measure(wSpec, hSpec)
            inputView.layout(0, 0, inputView.measuredWidth, inputView.measuredHeight)
        }

        // Test backspace touch down + cancel/up inside emoji panel
        val backspaceBtn = inputView.findViewById<View>(R.id.emoji_palette_backspace)
        val down = android.view.MotionEvent.obtain(0L, 0L, android.view.MotionEvent.ACTION_DOWN, 10f, 10f, 0)
        val cancel = android.view.MotionEvent.obtain(0L, 10L, android.view.MotionEvent.ACTION_CANCEL, 10f, 10f, 0)
        backspaceBtn.dispatchTouchEvent(down)
        backspaceBtn.dispatchTouchEvent(cancel)
        down.recycle()
        cancel.recycle()
    }

    @Test
    fun emptyFilteredEmojiList_doesNotCrashOnOpenScrollOrClose() {
        baseContext.config.recentlyUsedEmojis = emptyList()
        val serviceController = Robolectric.buildService(SimpleKeyboardIME::class.java).create()
        val ime = serviceController.get()
        ime.onInitializeInterface()
        val inputView = ime.onCreateInputView()
        ime.onStartInputView(EditorInfo(), false)

        val keyboardView = inputView.findViewById<MyKeyboardView>(R.id.keyboard_view)
        val emojiHolder = inputView.findViewById<View>(R.id.emoji_palette_holder)
        val list = inputView.findViewById<androidx.recyclerview.widget.RecyclerView>(R.id.emojis_list)
        val abcBtn = inputView.findViewById<View>(R.id.emoji_palette_mode_change)

        keyboardView.openEmojiPalette()
        invokeSetupEmojiAdapter(keyboardView, emptyList())

        val wSpec = View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY)
        val hSpec = View.MeasureSpec.makeMeasureSpec(2400, View.MeasureSpec.AT_MOST)
        inputView.measure(wSpec, hSpec)
        inputView.layout(0, 0, inputView.measuredWidth, inputView.measuredHeight)
        list.scrollBy(0, 200)
        assertEquals(View.VISIBLE, emojiHolder.visibility)
        assertEquals(0, list.adapter?.itemCount)

        abcBtn.performClick()
        assertEquals(View.GONE, emojiHolder.visibility)
    }

    @Test
    fun darkMode_withDeviceDefaultInputMethodTheme_populatesRealEmojis() {
        baseContext.config.recentlyUsedEmojis = listOf("NON_EXISTENT_EMOJI", "\uD83D\uDE00", "")
        val cfg = Configuration(baseContext.resources.configuration).apply {
            uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or Configuration.UI_MODE_NIGHT_YES
        }
        val themedCtx = ContextThemeWrapper(baseContext.createConfigurationContext(cfg), android.R.style.Theme_DeviceDefault_InputMethod)
        val outVal = android.util.TypedValue()
        val resolved = themedCtx.theme.resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, outVal, true)
        println("DEBUG Theme_DeviceDefault_InputMethod selectableItemBackgroundBorderless resolved=$resolved resId=${outVal.resourceId} type=${outVal.type}")

        val binding = KeyboardViewKeyboardBinding.inflate(LayoutInflater.from(themedCtx))
        val kv = binding.keyboardView
        val keyboard = MyKeyboard(kv.context, R.xml.keys_letters_english_qwerty, EditorInfo.IME_ACTION_SEARCH)

        kv.mOnKeyboardActionListener = listener
        kv.setKeyboardHolder(binding)
        kv.setKeyboard(keyboard)
        kv.setupKeyboard()
        binding.toolbarEmojiButton.performClick()

        val allEmojis = parseRawEmojiSpecsFile(baseContext, EMOJI_SPEC_FILE_PATH)
        invokeSetupEmojiAdapter(kv, allEmojis)

        val wSpec = View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY)
        val hSpec = View.MeasureSpec.makeMeasureSpec(2400, View.MeasureSpec.AT_MOST)
        binding.keyboardHolder.measure(wSpec, hSpec)
        binding.keyboardHolder.layout(0, 0, binding.keyboardHolder.measuredWidth, binding.keyboardHolder.measuredHeight)
        assertEquals(View.VISIBLE, binding.emojiPaletteHolder.visibility)
        assertEquals(8, (binding.emojisList.layoutManager as GridLayoutManager).spanCount)
    }

    @Test
    fun emojiAdapter_withUninitializedEmojiCompat_doesNotCrash() {
        val prev = try { EmojiCompat.get() } catch (_: Throwable) { null }
        val resetMethod = EmojiCompat::class.java.declaredMethods.firstOrNull { it.name == "reset" && it.parameterCount == 1 }
        try {
            val dummyConfig = object : EmojiCompat.Config(
                EmojiCompat.MetadataRepoLoader { callback ->
                    // Intentionally never finishes loading so loadState stays LOAD_STATE_LOADING
                }
            ) {}
            if (resetMethod != null) {
                resetMethod.isAccessible = true
                resetMethod.invoke(null, dummyConfig)
            } else {
                EmojiCompat.reset(dummyConfig)
            }
            val cfg = Configuration(baseContext.resources.configuration).apply {
                uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or Configuration.UI_MODE_NIGHT_YES
            }
            val themedCtx = ContextThemeWrapper(baseContext.createConfigurationContext(cfg), android.R.style.Theme_DeviceDefault_InputMethod)
            val binding = KeyboardViewKeyboardBinding.inflate(LayoutInflater.from(themedCtx))
            val kv = binding.keyboardView
            val keyboard = MyKeyboard(kv.context, R.xml.keys_letters_english_qwerty, EditorInfo.IME_ACTION_SEARCH)
            kv.mOnKeyboardActionListener = listener
            kv.setKeyboardHolder(binding)
            kv.setKeyboard(keyboard)
            kv.setupKeyboard()
            binding.toolbarEmojiButton.performClick()
            val allEmojis = parseRawEmojiSpecsFile(baseContext, EMOJI_SPEC_FILE_PATH)
            invokeSetupEmojiAdapter(kv, allEmojis)

            val wSpec = View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY)
            val hSpec = View.MeasureSpec.makeMeasureSpec(2400, View.MeasureSpec.AT_MOST)
            binding.keyboardHolder.measure(wSpec, hSpec)
            binding.keyboardHolder.layout(0, 0, binding.keyboardHolder.measuredWidth, binding.keyboardHolder.measuredHeight)
        } finally {
            try {
                if (prev != null) {
                    EmojiCompat.reset(prev)
                } else {
                    EmojiCompat.reset(BundledEmojiCompatConfig(baseContext))
                }
            } catch (_: Throwable) {
            }
        }
    }

    @Test
    fun emojiSearchMode_typingFiltersClearsAndReturnsCleanly() {
        baseContext.config.recentlyUsedEmojis = emptyList()
        val serviceController = Robolectric.buildService(SimpleKeyboardIME::class.java).create()
        val ime = serviceController.get()
        ime.onInitializeInterface()
        val inputView = ime.onCreateInputView()
        val searchEditorInfo = EditorInfo().apply {
            imeOptions = EditorInfo.IME_ACTION_SEARCH or EditorInfo.IME_FLAG_NO_ENTER_ACTION
        }
        ime.onStartInputView(searchEditorInfo, false)

        val fakeIc = android.view.inputmethod.BaseInputConnection(inputView, true)
        for (fieldName in listOf("mInputConnection", "mStartedInputConnection")) {
            try {
                val f = android.inputmethodservice.InputMethodService::class.java.getDeclaredField(fieldName)
                f.isAccessible = true
                f.set(ime, fakeIc)
            } catch (_: NoSuchFieldException) {
            }
        }

        val keyboardView = inputView.findViewById<MyKeyboardView>(R.id.keyboard_view)
        val emojiHolder = inputView.findViewById<View>(R.id.emoji_palette_holder)
        val searchBar = inputView.findViewById<View>(R.id.emoji_search_bar)
        val searchStrip = inputView.findViewById<View>(R.id.emoji_search_strip_holder)
        val searchInput = inputView.findViewById<android.widget.TextView>(R.id.emoji_search_input_text)
        val searchClear = inputView.findViewById<View>(R.id.emoji_search_clear)
        val searchBack = inputView.findViewById<View>(R.id.emoji_search_back)
        val searchResults = inputView.findViewById<androidx.recyclerview.widget.RecyclerView>(R.id.emoji_search_results_list)
        val toolbarHolder = inputView.findViewById<View>(R.id.toolbar_holder)

        keyboardView.mOnKeyboardActionListener = listener
        val allEmojis = parseRawEmojiSpecsFile(baseContext, EMOJI_SPEC_FILE_PATH)
        keyboardView.openEmojiPalette()
        invokeSetupEmojiAdapter(keyboardView, allEmojis)

        // Tap search pill to enter live search mode with QWERTY active
        searchBar.performClick()
        assertTrue(keyboardView.isEmojiSearchMode)
        assertEquals(View.VISIBLE, searchStrip.visibility)
        assertEquals(View.GONE, emojiHolder.visibility)
        assertEquals(View.GONE, toolbarHolder.visibility)

        // Type "fire" via IME onKey
        for (c in "fire") {
            ime.onKey(c.code)
        }
        assertEquals("fire", searchInput.text.toString())
        assertEquals(View.VISIBLE, searchClear.visibility)
        assertTrue((searchResults.adapter?.itemCount ?: 0) > 0)

        // Backspace once -> "fir"
        ime.onKey(MyKeyboard.KEYCODE_DELETE)
        assertEquals("fir", searchInput.text.toString())

        // Clear button resets query
        searchClear.performClick()
        assertEquals("", searchInput.text.toString())
        assertEquals(View.GONE, searchClear.visibility)

        // Back button returns to expanded emoji panel
        searchBack.performClick()
        assertEquals(false, keyboardView.isEmojiSearchMode)
        assertEquals(View.GONE, searchStrip.visibility)
        assertEquals(View.VISIBLE, emojiHolder.visibility)
    }
}
