package org.fossify.keyboard.activities

import android.animation.ValueAnimator
import android.app.ActivityOptions
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.isVisible
import androidx.interpolator.view.animation.FastOutSlowInInterpolator
import androidx.transition.AutoTransition
import androidx.transition.TransitionManager
import com.google.android.material.card.MaterialCardView
import com.google.android.material.chip.Chip
import org.fossify.commons.dialogs.ConfirmationDialog
import org.fossify.commons.dialogs.RadioGroupDialog
import org.fossify.commons.extensions.adjustAlpha
import org.fossify.commons.extensions.beGone
import org.fossify.commons.extensions.beGoneIf
import org.fossify.commons.extensions.beVisible
import org.fossify.commons.extensions.beVisibleIf
import org.fossify.commons.extensions.darkenColor
import org.fossify.commons.extensions.getProperBackgroundColor
import org.fossify.commons.extensions.getProperPrimaryColor
import org.fossify.commons.extensions.getProperTextColor
import org.fossify.commons.extensions.lightenColor
import org.fossify.commons.extensions.toast
import org.fossify.commons.extensions.updateTextColors
import org.fossify.commons.extensions.viewBinding
import org.fossify.commons.helpers.NavigationIcon
import org.fossify.commons.helpers.isTiramisuPlus
import org.fossify.commons.models.RadioItem
import org.fossify.keyboard.R
import org.fossify.keyboard.databinding.ActivitySettingsBinding
import org.fossify.keyboard.dialogs.ManageExcludedAppsDialog
import org.fossify.keyboard.dialogs.ManageKeyboardLanguagesDialog
import org.fossify.keyboard.dialogs.SliderPreferenceDialog
import org.fossify.keyboard.extensions.config
import org.fossify.keyboard.extensions.getCurrentVoiceInputMethod
import org.fossify.keyboard.extensions.getKeyboardLanguageText
import org.fossify.keyboard.extensions.getKeyboardLanguagesRadioItems
import org.fossify.keyboard.extensions.getVoiceInputMethods
import org.fossify.keyboard.extensions.getVoiceInputRadioItems
import org.fossify.keyboard.helpers.FeedbackManager
import org.fossify.keyboard.helpers.HistorySecurityManager
import org.fossify.keyboard.helpers.KEYBOARD_HEIGHT_100_PERCENT
import org.fossify.keyboard.helpers.KEYBOARD_HEIGHT_120_PERCENT
import org.fossify.keyboard.helpers.KEYBOARD_HEIGHT_140_PERCENT
import org.fossify.keyboard.helpers.KEYBOARD_HEIGHT_160_PERCENT
import org.fossify.keyboard.helpers.KEYBOARD_HEIGHT_70_PERCENT
import org.fossify.keyboard.helpers.KEYBOARD_HEIGHT_80_PERCENT
import org.fossify.keyboard.helpers.KEYBOARD_HEIGHT_90_PERCENT
import org.fossify.keyboard.helpers.Material3Palette
import org.fossify.keyboard.helpers.MyKeyboard
import org.fossify.keyboard.helpers.PasswordCaptureService
import org.fossify.keyboard.helpers.SOUND_ALWAYS
import org.fossify.keyboard.helpers.SOUND_NONE
import org.fossify.keyboard.helpers.SOUND_SYSTEM
import org.fossify.keyboard.helpers.TouchPersonalizationManager
import java.util.Locale
import kotlin.system.exitProcess

class SettingsActivity : SimpleActivity() {
    private val binding by viewBinding(ActivitySettingsBinding::inflate)

    private enum class SettingsCategory {
        ALL, APPEARANCE, TYPING, FEEDBACK, DATA
    }

    private var selectedCategory: SettingsCategory = SettingsCategory.ALL
    private var currentSearchQuery: String = ""
    private var hasPlayedEntranceAnimation: Boolean = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(binding.root)

