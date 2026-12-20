package org.fossify.keyboard.activities

import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.Drawable
import android.os.Build
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.fossify.keyboard.databases.InputHistoryDatabase
import org.fossify.keyboard.databinding.ActivityAppPickerBinding
import org.fossify.keyboard.databinding.ItemInstalledAppBinding
import org.fossify.keyboard.helpers.InputHistoryRecordingEngine
import org.fossify.keyboard.models.AttributionCorrection

class AppPickerActivity : AppCompatActivity() {

    private lateinit var binding: ActivityAppPickerBinding
    private var allApps: List<AppItem> = emptyList()
    private val adapter = AppAdapter()

    data class AppItem(
        val packageName: String,
        val appName: String,
        val icon: Drawable?
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityAppPickerBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.appPickerToolbar.setNavigationOnClickListener {
            finish()
        }

        binding.appPickerList.layoutManager = LinearLayoutManager(this)
        binding.appPickerList.adapter = adapter

        binding.appSearchInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                filterApps(s?.toString() ?: "")
            }
            override fun afterTextChanged(s: Editable?) {}
        })

        loadInstalledApps()
    }

    private fun loadInstalledApps() {
        lifecycleScope.launch(Dispatchers.IO) {
            val pm = packageManager
            val mainIntent = Intent(Intent.ACTION_MAIN, null).apply {
                addCategory(Intent.CATEGORY_LAUNCHER)
            }
            val resolveInfos = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.queryIntentActivities(mainIntent, PackageManager.ResolveInfoFlags.of(0))
            } else {
                @Suppress("DEPRECATION")
                pm.queryIntentActivities(mainIntent, 0)
            }

            val appList = resolveInfos.mapNotNull { ri ->
                val pkg = ri.activityInfo.packageName
                val label = ri.loadLabel(pm).toString()
                val icon = try { ri.loadIcon(pm) } catch (_: Exception) { null }
                AppItem(pkg, label, icon)
            }.distinctBy { it.packageName }.sortedBy { it.appName.lowercase() }

            allApps = appList

            withContext(Dispatchers.Main) {
                binding.appPickerProgress.visibility = android.view.View.GONE
                binding.appPickerList.visibility = android.view.View.VISIBLE
                adapter.setApps(allApps)
            }
        }
    }

    private fun filterApps(query: String) {
        if (query.isBlank()) {
            adapter.setApps(allApps)
            return
        }
        val q = query.trim().lowercase()
        val filtered = allApps.filter {
            it.appName.lowercase().contains(q) || it.packageName.lowercase().contains(q)
        }
        adapter.setApps(filtered)
    }

    private fun onAppSelected(selectedApp: AppItem) {
        val recordIds = intent.getLongArrayExtra("EXTRA_RECORD_IDS")?.toList()
            ?: listOf(intent.getLongExtra("EXTRA_RECORD_ID", 0L)).filter { it != 0L }
        val evidence = intent.getStringExtra("EXTRA_EVIDENCE") ?: "user_selected"

        lifecycleScope.launch(Dispatchers.IO) {
            val db = InputHistoryDatabase.getInstance(applicationContext)
            val now = System.currentTimeMillis()

            if (recordIds.isEmpty()) {
                val activeSessionId = InputHistoryRecordingEngine.currentSessionRowId
                val activeSession = db.inputHistoryDao().getAllSessionsList().firstOrNull { it.id == activeSessionId }
                val oldUser = activeSession?.user_id
                val oldPkg = activeSession?.app_package ?: InputHistoryRecordingEngine.currentPackage

                if (activeSessionId != 0L) {
                    db.attributionCorrectionDao().insertCorrection(
                        AttributionCorrection(
                            record_id = activeSessionId,
                            old_user_id = oldUser,
                            old_package_name = oldPkg,
                            new_user_id = oldUser ?: 0,
                            new_package_name = selectedApp.packageName,
                            evidence = evidence,
                            created_at = now
                        )
                    )
                    db.inputHistoryDao().updateEffectiveAttribution(
                        id = activeSessionId,
                        effectiveUserId = oldUser ?: 0,
                        effectivePackageName = selectedApp.packageName,
                        correctedAt = now
                    )
                }
                InputHistoryRecordingEngine.updateActiveAttributionPackage(selectedApp.packageName)
            } else {
                val sessions = db.inputHistoryDao().getAllSessionsList()
                for (id in recordIds) {
                    val session = sessions.firstOrNull { it.id == id }
                    val oldUser = session?.user_id
                    val oldPkg = session?.app_package ?: "unknown"

                    db.attributionCorrectionDao().insertCorrection(
                        AttributionCorrection(
                            record_id = id,
                            old_user_id = oldUser,
                            old_package_name = oldPkg,
                            new_user_id = oldUser ?: 0,
                            new_package_name = selectedApp.packageName,
                            evidence = evidence,
                            created_at = now
                        )
                    )
                    db.inputHistoryDao().updateEffectiveAttribution(
                        id = id,
                        effectiveUserId = oldUser ?: 0,
                        effectivePackageName = selectedApp.packageName,
                        correctedAt = now
                    )
                }
            }

            withContext(Dispatchers.Main) {
                finish()
            }
        }
    }

    private inner class AppAdapter : RecyclerView.Adapter<AppAdapter.ViewHolder>() {
        private var items: List<AppItem> = emptyList()

        fun setApps(apps: List<AppItem>) {
            items = apps
            notifyDataSetChanged()
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
            val binding = ItemInstalledAppBinding.inflate(LayoutInflater.from(parent.context), parent, false)
            return ViewHolder(binding)
        }

        override fun onBindViewHolder(holder: ViewHolder, position: Int) {
            holder.bind(items[position])
        }

        override fun getItemCount(): Int = items.size

        inner class ViewHolder(private val itemBinding: ItemInstalledAppBinding) : RecyclerView.ViewHolder(itemBinding.root) {
            fun bind(item: AppItem) {
                itemBinding.appName.text = item.appName
                itemBinding.appPackageName.text = item.packageName
                if (item.icon != null) {
                    itemBinding.appIcon.setImageDrawable(item.icon)
                } else {
                    itemBinding.appIcon.setImageResource(android.R.drawable.sym_def_app_icon)
                }
                itemBinding.root.setOnClickListener {
                    onAppSelected(item)
                }
            }
        }
    }
}
