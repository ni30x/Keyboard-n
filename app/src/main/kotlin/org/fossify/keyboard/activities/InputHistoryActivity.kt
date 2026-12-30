package org.fossify.keyboard.activities

import android.animation.ValueAnimator
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PersistableBundle
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.PopupWindow
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.isGone
import androidx.core.view.isVisible
import androidx.interpolator.view.animation.FastOutSlowInInterpolator
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.LinearSnapHelper
import androidx.recyclerview.widget.RecyclerView
import androidx.transition.AutoTransition
import androidx.transition.TransitionManager
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.fossify.commons.dialogs.ConfirmationDialog
import org.fossify.commons.extensions.adjustAlpha
import org.fossify.commons.extensions.beGone
import org.fossify.commons.extensions.beVisible
import org.fossify.commons.extensions.beVisibleIf
import org.fossify.commons.extensions.getProperBackgroundColor
import org.fossify.commons.extensions.getProperPrimaryColor
import org.fossify.commons.extensions.getProperTextColor
import org.fossify.commons.extensions.lightenColor
import org.fossify.commons.extensions.toast
import org.fossify.commons.extensions.viewBinding
import org.fossify.keyboard.R
import org.fossify.keyboard.adapters.CalendarAdapter
import org.fossify.keyboard.adapters.HistoryAppGroupCardAdapter
import org.fossify.keyboard.adapters.HistoryGroupingHelper
import org.fossify.keyboard.adapters.HistorySummaryCarouselAdapter
import org.fossify.keyboard.adapters.HistoryTodayTimelineAdapter
import org.fossify.keyboard.databases.InputHistoryDatabase
import org.fossify.keyboard.databinding.ActivityInputHistoryBinding
import org.fossify.keyboard.databinding.DialogClearHistoryPinBinding
import org.fossify.keyboard.databinding.DialogExportPasswordBinding
import org.fossify.keyboard.databinding.DialogHistorySessionDetailBinding
import org.fossify.keyboard.databinding.PopupHistorySessionPeekBinding
import org.fossify.keyboard.databinding.DialogImportPasswordBinding
import org.fossify.keyboard.databinding.DialogInputHistorySettingsBinding
import org.fossify.keyboard.databinding.DialogPasswordCaptureConsentBinding
import org.fossify.keyboard.databinding.DialogSetHistoryPinBinding
import org.fossify.keyboard.databinding.DialogUnlockHistoryPinBinding
import org.fossify.keyboard.dialogs.ManageExcludedAppsDialog
import org.fossify.keyboard.extensions.config
import org.fossify.keyboard.helpers.AccessibilityRecorderHelper
import org.fossify.keyboard.helpers.BiometricAuthController
import org.fossify.keyboard.helpers.EncryptedPasswordVault
import org.fossify.keyboard.helpers.HistoryBackupManager
import org.fossify.keyboard.helpers.HistorySecurityManager
import org.fossify.keyboard.helpers.InputContextDisplayHelper
import org.fossify.keyboard.helpers.InputHistoryRecordingEngine
import org.fossify.keyboard.helpers.Material3Palette
import org.fossify.keyboard.helpers.PasswordCaptureService
import org.fossify.keyboard.helpers.SessionDeletionUiHelper
import org.fossify.keyboard.helpers.SessionDeletionUiState
import org.fossify.keyboard.models.CalendarDayModel
import org.fossify.keyboard.models.InputHistorySession
import org.fossify.keyboard.models.SessionWithDeletions
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

class InputHistoryActivity : SimpleActivity() {

    companion object {
        const val EXTRA_OPEN_HISTORY_SETTINGS = "extra_open_history_settings"

        internal fun computePeekPopupY(
            anchorTopY: Int,
            anchorBottomY: Int,
            popupHeight: Int,
            screenHeight: Int,
            marginPx: Int
        ): Int {
            val minTop = marginPx
            val maxTop = (screenHeight - popupHeight - marginPx).coerceAtLeast(minTop)
            val aboveY = anchorTopY - popupHeight - marginPx
            return if (aboveY >= minTop) {
                aboveY
            } else {
                val belowY = anchorBottomY + marginPx
                belowY.coerceIn(minTop, maxTop)
            }
        }
    }

    private var pendingOpenSettingsAfterUnlock = false

    private val binding by viewBinding(ActivityInputHistoryBinding::inflate)

    private val deletionUiState = SessionDeletionUiState()
    private val detailTimeFormat = SimpleDateFormat("HH:mm:ss", Locale.getDefault())
    private val carouselDateFormat = SimpleDateFormat("EEE, MMM d, yyyy", Locale.getDefault())
    private var activeDetailRefreshCallback: (() -> Unit)? = null
    private var activePeekPopup: PopupWindow? = null

    private var latestBlocksMap: Map<Int, List<SessionWithDeletions>> = emptyMap()
    private var selectedBlockIndex: Int? = null
    private var totalCarouselCards: Int = 1

    private val summaryCarouselAdapter: HistorySummaryCarouselAdapter by lazy {
        HistorySummaryCarouselAdapter(
            onDateCardClicked = {
                if (selectedBlockIndex != null) {
                    selectedBlockIndex = null
                    renderFilteredBlocksAndGroups()
                    binding.summaryCarouselRecycler.smoothScrollToPosition(0)
                } else {
                    toggleCalendarVisibility()
                }
            },
            onTimeBlockCardClicked = { blockIdx ->
                selectedBlockIndex = if (selectedBlockIndex == blockIdx) null else blockIdx
                renderFilteredBlocksAndGroups()
            }
        )
    }

    private val appGroupAdapter: HistoryAppGroupCardAdapter by lazy {
        HistoryAppGroupCardAdapter(
            onSessionClicked = { sessionWithDeletions ->
                showSessionDetailBottomSheet(sessionWithDeletions)
            },
            onCorrectionRequested = { sessionIds, currentPkg ->
                val intent = Intent(this, AppPickerActivity::class.java).apply {
                    putExtra("EXTRA_RECORD_IDS", sessionIds.toLongArray())
                    putExtra("EXTRA_CURRENT_PACKAGE", currentPkg)
                }
                startActivity(intent)
            },
            onSessionLongPressed = { sessionWithDeletions, anchorView ->
                showSessionPeekPopup(sessionWithDeletions, anchorView)
            },
            onSessionPreviewDismissed = {
                dismissSessionPeekPopup()
            }
        )
    }

    private val todayTimelineAdapter: HistoryTodayTimelineAdapter by lazy {
        HistoryTodayTimelineAdapter(
            onSessionClicked = { sessionWithDeletions ->
                showSessionDetailBottomSheet(sessionWithDeletions)
            },
            onSessionLongPressed = { sessionWithDeletions, anchorView ->
                showSessionPeekPopup(sessionWithDeletions, anchorView)
            },
            onSessionPreviewDismissed = {
                dismissSessionPeekPopup()
            }
        )
    }

    private var isTodayTimelineMode: Boolean = false

    private lateinit var calendarAdapter: CalendarAdapter

    // Active session dates set for calendar indicators ("$year-$month-$day")
    private val sessionDatesSet = HashSet<String>()

    // Calendar navigation state
    private var displayedYear = 0
    private var displayedMonth = 0 // 0-indexed

    // Selected date state
    private var selectedYear = 0
    private var selectedMonth = 0
    private var selectedDay = 0

    // Filter state
    private enum class HistoryFilterMode {
        ALL,
        STATUSES,
        RECOVER,
        RETRIES,
        DUPLICATES
    }
    private var currentFilterMode = HistoryFilterMode.ALL
    private var currentFilterStatuses: List<String>? = null // null = ALL
    private var sessionsJob: Job? = null
    private var timestampsJob: Job? = null
    private var searchDebounceJob: Job? = null

