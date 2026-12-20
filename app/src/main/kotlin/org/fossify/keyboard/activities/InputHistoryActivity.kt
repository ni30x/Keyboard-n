package org.fossify.keyboard.activities

import android.animation.ValueAnimator
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PersistableBundle
import android.view.View
import android.view.WindowManager
import android.widget.ImageView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.core.view.isGone
import androidx.core.view.isVisible
import androidx.interpolator.view.animation.FastOutSlowInInterpolator
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import androidx.transition.AutoTransition
import androidx.transition.TransitionManager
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
import org.fossify.commons.helpers.NavigationIcon
import org.fossify.keyboard.R
import org.fossify.keyboard.adapters.CalendarAdapter
import org.fossify.keyboard.adapters.TimeBlockedHistoryAdapter
import org.fossify.keyboard.databases.InputHistoryDatabase
import org.fossify.keyboard.databinding.ActivityInputHistoryBinding
import org.fossify.keyboard.databinding.DialogClearHistoryPinBinding
import org.fossify.keyboard.databinding.DialogExportPasswordBinding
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
import org.fossify.keyboard.helpers.InputHistoryRecordingEngine
import org.fossify.keyboard.helpers.Material3Palette
import org.fossify.keyboard.helpers.PasswordCaptureService
import org.fossify.keyboard.models.CalendarDayModel
import org.fossify.keyboard.models.InputHistorySession
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

class InputHistoryActivity : SimpleActivity() {

    companion object {
        const val EXTRA_OPEN_HISTORY_SETTINGS = "extra_open_history_settings"
    }

    private var pendingOpenSettingsAfterUnlock = false

    private val binding by viewBinding(ActivityInputHistoryBinding::inflate)

