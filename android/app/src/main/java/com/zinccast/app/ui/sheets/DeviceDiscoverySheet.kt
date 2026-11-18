package com.zinccast.app.ui.sheets

import android.content.Context
import android.graphics.Color
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.zinccast.app.R
import com.zinccast.core.Renderer

/**
 * "Choose a TV" Bottom Sheet implementing frames D1–D7 and remediating:
 * - ZC-UX-008: Explicit 48dp Close ('X') button in sheet header.
 * - ZC-UX-017: Network-change and slow-discovery troubleshooting feedback.
 */
class DeviceDiscoverySheet(
    context: Context,
    private val onDeviceSelected: (Renderer) -> Unit,
    private val onManualAddRequested: (String) -> Unit,
    private val onRescanRequested: () -> Unit
) : BottomSheetDialog(context) {

    private val containerList: LinearLayout
    private val scanningHeader: LinearLayout
    private val progressScanning: ProgressBar
    private val textScanStatus: TextView
    private val emptyStateContainer: LinearLayout

    private val discoveryHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private var slowScanRunnable: Runnable? = null

    init {
        val density = context.resources.displayMetrics.density
        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = ContextCompat.getDrawable(context, R.drawable.zinc_bg_bottom_sheet)
            setPadding((16 * density).toInt(), (12 * density).toInt(), (16 * density).toInt(), (24 * density).toInt())
        }

        // --- 1. Sheet Header (Handle + Title + Close Button) ---
        // Handle bar
        val handleBar = View(context).apply {
            layoutParams = LinearLayout.LayoutParams((36 * density).toInt(), (4 * density).toInt()).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                bottomMargin = (12 * density).toInt()
            }
            background = ContextCompat.getDrawable(context, R.drawable.zinc_bg_segmented_thumb)
        }
        root.addView(handleBar)

        val headerRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = (16 * density).toInt()
            }
        }

        val textTitle = TextView(context).apply {
            text = "Choose a TV"
            textSize = 22f
            setTextColor(context.getColor(R.color.zinc_text_primary))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.0f)
        }
        headerRow.addView(textTitle)

        // Remediation for ZC-UX-008: Explicit 48dp Close button
        val btnClose = ImageView(context).apply {
            layoutParams = LinearLayout.LayoutParams((48 * density).toInt(), (48 * density).toInt())
            setPadding((12 * density).toInt(), (12 * density).toInt(), (12 * density).toInt(), (12 * density).toInt())
            setImageDrawable(ContextCompat.getDrawable(context, R.drawable.ic_zinc_x))
            setColorFilter(context.getColor(R.color.zinc_text_icon))
            contentDescription = "Close device selection sheet"
            setOnClickListener { dismiss() }
        }
        headerRow.addView(btnClose)
        root.addView(headerRow)

        // --- 2. Scanning Progress Row ---
        scanningHeader = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = (12 * density).toInt()
            }
        }
        progressScanning = ProgressBar(context, null, android.R.attr.progressBarStyleSmall).apply {
            layoutParams = LinearLayout.LayoutParams((18 * density).toInt(), (18 * density).toInt()).apply {
                marginEnd = (8 * density).toInt()
            }
        }
        scanningHeader.addView(progressScanning)

        textScanStatus = TextView(context).apply {
            text = "Searching on Wi-Fi..."
            textSize = 13.5f
            setTextColor(context.getColor(R.color.zinc_text_secondary))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.0f)
        }
        scanningHeader.addView(textScanStatus)

        val btnRescan = TextView(context).apply {
            text = "Rescan"
            textSize = 13.5f
            setTextColor(context.getColor(R.color.zinc_brand_ember))
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                (48 * density).toInt()
            ).apply {
                minimumWidth = (48 * density).toInt()
            }
            setPadding((12 * density).toInt(), 0, (12 * density).toInt(), 0)
            setOnClickListener { onRescanRequested() }
        }
        scanningHeader.addView(btnRescan)
        root.addView(scanningHeader)

        // --- 3. Scrollable List of Devices ---
        val scrollView = ScrollView(context).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                (240 * density).toInt()
            )
        }
        containerList = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }
        scrollView.addView(containerList)
        root.addView(scrollView)

        // --- 4. Empty State Container (D5) ---
        emptyStateContainer = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(0, (24 * density).toInt(), 0, (24 * density).toInt())
            visibility = View.GONE
        }
        val emptyIcon = ImageView(context).apply {
            layoutParams = LinearLayout.LayoutParams((48 * density).toInt(), (48 * density).toInt()).apply {
                bottomMargin = (8 * density).toInt()
            }
            setImageDrawable(ContextCompat.getDrawable(context, R.drawable.ic_zinc_tvoff))
            setColorFilter(context.getColor(R.color.zinc_status_warning))
        }
        emptyStateContainer.addView(emptyIcon)

        val emptyText = TextView(context).apply {
            text = "No DLNA TVs found\nEnsure your TV is powered on and connected to this Wi-Fi network"
            textSize = 13.5f
            setTextColor(context.getColor(R.color.zinc_text_secondary))
            gravity = Gravity.CENTER
        }
        emptyStateContainer.addView(emptyText)
        root.addView(emptyStateContainer)

        // --- 5. Manual IP Addition Button (ZC-UX-005: 48dp min touch target) ---
        val btnManualIp = TextView(context).apply {
            text = "+ Add TV by IP address"
            textSize = 14f
            setTextColor(context.getColor(R.color.zinc_brand_ember))
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                (48 * density).toInt()
            ).apply {
                topMargin = (12 * density).toInt()
                minimumHeight = (48 * density).toInt()
            }
            setOnClickListener {
                showManualIpDialog(context)
            }
        }
        root.addView(btnManualIp)

        setContentView(root)
    }

    fun setDevices(devices: List<Renderer>, isScanning: Boolean) {
        slowScanRunnable?.let { discoveryHandler.removeCallbacks(it) }
        progressScanning.visibility = if (isScanning) View.VISIBLE else View.GONE
        textScanStatus.text = if (isScanning) "Searching for TVs..." else "${devices.size} TV${if (devices.size > 1) "s" else ""} found"

        if (isScanning) {
            // Remediates ZC-UX-017: 5s slow discovery feedback prompt
            slowScanRunnable = Runnable {
                if (isShowing && containerList.childCount == 0) {
                    textScanStatus.text = "Still searching for TVs... Check TV Wi-Fi"
                }
            }
            discoveryHandler.postDelayed(slowScanRunnable!!, 5000)
        }

        containerList.removeAllViews()
        val density = context.resources.displayMetrics.density

        if (devices.isEmpty() && !isScanning) {
            emptyStateContainer.visibility = View.VISIBLE
            containerList.visibility = View.GONE
            return
        }
        emptyStateContainer.visibility = View.GONE
        containerList.visibility = View.VISIBLE

        devices.forEach { dev ->
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = ContextCompat.getDrawable(context, R.drawable.zinc_bg_surface_card)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    bottomMargin = (8 * density).toInt()
                    minimumHeight = (64 * density).toInt()
                }
                setPadding((14 * density).toInt(), (10 * density).toInt(), (14 * density).toInt(), (10 * density).toInt())
                isClickable = true
                isFocusable = true
                setOnClickListener {
                    onDeviceSelected(dev)
                    dismiss()
                }
            }

            val icon = ImageView(context).apply {
                layoutParams = LinearLayout.LayoutParams((40 * density).toInt(), (40 * density).toInt()).apply {
                    marginEnd = (12 * density).toInt()
                }
                background = ContextCompat.getDrawable(context, R.drawable.zinc_control_well)
                setImageDrawable(ContextCompat.getDrawable(context, R.drawable.ic_zinc_tv))
                setColorFilter(context.getColor(R.color.zinc_brand_ember))
                scaleType = ImageView.ScaleType.CENTER_INSIDE
            }
            row.addView(icon)

            val textCol = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.0f)
            }
            val title = TextView(context).apply {
                text = dev.name
                textSize = 15f
                setTextColor(context.getColor(R.color.zinc_text_primary))
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
            }
            textCol.addView(title)

            val meta = TextView(context).apply {
                text = "${dev.manufacturer} • ${dev.address}"
                textSize = 12f
                setTextColor(context.getColor(R.color.zinc_text_secondary))
            }
            textCol.addView(meta)
            row.addView(textCol)

            val statusBadge = TextView(context).apply {
                text = "READY"
                textSize = 11f
                setTextColor(context.getColor(R.color.zinc_status_success))
                setPadding((6 * density).toInt(), (2 * density).toInt(), (6 * density).toInt(), (2 * density).toInt())
            }
            row.addView(statusBadge)

            containerList.addView(row)
        }
    }

    private fun showManualIpDialog(context: Context) {
        val input = EditText(context).apply {
            hint = "http://192.168.1.50:8001/desc.xml"
            setTextColor(Color.WHITE)
            setHintTextColor(Color.GRAY)
        }
        MaterialAlertDialogBuilder(context)
            .setTitle("Add TV by Description URL")
            .setView(input)
            .setPositiveButton("Add") { _, _ ->
                val loc = input.text.toString().trim()
                if (loc.isNotEmpty()) onManualAddRequested(loc)
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    override fun onStop() {
        super.onStop()
        slowScanRunnable?.let { discoveryHandler.removeCallbacks(it) }
    }
}
