package com.github.dayflower.epup

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import java.text.DateFormat
import java.util.Date
import java.util.concurrent.Executors
import kotlin.math.roundToInt

internal class GalleryThumbnails {
    private val worker = Executors.newSingleThreadExecutor()
    private val ui = Handler(Looper.getMainLooper())
    private val cache =
        object : LruCache<GalleryEntry, Bitmap>(4 * 1024 * 1024) {
            override fun sizeOf(
                key: GalleryEntry,
                value: Bitmap,
            ) = value.byteCount
        }
    private var closed = false

    fun bind(
        entry: GalleryEntry,
        view: ImageView,
    ) {
        view.tag = entry
        val existing = cache.get(entry)
        showThumbnail(view, existing)
        if (existing != null) return

        worker.execute {
            // Keep every source pixel so that decoding preserves the dither pattern.
            val thumbnail =
                cache.get(entry) ?: BitmapFactory
                    .decodeFile(entry.png.path)
                    ?.also { cache.put(entry, it) }
            ui.post {
                if (!closed && view.tag == entry) showThumbnail(view, thumbnail)
            }
        }
    }

    private fun showThumbnail(
        view: ImageView,
        bitmap: Bitmap?,
    ) {
        view.setImageDrawable(
            bitmap?.let {
                BitmapDrawable(view.resources, it).apply { isFilterBitmap = true }
            },
        )
    }

    fun close() {
        closed = true
        worker.shutdownNow()
    }
}

internal class GalleryTiles(
    private val context: Context,
    private val entries: List<GalleryEntry>,
    private val selection: Set<GalleryEntry>?,
    private val enabled: Boolean,
    private val canAdd: Boolean,
    private val thumbnails: GalleryThumbnails,
) : BaseAdapter() {
    private val dates = DateFormat.getDateTimeInstance()

    override fun getCount() = entries.size + 1

    override fun getItem(position: Int) = entries.getOrNull(position - 1)

    override fun getItemId(position: Int) = position.toLong()

    override fun areAllItemsEnabled() = false

    override fun isEnabled(position: Int) = enabled && (position != 0 || (canAdd && selection == null))

    override fun getView(
        position: Int,
        convertView: View?,
        parent: ViewGroup,
    ): View {
        val tile = convertView as? Tile ?: Tile(context)
        val entry = getItem(position)
        val selected = selection != null && entry in selection
        tile.alpha = if (isEnabled(position)) 1f else 0.5f
        tile.isActivated = selected
        tile.contentDescription =
            if (entry == null) {
                context.getString(R.string.add_photo)
            } else {
                val summary = if (selected) R.string.selected_gallery_image else R.string.gallery_image
                context.getString(summary, dates.format(Date(entry.savedAt)))
            }
        tile.addLabel.visibility = if (entry == null) View.VISIBLE else View.GONE
        tile.image.visibility = if (entry == null) View.GONE else View.VISIBLE
        tile.check.visibility = if (selected) View.VISIBLE else View.GONE
        if (entry != null) {
            thumbnails.bind(entry, tile.image)
        } else {
            tile.image.tag = null
            tile.image.setImageDrawable(null)
        }
        return tile
    }

    private class Tile(
        context: Context,
    ) : FrameLayout(context) {
        private val density = resources.displayMetrics.density

        private fun dp(value: Int) = (value * density).roundToInt()

        val image =
            ImageView(context).apply {
                scaleType = ImageView.ScaleType.FIT_CENTER
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
        val addLabel =
            TextView(context).apply {
                setText(R.string.add_photo_tile)
                gravity = Gravity.CENTER
                setTextColor(context.getColor(R.color.gallery_tile_accent))
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
        val check =
            TextView(context).apply {
                text = "✓"
                gravity = Gravity.CENTER
                setTextColor(context.getColor(R.color.gallery_tile_on_accent))
                background =
                    GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        setColor(context.getColor(R.color.gallery_tile_accent))
                    }
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }

        init {
            background =
                GradientDrawable().apply {
                    cornerRadius = dp(8).toFloat()
                    setColor(context.getColor(R.color.gallery_tile_background))
                }
            clipToOutline = true
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
            addView(image, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
            addView(addLabel, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
            addView(
                check,
                LayoutParams(dp(28), dp(28), Gravity.TOP or Gravity.END).apply {
                    topMargin = dp(6)
                    marginEnd = dp(6)
                },
            )
        }

        override fun onMeasure(
            widthMeasureSpec: Int,
            heightMeasureSpec: Int,
        ) {
            val square = MeasureSpec.makeMeasureSpec(MeasureSpec.getSize(widthMeasureSpec), MeasureSpec.EXACTLY)
            super.onMeasure(square, square)
        }
    }
}