        binding.apply {
            setupEdgeToEdge(padBottomSystem = listOf(settingsNestedScrollview))
            setupMaterialScrollListener(binding.settingsNestedScrollview, binding.settingsAppbar)
            applyResponsiveContainerWidth()
            setupSearchAndCategoryFilter()
        }
    }

    override fun onResume() {
        super.onResume()
        setupTopAppBar(binding.settingsAppbar, NavigationIcon.Arrow)

        setupAutoSyncMaterialYou()
        setupCustomizeColors()
        setupUseEnglish()
        setupLanguage()
        setupManageClipboardItems()
        setupVibrateOnKeypress()
        setupHapticStrength()
        setupSoundOnKeypress()
        setupSoundVolume()
        setupLongPressDelay()
        setupShowPopupOnKeypress()
        setupPersonaliseTouch()
        setupResetTouchData()
        setupShowTouchDebugOverlay()
        setupShowKeyBorders()
        setupManageKeyboardLanguages()
        setupKeyboardLanguage()
        setupKeyboardHeightMultiplier()
        setupShowEmojiKey()
        setupShowLanguageSwitchKey()
        setupShowClipboardContent()
        setupSentencesCapitalization()
        setupShowNumbersRow()
        setupKeyboardHeightPreset()
        setupOneHandedMode()
        setupVoiceInputMethod()
        setupInputHistory()
        setupPersonalDictionary()

        syncConditionalDividers()
        applySettingsCardStyling()
        applyCategoryAndSearchFilter(animate = false)

        if (!hasPlayedEntranceAnimation) {
            hasPlayedEntranceAnimation = true
            playStaggeredSectionEntrance()
        }
    }

    private fun applyResponsiveContainerWidth() {
        val screenWidthDp = resources.configuration.screenWidthDp
        val maxContentWidthPx = TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            680f,
            resources.displayMetrics
        ).toInt()
        if (screenWidthDp >= 720) {
            val lp = binding.settingsHolder.layoutParams as? FrameLayout.LayoutParams ?: return
            lp.width = maxContentWidthPx
            lp.gravity = Gravity.CENTER_HORIZONTAL
            binding.settingsHolder.layoutParams = lp
        }
    }

    private fun setupSearchAndCategoryFilter() {
        binding.apply {
            settingsSearchInput.addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
                override fun afterTextChanged(s: Editable?) {
                    val query = s?.toString()?.trim().orEmpty()
                    settingsSearchClear.beVisibleIf(query.isNotEmpty())
                    if (query != currentSearchQuery) {
                        currentSearchQuery = query
                        applyCategoryAndSearchFilter(animate = true)
                    }
                }
            })

            settingsSearchClear.setOnClickListener {
                settingsSearchInput.setText("")
            }

            settingsCategoryChips.setOnCheckedStateChangeListener { _, checkedIds ->
                val checkedId = checkedIds.firstOrNull() ?: R.id.chip_category_all
                selectedCategory = when (checkedId) {
                    R.id.chip_category_appearance -> SettingsCategory.APPEARANCE
                    R.id.chip_category_typing -> SettingsCategory.TYPING
                    R.id.chip_category_feedback -> SettingsCategory.FEEDBACK
                    R.id.chip_category_data -> SettingsCategory.DATA
                    else -> SettingsCategory.ALL
                }
                applyCategoryAndSearchFilter(animate = true)
            }
        }
    }

    private fun animateSettingsTransition(durationMs: Long = 220L) {
        if (!ValueAnimator.areAnimatorsEnabled()) return
        val transition = AutoTransition().apply {
            duration = durationMs
            interpolator = FastOutSlowInInterpolator()
        }
        TransitionManager.beginDelayedTransition(binding.settingsHolder, transition)
    }

    private fun playStaggeredSectionEntrance() {
        if (!ValueAnimator.areAnimatorsEnabled()) return
        val sections = listOf<View>(
            binding.settingsSearchCard,
            binding.settingsCategoryScroll,
            binding.settingsColorCustomizationSectionLabel,
            binding.settingsCardColors,
            binding.settingsGeneralSettingsLabel,
            binding.settingsCardGeneral,
            binding.settingsLayoutAppearanceLabel,
            binding.settingsCardLayout,
            binding.settingsKeypressLabel,
            binding.settingsCardKeypress,
            binding.settingsTypingInputLabel,
            binding.settingsCardTyping,
            binding.settingsClipboardSettingsLabel,
            binding.settingsCardClipboard,
            binding.settingsInputHistoryLabel,
            binding.settingsCardInputHistory,
            binding.settingsPersonalDictionarySectionLabel,
            binding.settingsCardPersonalDictionary
        ).filter { it.isVisible }

        val slideOffsetPx = TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            14f,
            resources.displayMetrics
        )
        val decelerate = DecelerateInterpolator(1.6f)
        sections.forEachIndexed { index, view ->
            view.alpha = 0f
            view.translationY = slideOffsetPx
            view.animate()
                .alpha(1f)
                .translationY(0f)
                .setStartDelay((index * 20L).coerceAtMost(240L))
                .setDuration(240L)
                .setInterpolator(decelerate)
                .start()
        }
    }

    private fun startActivityWithSlide(intent: Intent) {
        val options = ActivityOptions.makeCustomAnimation(
            this,
            R.anim.slide_in_right,
            R.anim.slide_out_left
        ).toBundle()
        startActivity(intent, options)
    }

    private fun applySettingsCardStyling() {
        binding.apply {
            updateTextColors(settingsNestedScrollview)

            val palette = Material3Palette.resolve(this@SettingsActivity)
            val bgColor = getProperBackgroundColor()
            val primaryColor = getProperPrimaryColor()
            val textColor = getProperTextColor()
            val cardBgColor = if (palette.isDark) {
                if (bgColor == Color.BLACK) Color.parseColor("#16161B") else bgColor.lightenColor(4)
            } else {
                Color.WHITE
            }
            val cardStrokeColor = if (palette.isDark) {
                textColor.adjustAlpha(0.12f)
            } else {
                textColor.adjustAlpha(0.08f)
            }
            val badgeBgColor = primaryColor.adjustAlpha(0.12f)
            val badgeRadiusPx = TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP,
                12f,
                resources.displayMetrics
            )
            val iconCornerRadius = badgeRadiusPx

            // Style search bar
            settingsSearchCard.setCardBackgroundColor(cardBgColor)
            settingsSearchCard.strokeColor = cardStrokeColor
            settingsSearchIcon.setColorFilter(textColor.adjustAlpha(0.65f))
            settingsSearchClear.setColorFilter(textColor.adjustAlpha(0.65f))
            settingsSearchInput.setTextColor(textColor)
            settingsSearchInput.setHintTextColor(textColor.adjustAlpha(0.5f))

            // Style category filter chips
            val chipStates = arrayOf(
                intArrayOf(android.R.attr.state_checked),
                intArrayOf()
            )
            val chipBgColors = ColorStateList(
                chipStates,
                intArrayOf(primaryColor.adjustAlpha(0.16f), cardBgColor)
            )
            val chipTextColors = ColorStateList(
                chipStates,
                intArrayOf(primaryColor, textColor.adjustAlpha(0.85f))
            )
            val chipStrokeColors = ColorStateList(
                chipStates,
                intArrayOf(primaryColor.adjustAlpha(0.45f), cardStrokeColor)
            )
            for (i in 0 until settingsCategoryChips.childCount) {
                val chip = settingsCategoryChips.getChildAt(i) as? Chip ?: continue
                chip.chipBackgroundColor = chipBgColors
                chip.setTextColor(chipTextColors)
                chip.chipStrokeColor = chipStrokeColors
                chip.chipStrokeWidth = TypedValue.applyDimension(
                    TypedValue.COMPLEX_UNIT_DIP,
                    1f,
                    resources.displayMetrics
                )
            }

            // Style grouped MaterialCardViews
            listOf(
                settingsCardColors,
                settingsCardGeneral,
                settingsCardLayout,
                settingsCardKeypress,
                settingsCardTyping,
                settingsCardClipboard,
                settingsCardInputHistory,
                settingsCardPersonalDictionary
            ).forEach { card ->
                card.setCardBackgroundColor(cardBgColor)
                card.strokeColor = cardStrokeColor
            }

            // Style section headers
            arrayOf(
                settingsColorCustomizationSectionLabel,
                settingsGeneralSettingsLabel,
                settingsLayoutAppearanceLabel,
                settingsKeypressLabel,
                settingsTypingInputLabel,
                settingsClipboardSettingsLabel,
                settingsInputHistoryLabel,
                settingsPersonalDictionarySectionLabel
            ).forEach { header ->
                header.setTextColor(primaryColor)
            }

            // Style leading icon badges
            val regularIcons = listOf(
                iconAutoSyncMaterialYou,
                iconColorCustomization,
                iconUseEnglish,
                iconAppLanguage,
                iconKeyboardLanguage,
                iconManageLanguages,
                iconShowKeyBorders,
                iconShowNumbersRow,
                iconShowEmojiKey,
                iconShowLanguageSwitch,
                iconKeyboardHeightMult,
                iconKeyboardHeightPreset,
                iconOneHandedMode,
                iconShowPopup,
                iconVibrateOnKeypress,
                iconHapticStrength,
                iconSoundOnKeypress,
                iconSoundVolume,
                iconLongPressDelay,
                iconPersonaliseTouch,
                iconResetTouchData,
                iconShowTouchDebug,
                iconStartSentences,
                iconVoiceInput,
                iconManageClipboard,
                iconShowClipboardContent,
                iconInputHistory,
                iconHistorySecurity,
                iconPersonalDictionary
            )
            regularIcons.forEach { icon ->
                icon.background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = iconCornerRadius
                    setColor(badgeBgColor)
                }
                icon.setColorFilter(primaryColor)
            }

            // Style chevrons
            listOf(
                chevronColorCustomization,
                chevronAppLanguage,
                chevronKeyboardLanguage,
                chevronManageLanguages,
                chevronKeyboardHeightMult,
                chevronKeyboardHeightPreset,
                chevronOneHandedMode,
                chevronHapticStrength,
                chevronSoundOnKeypress,
                chevronSoundVolume,
                chevronLongPressDelay,
                chevronResetTouchData,
                chevronVoiceInput,
                chevronManageClipboard,
                chevronInputHistory,
                chevronHistorySecurity,
                chevronPersonalDictionary
            ).forEach { chevron ->
                chevron.setColorFilter(textColor.adjustAlpha(0.55f))
            }
        }
    }

    private fun syncConditionalDividers() {
        binding.apply {
            listOf(
                settingsCardColors,
                settingsCardGeneral,
                settingsCardLayout,
                settingsCardKeypress,
                settingsCardTyping,
                settingsCardClipboard,
                settingsCardInputHistory
            ).forEach { card ->
                val container = card.getChildAt(0) as? ViewGroup ?: return@forEach
                syncContainerDividers(container)
            }
        }
    }

    private fun syncContainerDividers(container: ViewGroup) {
        val children = (0 until container.childCount).map { container.getChildAt(it) }
        val isDivider: (View) -> Boolean = { v -> v !is ViewGroup && v !is TextView }

        for (i in children.indices) {
            val child = children[i]
            if (isDivider(child)) {
                val hasVisibleBefore = (0 until i).any { idx ->
                    val prev = children[idx]
                    !isDivider(prev) && prev.isVisible
                }
                val hasVisibleAfter = (i + 1 until children.size).any { idx ->
                    val next = children[idx]
                    !isDivider(next) && next.isVisible
                }
                child.beVisibleIf(hasVisibleBefore && hasVisibleAfter)
            }
        }
    }

    private fun applyCategoryAndSearchFilter(animate: Boolean) {
        if (animate) {
            animateSettingsTransition(200L)
        }
        val query = currentSearchQuery.lowercase(Locale.getDefault())

        data class SectionSpec(
            val category: SettingsCategory,
            val header: View,
            val card: MaterialCardView,
            val rows: List<Pair<View, () -> Boolean>>
        )

        val sections = listOf(
            SectionSpec(
                category = SettingsCategory.APPEARANCE,
                header = binding.settingsColorCustomizationSectionLabel,
                card = binding.settingsCardColors,
                rows = listOf(
                    binding.settingsAutoSyncMaterialYouHolder to { true },
                    binding.settingsColorCustomizationHolder to { !config.autoSyncMaterialYou }
                )
            ),
            SectionSpec(
                category = SettingsCategory.APPEARANCE,
                header = binding.settingsGeneralSettingsLabel,
                card = binding.settingsCardGeneral,
                rows = listOf(
                    binding.settingsUseEnglishHolder to { (config.wasUseEnglishToggled || Locale.getDefault().language != "en") && !isTiramisuPlus() },
                    binding.settingsLanguageHolder to { isTiramisuPlus() },
                    binding.settingsKeyboardLanguageHolder to { true },
                    binding.settingsManageKeyboardLanguagesHolder to { true }
                )
            ),
            SectionSpec(
                category = SettingsCategory.APPEARANCE,
                header = binding.settingsLayoutAppearanceLabel,
                card = binding.settingsCardLayout,
                rows = listOf(
                    binding.settingsShowKeyBordersHolder to { true },
                    binding.settingsShowNumbersRowHolder to { true },
                    binding.settingsShowEmojiKeyHolder to { true },
                    binding.settingsShowLanguageSwitchKeyHolder to { true },
                    binding.settingsKeyboardHeightMultiplierHolder to { true },
                    binding.settingsKeyboardHeightPresetHolder to { true },
                    binding.settingsOneHandedModeHolder to { true }
                )
            ),
            SectionSpec(
                category = SettingsCategory.FEEDBACK,
                header = binding.settingsKeypressLabel,
                card = binding.settingsCardKeypress,
                rows = listOf(
                    binding.settingsShowPopupOnKeypressHolder to { true },
                    binding.settingsVibrateOnKeypressHolder to { true },
                    binding.settingsHapticStrengthHolder to { config.vibrateOnKeypress },
                    binding.settingsSoundOnKeypressHolder to { true },
                    binding.settingsSoundVolumeHolder to { config.soundOnKeypress != SOUND_NONE },
                    binding.settingsLongPressDelayHolder to { true },
                    binding.settingsPersonaliseTouchHolder to { true },
                    binding.settingsResetTouchDataHolder to { config.personaliseTouch },
                    binding.settingsShowTouchDebugOverlayHolder to { true }
                )
            ),
            SectionSpec(
                category = SettingsCategory.TYPING,
                header = binding.settingsTypingInputLabel,
                card = binding.settingsCardTyping,
                rows = listOf(
                    binding.settingsStartSentencesCapitalizedHolder to { true },
                    binding.settingsVoiceInputMethodHolder to { true }
                )
            ),
            SectionSpec(
                category = SettingsCategory.DATA,
                header = binding.settingsClipboardSettingsLabel,
                card = binding.settingsCardClipboard,
                rows = listOf(
                    binding.settingsManageClipboardItemsHolder to { true },
                    binding.settingsShowClipboardContentHolder to { true }
                )
            ),
            SectionSpec(
                category = SettingsCategory.DATA,
                header = binding.settingsInputHistoryLabel,
                card = binding.settingsCardInputHistory,
                rows = listOf(
                    binding.settingsInputHistoryHolder to { true },
                    binding.settingsHistorySecurityHolder to { true }
                )
            ),
            SectionSpec(
                category = SettingsCategory.DATA,
                header = binding.settingsPersonalDictionarySectionLabel,
                card = binding.settingsCardPersonalDictionary,
                rows = listOf(
                    binding.settingsPersonalDictionaryHolder to { true }
                )
            )
        )

        var anyVisible = false

        for (spec in sections) {
            val categoryMatch = selectedCategory == SettingsCategory.ALL || selectedCategory == spec.category
            var sectionRowVisibleCount = 0
            for ((row, condition) in spec.rows) {
                val baseVisible = condition()
                val textMatch = if (query.isEmpty()) {
                    true
                } else {
                    collectSearchableText(row).contains(query) ||
                        (spec.header as? TextView)?.text?.toString()?.lowercase(Locale.getDefault())?.contains(query) == true
                }
                val visible = categoryMatch && baseVisible && textMatch
                row.beVisibleIf(visible)
                if (visible) sectionRowVisibleCount++
            }
            val showSection = sectionRowVisibleCount > 0
            spec.header.beVisibleIf(showSection)
            spec.card.beVisibleIf(showSection)
            if (showSection) anyVisible = true
        }

        syncConditionalDividers()
        binding.settingsSearchEmptyState.beVisibleIf(!anyVisible)
    }

    private fun collectSearchableText(view: View): String {
        if (view is TextView) {
            return view.text?.toString()?.lowercase(Locale.getDefault()).orEmpty()
        }
        if (view is ViewGroup) {
            val sb = StringBuilder()
            for (i in 0 until view.childCount) {
                val text = collectSearchableText(view.getChildAt(i))
                if (text.isNotEmpty()) {
                    if (sb.isNotEmpty()) sb.append(' ')
                    sb.append(text)
                }
            }
            return sb.toString()
        }
        return ""
    }

    private fun setupAutoSyncMaterialYou() {
        binding.apply {
            settingsAutoSyncMaterialYou.isChecked = config.autoSyncMaterialYou
            settingsColorCustomizationHolder.beGoneIf(config.autoSyncMaterialYou)
            settingsAutoSyncMaterialYouHolder.setOnClickListener {
                animateSettingsTransition()
                settingsAutoSyncMaterialYou.toggle()
                config.autoSyncMaterialYou = settingsAutoSyncMaterialYou.isChecked
                settingsColorCustomizationHolder.beGoneIf(config.autoSyncMaterialYou)
                syncConditionalDividers()
                applySettingsCardStyling()
            }
        }
    }

    private fun setupCustomizeColors() {
        binding.apply {
            settingsColorCustomizationHolder.setOnClickListener {
                startCustomizationActivity()
            }
        }
    }

    private fun setupUseEnglish() {
        binding.apply {
            settingsUseEnglishHolder.beVisibleIf((config.wasUseEnglishToggled || Locale.getDefault().language != "en") && !isTiramisuPlus())
            settingsUseEnglish.isChecked = config.useEnglish
            settingsUseEnglishHolder.setOnClickListener {
                settingsUseEnglish.toggle()
                config.useEnglish = settingsUseEnglish.isChecked
                exitProcess(0)
            }
        }
    }

    private fun setupLanguage() {
        binding.apply {
            settingsLanguage.text = Locale.getDefault().displayLanguage
            settingsLanguageHolder.beVisibleIf(isTiramisuPlus())
            settingsLanguageHolder.setOnClickListener {
                launchChangeAppLanguageIntent()
            }
        }
    }

    private fun setupManageClipboardItems() {
        binding.settingsManageClipboardItemsHolder.setOnClickListener {
            startActivityWithSlide(Intent(this, ManageClipboardItemsActivity::class.java))
        }
    }

    private fun setupInputHistory() {
        binding.settingsInputHistoryHolder.setOnClickListener {
            startActivityWithSlide(Intent(this, InputHistoryActivity::class.java))
        }

        val statusParts = buildList {
            add(if (config.recordInputHistory) "Recording on" else "Recording paused")
            add(if (config.historyLockEnabled) "Locked" else if (HistorySecurityManager.isPasswordSet(this@SettingsActivity)) "Vault ready" else "Vault unlocked")
            if (PasswordCaptureService.canCapturePasswords(this@SettingsActivity)) {
                add("Password capture on")
            }
        }
        binding.settingsHistorySecurityDesc.text = statusParts.joinToString(" • ")

        binding.settingsHistorySecurityHolder.setOnClickListener {
            val intent = Intent(this, InputHistoryActivity::class.java).apply {
                putExtra(InputHistoryActivity.EXTRA_OPEN_HISTORY_SETTINGS, true)
            }
            startActivityWithSlide(intent)
        }
    }

    private fun setupVibrateOnKeypress() {
        binding.apply {
            settingsVibrateOnKeypress.isChecked = config.vibrateOnKeypress
            settingsHapticStrengthHolder.beVisibleIf(config.vibrateOnKeypress)
            settingsVibrateOnKeypressHolder.setOnClickListener {
                animateSettingsTransition()
                settingsVibrateOnKeypress.toggle()
                config.vibrateOnKeypress = settingsVibrateOnKeypress.isChecked
                settingsHapticStrengthHolder.beVisibleIf(config.vibrateOnKeypress)
                syncConditionalDividers()
            }
        }
    }

    private fun setupHapticStrength() {
        binding.apply {
            settingsHapticStrength.text = "${config.hapticStrength}%"
            settingsHapticStrengthHolder.setOnClickListener {
                val feedbackManager = FeedbackManager(this@SettingsActivity)
                SliderPreferenceDialog(
                    activity = this@SettingsActivity,
                    title = getString(R.string.haptic_strength),
                    min = 1,
                    max = 100,
                    initialValue = config.hapticStrength,
                    step = 1,
                    formatValue = { "$it%" },
                    onProgressChanged = { strength ->
                        config.hapticStrength = strength
                        feedbackManager.performHaptic(binding.root)
                    },
                    onConfirmed = { strength ->
                        config.hapticStrength = strength
                        settingsHapticStrength.text = "$strength%"
                    }
                ).show()
            }
        }
    }

    private fun setupSoundOnKeypress() {
        binding.apply {
            settingsSoundOnKeypress.text = getSoundOnKeypressText(config.soundOnKeypress)
            settingsSoundVolumeHolder.beVisibleIf(config.soundOnKeypress != SOUND_NONE)
            settingsSoundOnKeypressHolder.setOnClickListener {
                val items = arrayListOf(
                    RadioItem(SOUND_NONE, getString(R.string.sound_none)),
                    RadioItem(SOUND_SYSTEM, getString(R.string.sound_system)),
                    RadioItem(SOUND_ALWAYS, getString(R.string.sound_always))
                )

                RadioGroupDialog(
                    activity = this@SettingsActivity,
                    items = items,
                    checkedItemId = config.soundOnKeypress
                ) {
                    animateSettingsTransition()
                    config.soundOnKeypress = it as Int
                    settingsSoundOnKeypress.text = getSoundOnKeypressText(config.soundOnKeypress)
                    settingsSoundVolumeHolder.beVisibleIf(config.soundOnKeypress != SOUND_NONE)
                    syncConditionalDividers()
                }
            }
        }
    }

    private fun setupSoundVolume() {
        binding.apply {
            settingsSoundVolume.text = "${config.soundVolume}%"
            settingsSoundVolumeHolder.setOnClickListener {
                val feedbackManager = FeedbackManager(this@SettingsActivity)
                SliderPreferenceDialog(
                    activity = this@SettingsActivity,
                    title = getString(R.string.sound_volume),
                    min = 0,
                    max = 100,
                    initialValue = config.soundVolume,
                    step = 5,
                    formatValue = { "$it%" },
                    onProgressChanged = { vol ->
                        config.soundVolume = vol
                        feedbackManager.performSound(MyKeyboard.KEYCODE_SPACE)
                    },
                    onConfirmed = { vol ->
                        config.soundVolume = vol
                        settingsSoundVolume.text = "$vol%"
                    }
                ).show()
            }
        }
    }

    private fun setupLongPressDelay() {
        binding.apply {
            settingsLongPressDelay.text = "${config.longPressDelayMs} ms"
            settingsLongPressDelayHolder.setOnClickListener {
                SliderPreferenceDialog(
                    activity = this@SettingsActivity,
                    title = getString(R.string.long_press_delay),
                    min = 100,
                    max = 700,
                    initialValue = config.longPressDelayMs.toInt(),
                    step = 10,
                    formatValue = { "$it ms" },
                    onConfirmed = { delay ->
                        config.longPressDelayMs = delay.toLong()
                        settingsLongPressDelay.text = "$delay ms"
                    }
                ).show()
            }
        }
    }

    private fun getSoundOnKeypressText(mode: Int): String = getString(
        when (mode) {
            SOUND_SYSTEM -> R.string.sound_system
            SOUND_ALWAYS -> R.string.sound_always
            else -> R.string.sound_none
        }
    )

    private fun setupShowPopupOnKeypress() {
        binding.apply {
            settingsShowPopupOnKeypress.isChecked = config.showPopupOnKeypress
            settingsShowPopupOnKeypressHolder.setOnClickListener {
                settingsShowPopupOnKeypress.toggle()
                config.showPopupOnKeypress = settingsShowPopupOnKeypress.isChecked
            }
        }
    }

    private fun setupPersonaliseTouch() {
        binding.apply {
            settingsPersonaliseTouch.isChecked = config.personaliseTouch
            settingsResetTouchDataHolder.beVisibleIf(config.personaliseTouch)
            settingsPersonaliseTouchHolder.setOnClickListener {
                animateSettingsTransition()
                settingsPersonaliseTouch.toggle()
                config.personaliseTouch = settingsPersonaliseTouch.isChecked
                settingsResetTouchDataHolder.beVisibleIf(config.personaliseTouch)
                syncConditionalDividers()
            }
        }
    }

    private fun setupResetTouchData() {
        binding.settingsResetTouchDataHolder.setOnClickListener {
            ConfirmationDialog(
                activity = this,
                message = getString(R.string.reset_touch_data_confirmation),
                positive = R.string.ok,
                negative = R.string.cancel
            ) {
                TouchPersonalizationManager.getInstance(this).resetAllData {
                    toast(R.string.touch_data_reset_success)
                }
            }
        }
    }

    private fun setupShowTouchDebugOverlay() {
        binding.apply {
            settingsShowTouchDebugOverlay.isChecked = config.showTouchDebugOverlay
            settingsShowTouchDebugOverlayHolder.setOnClickListener {
                settingsShowTouchDebugOverlay.toggle()
                config.showTouchDebugOverlay = settingsShowTouchDebugOverlay.isChecked
            }
        }
    }

    private fun setupShowKeyBorders() {
        binding.apply {
            settingsShowKeyBorders.isChecked = config.showKeyBorders
            settingsShowKeyBordersHolder.setOnClickListener {
                settingsShowKeyBorders.toggle()
                config.showKeyBorders = settingsShowKeyBorders.isChecked
            }
        }
    }

    private fun setupManageKeyboardLanguages() {
        binding.apply {
            settingsManageKeyboardLanguagesHolder.setOnClickListener {
                ManageKeyboardLanguagesDialog(this@SettingsActivity) {
                    settingsKeyboardLanguage.text = getKeyboardLanguageText(config.keyboardLanguage)
                }
            }
        }
    }

    private fun setupKeyboardLanguage() {
        binding.apply {
            settingsKeyboardLanguage.text = getKeyboardLanguageText(config.keyboardLanguage)
            settingsKeyboardLanguageHolder.setOnClickListener {
                val items = getKeyboardLanguagesRadioItems()
                RadioGroupDialog(this@SettingsActivity, items, config.keyboardLanguage) {
                    config.keyboardLanguage = it as Int
                    settingsKeyboardLanguage.text = getKeyboardLanguageText(config.keyboardLanguage)
                }
            }
        }
    }

    private fun setupKeyboardHeightMultiplier() {
        binding.apply {
            settingsKeyboardHeightMultiplier.text =
                getKeyboardHeightPercentageText(config.keyboardHeightPercentage)
            settingsKeyboardHeightMultiplierHolder.setOnClickListener {
                val items = arrayListOf(
                    RadioItem(
                        id = KEYBOARD_HEIGHT_70_PERCENT,
                        title = getKeyboardHeightPercentageText(KEYBOARD_HEIGHT_70_PERCENT)
                    ),
                    RadioItem(
                        id = KEYBOARD_HEIGHT_80_PERCENT,
                        title = getKeyboardHeightPercentageText(KEYBOARD_HEIGHT_80_PERCENT)
                    ),
                    RadioItem(
                        id = KEYBOARD_HEIGHT_90_PERCENT,
                        title = getKeyboardHeightPercentageText(KEYBOARD_HEIGHT_90_PERCENT)
                    ),
                    RadioItem(
                        id = KEYBOARD_HEIGHT_100_PERCENT,
                        title = getKeyboardHeightPercentageText(KEYBOARD_HEIGHT_100_PERCENT)
                    ),
                    RadioItem(
                        id = KEYBOARD_HEIGHT_120_PERCENT,
                        title = getKeyboardHeightPercentageText(KEYBOARD_HEIGHT_120_PERCENT)
                    ),
                    RadioItem(
                        id = KEYBOARD_HEIGHT_140_PERCENT,
                        title = getKeyboardHeightPercentageText(KEYBOARD_HEIGHT_140_PERCENT)
                    ),
                    RadioItem(
                        id = KEYBOARD_HEIGHT_160_PERCENT,
                        title = getKeyboardHeightPercentageText(KEYBOARD_HEIGHT_160_PERCENT)
                    ),
                )

                RadioGroupDialog(this@SettingsActivity, items, config.keyboardHeightPercentage) {
                    config.keyboardHeightPercentage = it as Int
                    settingsKeyboardHeightMultiplier.text =
                        getKeyboardHeightPercentageText(config.keyboardHeightPercentage)
                }
            }
        }
    }

    private fun getKeyboardHeightPercentageText(keyboardHeightPercentage: Int): String =
        "$keyboardHeightPercentage%"

    private fun setupShowClipboardContent() {
        binding.apply {
            settingsShowClipboardContent.isChecked = config.showClipboardContent
            settingsShowClipboardContentHolder.setOnClickListener {
                settingsShowClipboardContent.toggle()
                config.showClipboardContent = settingsShowClipboardContent.isChecked
            }
        }
    }

    private fun setupSentencesCapitalization() {
        binding.apply {
            settingsStartSentencesCapitalized.isChecked = config.enableSentencesCapitalization
            settingsStartSentencesCapitalizedHolder.setOnClickListener {
                settingsStartSentencesCapitalized.toggle()
                config.enableSentencesCapitalization = settingsStartSentencesCapitalized.isChecked
            }
        }
    }

    private fun setupShowEmojiKey() {
        binding.apply {
            settingsShowEmojiKeyHolder.setOnClickListener {
                settingsShowEmojiKey.toggle()
                config.showEmojiKey = settingsShowEmojiKey.isChecked
                if (settingsShowEmojiKey.isChecked) {
                    config.showLanguageSwitchKey = false
                    settingsShowLanguageSwitchKey.isChecked = false
                }
            }
            settingsShowEmojiKey.isChecked = config.showEmojiKey
        }
    }

    private fun setupShowLanguageSwitchKey() {
        binding.apply {
            settingsShowLanguageSwitchKeyHolder.setOnClickListener {
                settingsShowLanguageSwitchKey.toggle()
                config.showLanguageSwitchKey = settingsShowLanguageSwitchKey.isChecked
                if (settingsShowLanguageSwitchKey.isChecked) {
                    config.showEmojiKey = false
                    settingsShowEmojiKey.isChecked = false
                }
            }
            settingsShowLanguageSwitchKey.isChecked = config.showLanguageSwitchKey
        }
    }

    private fun setupShowNumbersRow() {
        binding.apply {
            settingsShowNumbersRow.isChecked = config.showNumbersRow
            settingsShowNumbersRowHolder.setOnClickListener {
                settingsShowNumbersRow.toggle()
                config.showNumbersRow = settingsShowNumbersRow.isChecked
            }
        }
    }

    private fun setupVoiceInputMethod() {
        binding.apply {
            settingsVoiceInputMethodValue.text =
                getCurrentVoiceInputMethod()?.first?.loadLabel(packageManager)
                    ?: getString(R.string.none)
            settingsVoiceInputMethodHolder.setOnClickListener {
                val inputMethods = getVoiceInputMethods()
                if (inputMethods.isEmpty()) {
                    toast(R.string.no_app_found)
                    return@setOnClickListener
                }

                RadioGroupDialog(
                    activity = this@SettingsActivity,
                    items = getVoiceInputRadioItems(),
                    checkedItemId = inputMethods.indexOf(getCurrentVoiceInputMethod(inputMethods))
                ) {
                    config.voiceInputMethod = inputMethods.getOrNull(it as Int)?.first?.id.orEmpty()
                    settingsVoiceInputMethodValue.text =
                        getCurrentVoiceInputMethod(inputMethods)?.first?.loadLabel(packageManager)
                            ?: getString(R.string.none)
                }
            }
        }
    }

    private val heightPresetLabels = arrayOf(
        "Extra Short (70%)",
        "Short (80%)",
        "Medium-Short (90%)",
        "Normal (100%)",
        "Tall (120%)",
        "Very Tall (140%)",
        "Extra Tall (160%)"
    )

    private fun setupKeyboardHeightPreset() {
        binding.apply {
            settingsKeyboardHeightPresetValue.text = heightPresetLabels.getOrNull(config.keyboardHeightPreset) ?: heightPresetLabels[3]
            settingsKeyboardHeightPresetHolder.setOnClickListener {
                val items = heightPresetLabels.mapIndexed { index, label -> RadioItem(index, label) }.toCollection(ArrayList())
                RadioGroupDialog(
                    activity = this@SettingsActivity,
                    items = items,
                    checkedItemId = config.keyboardHeightPreset
                ) {
                    config.keyboardHeightPreset = it as Int
                    settingsKeyboardHeightPresetValue.text = heightPresetLabels[config.keyboardHeightPreset]
                }
            }
        }
    }

    private val oneHandedLabels = arrayOf("Off", "Left-Handed", "Right-Handed", "Floating / Movable")

    private fun setupOneHandedMode() {
        binding.apply {
            settingsOneHandedModeValue.text = oneHandedLabels.getOrNull(config.oneHandedMode) ?: oneHandedLabels[0]
            settingsOneHandedModeHolder.setOnClickListener {
                val items = oneHandedLabels.mapIndexed { index, label -> RadioItem(index, label) }.toCollection(ArrayList())
                RadioGroupDialog(
                    activity = this@SettingsActivity,
                    items = items,
                    checkedItemId = config.oneHandedMode
                ) {
                    config.oneHandedMode = it as Int
                    settingsOneHandedModeValue.text = oneHandedLabels[config.oneHandedMode]
                }
            }
        }
    }

    private fun setupPersonalDictionary() {
        binding.settingsPersonalDictionaryHolder.setOnClickListener {
            startActivityWithSlide(Intent(this, PersonalDictionaryActivity::class.java))
        }
    }
}

