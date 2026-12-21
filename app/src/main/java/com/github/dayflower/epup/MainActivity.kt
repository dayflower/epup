package com.github.dayflower.epup

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.ImageDecoder
import android.net.Uri
import android.nfc.NfcAdapter
import android.nfc.Tag
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.provider.MediaStore
import android.provider.Settings
import android.view.Gravity
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import java.io.File
import java.text.DateFormat
import java.util.Date
import java.util.concurrent.Executors
import kotlin.math.roundToInt

class MainActivity : Activity() {
    private enum class Screen { IDENTIFY, EDIT, GALLERY, SETTINGS, TRANSFER }

    private sealed interface Scan {
        data object Identify : Scan
        data class Upload(val transfer: PreparedTransfer) : Scan
    }

    private data class Selection(val entry: GalleryEntry, val image: PreparedImage)

    private val worker = Executors.newSingleThreadExecutor()
    private val nfc by lazy { NfcAdapter.getDefaultAdapter(this) }
    private val gallery by lazy { Gallery(File(filesDir, "gallery")) }
    private var screen = Screen.IDENTIFY
    private var scan: Scan? = Scan.Identify
    private var readerEnabled = false
    private var foreground = false
    @Volatile private var nfcSession = 0
    private var working = false
    private var keychain: Keychain? = null
    private var source: Bitmap? = null
    private var prepared: PreparedImage? = null
    private var entries = listOf<GalleryEntry>()
    private var selected: Selection? = null
    private var resize = Resize.CROP
    private var reduction = Reduction.NEAREST
    private var reductionOptions = ReductionOptions()
    private val diffusionStrengths = (0..100 step 10).toList()
    private var policy = LzoPolicy.WHEN_SMALLER
    private var notice = ""
    private var transferStatus = ""
    private lateinit var content: LinearLayout
    private var transferLabel: TextView? = null
    private val editable get() = keychain?.palette != null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val prefs = getPreferences(MODE_PRIVATE)
        policy = LzoPolicy.entries.firstOrNull { it.name == prefs.getString("lzoPolicy", null) }
            ?: LzoPolicy.WHEN_SMALLER
        render()
    }

    override fun onResume() {
        super.onResume()
        foreground = true
        updateReader()
        render()
    }

    override fun onPause() {
        foreground = false
        nfcSession++
        updateReader()
        super.onPause()
    }

    override fun onDestroy() {
        worker.shutdownNow()
        super.onDestroy()
    }

    private fun updateReader() {
        val shouldRead = foreground && scan != null && !working && nfc?.isEnabled == true
        if (shouldRead && !readerEnabled) {
            val session = nfcSession
            val upload = scan as? Scan.Upload
            val options = if (upload?.transfer?.image?.profile == Profile.SIX) {
                Bundle().apply {
                    // Let the first DE request run before the platform checks tag presence.
                    putInt(NfcAdapter.EXTRA_READER_PRESENCE_CHECK_DELAY, 5000)
                }
            } else null
            nfc?.enableReaderMode(this, { tag ->
                runOnUiThread {
                    if (foreground && nfcSession == session && !working) {
                        scan?.let { handleTag(tag, it, session) }
                    }
                }
            }, NfcAdapter.FLAG_READER_NFC_A or NfcAdapter.FLAG_READER_NFC_B or
                NfcAdapter.FLAG_READER_SKIP_NDEF_CHECK or NfcAdapter.FLAG_READER_NO_PLATFORM_SOUNDS, options)
            readerEnabled = true
        } else if (!shouldRead && readerEnabled && !working) {
            nfc?.disableReaderMode(this)
            readerEnabled = false
        }
        if (foreground && (scan != null || (working && screen == Screen.TRANSFER))) {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    private fun handleTag(tag: Tag, action: Scan, session: Int) {
        scan = null
        working = true
        notice = if (action == Scan.Identify) "Reading keychain…" else ""
        if (action is Scan.Upload) transferStatus = "Checking destination…"
        render()
        when (action) {
            Scan.Identify -> worker.execute {
                val result = runCatching {
                    val device = AndroidNfc(tag) { nfcSession == session }.use {
                        it.connect()
                        Transfer.identify(it)
                    }
                    val images = device.profile?.let(gallery::list).orEmpty()
                    device to images
                }
                finishWork {
                    result.onSuccess { (device, images) ->
                        keychain = device
                        entries = images
                        selected = selected?.takeIf { it.entry in images }
                        prepared = null
                        notice = ""
                    }.onFailure {
                        notice = "Could not read the keychain. ${it.message.orEmpty()}"
                    }
                }
            }
            is Scan.Upload -> worker.execute {
                val result = runCatching {
                    AndroidNfc(tag) { nfcSession == session }.use { connection ->
                        connection.connect()
                        val transport = if (BuildConfig.DEBUG) {
                            TransferLog.log(connection, action.transfer)
                        } else connection
                        Transfer(SystemClock::elapsedRealtime, Thread::sleep).upload(transport, action.transfer) { progress ->
                            runOnUiThread {
                                if (isDestroyed) return@runOnUiThread
                                transferStatus = when (progress) {
                                    is Progress.Transferring -> "Transferring ${progress.sent} of ${progress.total} fragments. Keep the phone against the keychain."
                                    Progress.Refreshing -> "Waiting for the display refresh. Keep the phone against the keychain."
                                    Progress.Completed -> "Display refresh confirmed."
                                }
                                transferLabel?.text = transferStatus
                            }
                        }
                    }
                }
                finishWork {
                    result.onFailure {
                        transferStatus = it.message ?: "The NFC exchange failed."
                    }
                }
            }
        }
    }

    private fun finishWork(action: () -> Unit) {
        runOnUiThread {
            if (isDestroyed) return@runOnUiThread
            working = false
            // Reset Reader Mode after closing the connection, so a second tap starts a fresh exchange.
            nfcSession++
            action()
            updateReader()
            render()
        }
    }

    private fun navigate(destination: Screen) {
        screen = destination
        notice = ""
        if (destination == Screen.EDIT && prepared == null && source != null && editable) {
            prepareImage()
        } else {
            render()
        }
    }

    private fun startIdentification() {
        keychain = null
        prepared = null
        entries = emptyList()
        scan = Scan.Identify
        navigate(Screen.IDENTIFY)
        updateReader()
    }

    private fun pickPhoto() {
        val picker = if (Build.VERSION.SDK_INT >= 33) Intent(MediaStore.ACTION_PICK_IMAGES).setType("image/*") else null
        try {
            if (picker == null) throw ActivityNotFoundException()
            startActivityForResult(picker, 1)
        } catch (_: ActivityNotFoundException) {
            try {
                startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).setType("image/*")
                    .addCategory(Intent.CATEGORY_OPENABLE), 1)
            } catch (_: ActivityNotFoundException) {
                notice = "No system image picker is available."
                render()
            }
        }
    }

    @Deprecated("Uses the platform activity result API.")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == 1 && resultCode == RESULT_OK) data?.data?.let(::prepareImage)
    }

    private fun prepareImage(uri: Uri? = null) {
        val device = keychain ?: return
        val profile = device.profile ?: return
        val palette = device.palette ?: return
        val currentSource = source
        val resizeMode = resize
        val reductionMode = reduction
        val options = reductionOptions
        working = true
        prepared = null
        notice = "Preparing image…"
        render()
        worker.execute {
            val result = runCatching {
                val bitmap = if (uri != null) {
                    ImageDecoder.decodeBitmap(ImageDecoder.createSource(contentResolver, uri)) { decoder, info, _ ->
                        val scale = minOf(1.0, (profile.size * 8.0) / maxOf(info.size.width, info.size.height))
                        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                        decoder.setTargetColorSpace(android.graphics.ColorSpace.get(android.graphics.ColorSpace.Named.SRGB))
                        decoder.setTargetSize((info.size.width * scale).roundToInt().coerceAtLeast(1),
                            (info.size.height * scale).roundToInt().coerceAtLeast(1))
                    }
                } else checkNotNull(currentSource)
                try {
                    val pixels = IntArray(bitmap.width * bitmap.height)
                    bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
                    bitmap to ImagePreparation.prepare(pixels, bitmap.width, bitmap.height, profile,
                        palette.keys, resizeMode, reductionMode, options)
                } catch (e: Exception) {
                    if (uri != null) bitmap.recycle()
                    throw e
                }
            }
            finishWork {
                result.onSuccess { (bitmap, image) ->
                    if (source !== bitmap) source?.recycle()
                    source = bitmap
                    prepared = image
                    notice = ""
                }.onFailure { notice = "Could not prepare the image. ${it.message.orEmpty()}" }
            }
        }
    }

    private fun saveImage(image: PreparedImage) {
        working = true
        notice = "Saving image…"
        render()
        worker.execute {
            val result = runCatching { gallery.save(image) }
            finishWork {
                result.onSuccess { entry ->
                    entries = listOf(entry) + entries
                    selected = Selection(entry, image)
                    navigate(Screen.GALLERY)
                }.onFailure { notice = "Could not save the image. ${it.message.orEmpty()}" }
            }
        }
    }

    private fun selectImage(entry: GalleryEntry) {
        val profile = keychain?.profile ?: return
        working = true
        notice = "Loading saved image…"
        render()
        worker.execute {
            val result = runCatching { gallery.load(entry, profile) }
            finishWork {
                result.onSuccess {
                    selected = Selection(entry, it)
                    notice = ""
                }.onFailure { notice = "Could not load the saved image. ${it.message.orEmpty()}" }
            }
        }
    }

    private fun prepareUpload(image: PreparedImage) {
        val active = keychain ?: return
        val setting = policy
        screen = Screen.TRANSFER
        working = true
        transferStatus = "Preparing NFC payload…"
        render()
        worker.execute {
            val result = runCatching { Transfer.prepare(image, active, setting) }
            finishWork {
                result.onSuccess {
                    transferStatus = "Waiting for a keychain. Keep the phone against it until the display refresh is confirmed."
                    scan = Scan.Upload(it)
                }.onFailure { transferStatus = it.message ?: "Could not prepare the upload." }
            }
        }
    }

    private fun render() {
        transferLabel = null
        val scroll = ScrollView(this).apply { isFillViewport = true }
        val outer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
        }
        content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(14), dp(20), dp(24))
        }
        outer.addView(content, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        scroll.addView(outer)
        scroll.setOnApplyWindowInsetsListener { view, insets ->
            if (Build.VERSION.SDK_INT >= 30) {
                val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            } else {
                @Suppress("DEPRECATION")
                view.setPadding(insets.systemWindowInsetLeft, insets.systemWindowInsetTop,
                    insets.systemWindowInsetRight, insets.systemWindowInsetBottom)
            }
            insets
        }
        setContentView(scroll)

        heading(when (screen) {
            Screen.IDENTIFY -> "Identify keychain"
            Screen.EDIT -> "Prepare image"
            Screen.GALLERY -> "Gallery"
            Screen.SETTINGS -> "Upload settings"
            Screen.TRANSFER -> "NFC upload"
        })
        if (screen != Screen.IDENTIFY && screen != Screen.TRANSFER) {
            keychain?.profile?.let { label(it.label) }
            row {
                if (screen != Screen.EDIT) addButton("Edit", !working && editable) { navigate(Screen.EDIT) }
                if (screen != Screen.GALLERY) addButton("Gallery", !working) { navigate(Screen.GALLERY) }
                if (screen != Screen.SETTINGS) addButton("Settings", !working) { navigate(Screen.SETTINGS) }
                addButton("Change tag", !working, ::startIdentification)
            }
        }

        when (screen) {
            Screen.IDENTIFY -> renderIdentification()
            Screen.EDIT -> renderEditor()
            Screen.GALLERY -> renderGallery()
            Screen.SETTINGS -> choose("LZO1X policy", LzoPolicy.entries.map { it.label }, policy.ordinal) {
                policy = LzoPolicy.entries[it]
                getPreferences(MODE_PRIVATE).edit().putString("lzoPolicy", policy.name).apply()
            }
            Screen.TRANSFER -> renderTransfer()
        }
        if (notice.isNotBlank()) label(notice)
    }

    private fun renderIdentification() {
        val active = keychain
        if (active != null) {
            label(active.assessment)
            label("Compression: ${active.compression.name.lowercase()}")
            for (tag in listOf(0xc0, 0xa0, 0xd1, 0xe0)) {
                val value = active.tlvs[tag]?.let { if (it.isEmpty()) "Empty" else it.hex() } ?: "Absent"
                label("%02X   %s".format(tag, value))
            }
            active.paletteError?.let { label(it) }
            if (active.profile != null) row {
                addButton("Edit image", editable) { navigate(Screen.EDIT) }
                addButton("Gallery") { navigate(Screen.GALLERY) }
            }
        }
        if (scan == Scan.Identify) {
            label("Hold an NFC ePaper keychain against the phone.")
            renderNfcAvailability()
        } else if (!working) {
            content.addButton(if (active == null) "Tap again" else "Identify another keychain", action = ::startIdentification)
        }
    }

    private fun renderEditor() {
        content.addButton("Choose photo", !working && editable, ::pickPhoto)
        choose("Resize", Resize.entries.map { it.label }, resize.ordinal) {
            resize = Resize.entries[it]
            if (source != null) prepareImage()
        }
        choose("Reduction", Reduction.entries.map { it.label }, reduction.ordinal) {
            reduction = Reduction.entries[it]
            if (source != null) prepareImage() else render()
        }
        when {
            reduction == Reduction.BAYER -> {
                choose("Bayer matrix size", BayerSize.entries.map { it.label }, reductionOptions.bayerSize.ordinal) {
                    reductionOptions = reductionOptions.copy(bayerSize = BayerSize.entries[it])
                    if (source != null) prepareImage()
                }
            }
            ImagePreparation.usesErrorDiffusion(reduction) -> {
                choose("Scan direction", ScanDirection.entries.map { it.label }, reductionOptions.scanDirection.ordinal) {
                    reductionOptions = reductionOptions.copy(scanDirection = ScanDirection.entries[it])
                    if (source != null) prepareImage()
                }
                choose("Error diffusion strength", diffusionStrengths.map { "$it%" },
                    diffusionStrengths.indexOf(reductionOptions.diffusionStrength)) {
                    reductionOptions = reductionOptions.copy(diffusionStrength = diffusionStrengths[it])
                    if (source != null) prepareImage()
                }
            }
        }
        prepared?.let { image ->
            preview(image)
            content.addButton("Save to gallery", !working) { saveImage(image) }
        }
    }

    private fun renderGallery() {
        if (entries.isEmpty()) label("No saved images for this keychain profile.")
        selected?.let { selection ->
            preview(selection.image)
            content.addButton("Upload", !working && keychain?.let(Transfer::blockedReason) == null) {
                prepareUpload(selection.image)
            }
        }
        keychain?.let(Transfer::blockedReason)?.let { label(it) }
        val dates = DateFormat.getDateTimeInstance()
        entries.forEach { entry ->
            val date = dates.format(Date(entry.savedAt))
            val isSelected = entry == selected?.entry
            content.addButton(if (isSelected) "Selected · $date" else date, !working && !isSelected) {
                selectImage(entry)
            }
        }
    }

    private fun renderTransfer() {
        transferLabel = label(transferStatus).apply { accessibilityLiveRegion = TextView.ACCESSIBILITY_LIVE_REGION_POLITE }
        if (scan is Scan.Upload) renderNfcAvailability()
        if (!working) content.addButton(if (scan != null) "Cancel" else "Back to gallery") {
            scan = null
            updateReader()
            navigate(Screen.GALLERY)
        }
    }

    private fun renderNfcAvailability() {
        if (nfc == null) {
            label("This phone has no NFC adapter.")
        } else if (nfc?.isEnabled == false) {
            content.addButton("Enable NFC in settings") { startActivity(Intent(Settings.ACTION_NFC_SETTINGS)) }
        }
    }

    private fun choose(label: String, options: List<String>, current: Int, onChange: (Int) -> Unit) {
        val caption = label(label)
        val spinner = Spinner(this).apply {
            id = android.view.View.generateViewId()
            isEnabled = !working
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, options)
            setSelection(current)
            onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
                override fun onNothingSelected(parent: android.widget.AdapterView<*>?) = Unit
                override fun onItemSelected(parent: android.widget.AdapterView<*>?, view: android.view.View?, position: Int, id: Long) {
                    if (!working && position != current) onChange(position)
                }
            }
        }
        caption.labelFor = spinner.id
        content.addView(spinner, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(48)))
    }

    private fun preview(image: PreparedImage) {
        content.addView(ImageView(this).apply {
            contentDescription = "Image preview in display orientation"
            scaleType = ImageView.ScaleType.FIT_CENTER
            setImageBitmap(image.bitmap())
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(240)))
    }

    private fun heading(text: String) {
        label(text).apply {
            textSize = 28f
            setTextColor(Color.rgb(31, 54, 48))
            isAccessibilityHeading = true
        }
    }

    private fun label(value: String): TextView = TextView(this).apply {
        text = value
        textSize = 16f
        setTextColor(Color.rgb(34, 44, 41))
        setPadding(0, dp(6), 0, dp(6))
        content.addView(this)
    }

    private fun row(buttons: LinearLayout.() -> Unit) {
        content.addView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            buttons()
        })
    }

    private fun LinearLayout.addButton(label: String, enabled: Boolean = true, action: () -> Unit) {
        addView(Button(this@MainActivity).apply {
            text = label
            isEnabled = enabled
            isAllCaps = false
            setOnClickListener { action() }
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).roundToInt()
}
