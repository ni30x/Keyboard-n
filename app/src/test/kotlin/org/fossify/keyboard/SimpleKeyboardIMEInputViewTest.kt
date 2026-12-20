package org.fossify.keyboard

import android.content.Context
import android.content.ContextWrapper
import android.content.pm.PackageManager
import android.view.View
import android.view.ViewGroup
import android.view.ViewParent
import org.fossify.commons.helpers.BACKGROUND_COLOR
import org.fossify.commons.helpers.PRIMARY_COLOR
import org.fossify.commons.helpers.TEXT_COLOR
import org.fossify.keyboard.services.SimpleKeyboardIME
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class SimpleKeyboardIMEInputViewTest {

    private class MockContext : ContextWrapper(null) {
        override fun getPackageManager(): PackageManager? = null
        override fun getApplicationContext(): Context = this
        override fun getPackageName(): String = "org.fossify.keyboard"
    }

    private class TestContainer(context: Context) : ViewGroup(context) {
        var customId: Int = View.NO_ID
        override fun getId(): Int = customId

        var removeViewCalled = false
        var removedView: View? = null

        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {}

        override fun removeView(view: View?) {
            removeViewCalled = true
            removedView = view
        }
    }

    private lateinit var context: MockContext
    private lateinit var ime: SimpleKeyboardIME

    @Before
    fun setUp() {
        context = MockContext()
        ime = SimpleKeyboardIME()
    }

    @Test
    fun testIsImeOwnedContainer_RecognizesInputAreaAndKeyboardHolder() {
        val inputAreaContainer = TestContainer(context).apply { customId = android.R.id.inputArea }
        val keyboardHolderContainer = TestContainer(context).apply { customId = R.id.keyboard_holder }
        val randomContainer = TestContainer(context).apply { customId = 999999 }

        assertTrue("Should recognize android.R.id.inputArea", ime.isImeOwnedContainer(inputAreaContainer))
        assertTrue("Should recognize R.id.keyboard_holder", ime.isImeOwnedContainer(keyboardHolderContainer))
        // Random container without IME context should be false
        assertFalse("Random container should not be recognized as IME container", ime.isImeOwnedContainer(randomContainer))
    }

    @Test
    fun testIsImeOwnedContainer_NullOrNonView() {
        assertFalse(ime.isImeOwnedContainer(null))
    }

    @Test
    fun testSetInputView_SafeExecution() {
        val view = View(context)
        // Calling setInputView with clean unattached view should succeed
        ime.setInputView(view)
    }

    @Test
    fun testCachedInputViewAccessors() {
        val view = View(context)
        ime.setCachedInputViewForTest(view)
        assertEquals(view, ime.getCachedInputViewForTest())

        ime.onDestroy()
        assertNull("onDestroy must clear cachedInputView", ime.getCachedInputViewForTest())
    }

    @Test
    fun testSetInputView_MultipleRapidCalls_DoesNotThrow() {
        val view = View(context)
        // Rapid succession of showSoftInput/setInputView calls
        repeat(10) {
            ime.setInputView(view)
        }
    }

    @Test
    fun testInputViewReuse_AfterDismissalAndReopen() {
        val view = View(context)
        ime.setCachedInputViewForTest(view)

        // Dismiss keyboard (finish input view)
        ime.onFinishInputView(false)
        assertEquals("Cached view should be retained on dismissal for fast reopening", view, ime.getCachedInputViewForTest())

        // Reopen keyboard (setInputView)
        ime.setInputView(view)
        assertEquals(view, ime.getCachedInputViewForTest())
    }

    @Test
    fun testOnSharedPreferenceChanged_WhileUninitialized_DoesNotCrash() {
        ime.onSharedPreferenceChanged(null, org.fossify.keyboard.helpers.HEIGHT_PERCENTAGE)
        ime.onSharedPreferenceChanged(null, org.fossify.keyboard.helpers.SHOW_KEY_BORDERS)
        ime.onSharedPreferenceChanged(null, org.fossify.keyboard.helpers.AUTO_SYNC_MATERIAL_YOU)
        ime.onSharedPreferenceChanged(null, TEXT_COLOR)
        ime.onSharedPreferenceChanged(null, BACKGROUND_COLOR)
        ime.onSharedPreferenceChanged(null, PRIMARY_COLOR)
    }
}