    // Export & Import state
    private var pendingExportPassword = ""
    private val exportDocumentLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri: Uri? ->
        if (uri != null && pendingExportPassword.isNotEmpty()) {
            performExportToUri(uri, pendingExportPassword)
        }
        pendingExportPassword = ""
    }

    private val importDocumentLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            showImportPasswordDialog(uri)
        }
    }

    // Part A Filter & Search state
    private var searchQuery: String = ""
    private var selectedAppPackage: String? = null
    private var customDateRange: Pair<Long, Long>? = null
    private var isNewestFirst: Boolean = true

    private val monthYearFormat = SimpleDateFormat("MMMM yyyy", Locale.getDefault())
    private val dayHeaderFormat = SimpleDateFormat("EEEE, MMM d, yyyy", Locale.getDefault())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(binding.root)

        val todayCal = Calendar.getInstance()
        displayedYear = todayCal.get(Calendar.YEAR)
        displayedMonth = todayCal.get(Calendar.MONTH)
        selectedYear = displayedYear
        selectedMonth = displayedMonth
        selectedDay = todayCal.get(Calendar.DAY_OF_MONTH)

        initViews()
        setupOptionsMenu()
        setupCalendarNavigation()
        setupFilterChips()

        pendingOpenSettingsAfterUnlock = intent?.getBooleanExtra(EXTRA_OPEN_HISTORY_SETTINGS, false) == true

        // Feature-level authentication gate:
        // Requires authentication when historyLockEnabled OR fingerprintUnlockEnabled is enabled
        if (!isAuthRequired || HistorySecurityManager.isUnlocked) {
            showUnlockedContent()
        } else {
            showLockedScreen()
            authenticateUser(isInitial = true)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.getBooleanExtra(EXTRA_OPEN_HISTORY_SETTINGS, false)) {
            if (isUnlocked) {
                showInputHistorySettingsDialog()
            } else {
                pendingOpenSettingsAfterUnlock = true
                authenticateUser(isInitial = false)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        applyDarkSystemBars()
        updateAccessibilityStatusBanner()
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (activePeekPopup?.isShowing == true &&
            (ev.actionMasked == MotionEvent.ACTION_UP || ev.actionMasked == MotionEvent.ACTION_CANCEL)
        ) {
            dismissSessionPeekPopup()
        }
        return super.dispatchTouchEvent(ev)
    }

    override fun onPause() {
        dismissSessionPeekPopup()
        super.onPause()
    }

    override fun onDestroy() {
        dismissSessionPeekPopup()
        searchDebounceJob?.cancel()
        pendingExportPassword = ""
        activeDetailRefreshCallback = null
        clearAllRevealedSecrets()
        if (isAuthRequired && !isChangingConfigurations) {
            HistorySecurityManager.isUnlocked = false
        }
        super.onDestroy()
    }

    private fun setRevealedSecret(vaultEntryId: String, plaintext: String?) {
        appGroupAdapter.setPasswordRevealed(vaultEntryId, plaintext)
        todayTimelineAdapter.setPasswordRevealed(vaultEntryId, plaintext)
    }

    private fun clearSingleRevealedSecret(vaultEntryId: String) {
        appGroupAdapter.clearRevealedSecret(vaultEntryId)
        todayTimelineAdapter.clearRevealedSecret(vaultEntryId)
    }

    private fun clearAllRevealedSecrets() {
        appGroupAdapter.clearRevealedSecrets()
        todayTimelineAdapter.clearRevealedSecrets()
    }

    private fun applyDarkSystemBars() {
        val bg = ContextCompat.getColor(this, R.color.history_bg)
        window.statusBarColor = bg
        window.navigationBarColor = bg
        WindowInsetsControllerCompat(window, window.decorView).apply {
            isAppearanceLightStatusBars = false
            isAppearanceLightNavigationBars = false
        }
    }

    private fun initViews() {
        applyDarkSystemBars()
        binding.apply {
            ViewCompat.setOnApplyWindowInsetsListener(inputHistoryCoordinator) { _, insets ->
                val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
                historyMainContent.setPadding(bars.left, bars.top, bars.right, 0)
                historyLockedContainer.setPadding(bars.left + 28, bars.top, bars.right + 28, bars.bottom)
                timeBlockedList.setPadding(
                    timeBlockedList.paddingLeft,
                    timeBlockedList.paddingTop,
                    timeBlockedList.paddingRight,
                    bars.bottom + (24 * resources.displayMetrics.density).toInt()
                )
                insets
            }

            // Header buttons
            historyBackButton.setOnClickListener { finish() }
            historySettingsButton.setOnClickListener {
                if (!isUnlocked) {
                    authenticateUser(isInitial = false)
                } else {
                    showInputHistorySettingsDialog()
                }
            }
            historyMoreButton.setOnClickListener { anchor ->
                if (!isUnlocked) {
                    authenticateUser(isInitial = false)
                } else {
                    showOverflowPopupMenu(anchor)
                }
            }

            // Summary Carousel (horizontal date + 2-hour block cards)
            val carouselLm = LinearLayoutManager(this@InputHistoryActivity, RecyclerView.HORIZONTAL, false)
            summaryCarouselRecycler.layoutManager = carouselLm
            summaryCarouselRecycler.adapter = summaryCarouselAdapter
            LinearSnapHelper().attachToRecyclerView(summaryCarouselRecycler)
            summaryCarouselRecycler.addOnScrollListener(object : RecyclerView.OnScrollListener() {
                override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                    val pos = carouselLm.findFirstCompletelyVisibleItemPosition()
                        .takeIf { it != RecyclerView.NO_POSITION }
                        ?: carouselLm.findFirstVisibleItemPosition().takeIf { it != RecyclerView.NO_POSITION }
                        ?: 0
                    updateCarouselDots(activeIndex = pos)
                }
            })

            // Main grouped app cards list
            timeBlockedList.adapter = appGroupAdapter

            // Setup calendar grid (7 columns, dark surface)
            calendarGrid.layoutManager = GridLayoutManager(this@InputHistoryActivity, 7)
            calendarAdapter = CalendarAdapter(useDarkSurface = true) { dayModel ->
                selectedYear = dayModel.year
                selectedMonth = dayModel.month
                selectedDay = dayModel.day
                customDateRange = null
                selectedBlockIndex = null
                isTodayTimelineMode = false
                updateTodayTimelineButtonVisualState()
                filterDateLabel.text = getString(R.string.filter_date_short)
                updateFilterPillStyle(filterDateRangeButton, false)
                calendarCard.beGone()
                updateCalendarDisplay()
                loadSelectedDaySessions()
            }
            calendarGrid.adapter = calendarAdapter

            // Unlock button on locked overlay
            historyUnlockButton.setOnClickListener {
                authenticateUser(isInitial = false)
            }

            // Accessibility Primary Recorder banner
            accessibilityStatusCard.setOnClickListener {
                AccessibilityRecorderHelper.showSetupDisclosureAndOpenSettings(this@InputHistoryActivity)
            }
            accessibilityStatusActionButton.setOnClickListener {
                AccessibilityRecorderHelper.showSetupDisclosureAndOpenSettings(this@InputHistoryActivity)
            }

            // Quick Day Stepping (< Prev Day, Next Day >)
            selectedDatePrevDay.setOnClickListener {
                stepSelectedDay(-1)
            }

            selectedDateNextDay.setOnClickListener {
                stepSelectedDay(1)
            }

            // Empty state action button
            emptyStateActionButton.setOnClickListener {
                if (!config.recordInputHistory) {
                    config.recordInputHistory = true
                    toast("${getString(R.string.record_input_history)}: ON")
                    loadSelectedDaySessions()
                } else if (hasActiveFiltersOrSearch()) {
                    resetAllFilters()
                } else {
                    toggleCalendarVisibility()
                }
            }

            setupSearchInput()
            setupAppFilterButton()
            setupDateRangeFilterButton()
            setupSortButton()
            setupTodayTimelineButton()
        }
    }

    private fun setupTodayTimelineButton() {
        binding.todayTimelineButton.setOnClickListener {
            if (isTodayTimelineMode) {
                isTodayTimelineMode = false
                updateTodayTimelineButtonVisualState()
                renderFilteredBlocksAndGroups()
            } else {
                val today = Calendar.getInstance()
                val dateChanged = displayedYear != today.get(Calendar.YEAR) ||
                    displayedMonth != today.get(Calendar.MONTH) ||
                    selectedYear != today.get(Calendar.YEAR) ||
                    selectedMonth != today.get(Calendar.MONTH) ||
                    selectedDay != today.get(Calendar.DAY_OF_MONTH) ||
                    customDateRange != null

                isTodayTimelineMode = true
                displayedYear = today.get(Calendar.YEAR)
                displayedMonth = today.get(Calendar.MONTH)
                selectedYear = displayedYear
                selectedMonth = displayedMonth
                selectedDay = today.get(Calendar.DAY_OF_MONTH)
                customDateRange = null
                selectedBlockIndex = null
                binding.calendarCard.beGone()
                binding.filterDateLabel.text = getString(R.string.filter_date_short)
                updateFilterPillStyle(binding.filterDateRangeButton, false)
                updateTodayTimelineButtonVisualState()
                updateCalendarDisplay()

                if (dateChanged) {
                    loadSelectedDaySessions()
                } else {
                    renderFilteredBlocksAndGroups()
                }
            }
        }
        updateTodayTimelineButtonVisualState()
    }

    private fun updateTodayTimelineButtonVisualState() {
        val active = isTodayTimelineMode
        binding.todayTimelinePill.setBackgroundResource(
            if (active) R.drawable.bg_history_filter_pill_active else R.drawable.bg_history_filter_pill
        )
        val iconColor = ContextCompat.getColor(
            this,
            if (active) R.color.history_accent_blue else R.color.history_text_secondary
        )
        val textColor = ContextCompat.getColor(
            this,
            if (active) R.color.history_text_primary else R.color.history_text_secondary
        )
        binding.todayTimelineIcon.setColorFilter(iconColor)
        binding.todayTimelineLabel.setTextColor(textColor)
    }

    private fun hasActiveFiltersOrSearch(): Boolean {
        return searchQuery.isNotEmpty() ||
            selectedAppPackage != null ||
            currentFilterStatuses != null ||
            currentFilterMode != HistoryFilterMode.ALL ||
            selectedBlockIndex != null
    }

    private fun resetAllFilters() {
        binding.historySearchInput.text = null
        searchQuery = ""
        selectedAppPackage = null
        selectedBlockIndex = null
        binding.filterAppLabel.text = getString(R.string.filter_all_apps)
        updateFilterPillStyle(binding.filterAppButton, false)
        currentFilterStatuses = null
        currentFilterMode = HistoryFilterMode.ALL
        updateFilterTabsVisualState()
        loadSelectedDaySessions()
    }

    private fun stepSelectedDay(deltaDays: Int) {
        val cal = Calendar.getInstance().apply {
            set(Calendar.YEAR, selectedYear)
            set(Calendar.MONTH, selectedMonth)
            set(Calendar.DAY_OF_MONTH, selectedDay)
            add(Calendar.DAY_OF_MONTH, deltaDays)
        }
        selectedYear = cal.get(Calendar.YEAR)
        selectedMonth = cal.get(Calendar.MONTH)
        selectedDay = cal.get(Calendar.DAY_OF_MONTH)
        displayedYear = selectedYear
        displayedMonth = selectedMonth
        customDateRange = null
        selectedBlockIndex = null
        isTodayTimelineMode = false
        updateTodayTimelineButtonVisualState()
        binding.filterDateLabel.text = getString(R.string.filter_date_short)
        updateFilterPillStyle(binding.filterDateRangeButton, false)
        updateCalendarDisplay()
        loadSelectedDaySessions()
    }

    private fun toggleCalendarVisibility() {
        if (binding.calendarCard.isGone) {
            binding.calendarCard.beVisible()
            updateFilterPillStyle(binding.filterDateRangeButton, true)
        } else {
            binding.calendarCard.beGone()
            updateFilterPillStyle(binding.filterDateRangeButton, customDateRange != null)
        }
    }

    private fun updateFilterPillStyle(pill: View, active: Boolean) {
        pill.setBackgroundResource(
            if (active) R.drawable.bg_history_filter_pill_active else R.drawable.bg_history_filter_pill
        )
    }

    private fun setupSearchInput() {
        binding.historySearchClearButton.setOnClickListener {
            binding.historySearchInput.text = null
        }
        binding.historySearchInput.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                searchQuery = s?.toString()?.trim() ?: ""
                binding.historySearchClearButton.beVisibleIf(!s.isNullOrEmpty())
                searchDebounceJob?.cancel()
                searchDebounceJob = lifecycleScope.launch {
                    delay(200L)
                    loadSelectedDaySessions()
                }
            }
            override fun afterTextChanged(s: android.text.Editable?) {}
        })
    }

    private fun setupAppFilterButton() {
        binding.filterAppButton.setOnClickListener {
            lifecycleScope.launch(Dispatchers.IO) {
                val dao = InputHistoryDatabase.getInstance(applicationContext).inputHistoryDao()
                val distinctPkgs = dao.getDistinctPackages()
                val pm = packageManager
                val appItems = distinctPkgs.map { pkg ->
                    val label = try {
                        val info = pm.getApplicationInfo(pkg, 0)
                        pm.getApplicationLabel(info).toString()
                    } catch (e: Exception) {
                        pkg
                    }
                    pkg to label
                }.sortedBy { it.second }

                withContext(Dispatchers.Main) {
                    val labels = mutableListOf(getString(R.string.filter_all_apps))
                    labels.addAll(appItems.map { "${it.second} (${it.first})" })
                    val checkedIndex = if (selectedAppPackage == null) 0 else appItems.indexOfFirst { it.first == selectedAppPackage } + 1

                    MaterialAlertDialogBuilder(this@InputHistoryActivity)
                        .setTitle(R.string.filter_all_apps)
                        .setSingleChoiceItems(labels.toTypedArray(), if (checkedIndex >= 0) checkedIndex else 0) { dialog, which ->
                            selectedAppPackage = if (which == 0) null else appItems.getOrNull(which - 1)?.first
                            binding.filterAppLabel.text = if (selectedAppPackage == null) {
                                getString(R.string.filter_all_apps)
                            } else {
                                appItems.getOrNull(which - 1)?.second ?: selectedAppPackage
                            }
                            updateFilterPillStyle(binding.filterAppButton, selectedAppPackage != null)
                            dialog.dismiss()
                            loadSelectedDaySessions()
                        }
                        .setNegativeButton(R.string.cancel, null)
                        .show()
                }
            }
        }
    }

    private fun setupDateRangeFilterButton() {
        binding.filterDateRangeButton.setOnClickListener {
            toggleCalendarVisibility()
        }
    }

    private fun setupSortButton() {
        binding.filterSortButton.setOnClickListener {
            isNewestFirst = !isNewestFirst
            binding.filterSortLabel.text = if (isNewestFirst) getString(R.string.sort_newest) else getString(R.string.sort_oldest)
            loadSelectedDaySessions()
        }
    }

    private val isAuthRequired: Boolean
        get() = config.historyLockEnabled || config.fingerprintUnlockEnabled

    private val isUnlocked: Boolean
        get() = !isAuthRequired || HistorySecurityManager.isUnlocked

    private fun setupOptionsMenu() {
        // Overflow options menu is presented via showOverflowPopupMenu() on historyMoreButton
    }

    private fun showOverflowPopupMenu(anchor: View) {
        val popup = PopupMenu(this, anchor)
        popup.menuInflater.inflate(R.menu.menu_input_history, popup.menu)
        popup.menu.findItem(R.id.action_chat_message_history)?.isVisible = false
        popup.setOnMenuItemClickListener { menuItem ->
            when (menuItem.itemId) {
                R.id.action_settings -> {
                    showInputHistorySettingsDialog()
                    true
                }
                R.id.action_manage_excluded_apps -> {
                    ManageExcludedAppsDialog(this) {}.show()
                    true
                }
                R.id.action_history_retention -> {
                    showRetentionChoiceDialog()
                    true
                }
                R.id.action_export -> {
                    showExportPasswordDialog()
                    true
                }
                R.id.action_import -> {
                    startImportFilePicker()
                    true
                }
                R.id.action_lock_now -> {
                    if (!isAuthRequired) {
                        toast(R.string.history_lock_summary)
                    } else {
                        lockFeature()
                    }
                    true
                }
                R.id.action_change_pin -> {
                    val isChanging = HistorySecurityManager.isPasswordSet(this)
                    if (config.fingerprintUnlockEnabled && isChanging) {
                        authenticateForProtectedAction(
                            title = getString(R.string.change_app_vault_password),
                            subtitle = getString(R.string.authenticate_to_change_password_capture)
                        ) {
                            showSetPinDialog(isChangingPin = true)
                        }
                    } else {
                        showSetPinDialog(isChangingPin = isChanging)
                    }
                    true
                }
                R.id.action_view_logs -> {
                    startActivity(Intent(this, DebugLogActivity::class.java))
                    true
                }
                R.id.action_clear_all -> {
                    confirmClearHistory()
                    true
                }
                else -> false
            }
        }
        popup.show()
    }

    private fun showInputHistorySettingsDialog() {
        val dialogBinding = DialogInputHistorySettingsBinding.inflate(layoutInflater)
        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.input_history_settings)
            .setView(dialogBinding.root)
            .setPositiveButton(R.string.ok, null)
            .create()

        // Style grouped Material 3 cards & section headers
        val palette = Material3Palette.resolve(this)
        val bgColor = getProperBackgroundColor()
        val primaryColor = getProperPrimaryColor()
        val textColor = getProperTextColor()
        val cardBgColor = if (palette.isDark) {
            if (bgColor == Color.BLACK) Color.parseColor("#1B1B22") else bgColor.lightenColor(6)
        } else {
            Color.WHITE
        }
        val cardStrokeColor = if (palette.isDark) {
            textColor.adjustAlpha(0.14f)
        } else {
            textColor.adjustAlpha(0.10f)
        }
        listOf(
            dialogBinding.sectionCaptureCard,
            dialogBinding.sectionSecurityCard,
            dialogBinding.sectionPrivacyCard,
            dialogBinding.sectionDataCard
        ).forEach { card ->
            card.setCardBackgroundColor(cardBgColor)
            card.strokeColor = cardStrokeColor
        }
        listOf(
            dialogBinding.sectionSecurityIcon,
            dialogBinding.sectionPrivacyIcon,
            dialogBinding.sectionDataIcon
        ).forEach { icon ->
            icon.setColorFilter(primaryColor)
        }

        // Expandable accordion section helper with smooth transition & chevron rotation
        fun bindExpandableSection(
            header: View,
            content: View,
            chevron: ImageView
        ) {
            header.setOnClickListener {
                if (ValueAnimator.areAnimatorsEnabled()) {
                    TransitionManager.beginDelayedTransition(
                        dialogBinding.dialogHistorySettingsContainer,
                        AutoTransition().apply {
                            duration = 200L
                            interpolator = FastOutSlowInInterpolator()
                        }
                    )
                }
                val expand = !content.isVisible
                content.beVisibleIf(expand)
                chevron.animate()
                    .rotation(if (expand) 180f else 0f)
                    .setDuration(if (ValueAnimator.areAnimatorsEnabled()) 200L else 0L)
                    .start()
            }
        }
        bindExpandableSection(
            dialogBinding.sectionSecurityHeader,
            dialogBinding.sectionSecurityContent,
            dialogBinding.sectionSecurityChevron
        )
        bindExpandableSection(
            dialogBinding.sectionPrivacyHeader,
            dialogBinding.sectionPrivacyContent,
            dialogBinding.sectionPrivacyChevron
        )
        bindExpandableSection(
            dialogBinding.sectionDataHeader,
            dialogBinding.sectionDataContent,
            dialogBinding.sectionDataChevron
        )

        // Helper functions to keep collapsed section summaries live and accurate
        val updateSecuritySummaries = {
            val isPinSet = HistorySecurityManager.isPasswordSet(this)
            val isLockOn = config.historyLockEnabled
            val isFingerprintOn = config.fingerprintUnlockEnabled
            val isPasswordCaptureOn = PasswordCaptureService.canCapturePasswords(this)

            dialogBinding.settingPinStatusValue.text = getString(
                if (isPinSet) R.string.app_vault_password_set else R.string.app_vault_password_not_set
            )
            val parts = buildList {
                add(if (isLockOn) "History locked" else "Unlocked")
                add(if (isPinSet) "Vault PIN set" else "Vault PIN not set")
                if (isFingerprintOn) add("Fingerprint")
                if (isPasswordCaptureOn) add("Password capture")
            }
            dialogBinding.sectionSecuritySummary.text = parts.joinToString(" • ")
        }

        val updatePrivacySummaries = {
            val retentionLabel = getRetentionLabel(config.historyRetentionDays)
            dialogBinding.settingRetentionValue.text = retentionLabel

            val count = config.blockedHistoryPackages.size
            val excludedLabel = when (count) {
                0 -> getString(R.string.no_excluded_apps)
                1 -> "1 app excluded"
                else -> "$count apps excluded"
            }
            dialogBinding.settingExcludedAppsValue.text = excludedLabel
            dialogBinding.sectionPrivacySummary.text = "$retentionLabel • $excludedLabel"
        }

        // 1. Record Switch
        dialogBinding.settingSwitchRecord.isChecked = config.recordInputHistory
        dialogBinding.settingRecordRow.setOnClickListener {
            dialogBinding.settingSwitchRecord.toggle()
        }
        dialogBinding.settingSwitchRecord.setOnCheckedChangeListener { _, isChecked ->
            config.recordInputHistory = isChecked
            if (!isChecked) {
                InputHistoryRecordingEngine.stopRecording()
            }
            updateAccessibilityStatusBanner()
            loadSelectedDaySessions()
        }

        // 1b. Accessibility Primary Recorder Row
        val accessibilityActive = AccessibilityRecorderHelper.isRecorderActive(this)
        dialogBinding.settingAccessibilityRecorderStatus.text = getString(
            if (accessibilityActive) {
                R.string.accessibility_recorder_status_on
            } else {
                R.string.accessibility_recorder_status_off
            }
        )
        dialogBinding.settingAccessibilityRecorderRow.setOnClickListener {
            dialog.dismiss()
            AccessibilityRecorderHelper.showSetupDisclosureAndOpenSettings(this)
        }

        // 2. History Lock Switch
        dialogBinding.settingSwitchLock.isChecked = config.historyLockEnabled
        dialogBinding.settingSwitchLock.isClickable = false
        dialogBinding.settingLockRow.setOnClickListener {
            val wantEnable = !dialogBinding.settingSwitchLock.isChecked
            if (wantEnable && !HistorySecurityManager.isPasswordSet(this)) {
                showSetPinDialog(isChangingPin = false) {
                    config.historyLockEnabled = true
                    dialogBinding.settingSwitchLock.isChecked = true
                    updateSecuritySummaries()
                }
            } else {
                config.historyLockEnabled = wantEnable
                dialogBinding.settingSwitchLock.isChecked = wantEnable
                updateSecuritySummaries()
            }
        }

        // 3. App Vault Password / PIN
        dialogBinding.settingChangePinRow.setOnClickListener {
            val isChanging = HistorySecurityManager.isPasswordSet(this)
            if (config.fingerprintUnlockEnabled && isChanging) {
                authenticateForProtectedAction(
                    title = getString(R.string.change_app_vault_password),
                    subtitle = getString(R.string.authenticate_to_change_password_capture)
                ) {
                    showSetPinDialog(isChangingPin = true) {
                        updateSecuritySummaries()
                    }
                }
            } else {
                showSetPinDialog(isChangingPin = isChanging) {
                    updateSecuritySummaries()
                }
            }
        }

        // 4. Fingerprint Unlock Switch
        dialogBinding.settingSwitchFingerprint.isChecked = config.fingerprintUnlockEnabled
        dialogBinding.settingSwitchFingerprint.isClickable = false
        dialogBinding.settingFingerprintRow.setOnClickListener {
            val wantEnable = !dialogBinding.settingSwitchFingerprint.isChecked
            if (wantEnable) {
                if (!HistorySecurityManager.isPasswordSet(this)) {
                    toast(R.string.password_required_before_capture)
                    showSetPinDialog(isChangingPin = false) {
                        config.fingerprintUnlockEnabled = true
                        dialogBinding.settingSwitchFingerprint.isChecked = true
                        updateSecuritySummaries()
                    }
                } else {
                    config.fingerprintUnlockEnabled = true
                    dialogBinding.settingSwitchFingerprint.isChecked = true
                    updateSecuritySummaries()
                }
            } else {
                authenticateForProtectedAction(
                    title = getString(R.string.enable_fingerprint_unlock),
                    subtitle = getString(R.string.enable_fingerprint_unlock_summary)
                ) {
                    config.fingerprintUnlockEnabled = false
                    dialogBinding.settingSwitchFingerprint.isChecked = false
                    updateSecuritySummaries()
                }
            }
        }

        // 5. Encrypted Password Capture & Clear Passwords (Unified inside Security & Vault)
        dialogBinding.settingSwitchPasswordCapture.isChecked = PasswordCaptureService.canCapturePasswords(this)
        dialogBinding.settingSwitchPasswordCapture.isClickable = false
        dialogBinding.settingPasswordCaptureRow.setOnClickListener {
            val wantEnable = !dialogBinding.settingSwitchPasswordCapture.isChecked
            val applyToggle = {
                if (!wantEnable) {
                    config.passwordCaptureBetaSettingEnabled = false
                    dialogBinding.settingSwitchPasswordCapture.isChecked = false
                    updateSecuritySummaries()
                    toast(R.string.password_capture_disabled_toast)
                } else {
                    val proceedConsent = {
                        showPasswordCaptureConsentDialog {
                            config.passwordCaptureConsentAccepted = true
                            config.passwordCaptureBetaSettingEnabled = true
                            dialogBinding.settingSwitchPasswordCapture.isChecked = true
                            updateSecuritySummaries()
                            toast(R.string.password_capture_enabled_toast)
                        }
                    }
                    if (!HistorySecurityManager.isPasswordSet(this)) {
                        toast(R.string.password_required_before_capture)
                        showSetPinDialog(isChangingPin = false) {
                            updateSecuritySummaries()
                            proceedConsent()
                        }
                    } else {
                        proceedConsent()
                    }
                }
            }

            if (config.fingerprintUnlockEnabled) {
                authenticateForProtectedAction(
                    title = getString(R.string.enable_fingerprint_unlock),
                    subtitle = getString(R.string.authenticate_to_change_password_capture)
                ) {
                    applyToggle()
                }
            } else {
                applyToggle()
            }
        }

        dialogBinding.settingClearPasswordsRow.setOnClickListener {
            confirmClearCapturedPasswords()
        }

        // 6. Retention Policy & Excluded Apps (Privacy & Retention)
        dialogBinding.settingRetentionRow.setOnClickListener {
            showRetentionChoiceDialog {
                updatePrivacySummaries()
            }
        }
        dialogBinding.settingExcludedAppsRow.setOnClickListener {
            ManageExcludedAppsDialog(this) {
                updatePrivacySummaries()
            }.show()
        }

        // 7. Export, Import, Debug Logs, Clear All (Backup & Maintenance)
        dialogBinding.settingExportButton.setOnClickListener {
            dialog.dismiss()
            showExportPasswordDialog()
        }
        dialogBinding.settingImportButton.setOnClickListener {
            dialog.dismiss()
            startImportFilePicker()
        }
        dialogBinding.settingDebugLogsRow.setOnClickListener {
            dialog.dismiss()
            startActivity(Intent(this, DebugLogActivity::class.java))
        }
        dialogBinding.settingClearAllRow.setOnClickListener {
            dialog.dismiss()
            confirmClearHistory()
        }

        updateSecuritySummaries()
        updatePrivacySummaries()
        dialog.show()
    }

    private fun getRetentionLabel(days: Int): String {
        return when (days) {
            7 -> getString(R.string.history_retention_7_days)
            30 -> getString(R.string.history_retention_30_days)
            90 -> getString(R.string.history_retention_90_days)
            else -> getString(R.string.history_retention_forever)
        }
    }

    private fun showRetentionChoiceDialog(onUpdated: (() -> Unit)? = null) {
        val options = arrayOf(
            getString(R.string.history_retention_forever),
            getString(R.string.history_retention_7_days),
            getString(R.string.history_retention_30_days),
            getString(R.string.history_retention_90_days)
        )
        val currentDays = config.historyRetentionDays
        val selectedIndex = when (currentDays) {
            7 -> 1
            30 -> 2
            90 -> 3
            else -> 0
        }

        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.history_retention)
            .setSingleChoiceItems(options, selectedIndex) { dialog, which ->
                val newDays = when (which) {
                    1 -> 7
                    2 -> 30
                    3 -> 90
                    else -> 0
                }
                if (newDays != 0 && !config.isRetentionAcknowledged(newDays)) {
                    ConfirmationDialog(
                        activity = this,
                        message = getString(R.string.confirm_retention_msg, newDays),
                        positive = R.string.ok,
                        negative = R.string.cancel
                    ) {
                        config.historyRetentionDays = newDays
                        config.setRetentionAcknowledged(newDays)
                        toast("${getString(R.string.history_retention)}: ${options[which]}")
                        onUpdated?.invoke()
                    }
                } else {
                    config.historyRetentionDays = newDays
                    config.setRetentionAcknowledged(newDays)
                    toast("${getString(R.string.history_retention)}: ${options[which]}")
                    onUpdated?.invoke()
                }
                dialog.dismiss()
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    // ==========================================
    // Phase 6: Encrypted Export & Import
    // ==========================================

    private fun showExportPasswordDialog() {
        val dialogBinding = DialogExportPasswordBinding.inflate(layoutInflater)

        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.export_history_title)
            .setView(dialogBinding.root)
            .setPositiveButton(R.string.export_history, null)
            .setNegativeButton(R.string.cancel, null)
            .create()

        dialog.show()

        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val pass = dialogBinding.exportPasswordInput.text?.toString() ?: ""
            val confirmPass = dialogBinding.exportPasswordConfirmInput.text?.toString() ?: ""

            dialogBinding.exportPasswordLayout.error = null
            dialogBinding.exportPasswordConfirmLayout.error = null

            if (pass.length < 6) {
                dialogBinding.exportPasswordLayout.error = getString(R.string.password_too_short)
                return@setOnClickListener
            }

            if (pass != confirmPass) {
                dialogBinding.exportPasswordConfirmLayout.error = getString(R.string.passwords_dont_match)
                return@setOnClickListener
            }

            pendingExportPassword = pass
            dialog.dismiss()

            // Launch SAF file creator
            val dateStr = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.getDefault()).format(Date())
            val defaultFilename = "input_history_backup_$dateStr.json"
            exportDocumentLauncher.launch(defaultFilename)
        }
    }

    private fun performExportToUri(uri: Uri, password: String) {
        lifecycleScope.launch(Dispatchers.IO) {
            try {
                val outputStream = contentResolver.openOutputStream(uri)
                if (outputStream == null) {
                    withContext(Dispatchers.Main) {
                        toast(getString(R.string.export_failed, "Cannot open output stream"))
                    }
                    return@launch
                }

                val count = HistoryBackupManager.exportEncryptedHistory(
                    applicationContext,
                    outputStream,
                    password
                )

                withContext(Dispatchers.Main) {
                    if (count == 0) {
                        toast(R.string.no_sessions_to_export)
                    } else {
                        toast(getString(R.string.export_successful, count))
                    }
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    toast(getString(R.string.export_failed, e.localizedMessage ?: "Unknown error"))
                }
            }
        }
    }

    private fun startImportFilePicker() {
        importDocumentLauncher.launch(arrayOf("application/json", "*/*"))
    }

    private fun showImportPasswordDialog(uri: Uri) {
        val dialogBinding = DialogImportPasswordBinding.inflate(layoutInflater)

        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.import_history_title)
            .setView(dialogBinding.root)
            .setPositiveButton(R.string.import_history, null)
            .setNegativeButton(R.string.cancel, null)
            .create()

        dialog.show()

        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val pass = dialogBinding.importPasswordInput.text?.toString() ?: ""

            if (pass.isEmpty()) {
                dialogBinding.importPasswordLayout.error = getString(R.string.password_required)
                return@setOnClickListener
            }

            dialogBinding.importPasswordLayout.error = null
            dialog.dismiss()
            performImportFromUri(uri, pass)
        }
    }

    private fun performImportFromUri(uri: Uri, password: String) {
        lifecycleScope.launch(Dispatchers.IO) {
            try {
                val inputStream = contentResolver.openInputStream(uri)
                if (inputStream == null) {
                    withContext(Dispatchers.Main) {
                        toast(getString(R.string.import_failed, "Cannot open input stream"))
                    }
                    return@launch
                }

                val result = HistoryBackupManager.importEncryptedHistory(
                    applicationContext,
                    inputStream,
                    password
                )

                withContext(Dispatchers.Main) {
                    when (result) {
                        is HistoryBackupManager.ImportResult.Success -> {
                            toast(getString(R.string.import_successful, result.importedCount))
                            observeAllSessionDates()
                            loadSelectedDaySessions()
                        }
                        is HistoryBackupManager.ImportResult.Error -> {
                            toast(getString(R.string.import_failed, result.message))
                        }
                    }
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    toast(getString(R.string.import_failed, e.localizedMessage ?: "Unknown error"))
                }
            }
        }
    }

    // ==========================================
    // Phase 5: Feature-Level Authentication Gate
    // ==========================================

    private fun showLockedScreen() {
        binding.historyLockedContainer.beVisibleIf(true)
        binding.historyMainContent.beVisibleIf(false)
    }

    private fun showUnlockedContent() {
        HistorySecurityManager.isUnlocked = true
        binding.historyLockedContainer.beVisibleIf(false)
        binding.historyMainContent.beVisibleIf(true)
        updateAccessibilityStatusBanner()
        InputHistoryRecordingEngine.compactExistingLifecycleDuplicates(applicationContext)
        observeAllSessionDates()
        loadSelectedDaySessions()
        if (pendingOpenSettingsAfterUnlock) {
            pendingOpenSettingsAfterUnlock = false
            showInputHistorySettingsDialog()
        }
    }

    private fun updateAccessibilityStatusBanner() {
        val isActive = AccessibilityRecorderHelper.isRecorderActive(this)
        val showCard = config.recordInputHistory && !isActive
        binding.accessibilityStatusCard.beVisibleIf(showCard)
        if (!showCard) return

        binding.accessibilityStatusTitle.setText(R.string.accessibility_recorder_inactive_title)
        binding.accessibilityStatusSummary.setText(R.string.accessibility_recorder_inactive_summary)
        binding.accessibilityStatusActionButton.setText(R.string.accessibility_recorder_enable_btn)
    }

    private fun lockFeature() {
        activeDetailRefreshCallback = null
        clearAllRevealedSecrets()
        HistorySecurityManager.isUnlocked = false
        sessionsJob?.cancel()
        timestampsJob?.cancel()
        showLockedScreen()
    }

    private fun authenticateUser(isInitial: Boolean) {
        if (!isAuthRequired || HistorySecurityManager.isUnlocked) {
            showUnlockedContent()
            return
        }

        val decision = BiometricAuthController.resolveAuthenticationFlow(
            fingerprintUnlockEnabled = config.fingerprintUnlockEnabled,
            historyLockEnabled = config.historyLockEnabled,
            biometricStatus = BiometricAuthController.getBiometricStatus(this),
            isPasswordSet = HistorySecurityManager.isPasswordSet(this)
        )

        when (decision) {
            BiometricAuthController.AuthFlowDecision.NO_AUTH_REQUIRED -> showUnlockedContent()
            BiometricAuthController.AuthFlowDecision.REQUIRES_PASSWORD_SETUP -> {
                showSetPinDialog(isChangingPin = false)
            }
            BiometricAuthController.AuthFlowDecision.REQUIRE_APP_PASSWORD_FALLBACK -> {
                if (config.fingerprintUnlockEnabled) {
                    toast(R.string.biometric_unavailable_fallback)
                }
                showPinUnlockDialog(canUseBiometrics = false)
            }
            BiometricAuthController.AuthFlowDecision.PROMPT_BIOMETRIC_WITH_PASSWORD_FALLBACK -> {
                BiometricAuthController.authenticate(
                    activity = this,
                    title = getString(R.string.unlock_input_history),
                    subtitle = getString(R.string.authenticate_to_access_history),
                    onSuccess = { onAuthSuccess() },
                    onFallbackPasswordRequired = { canRetryBio, reason ->
                        if (!reason.isNullOrEmpty() && !canRetryBio) {
                            toast(reason)
                        }
                        showPinUnlockDialog(canUseBiometrics = canRetryBio)
                    }
                )
            }
        }
    }

    private fun authenticateForProtectedAction(
        title: String,
        subtitle: String,
        onAuthenticated: () -> Unit
    ) {
        val requirePerActionBio = config.fingerprintUnlockEnabled
        val decision = BiometricAuthController.resolveAuthenticationFlow(
            fingerprintUnlockEnabled = requirePerActionBio,
            historyLockEnabled = config.historyLockEnabled && !HistorySecurityManager.isUnlocked,
            biometricStatus = BiometricAuthController.getBiometricStatus(this),
            isPasswordSet = HistorySecurityManager.isPasswordSet(this)
        )

        when (decision) {
            BiometricAuthController.AuthFlowDecision.NO_AUTH_REQUIRED -> onAuthenticated()
            BiometricAuthController.AuthFlowDecision.REQUIRES_PASSWORD_SETUP -> {
                showSetPinDialog(isChangingPin = false) {
                    onAuthenticated()
                }
            }
            BiometricAuthController.AuthFlowDecision.REQUIRE_APP_PASSWORD_FALLBACK -> {
                if (requirePerActionBio) {
                    toast(R.string.biometric_unavailable_fallback)
                }
                showPinUnlockDialog(
                    canUseBiometrics = false,
                    dialogTitle = getString(R.string.use_app_password),
                    dialogSubtitle = subtitle,
                    finishActivityOnCancel = false,
                    onVerified = onAuthenticated
                )
            }
            BiometricAuthController.AuthFlowDecision.PROMPT_BIOMETRIC_WITH_PASSWORD_FALLBACK -> {
                BiometricAuthController.authenticate(
                    activity = this,
                    title = title,
                    subtitle = subtitle,
                    onSuccess = onAuthenticated,
                    onFallbackPasswordRequired = { canRetryBio, reason ->
                        if (!reason.isNullOrEmpty() && !canRetryBio) {
                            toast(reason)
                        }
                        showPinUnlockDialog(
                            canUseBiometrics = canRetryBio,
                            dialogTitle = getString(R.string.use_app_password),
                            dialogSubtitle = subtitle,
                            finishActivityOnCancel = false,
                            onVerified = onAuthenticated,
                            onRetryBiometrics = {
                                authenticateForProtectedAction(title, subtitle, onAuthenticated)
                            }
                        )
                    }
                )
            }
        }
    }

    private fun handleRevealPasswordClick(session: InputHistorySession, currentlyRevealed: Boolean) {
        val vaultId = session.vault_entry_id
        if (vaultId.isNullOrEmpty()) {
            toast(R.string.password_secret_unavailable)
            return
        }

        if (currentlyRevealed) {
            setRevealedSecret(vaultId, null)
            activeDetailRefreshCallback?.invoke()
            return
        }

        authenticateForProtectedAction(
            title = getString(R.string.show_password),
            subtitle = getString(R.string.authenticate_to_reveal_password)
        ) {
            val secret = PasswordCaptureService.readCapturedPassword(
                context = applicationContext,
                vaultEntryId = vaultId,
                isAuthenticated = true
            )
            if (secret == null) {
                toast(R.string.password_secret_unavailable)
            } else {
                setRevealedSecret(vaultId, secret)
                activeDetailRefreshCallback?.invoke()
            }
        }
    }

    private fun deleteSessionWithOptionalVault(session: InputHistorySession, onDone: (() -> Unit)? = null) {
        lifecycleScope.launch(Dispatchers.IO) {
            val deleted = try {
                val dao = InputHistoryDatabase.getInstance(applicationContext).inputHistoryDao()
                dao.deleteById(session.id)
                if (session.is_password_entry && !session.vault_entry_id.isNullOrEmpty()) {
                    EncryptedPasswordVault.deleteSecret(applicationContext, session.vault_entry_id)
                }
                true
            } catch (_: Exception) {
                false
            }
            withContext(Dispatchers.Main) {
                if (deleted) {
                    if (session.is_password_entry && !session.vault_entry_id.isNullOrEmpty()) {
                        clearSingleRevealedSecret(session.vault_entry_id)
                    }
                    val msg = if (!session.duplicate_group_id.isNullOrEmpty()) {
                        "Duplicate entry deleted"
                    } else {
                        "Session deleted"
                    }
                    toast(msg)
                    onDone?.invoke()
                } else {
                    toast(R.string.unknown_error_occurred)
                }
            }
        }
    }

    private fun showSessionDetailBottomSheet(sessionWithDeletions: SessionWithDeletions) {
        val session = sessionWithDeletions.session
        val deletions = sessionWithDeletions.deletions
        val sheetDialog = BottomSheetDialog(this)
        val sheetBinding = DialogHistorySessionDetailBinding.inflate(layoutInflater)
        sheetDialog.setContentView(sheetBinding.root)
        (sheetBinding.root.parent as? View)?.setBackgroundColor(Color.TRANSPARENT)

        val effectivePkg = session.effective_package_name ?: session.app_package
        val resolvedLabel = appGroupAdapter.resolvePackageLabel(this, effectivePkg, session.app_label)
        val icon = appGroupAdapter.resolvePackageIcon(this, effectivePkg)
        if (icon != null) {
            sheetBinding.detailAppIcon.imageTintList = null
            sheetBinding.detailAppIcon.setImageDrawable(icon)
        } else {
            sheetBinding.detailAppIcon.setImageResource(R.drawable.ic_apps_vector)
            sheetBinding.detailAppIcon.setColorFilter(ContextCompat.getColor(this, R.color.history_text_primary))
        }
        sheetBinding.detailAppName.text = resolvedLabel
        sheetBinding.detailAppPackage.text = effectivePkg

        val activityTs = HistoryGroupingHelper.activityTime(sessionWithDeletions)
        val timeText = detailTimeFormat.format(Date(activityTs))
        sheetBinding.detailSessionTime.text = if (session.end_timestamp - session.start_timestamp >= 60_000L) {
            "$timeText (edited)"
        } else {
            timeText
        }

        // Status badge styled for obsidian dark surface
        val (statusText, statusColorHex, statusBgHex) = resolveSessionStatusStyle(session.status)
        sheetBinding.detailStatusBadge.text = statusText
        sheetBinding.detailStatusBadge.setTextColor(Color.parseColor(statusColorHex))
        sheetBinding.detailStatusBadge.background = GradientDrawable().apply {
            cornerRadius = 18f
            setColor(Color.parseColor(statusBgHex))
            setStroke(1, Color.parseColor(statusColorHex))
        }

        // Snapshot / Checkpoint badge
        when (session.record_kind) {
            InputHistoryRecordingEngine.RECORD_KIND_SNAPSHOT -> {
                sheetBinding.detailSnapshotBadge.visibility = View.VISIBLE
                sheetBinding.detailSnapshotBadge.text = "SNAPSHOT"
                sheetBinding.detailSnapshotBadge.setTextColor(ContextCompat.getColor(this, R.color.history_text_secondary))
                sheetBinding.detailSnapshotBadge.background = GradientDrawable().apply {
                    cornerRadius = 16f
                    setColor(Color.parseColor("#1F969CA8"))
                    setStroke(1, Color.parseColor("#737985"))
                }
            }
            InputHistoryRecordingEngine.RECORD_KIND_CHECKPOINT -> {
                sheetBinding.detailSnapshotBadge.visibility = View.VISIBLE
                sheetBinding.detailSnapshotBadge.text = "CHECKPOINT"
                sheetBinding.detailSnapshotBadge.setTextColor(ContextCompat.getColor(this, R.color.history_accent_purple))
                sheetBinding.detailSnapshotBadge.background = GradientDrawable().apply {
                    cornerRadius = 16f
                    setColor(Color.parseColor("#22C084FC"))
                    setStroke(1, Color.parseColor("#C084FC"))
                }
            }
            else -> sheetBinding.detailSnapshotBadge.visibility = View.GONE
        }

        // Lifecycle chain label
        val lid = session.lifecycle_id
        if (!lid.isNullOrEmpty() && lid != "legacy") {
            val shortId = if (lid.length > 8) lid.take(8) else lid
            sheetBinding.detailLifecycleText.visibility = View.VISIBLE
            sheetBinding.detailLifecycleText.text = if (session.retry_of != null) {
                "↳ Lifecycle #$shortId (retry of #${session.retry_of})"
            } else {
                "↳ Lifecycle #$shortId"
            }
        } else {
            sheetBinding.detailLifecycleText.visibility = View.GONE
        }

        // Context summary
        val ctxSummary = InputContextDisplayHelper.formatSessionContext(this, session)
        if (ctxSummary != null) {
            sheetBinding.detailContextSummary.visibility = View.VISIBLE
            sheetBinding.detailContextSummary.text = ctxSummary
        } else {
            sheetBinding.detailContextSummary.visibility = View.GONE
        }

        // Duplicate badge & delete label
        val isDuplicate = !session.duplicate_group_id.isNullOrEmpty()
        if (isDuplicate) {
            sheetBinding.detailDuplicateBadge.visibility = View.VISIBLE
            sheetBinding.detailDuplicateBadge.setTextColor(ContextCompat.getColor(this, R.color.history_accent_purple))
            sheetBinding.detailDuplicateBadge.background = GradientDrawable().apply {
                cornerRadius = 16f
                setColor(Color.parseColor("#22C084FC"))
                setStroke(1, Color.parseColor("#C084FC"))
            }
            sheetBinding.detailBtnDelete.text = getString(R.string.history_delete_duplicate)
        } else {
            sheetBinding.detailDuplicateBadge.visibility = View.GONE
            sheetBinding.detailBtnDelete.text = getString(R.string.history_delete_session)
        }

        // Content & password or deletions ledger binding
        val bindContentState: () -> Unit = {
            if (session.is_password_entry) {
                sheetBinding.detailDeletionsBadge.text = getString(R.string.history_no_edits)
                sheetBinding.detailBtnToggleDeleted.visibility = View.GONE
                sheetBinding.detailPasswordBadge.visibility = View.VISIBLE
                sheetBinding.detailPasswordBadge.setTextColor(ContextCompat.getColor(this, R.color.history_accent_pink))
                sheetBinding.detailPasswordBadge.background = GradientDrawable().apply {
                    cornerRadius = 16f
                    setColor(Color.parseColor("#22F472B6"))
                    setStroke(1, Color.parseColor("#F472B6"))
                }
                sheetBinding.detailPasswordActions.visibility = View.VISIBLE

                val revealed = appGroupAdapter.getRevealedSecret(session.vault_entry_id)
                val isRevealed = revealed != null
                sheetBinding.detailBtnShowPassword.setText(if (isRevealed) R.string.hide_password else R.string.show_password)
                sheetBinding.detailBtnShowPassword.setIconResource(
                    if (isRevealed) R.drawable.ic_visibility_off_vector else R.drawable.ic_visibility_vector
                )
                sheetBinding.detailContentText.setTextIsSelectable(isRevealed)
                sheetBinding.detailContentText.text = revealed ?: HistorySecurityManager.MASKED_PASSWORD_PLACEHOLDER
                sheetBinding.detailBtnShowPassword.setOnClickListener {
                    handleRevealPasswordClick(session, isRevealed)
                }
                sheetBinding.detailBtnCopyPassword.setOnClickListener {
                    handleCopyPasswordClick(session)
                }
            } else {
                sheetBinding.detailPasswordBadge.visibility = View.GONE
                sheetBinding.detailPasswordActions.visibility = View.GONE
                SessionDeletionUiHelper.bindNonPasswordSession(
                    views = SessionDeletionUiHelper.Views(
                        deletionsCountView = sheetBinding.detailDeletionsBadge,
                        contentTextView = sheetBinding.detailContentText,
                        toggleShowDeletedButton = sheetBinding.detailBtnToggleDeleted
                    ),
                    session = session,
                    deletions = deletions,
                    uiState = deletionUiState,
                    onRequestRebind = { activeDetailRefreshCallback?.invoke() }
                )
            }
        }
        activeDetailRefreshCallback = bindContentState
        bindContentState()

        // Attribution correction button
        sheetBinding.detailBtnChangeApp.text = if (session.attribution_confidence < 0.5f) {
            getString(R.string.assign_app)
        } else {
            getString(R.string.change_app)
        }
        sheetBinding.detailBtnChangeApp.setOnClickListener {
            sheetDialog.dismiss()
            if (session.id != 0L) {
                val intent = Intent(this, AppPickerActivity::class.java).apply {
                    putExtra("EXTRA_RECORD_IDS", longArrayOf(session.id))
                    putExtra("EXTRA_CURRENT_PACKAGE", effectivePkg)
                }
                startActivity(intent)
            }
        }

        // Delete button
        sheetBinding.detailBtnDelete.setOnClickListener {
            deleteSessionWithOptionalVault(session) {
                sheetDialog.dismiss()
            }
        }

        sheetDialog.setOnDismissListener {
            activeDetailRefreshCallback = null
        }
        sheetDialog.show()
    }

    private fun resolveSessionStatusStyle(status: String): Triple<String, String, String> = when (status) {
        InputHistoryRecordingEngine.STATUS_SENT, "0", "COMPLETED" -> Triple("SENT", "#4ADE80", "#1F4ADE80")
        InputHistoryRecordingEngine.STATUS_LEFT_FIELD -> Triple("LEFT FIELD", "#6FA3FF", "#1F6FA3FF")
        InputHistoryRecordingEngine.STATUS_DISCARDED, "1" -> Triple("DISCARDED", "#FB923C", "#22FB923C")
        InputHistoryRecordingEngine.STATUS_CLEARED_UNKNOWN -> Triple("UNCLEAR", "#969CA8", "#20969CA8")
        InputHistoryRecordingEngine.STATUS_RECOVERED -> Triple("RECOVERED", "#C084FC", "#22C084FC")
        InputHistoryRecordingEngine.STATUS_DRAFT -> Triple("DRAFT", "#FACC15", "#22FACC15")
        InputHistoryRecordingEngine.STATUS_SEND_FAILED_SUSPECTED -> Triple("FAILED", "#F87171", "#22F87171")
        InputHistoryRecordingEngine.STATUS_SUBMITTED_QUERY -> Triple("QUERY", "#2DD4BF", "#202DD4BF")
        InputHistoryRecordingEngine.STATUS_RETRY_SUSPECTED -> Triple("RETRY", "#FACC15", "#22FACC15")
        else -> Triple(status, "#969CA8", "#20969CA8")
    }

    private fun bindSessionPeekCard(
        peekBinding: PopupHistorySessionPeekBinding,
        sessionWithDeletions: SessionWithDeletions
    ) {
        val session = sessionWithDeletions.session
        val deletions = sessionWithDeletions.deletions
        val effectivePkg = session.effective_package_name ?: session.app_package
        val resolvedLabel = appGroupAdapter.resolvePackageLabel(this, effectivePkg, session.app_label)
        val icon = appGroupAdapter.resolvePackageIcon(this, effectivePkg)
        if (icon != null) {
            peekBinding.peekAppIcon.imageTintList = null
            peekBinding.peekAppIcon.setImageDrawable(icon)
        } else {
            peekBinding.peekAppIcon.setImageResource(R.drawable.ic_apps_vector)
            peekBinding.peekAppIcon.setColorFilter(ContextCompat.getColor(this, R.color.history_text_primary))
        }
        peekBinding.peekAppName.text = resolvedLabel
        peekBinding.peekAppPackage.text = effectivePkg

        val activityTs = HistoryGroupingHelper.activityTime(sessionWithDeletions)
        val timeText = detailTimeFormat.format(Date(activityTs))
        peekBinding.peekSessionTime.text = if (session.end_timestamp - session.start_timestamp >= 60_000L) {
            "$timeText (edited)"
        } else {
            timeText
        }

        val (statusText, statusColorHex, statusBgHex) = resolveSessionStatusStyle(session.status)
        peekBinding.peekStatusBadge.text = statusText
        peekBinding.peekStatusBadge.setTextColor(Color.parseColor(statusColorHex))
        peekBinding.peekStatusBadge.background = GradientDrawable().apply {
            cornerRadius = 18f
            setColor(Color.parseColor(statusBgHex))
            setStroke(1, Color.parseColor(statusColorHex))
        }

        when (session.record_kind) {
            InputHistoryRecordingEngine.RECORD_KIND_SNAPSHOT -> {
                peekBinding.peekSnapshotBadge.visibility = View.VISIBLE
                peekBinding.peekSnapshotBadge.text = "SNAPSHOT"
                peekBinding.peekSnapshotBadge.setTextColor(ContextCompat.getColor(this, R.color.history_text_secondary))
                peekBinding.peekSnapshotBadge.background = GradientDrawable().apply {
                    cornerRadius = 16f
                    setColor(Color.parseColor("#1F969CA8"))
                    setStroke(1, Color.parseColor("#737985"))
                }
            }
            InputHistoryRecordingEngine.RECORD_KIND_CHECKPOINT -> {
                peekBinding.peekSnapshotBadge.visibility = View.VISIBLE
                peekBinding.peekSnapshotBadge.text = "CHECKPOINT"
                peekBinding.peekSnapshotBadge.setTextColor(ContextCompat.getColor(this, R.color.history_accent_purple))
                peekBinding.peekSnapshotBadge.background = GradientDrawable().apply {
                    cornerRadius = 16f
                    setColor(Color.parseColor("#22C084FC"))
                    setStroke(1, Color.parseColor("#C084FC"))
                }
            }
            else -> peekBinding.peekSnapshotBadge.visibility = View.GONE
        }

        val lid = session.lifecycle_id
        if (!lid.isNullOrEmpty() && lid != "legacy") {
            val shortId = if (lid.length > 8) lid.take(8) else lid
            peekBinding.peekLifecycleText.visibility = View.VISIBLE
            peekBinding.peekLifecycleText.text = if (session.retry_of != null) {
                "↳ Lifecycle #$shortId (retry of #${session.retry_of})"
            } else {
                "↳ Lifecycle #$shortId"
            }
        } else {
            peekBinding.peekLifecycleText.visibility = View.GONE
        }

        val ctxSummary = InputContextDisplayHelper.formatSessionContext(this, session)
        if (ctxSummary != null) {
            peekBinding.peekContextSummary.visibility = View.VISIBLE
            peekBinding.peekContextSummary.text = ctxSummary
        } else {
            peekBinding.peekContextSummary.visibility = View.GONE
        }

        if (!session.duplicate_group_id.isNullOrEmpty()) {
            peekBinding.peekDuplicateBadge.visibility = View.VISIBLE
            peekBinding.peekDuplicateBadge.setTextColor(ContextCompat.getColor(this, R.color.history_accent_purple))
            peekBinding.peekDuplicateBadge.background = GradientDrawable().apply {
                cornerRadius = 16f
                setColor(Color.parseColor("#22C084FC"))
                setStroke(1, Color.parseColor("#C084FC"))
            }
        } else {
            peekBinding.peekDuplicateBadge.visibility = View.GONE
        }

        if (session.is_password_entry) {
            peekBinding.peekDeletionsBadge.text = getString(R.string.history_no_edits)
            peekBinding.peekPasswordBadge.visibility = View.VISIBLE
            peekBinding.peekPasswordBadge.setTextColor(ContextCompat.getColor(this, R.color.history_accent_pink))
            peekBinding.peekPasswordBadge.background = GradientDrawable().apply {
                cornerRadius = 16f
                setColor(Color.parseColor("#22F472B6"))
                setStroke(1, Color.parseColor("#F472B6"))
            }
            val revealed = appGroupAdapter.getRevealedSecret(session.vault_entry_id)
            peekBinding.peekContentText.text = revealed ?: HistorySecurityManager.MASKED_PASSWORD_PLACEHOLDER
            peekBinding.peekContentText.setTextColor(ContextCompat.getColor(this, R.color.history_text_primary))
        } else {
            peekBinding.peekPasswordBadge.visibility = View.GONE
            val formatted = org.fossify.keyboard.helpers.DeletionDisplayFormatter.format(session.final_text, deletions)
            val deletionCount = formatted.totalVerifiedSpans
            peekBinding.peekDeletionsBadge.text = when {
                formatted.clusters.isEmpty() -> getString(R.string.history_no_edits)
                deletionCount == 1 -> "1 deletion"
                else -> "$deletionCount deletions"
            }
            val previewText = when {
                formatted.cleanText.isNotEmpty() -> formatted.cleanText
                deletions.isNotEmpty() -> getString(R.string.history_all_text_cleared)
                else -> getString(R.string.history_empty_session)
            }
            peekBinding.peekContentText.text = previewText
            peekBinding.peekContentText.setTextColor(
                ContextCompat.getColor(
                    this,
                    if (formatted.cleanText.isNotEmpty()) R.color.history_text_primary else R.color.history_text_muted
                )
            )
        }
    }

    private fun showSessionPeekPopup(sessionWithDeletions: SessionWithDeletions, anchorView: View) {
        if (isFinishing || isDestroyed || !anchorView.isAttachedToWindow) return
        dismissSessionPeekPopup()

        val peekBinding = PopupHistorySessionPeekBinding.inflate(layoutInflater)
        bindSessionPeekCard(peekBinding, sessionWithDeletions)

        val density = resources.displayMetrics.density
        val sideMarginPx = (16f * density).toInt()
        val popupWidth = (resources.displayMetrics.widthPixels - sideMarginPx * 2).coerceAtLeast(1)

        // Keep popup non-focusable and non-touchable so the originating view & activity keep receiving ACTION_UP/CANCEL
        val popup = PopupWindow(
            peekBinding.root,
            popupWidth,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            false
        ).apply {
            isTouchable = false
            isOutsideTouchable = false
            isClippingEnabled = true
            elevation = 16f * density
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        }

        peekBinding.root.measure(
            View.MeasureSpec.makeMeasureSpec(popupWidth, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(resources.displayMetrics.heightPixels, View.MeasureSpec.AT_MOST)
        )
        val popupHeight = peekBinding.root.measuredHeight

        val anchorLocation = IntArray(2)
        anchorView.getLocationInWindow(anchorLocation)
        val anchorTop = anchorLocation[1]
        val anchorBottom = anchorTop + anchorView.height
        val targetY = computePeekPopupY(
            anchorTopY = anchorTop,
            anchorBottomY = anchorBottom,
            popupHeight = popupHeight,
            screenHeight = resources.displayMetrics.heightPixels,
            marginPx = (12f * density).toInt()
        )

        peekBinding.root.alpha = 0f
        peekBinding.root.scaleX = 0.94f
        peekBinding.root.scaleY = 0.94f
        activePeekPopup = popup
        popup.showAtLocation(window.decorView, Gravity.TOP or Gravity.CENTER_HORIZONTAL, 0, targetY)
        peekBinding.root.animate()
            .alpha(1f)
            .scaleX(1f)
            .scaleY(1f)
            .setDuration(130L)
            .setInterpolator(DecelerateInterpolator())
            .start()
    }

    private fun dismissSessionPeekPopup() {
        val popup = activePeekPopup ?: return
        activePeekPopup = null
        try {
            if (popup.isShowing) {
                popup.dismiss()
            }
        } catch (_: IllegalArgumentException) {
            // Window already detached
        }
    }

    private fun handleCopyPasswordClick(session: InputHistorySession) {
        val vaultId = session.vault_entry_id
        if (vaultId.isNullOrEmpty()) {
            toast(R.string.password_secret_unavailable)
            return
        }

        authenticateForProtectedAction(
            title = getString(R.string.copy_password),
            subtitle = getString(R.string.authenticate_to_reveal_password)
        ) {
            val secret = PasswordCaptureService.readCapturedPassword(
                context = applicationContext,
                vaultEntryId = vaultId,
                isAuthenticated = true
            )
            if (secret == null) {
                toast(R.string.password_secret_unavailable)
                return@authenticateForProtectedAction
            }

            val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            if (clipboard != null) {
                val clip = ClipData.newPlainText(getString(R.string.password_entry_badge), secret).apply {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                        val sensitiveKey = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            ClipDescription.EXTRA_IS_SENSITIVE
                        } else {
                            "android.content.extra.IS_SENSITIVE"
                        }
                        description.extras = PersistableBundle().apply {
                            putBoolean(sensitiveKey, true)
                        }
                    }
                }
                clipboard.setPrimaryClip(clip)
                toast(R.string.password_copied_to_clipboard)
            }
        }
    }

    private fun showPasswordCaptureConsentDialog(onConsentAccepted: () -> Unit) {
        val dialogBinding = DialogPasswordCaptureConsentBinding.inflate(layoutInflater)

        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.password_capture_consent_title)
            .setView(dialogBinding.root)
            .setPositiveButton(R.string.password_capture_enable_action) { _, _ ->
                onConsentAccepted()
            }
            .setNegativeButton(R.string.cancel, null)
            .create()

        dialog.show()

        val positiveBtn = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
        positiveBtn.isEnabled = false
        dialogBinding.passwordCaptureConsentCheckbox.setOnCheckedChangeListener { _, isChecked ->
            positiveBtn.isEnabled = isChecked
        }
    }

    private fun confirmClearCapturedPasswords() {
        val runClear = {
            ConfirmationDialog(
                activity = this,
                message = getString(R.string.clear_all_passwords_confirm_msg),
                messageId = R.string.clear_all_passwords_confirm_msg,
                positive = R.string.permanently_delete,
                negative = R.string.cancel
            ) {
                lifecycleScope.launch(Dispatchers.IO) {
                    PasswordCaptureService.clearAllCapturedPasswords(applicationContext)
                    withContext(Dispatchers.Main) {
                        clearAllRevealedSecrets()
                        toast(R.string.captured_passwords_cleared)
                        observeAllSessionDates()
                        loadSelectedDaySessions()
                    }
                }
            }
        }

        if (config.fingerprintUnlockEnabled) {
            authenticateForProtectedAction(
                title = getString(R.string.clear_all_captured_passwords),
                subtitle = getString(R.string.clear_all_captured_passwords_summary)
            ) {
                runClear()
            }
        } else {
            runClear()
        }
    }

    private fun showSetPinDialog(isChangingPin: Boolean, onSaved: (() -> Unit)? = null) {
        val dialogBinding = DialogSetHistoryPinBinding.inflate(layoutInflater)
        dialogBinding.setPinDescription.text = getString(R.string.set_vault_password_desc)

        val isMandatoryInitialSetup = !isChangingPin && onSaved == null && isAuthRequired && !HistorySecurityManager.isUnlocked
        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle(if (isChangingPin) R.string.change_app_vault_password else R.string.set_app_vault_password)
            .setView(dialogBinding.root)
            .setPositiveButton(R.string.ok, null)
            .setNegativeButton(R.string.cancel) { d, _ ->
                d.dismiss()
                if (isMandatoryInitialSetup) {
                    finish()
                }
            }
            .setCancelable(!isMandatoryInitialSetup)
            .create()

        dialog.setOnCancelListener {
            if (isMandatoryInitialSetup) {
                finish()
            }
        }

        dialog.show()

        // Override positive button click to prevent auto-dismiss on validation failure
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val pin = dialogBinding.pinInput.text?.toString()?.trim() ?: ""
            val confirm = dialogBinding.pinConfirmInput.text?.toString()?.trim() ?: ""

            dialogBinding.pinInputLayout.error = null
            dialogBinding.pinConfirmLayout.error = null

            if (pin.length < 4) {
                dialogBinding.pinInputLayout.error = getString(R.string.vault_password_too_short)
                return@setOnClickListener
            }

            if (pin != confirm) {
                dialogBinding.pinConfirmLayout.error = getString(R.string.vault_password_mismatch)
                return@setOnClickListener
            }

            // Secure storage via EncryptedSharedPreferences (never plaintext, never logged)
            HistorySecurityManager.setVaultPassword(this, pin)
            toast(R.string.vault_password_saved)
            dialog.dismiss()
            if (onSaved != null) {
                onSaved()
            } else {
                onAuthSuccess()
            }
        }
    }

    private fun showPinUnlockDialog(
        canUseBiometrics: Boolean,
        dialogTitle: String = getString(R.string.unlock_input_history),
        dialogSubtitle: String = getString(R.string.unlock_with_app_password_desc),
        finishActivityOnCancel: Boolean = true,
        onVerified: (() -> Unit)? = null,
        onRetryBiometrics: (() -> Unit)? = null
    ) {
        val dialogBinding = DialogUnlockHistoryPinBinding.inflate(layoutInflater)
        dialogBinding.unlockPinDescription.text = dialogSubtitle
        dialogBinding.unlockUseBiometricsBtn.beVisibleIf(canUseBiometrics)

        var dialogRef: AlertDialog? = null

        dialogBinding.unlockUseBiometricsBtn.setOnClickListener {
            dialogRef?.dismiss()
            if (onRetryBiometrics != null) {
                onRetryBiometrics()
            } else {
                authenticateUser(isInitial = false)
            }
        }

        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle(dialogTitle)
            .setView(dialogBinding.root)
            .setPositiveButton(R.string.unlock, null)
            .setNegativeButton(R.string.cancel) { d, _ ->
                d.dismiss()
                if (finishActivityOnCancel && !HistorySecurityManager.isUnlocked) {
                    finish()
                }
            }
            .setCancelable(!finishActivityOnCancel)
            .create()

        dialogRef = dialog
        dialog.show()

        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val enteredPin = dialogBinding.unlockPinInput.text?.toString()?.trim() ?: ""
            if (HistorySecurityManager.verifyVaultPassword(this, enteredPin)) {
                dialogBinding.unlockPinLayout.error = null
                dialog.dismiss()
                if (onVerified != null) {
                    onVerified()
                } else {
                    onAuthSuccess()
                }
            } else {
                dialogBinding.unlockPinLayout.error = getString(R.string.incorrect_vault_password)
                dialogBinding.unlockPinInput.setText("")
            }
        }
    }

    private fun onAuthSuccess() {
        HistorySecurityManager.isUnlocked = true
        showUnlockedContent()
    }

    private fun confirmClearHistory() {
        if (!HistorySecurityManager.isPasswordSet(this)) {
            // Fallback confirmation if no PIN has been set
            ConfirmationDialog(
                activity = this,
                message = "",
                messageId = R.string.clear_history_confirmation,
                positive = R.string.yes,
                negative = R.string.cancel
            ) {
                executePermanentDeletion()
            }
            return
        }

        // Require Phase 5 PIN/Vault Password confirmation to permanently delete all history records
        val dialogBinding = DialogClearHistoryPinBinding.inflate(layoutInflater)
        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.clear_history_pin_title)
            .setView(dialogBinding.root)
            .setPositiveButton(R.string.permanently_delete, null)
            .setNegativeButton(R.string.cancel, null)
            .create()

        dialog.show()

        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val enteredPin = dialogBinding.clearPinInput.text?.toString()?.trim() ?: ""
            if (HistorySecurityManager.verifyVaultPassword(this, enteredPin)) {
                dialog.dismiss()
                executePermanentDeletion()
            } else {
                dialogBinding.clearPinLayout.error = getString(R.string.incorrect_vault_password)
                dialogBinding.clearPinInput.setText("")
            }
        }
    }

    private fun executePermanentDeletion() {
        lifecycleScope.launch(Dispatchers.IO) {
            val cleared = try {
                val db = InputHistoryDatabase.getInstance(applicationContext)
                db.runInTransaction {
                    db.inputHistoryDao().clearAll()
                    db.deletionEventDao().clearAll()
                }
                EncryptedPasswordVault.clearAllSecrets(applicationContext)
                true
            } catch (_: Exception) {
                false
            }

            withContext(Dispatchers.Main) {
                if (cleared) {
                    clearAllRevealedSecrets()
                    toast(R.string.history_permanently_cleared)
                    sessionDatesSet.clear()
                    updateCalendarDisplay()
                    loadSelectedDaySessions()
                } else {
                    toast(R.string.unknown_error_occurred)
                }
            }
        }
    }

    // ==========================================
    // Calendar Navigation & Day View Loading
    // ==========================================

    private fun setupCalendarNavigation() {
        binding.apply {
            calendarPrevMonth.setOnClickListener {
                if (displayedMonth == 0) {
                    displayedMonth = 11
                    displayedYear--
                } else {
                    displayedMonth--
                }
                updateCalendarDisplay()
            }

            calendarNextMonth.setOnClickListener {
                if (displayedMonth == 11) {
                    displayedMonth = 0
                    displayedYear++
                } else {
                    displayedMonth++
                }
                updateCalendarDisplay()
            }

            calendarTodayBtn.setOnClickListener {
                val today = Calendar.getInstance()
                displayedYear = today.get(Calendar.YEAR)
                displayedMonth = today.get(Calendar.MONTH)
                selectedYear = displayedYear
                selectedMonth = displayedMonth
                selectedDay = today.get(Calendar.DAY_OF_MONTH)
                isTodayTimelineMode = false
                updateTodayTimelineButtonVisualState()
                updateCalendarDisplay()
                loadSelectedDaySessions()
            }
        }
        updateCalendarDisplay()
    }

    private fun setupFilterChips() {
        binding.apply {
            segTabAll.setOnClickListener {
                currentFilterMode = HistoryFilterMode.ALL
                currentFilterStatuses = null
                selectedBlockIndex = null
                updateFilterTabsVisualState()
                loadSelectedDaySessions()
            }
            segTabSent.setOnClickListener {
                currentFilterMode = HistoryFilterMode.STATUSES
                currentFilterStatuses = listOf(
                    InputHistoryRecordingEngine.STATUS_SENT,
                    InputHistoryRecordingEngine.STATUS_LEFT_FIELD,
                    "0",
                    "COMPLETED"
                )
                selectedBlockIndex = null
                updateFilterTabsVisualState()
                loadSelectedDaySessions()
            }
            segTabDiscarded.setOnClickListener {
                currentFilterMode = HistoryFilterMode.STATUSES
                currentFilterStatuses = listOf(
                    InputHistoryRecordingEngine.STATUS_DISCARDED,
                    "1"
                )
                selectedBlockIndex = null
                updateFilterTabsVisualState()
                loadSelectedDaySessions()
            }
            segTabUnclear.setOnClickListener {
                currentFilterMode = HistoryFilterMode.STATUSES
                currentFilterStatuses = listOf(InputHistoryRecordingEngine.STATUS_CLEARED_UNKNOWN)
                selectedBlockIndex = null
                updateFilterTabsVisualState()
                loadSelectedDaySessions()
            }
            segTabFailed.setOnClickListener {
                currentFilterMode = HistoryFilterMode.STATUSES
                currentFilterStatuses = listOf(InputHistoryRecordingEngine.STATUS_SEND_FAILED_SUSPECTED)
                selectedBlockIndex = null
                updateFilterTabsVisualState()
                loadSelectedDaySessions()
            }

            extraFilterQuery.setOnClickListener {
                if (currentFilterMode == HistoryFilterMode.STATUSES &&
                    currentFilterStatuses == listOf(InputHistoryRecordingEngine.STATUS_SUBMITTED_QUERY)
                ) {
                    currentFilterMode = HistoryFilterMode.ALL
                    currentFilterStatuses = null
                } else {
                    currentFilterMode = HistoryFilterMode.STATUSES
                    currentFilterStatuses = listOf(InputHistoryRecordingEngine.STATUS_SUBMITTED_QUERY)
                }
                selectedBlockIndex = null
                updateFilterTabsVisualState()
                loadSelectedDaySessions()
            }
            extraFilterRecover.setOnClickListener {
                currentFilterMode = if (currentFilterMode == HistoryFilterMode.RECOVER) {
                    HistoryFilterMode.ALL
                } else {
                    HistoryFilterMode.RECOVER
                }
                currentFilterStatuses = null
                selectedBlockIndex = null
                updateFilterTabsVisualState()
                loadSelectedDaySessions()
            }
            extraFilterRetries.setOnClickListener {
                currentFilterMode = if (currentFilterMode == HistoryFilterMode.RETRIES) {
                    HistoryFilterMode.ALL
                } else {
                    HistoryFilterMode.RETRIES
                }
                currentFilterStatuses = null
                selectedBlockIndex = null
                updateFilterTabsVisualState()
                loadSelectedDaySessions()
            }
            extraFilterDuplicates.setOnClickListener {
                currentFilterMode = if (currentFilterMode == HistoryFilterMode.DUPLICATES) {
                    HistoryFilterMode.ALL
                } else {
                    HistoryFilterMode.DUPLICATES
                }
                currentFilterStatuses = null
                selectedBlockIndex = null
                updateFilterTabsVisualState()
                loadSelectedDaySessions()
            }
        }
        updateFilterTabsVisualState()
    }

    private fun updateFilterTabsVisualState() {
        val activeSegIndex = when {
            currentFilterMode == HistoryFilterMode.ALL -> 0
            currentFilterMode == HistoryFilterMode.STATUSES &&
                currentFilterStatuses?.contains(InputHistoryRecordingEngine.STATUS_SENT) == true -> 1
            currentFilterMode == HistoryFilterMode.STATUSES &&
                currentFilterStatuses?.contains(InputHistoryRecordingEngine.STATUS_DISCARDED) == true -> 2
            currentFilterMode == HistoryFilterMode.STATUSES &&
                currentFilterStatuses?.contains(InputHistoryRecordingEngine.STATUS_CLEARED_UNKNOWN) == true -> 3
            currentFilterMode == HistoryFilterMode.STATUSES &&
                currentFilterStatuses?.contains(InputHistoryRecordingEngine.STATUS_SEND_FAILED_SUSPECTED) == true -> 4
            else -> -1
        }

        val tabs = listOf(
            binding.segTabAll,
            binding.segTabSent,
            binding.segTabDiscarded,
            binding.segTabUnclear,
            binding.segTabFailed
        )
        tabs.forEachIndexed { idx, tab ->
            val isActive = idx == activeSegIndex
            if (isActive) {
                tab.setBackgroundResource(R.drawable.bg_history_segmented_active)
                tab.setTypeface(null, android.graphics.Typeface.BOLD)
                tab.setTextColor(ContextCompat.getColor(this, R.color.history_text_primary))
            } else {
                tab.background = null
                tab.setTypeface(null, android.graphics.Typeface.NORMAL)
                tab.setTextColor(ContextCompat.getColor(this, R.color.history_text_primary))
            }
        }

        val divs = listOf(binding.segDiv1, binding.segDiv2, binding.segDiv3, binding.segDiv4)
        divs.forEachIndexed { idx, div ->
            val adjacentToActive = activeSegIndex == idx || activeSegIndex == idx + 1
            div.visibility = if (adjacentToActive) View.INVISIBLE else View.VISIBLE
        }

        val isQuery = currentFilterMode == HistoryFilterMode.STATUSES &&
            currentFilterStatuses?.contains(InputHistoryRecordingEngine.STATUS_SUBMITTED_QUERY) == true
        setSecondaryPillActive(binding.extraFilterQuery, isQuery)
        setSecondaryPillActive(binding.extraFilterRecover, currentFilterMode == HistoryFilterMode.RECOVER)
        setSecondaryPillActive(binding.extraFilterRetries, currentFilterMode == HistoryFilterMode.RETRIES)
        setSecondaryPillActive(binding.extraFilterDuplicates, currentFilterMode == HistoryFilterMode.DUPLICATES)
    }

    private fun setSecondaryPillActive(view: TextView, active: Boolean) {
        view.setBackgroundResource(
            if (active) R.drawable.bg_history_filter_pill_active else R.drawable.bg_history_filter_pill
        )
        view.setTextColor(
            ContextCompat.getColor(
                this,
                if (active) R.color.history_text_primary else R.color.history_text_secondary
            )
        )
    }

    /**
     * Observes all recorded session timestamps from Room to mark dates with indicator dots.
     */
    private fun observeAllSessionDates() {
        timestampsJob?.cancel()
        val dao = InputHistoryDatabase.getInstance(applicationContext).inputHistoryDao()
        timestampsJob = lifecycleScope.launch {
            dao.getAllSessionTimestamps().collectLatest { timestamps ->
                sessionDatesSet.clear()
                val cal = Calendar.getInstance()
                for (ts in timestamps) {
                    cal.timeInMillis = ts
                    val y = cal.get(Calendar.YEAR)
                    val m = cal.get(Calendar.MONTH)
                    val d = cal.get(Calendar.DAY_OF_MONTH)
                    sessionDatesSet.add("$y-$m-$d")
                }
                updateCalendarDisplay()
            }
        }
    }

    /**
     * Generates day cells for displayedMonth/displayedYear and updates calendarAdapter.
     */
    private fun updateCalendarDisplay() {
        val cal = Calendar.getInstance().apply {
            set(Calendar.YEAR, displayedYear)
            set(Calendar.MONTH, displayedMonth)
            set(Calendar.DAY_OF_MONTH, 1)
        }

        binding.calendarMonthTitle.text = monthYearFormat.format(cal.time)

        // Determine starting day of week (Sunday=1, Monday=2, etc.)
        val startDayOfWeek = cal.get(Calendar.DAY_OF_WEEK) // 1..7 (1 = Sunday)
        val maxDaysInMonth = cal.getActualMaximum(Calendar.DAY_OF_MONTH)

        val todayCal = Calendar.getInstance()
        val todayYear = todayCal.get(Calendar.YEAR)
        val todayMonth = todayCal.get(Calendar.MONTH)
        val todayDay = todayCal.get(Calendar.DAY_OF_MONTH)

        val dayCells = ArrayList<CalendarDayModel>()

        // 1. Add empty padding cells for days before the 1st
        val leadingEmptyCount = startDayOfWeek - 1
        for (i in 0 until leadingEmptyCount) {
            dayCells.add(
                CalendarDayModel(
                    day = 0,
                    month = displayedMonth,
                    year = displayedYear,
                    isCurrentMonth = false,
                    isSelected = false,
                    isToday = false,
                    hasSessions = false
                )
            )
        }

        // 2. Add actual days of current month
        for (d in 1..maxDaysInMonth) {
            val dateKey = "$displayedYear-$displayedMonth-$d"
            val hasSessions = sessionDatesSet.contains(dateKey)
            val isSelected = (displayedYear == selectedYear && displayedMonth == selectedMonth && d == selectedDay)
            val isToday = (displayedYear == todayYear && displayedMonth == todayMonth && d == todayDay)

            dayCells.add(
                CalendarDayModel(
                    day = d,
                    month = displayedMonth,
                    year = displayedYear,
                    isCurrentMonth = true,
                    isSelected = isSelected,
                    isToday = isToday,
                    hasSessions = hasSessions
                )
            )
        }

        // 3. Trailing padding to make multiple of 7
        val trailingEmptyCount = (7 - (dayCells.size % 7)) % 7
        for (i in 0 until trailingEmptyCount) {
            dayCells.add(
                CalendarDayModel(
                    day = 0,
                    month = displayedMonth,
                    year = displayedYear,
                    isCurrentMonth = false,
                    isSelected = false,
                    isToday = false,
                    hasSessions = false
                )
            )
        }

        calendarAdapter.setDays(dayCells)
    }

    /**
     * Loads sessions for the selected day or custom date range.
     */
    private fun loadSelectedDaySessions() {
        sessionsJob?.cancel()

        val cal = Calendar.getInstance().apply {
            set(Calendar.YEAR, selectedYear)
            set(Calendar.MONTH, selectedMonth)
            set(Calendar.DAY_OF_MONTH, selectedDay)
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        val startOfDay = cal.timeInMillis

        binding.selectedDateTitle.text = if (customDateRange != null) {
            val fmt = SimpleDateFormat("MMM d, yyyy", Locale.getDefault())
            "${fmt.format(Date(customDateRange!!.first))} – ${fmt.format(Date(customDateRange!!.second))}"
        } else {
            dayHeaderFormat.format(cal.time)
        }

        cal.set(Calendar.HOUR_OF_DAY, 23)
        cal.set(Calendar.MINUTE, 59)
        cal.set(Calendar.SECOND, 59)
        cal.set(Calendar.MILLISECOND, 999)
        val endOfDay = cal.timeInMillis

        val queryStart = customDateRange?.first ?: startOfDay
        val queryEnd = customDateRange?.second ?: endOfDay

        val dao = InputHistoryDatabase.getInstance(applicationContext).inputHistoryDao()
        val flow = when (currentFilterMode) {
            HistoryFilterMode.ALL -> dao.getSessionsWithDeletionsInRange(queryStart, queryEnd)
            HistoryFilterMode.STATUSES -> dao.getSessionsWithDeletionsInRangeAndStatuses(
                queryStart,
                queryEnd,
                currentFilterStatuses ?: emptyList()
            )
            HistoryFilterMode.RECOVER -> dao.getRecoverSessionsInRange(queryStart, queryEnd)
            HistoryFilterMode.RETRIES -> dao.getRetrySessionsInRange(queryStart, queryEnd)
            HistoryFilterMode.DUPLICATES -> dao.getDuplicateSessionsInRange(queryStart, queryEnd)
        }

        sessionsJob = lifecycleScope.launch {
            flow.collectLatest { rawSessions ->
                val filtered = rawSessions.filter { item ->
                    val s = item.session
                    val effectivePkg = s.effective_package_name ?: s.app_package
                    if (selectedAppPackage != null && effectivePkg != selectedAppPackage) {
                        return@filter false
                    }
                    if (searchQuery.isNotEmpty()) {
                        val normQuery = java.text.Normalizer.normalize(searchQuery, java.text.Normalizer.Form.NFC)
                        val normText = java.text.Normalizer.normalize(s.final_text, java.text.Normalizer.Form.NFC)
                        val matchesText = normText.contains(normQuery, ignoreCase = true)
                        val matchesContext = if (!s.is_password_entry) {
                            listOfNotNull(
                                s.recipient_display_name,
                                s.recipient_username,
                                s.recipient_email,
                                s.field_label
                            ).any { candidate ->
                                java.text.Normalizer.normalize(candidate, java.text.Normalizer.Form.NFC)
                                    .contains(normQuery, ignoreCase = true)
                            }
                        } else {
                            false
                        }
                        if (!matchesText && !matchesContext) {
                            return@filter false
                        }
                    }
                    true
                }.let { list ->
                    if (isNewestFirst) {
                        list.sortedWith(
                            compareByDescending<org.fossify.keyboard.models.SessionWithDeletions> {
                                maxOf(it.session.end_timestamp, it.session.start_timestamp)
                            }.thenByDescending { it.session.id }
                        )
                    } else {
                        list.sortedWith(
                            compareBy<org.fossify.keyboard.models.SessionWithDeletions> {
                                maxOf(it.session.end_timestamp, it.session.start_timestamp)
                            }.thenBy { it.session.id }
                        )
                    }
                }

                latestBlocksMap = HistoryGroupingHelper.groupByTwoHourBlocks(filtered, isNewestFirst)
                if (selectedBlockIndex != null && !latestBlocksMap.containsKey(selectedBlockIndex)) {
                    selectedBlockIndex = null
                }
                renderFilteredBlocksAndGroups()
            }
        }
    }

    private fun currentCarouselDateLabel(): String {
        return if (customDateRange != null) {
            val fmt = SimpleDateFormat("MMM d, yyyy", Locale.getDefault())
            "${fmt.format(Date(customDateRange!!.first))} – ${fmt.format(Date(customDateRange!!.second))}"
        } else {
            val cal = Calendar.getInstance().apply {
                set(Calendar.YEAR, selectedYear)
                set(Calendar.MONTH, selectedMonth)
                set(Calendar.DAY_OF_MONTH, selectedDay)
            }
            carouselDateFormat.format(cal.time)
        }
    }

    private fun renderFilteredBlocksAndGroups() {
        val dateLabel = currentCarouselDateLabel()
        val cards = HistoryGroupingHelper.buildSummaryCards(
            dateLabel = dateLabel,
            blocks = latestBlocksMap,
            selectedBlockIndex = selectedBlockIndex
        )
        totalCarouselCards = cards.size
        summaryCarouselAdapter.submitList(cards)

        val activeDotIdx = if (selectedBlockIndex == null) {
            0
        } else {
            val idx = latestBlocksMap.keys.indexOf(selectedBlockIndex)
            if (idx >= 0) idx + 1 else 0
        }
        updateCarouselDots(activeIndex = activeDotIdx)

        val visibleSessions = if (selectedBlockIndex == null) {
            latestBlocksMap.values.flatten()
        } else {
            latestBlocksMap[selectedBlockIndex].orEmpty()
        }
        val isEmpty: Boolean
        if (isTodayTimelineMode) {
            if (binding.timeBlockedList.adapter !== todayTimelineAdapter) {
                binding.timeBlockedList.adapter = todayTimelineAdapter
            }
            todayTimelineAdapter.submitSessions(visibleSessions, isNewestFirst)
            isEmpty = visibleSessions.isEmpty()
        } else {
            if (binding.timeBlockedList.adapter !== appGroupAdapter) {
                binding.timeBlockedList.adapter = appGroupAdapter
            }
            val appGroups = HistoryGroupingHelper.buildAppGroups(visibleSessions, isNewestFirst)
            appGroupAdapter.submitGroups(appGroups)
            isEmpty = appGroups.isEmpty()
        }
        binding.timeBlockedList.beVisibleIf(!isEmpty)
        binding.inputHistoryPlaceholderContainer.beVisibleIf(isEmpty)

        if (isEmpty) {
            if (!config.recordInputHistory) {
                binding.emptyStateIcon.setImageResource(R.drawable.ic_access_time_vector)
                binding.emptyStateTitle.text = getString(R.string.recording_paused)
                binding.inputHistoryPlaceholder.text = getString(R.string.recording_paused_desc)
                binding.emptyStateActionButton.beVisible()
                binding.emptyStateActionButton.text = getString(R.string.enable_recording)
                binding.emptyStateActionButton.setIconResource(R.drawable.ic_keyboard_vector)
            } else if (hasActiveFiltersOrSearch()) {
                binding.emptyStateIcon.setImageResource(R.drawable.ic_search_vector)
                binding.emptyStateTitle.text = getString(R.string.no_sessions_found_title)
                binding.inputHistoryPlaceholder.text = "No sessions matched your active search or filters."
                binding.emptyStateActionButton.beVisible()
                binding.emptyStateActionButton.text = getString(R.string.reset_filters)
                binding.emptyStateActionButton.setIconResource(R.drawable.ic_apps_vector)
            } else {
                binding.emptyStateIcon.setImageResource(R.drawable.ic_access_time_vector)
                binding.emptyStateTitle.text = getString(R.string.no_sessions_found_title)
                binding.inputHistoryPlaceholder.text = getString(
                    if (isTodayTimelineMode) R.string.no_sessions_today else R.string.no_sessions_on_date
                )
                binding.emptyStateActionButton.beVisible()
                binding.emptyStateActionButton.text = getString(R.string.open_calendar)
                binding.emptyStateActionButton.setIconResource(R.drawable.ic_calendar_vector)
            }
        }
    }

    private fun updateCarouselDots(activeIndex: Int) {
        val container = binding.carouselDotsContainer
        val dotCount = totalCarouselCards.coerceIn(1, 7)
        if (dotCount <= 1) {
            container.removeAllViews()
            container.visibility = View.INVISIBLE
            return
        }
        container.visibility = View.VISIBLE
        val density = resources.displayMetrics.density
        val activeDot = activeIndex.coerceIn(0, dotCount - 1)
        if (container.childCount != dotCount) {
            container.removeAllViews()
            repeat(dotCount) {
                val dot = View(this)
                val lp = LinearLayout.LayoutParams(
                    (6 * density).toInt(),
                    (6 * density).toInt()
                ).apply {
                    marginStart = (4 * density).toInt()
                    marginEnd = (4 * density).toInt()
                }
                dot.layoutParams = lp
                container.addView(dot)
            }
        }
        for (i in 0 until container.childCount) {
            val dot = container.getChildAt(i)
            val isActive = i == activeDot
            dot.setBackgroundResource(
                if (isActive) R.drawable.bg_history_dot_active else R.drawable.bg_history_dot_inactive
            )
            val sizePx = ((if (isActive) 7f else 6f) * density).toInt()
            val lp = dot.layoutParams as LinearLayout.LayoutParams
            if (lp.width != sizePx || lp.height != sizePx) {
                lp.width = sizePx
                lp.height = sizePx
                dot.layoutParams = lp
            }
        }
    }
}