    private val timeBlockedAdapter: TimeBlockedHistoryAdapter by lazy {
        TimeBlockedHistoryAdapter(
            onCorrectionRequested = { sessionIds, currentPkg ->
                val intent = Intent(this, AppPickerActivity::class.java).apply {
                    putExtra("EXTRA_RECORD_IDS", sessionIds.toLongArray())
                    putExtra("EXTRA_CURRENT_PACKAGE", currentPkg)
                }
                startActivity(intent)
            },
            onDeleteSessionRequested = { session ->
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
                                timeBlockedAdapter.clearRevealedSecret(session.vault_entry_id)
                            }
                            val msg = if (!session.duplicate_group_id.isNullOrEmpty()) {
                                "Duplicate entry deleted"
                            } else {
                                "Session deleted"
                            }
                            toast(msg)
                        } else {
                            toast(R.string.unknown_error_occurred)
                        }
                    }
                }
            },
            onRevealPasswordRequested = { session, currentlyRevealed ->
                handleRevealPasswordClick(session, currentlyRevealed)
            },
            onCopyPasswordRequested = { session ->
                handleCopyPasswordClick(session)
            }
        )
    }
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
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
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
        setupTopAppBar(binding.inputHistoryAppbar, NavigationIcon.Arrow)
        updateAccessibilityStatusBanner()
    }

    override fun onDestroy() {
        searchDebounceJob?.cancel()
        pendingExportPassword = ""
        timeBlockedAdapter.clearRevealedSecrets()
        if (isAuthRequired && !isChangingConfigurations) {
            HistorySecurityManager.isUnlocked = false
        }
        super.onDestroy()
    }

    private fun initViews() {
        binding.apply {
            setupEdgeToEdge(padBottomSystem = listOf(timeBlockedList))
            setupMaterialScrollListener(timeBlockedList, inputHistoryAppbar)

            // Setup time-blocked day view recycler
            timeBlockedList.adapter = timeBlockedAdapter

            // Setup calendar grid (7 columns)
            calendarGrid.layoutManager = GridLayoutManager(this@InputHistoryActivity, 7)
            calendarAdapter = CalendarAdapter { dayModel ->
                selectedYear = dayModel.year
                selectedMonth = dayModel.month
                selectedDay = dayModel.day
                customDateRange = null
                filterDateRangeButton.text = getString(R.string.filter_date_range)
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
                val cal = Calendar.getInstance().apply {
                    set(Calendar.YEAR, selectedYear)
                    set(Calendar.MONTH, selectedMonth)
                    set(Calendar.DAY_OF_MONTH, selectedDay)
                    add(Calendar.DAY_OF_MONTH, -1)
                }
                selectedYear = cal.get(Calendar.YEAR)
                selectedMonth = cal.get(Calendar.MONTH)
                selectedDay = cal.get(Calendar.DAY_OF_MONTH)
                displayedYear = selectedYear
                displayedMonth = selectedMonth
                customDateRange = null
                filterDateRangeButton.text = getString(R.string.filter_date_range)
                updateCalendarDisplay()
                loadSelectedDaySessions()
            }

            selectedDateNextDay.setOnClickListener {
                val cal = Calendar.getInstance().apply {
                    set(Calendar.YEAR, selectedYear)
                    set(Calendar.MONTH, selectedMonth)
                    set(Calendar.DAY_OF_MONTH, selectedDay)
                    add(Calendar.DAY_OF_MONTH, 1)
                }
                selectedYear = cal.get(Calendar.YEAR)
                selectedMonth = cal.get(Calendar.MONTH)
                selectedDay = cal.get(Calendar.DAY_OF_MONTH)
                displayedYear = selectedYear
                displayedMonth = selectedMonth
                customDateRange = null
                filterDateRangeButton.text = getString(R.string.filter_date_range)
                updateCalendarDisplay()
                loadSelectedDaySessions()
            }

            // Clicking date title toggles the calendar view
            selectedDateTitle.setOnClickListener {
                if (calendarCard.isGone) {
                    calendarCard.beVisible()
                } else {
                    calendarCard.beGone()
                }
            }

            // Empty state action button
            emptyStateActionButton.setOnClickListener {
                if (!config.recordInputHistory) {
                    config.recordInputHistory = true
                    toast("${getString(R.string.record_input_history)}: ON")
                    loadSelectedDaySessions()
                } else if (searchQuery.isNotEmpty() || selectedAppPackage != null || currentFilterStatuses != null || currentFilterMode != HistoryFilterMode.ALL) {
                    historySearchInput.text = null
                    searchQuery = ""
                    selectedAppPackage = null
                    filterAppButton.text = getString(R.string.filter_all_apps)
                    inputHistoryFilterGroup.check(R.id.filter_chip_all)
                    currentFilterStatuses = null
                    currentFilterMode = HistoryFilterMode.ALL
                    loadSelectedDaySessions()
                } else {
                    if (calendarCard.isGone) {
                        calendarCard.beVisible()
                    } else {
                        calendarCard.beGone()
                    }
                }
            }

            setupSearchInput()
            setupAppFilterButton()
            setupDateRangeFilterButton()
            setupSortButton()
        }
    }

    private fun setupSearchInput() {
        binding.historySearchInput.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                searchQuery = s?.toString()?.trim() ?: ""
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
                            binding.filterAppButton.text = if (selectedAppPackage == null) {
                                getString(R.string.filter_all_apps)
                            } else {
                                appItems.getOrNull(which - 1)?.second ?: selectedAppPackage
                            }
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
            if (binding.calendarCard.isGone) {
                binding.calendarCard.beVisible()
            } else {
                binding.calendarCard.beGone()
            }
        }
    }

    private fun setupSortButton() {
        binding.filterSortButton.setOnClickListener {
            isNewestFirst = !isNewestFirst
            binding.filterSortButton.text = if (isNewestFirst) getString(R.string.sort_newest) else getString(R.string.sort_oldest)
            loadSelectedDaySessions()
        }
    }

    private val isAuthRequired: Boolean
        get() = config.historyLockEnabled || config.fingerprintUnlockEnabled

    private val isUnlocked: Boolean
        get() = !isAuthRequired || HistorySecurityManager.isUnlocked

    private fun setupOptionsMenu() {
        binding.inputHistoryToolbar.menu.findItem(R.id.action_chat_message_history)?.isVisible = false
        binding.inputHistoryToolbar.setOnMenuItemClickListener { menuItem ->
            if (!isUnlocked) {
                authenticateUser(isInitial = false)
                return@setOnMenuItemClickListener true
            }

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
        val showCard = config.recordInputHistory
        binding.accessibilityStatusCard.beVisibleIf(showCard)
        if (!showCard) return

        val isActive = AccessibilityRecorderHelper.isRecorderActive(this)
        binding.accessibilityStatusTitle.setText(
            if (isActive) {
                R.string.accessibility_recorder_active_title
            } else {
                R.string.accessibility_recorder_inactive_title
            }
        )
        binding.accessibilityStatusSummary.setText(
            if (isActive) {
                R.string.accessibility_recorder_active_summary
            } else {
                R.string.accessibility_recorder_inactive_summary
            }
        )
        binding.accessibilityStatusActionButton.setText(
            if (isActive) {
                R.string.accessibility_recorder_manage_btn
            } else {
                R.string.accessibility_recorder_enable_btn
            }
        )
    }

    private fun lockFeature() {
        timeBlockedAdapter.clearRevealedSecrets()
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
            timeBlockedAdapter.setPasswordRevealed(vaultId, null)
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
                timeBlockedAdapter.setPasswordRevealed(vaultId, secret)
            }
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
                        timeBlockedAdapter.clearRevealedSecrets()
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
                    timeBlockedAdapter.clearRevealedSecrets()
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
                updateCalendarDisplay()
                loadSelectedDaySessions()
            }
        }
        updateCalendarDisplay()
    }

    private fun setupFilterChips() {
        binding.inputHistoryFilterGroup.setOnCheckedStateChangeListener { _, checkedIds ->
            when {
                checkedIds.contains(R.id.filter_chip_sent) -> {
                    currentFilterMode = HistoryFilterMode.STATUSES
                    currentFilterStatuses = listOf(
                        InputHistoryRecordingEngine.STATUS_SENT,
                        InputHistoryRecordingEngine.STATUS_LEFT_FIELD,
                        "0",
                        "COMPLETED"
                    )
                }
                checkedIds.contains(R.id.filter_chip_discarded) -> {
                    currentFilterMode = HistoryFilterMode.STATUSES
                    currentFilterStatuses = listOf(
                        InputHistoryRecordingEngine.STATUS_DISCARDED,
                        "1"
                    )
                }
                checkedIds.contains(R.id.filter_chip_unclear) -> {
                    currentFilterMode = HistoryFilterMode.STATUSES
                    currentFilterStatuses = listOf(
                        InputHistoryRecordingEngine.STATUS_CLEARED_UNKNOWN
                    )
                }
                checkedIds.contains(R.id.filter_chip_failed_suspected) -> {
                    currentFilterMode = HistoryFilterMode.STATUSES
                    currentFilterStatuses = listOf(
                        InputHistoryRecordingEngine.STATUS_SEND_FAILED_SUSPECTED
                    )
                }
                checkedIds.contains(R.id.filter_chip_query) -> {
                    currentFilterMode = HistoryFilterMode.STATUSES
                    currentFilterStatuses = listOf(
                        InputHistoryRecordingEngine.STATUS_SUBMITTED_QUERY
                    )
                }
                checkedIds.contains(R.id.filter_chip_recover) -> {
                    currentFilterMode = HistoryFilterMode.RECOVER
                    currentFilterStatuses = null
                }
                checkedIds.contains(R.id.filter_chip_retries) -> {
                    currentFilterMode = HistoryFilterMode.RETRIES
                    currentFilterStatuses = null
                }
                checkedIds.contains(R.id.filter_chip_duplicates) -> {
                    currentFilterMode = HistoryFilterMode.DUPLICATES
                    currentFilterStatuses = null
                }
                else -> {
                    currentFilterMode = HistoryFilterMode.ALL
                    currentFilterStatuses = null
                }
            }
            loadSelectedDaySessions()
        }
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

                timeBlockedAdapter.setSessions(filtered, isNewestFirst)

                val count = filtered.size
                binding.selectedDateSummary.text = when (count) {
                    0 -> "0 sessions"
                    1 -> "1 session"
                    else -> "$count sessions"
                }

                binding.timeBlockedList.beVisibleIf(filtered.isNotEmpty())
                binding.inputHistoryPlaceholderContainer.beVisibleIf(filtered.isEmpty())

                if (filtered.isEmpty()) {
                    if (!config.recordInputHistory) {
                        binding.emptyStateIcon.setImageResource(R.drawable.ic_access_time_vector)
                        binding.emptyStateTitle.text = getString(R.string.recording_paused)
                        binding.inputHistoryPlaceholder.text = getString(R.string.recording_paused_desc)
                        binding.emptyStateActionButton.beVisible()
                        binding.emptyStateActionButton.text = getString(R.string.enable_recording)
                        binding.emptyStateActionButton.setIconResource(R.drawable.ic_keyboard_vector)
                    } else if (searchQuery.isNotEmpty() || selectedAppPackage != null || currentFilterStatuses != null || currentFilterMode != HistoryFilterMode.ALL) {
                        binding.emptyStateIcon.setImageResource(R.drawable.ic_search_vector)
                        binding.emptyStateTitle.text = getString(R.string.no_sessions_found_title)
                        binding.inputHistoryPlaceholder.text = "No sessions matched your active search or filters."
                        binding.emptyStateActionButton.beVisible()
                        binding.emptyStateActionButton.text = getString(R.string.reset_filters)
                        binding.emptyStateActionButton.setIconResource(R.drawable.ic_apps_vector)
                    } else {
                        binding.emptyStateIcon.setImageResource(R.drawable.ic_access_time_vector)
                        binding.emptyStateTitle.text = getString(R.string.no_sessions_found_title)
                        binding.inputHistoryPlaceholder.text = getString(R.string.no_sessions_on_date)
                        binding.emptyStateActionButton.beVisible()
                        binding.emptyStateActionButton.text = getString(R.string.open_calendar)
                        binding.emptyStateActionButton.setIconResource(R.drawable.ic_calendar_vector)
                    }
                }
            }
        }
    }
}
