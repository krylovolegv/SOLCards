package com.lightnotes.app.ui.home

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.StaggeredGridLayoutManager
import com.lightnotes.app.R
import kotlin.math.roundToInt

/**
 * Lightweight, non-blocking overlay fast-scroll thumb for [RecyclerView].
 *
 * - Captures ACTION_DOWN only within a 24dp right-edge strip AND inside the visible
 *   thumb's vertical bounds; passes all other touches through to cards and normal scroll.
 * - Spans the list viewport below the fixed folder bar down to the bottom inset and clamps
 *   scrubbing so the viewport never overscrolls beyond the last note.
 * - Observes adapter data, layout, and scroll changes reliably across filters and folders.
 */
class RecyclerFastScrollView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private val density = resources.displayMetrics.density
    private val idleWidthPx = 8f * density
    private val dragWidthPx = 10f * density
    private val thumbHeightPx = 68f * density
    private val rightMarginPx = 4f * density
    private val touchStripWidthPx = 24f * density
    private val verticalEdgeMarginPx = 6f * density
    private val cornerRadiusPx = 6f * density

    private val idleColor = 0xB38E8E93.toInt()
    private val dragColor = ContextCompat.getColor(context, R.color.brand_amber)

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val thumbRect = RectF()

    private var lastBoundRecyclerView: RecyclerView? = null
    private var attachedRecyclerView: RecyclerView? = null
    private var attachedAdapter: RecyclerView.Adapter<*>? = null

    private var thumbTopPx = 0f
    private var hasOverflow = false
    private var hasShownOnLaunch = false
    private var isDragging = false
    private var dragStartTouchY = 0f
    private var dragStartThumbTop = 0f
    private var pendingClampRunnable: Runnable? = null

    private val fadeOutRunnable = Runnable {
        if (!isDragging) {
            animate().alpha(0f).setDuration(FADE_OUT_MS).start()
        }
    }

    private val scrollListener = object : RecyclerView.OnScrollListener() {
        override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
            if (!isDragging) {
                syncObservedAdapterIfNeeded(recyclerView)
                updateOverflowAndThumb(showThumb = dy != 0)
            }
        }
    }

    private val layoutChangeListener = OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
        if (!isDragging) {
            attachedRecyclerView?.let { syncObservedAdapterIfNeeded(it) }
            updateOverflowAndThumb(showThumb = false)
        }
    }

    private val dataObserver = object : RecyclerView.AdapterDataObserver() {
        override fun onChanged() = scheduleRecalc()
        override fun onItemRangeInserted(positionStart: Int, itemCount: Int) = scheduleRecalc()
        override fun onItemRangeRemoved(positionStart: Int, itemCount: Int) = scheduleRecalc()
        override fun onItemRangeMoved(fromPosition: Int, toPosition: Int, itemCount: Int) = scheduleRecalc()
    }

    init {
        alpha = 0f
    }

    private fun syncObservedAdapterIfNeeded(recyclerView: RecyclerView) {
        val currentAdapter = recyclerView.adapter
        if (currentAdapter !== attachedAdapter) {
            attachedAdapter?.unregisterAdapterDataObserver(dataObserver)
            attachedAdapter = currentAdapter
            currentAdapter?.registerAdapterDataObserver(dataObserver)
        }
    }

    fun attachTo(recyclerView: RecyclerView) {
        detachListeners()
        lastBoundRecyclerView = recyclerView
        attachedRecyclerView = recyclerView
        recyclerView.addOnScrollListener(scrollListener)
        recyclerView.addOnLayoutChangeListener(layoutChangeListener)
        syncObservedAdapterIfNeeded(recyclerView)
        recyclerView.post { updateOverflowAndThumb(showThumb = false) }
    }

    private fun detachListeners() {
        removeCallbacks(fadeOutRunnable)
        pendingClampRunnable?.let { attachedRecyclerView?.removeCallbacks(it) }
        pendingClampRunnable = null
        animate().cancel()
        attachedRecyclerView?.removeOnScrollListener(scrollListener)
        attachedRecyclerView?.removeOnLayoutChangeListener(layoutChangeListener)
        attachedAdapter?.unregisterAdapterDataObserver(dataObserver)
        attachedRecyclerView = null
        attachedAdapter = null
        hasOverflow = false
        isDragging = false
    }

    fun detach() {
        lastBoundRecyclerView = null
        detachListeners()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        val rv = lastBoundRecyclerView
        if (rv != null && attachedRecyclerView == null) {
            attachTo(rv)
        }
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        detachListeners()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (!isDragging) {
            updateOverflowAndThumb(showThumb = false)
        }
    }

    private fun scheduleRecalc() {
        val rv = attachedRecyclerView ?: return
        rv.post {
            if (!isDragging) {
                updateOverflowAndThumb(showThumb = false)
            }
        }
    }

    private fun trackTopPx(): Float = paddingTop.toFloat()

    private fun trackBottomPx(): Float =
        (height - paddingBottom - verticalEdgeMarginPx).coerceAtLeast(trackTopPx() + thumbHeightPx)

    private fun updateOverflowAndThumb(showThumb: Boolean) {
        val rv = attachedRecyclerView ?: return
        if (height <= 0) return

        val range = rv.computeVerticalScrollRange()
        val extent = rv.computeVerticalScrollExtent()
        val maxScroll = (range - extent).coerceAtLeast(0)

        if (maxScroll <= 0 || extent <= 0) {
            hasOverflow = false
            isDragging = false
            removeCallbacks(fadeOutRunnable)
            animate().cancel()
            alpha = 0f
            invalidate()
            return
        }

        hasOverflow = true
        val offset = rv.computeVerticalScrollOffset().coerceIn(0, maxScroll)
        val fraction = offset.toFloat() / maxScroll.toFloat()

        val trackTop = trackTopPx()
        val scrollableTrack = (trackBottomPx() - trackTop - thumbHeightPx).coerceAtLeast(0f)
        thumbTopPx = trackTop + scrollableTrack * fraction

        if (showThumb || !hasShownOnLaunch) {
            hasShownOnLaunch = true
            showThumbAndScheduleFade()
        }
        invalidate()
    }

    private fun showThumbAndScheduleFade() {
        if (!hasOverflow) return
        removeCallbacks(fadeOutRunnable)
        animate().cancel()
        alpha = 1f
        if (!isDragging) {
            postDelayed(fadeOutRunnable, AUTO_HIDE_DELAY_MS)
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (!hasOverflow || width <= 0 || height <= 0) return

        val thumbW = if (isDragging) dragWidthPx else idleWidthPx
        val right = width - rightMarginPx
        val left = right - thumbW
        thumbRect.set(left, thumbTopPx, right, thumbTopPx + thumbHeightPx)
        paint.color = if (isDragging) dragColor else idleColor
        canvas.drawRoundRect(thumbRect, cornerRadiusPx, cornerRadiusPx, paint)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val rv = attachedRecyclerView ?: return false
        if (!hasOverflow || visibility != View.VISIBLE || alpha < 0.05f) return false

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val hitLeft = width - touchStripWidthPx
                if (event.x < hitLeft || event.y < thumbTopPx || event.y > thumbTopPx + thumbHeightPx) {
                    return false
                }
                isDragging = true
                parent?.requestDisallowInterceptTouchEvent(true)
                showThumbAndScheduleFade()
                dragStartTouchY = event.y
                dragStartThumbTop = thumbTopPx
                invalidate()
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                if (!isDragging) return false
                val trackTop = trackTopPx()
                val scrollableTrack = (trackBottomPx() - trackTop - thumbHeightPx).coerceAtLeast(1f)
                val newThumbTop = (dragStartThumbTop + (event.y - dragStartTouchY))
                    .coerceIn(trackTop, trackTop + scrollableTrack)
                thumbTopPx = newThumbTop

                val fraction = ((newThumbTop - trackTop) / scrollableTrack).coerceIn(0f, 1f)
                val itemCount = rv.adapter?.itemCount ?: 0
                if (itemCount > 0) {
                    val spanCount = when (val lm = rv.layoutManager) {
                        is StaggeredGridLayoutManager -> lm.spanCount.coerceAtLeast(1)
                        else -> 1
                    }
                    val viewportHeightPx = (rv.height - rv.paddingTop - rv.paddingBottom).coerceAtLeast(1)
                    val avgRowHeightPx = estimateAverageChildHeightPx(rv)
                    val target = computeScrubTarget(
                        fraction = fraction,
                        itemCount = itemCount,
                        spanCount = spanCount,
                        viewportHeightPx = viewportHeightPx,
                        avgRowHeightPx = avgRowHeightPx
                    )
                    when (val lm = rv.layoutManager) {
                        is LinearLayoutManager -> lm.scrollToPositionWithOffset(target.targetPosition, target.topOffsetPx)
                        is StaggeredGridLayoutManager -> lm.scrollToPositionWithOffset(target.targetPosition, target.topOffsetPx)
                        else -> rv.scrollToPosition(target.targetPosition)
                    }
                    scheduleBottomClamp(rv, clampToVeryBottom = fraction >= 0.995f)
                }
                invalidate()
                return true
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (!isDragging) return false
                isDragging = false
                parent?.requestDisallowInterceptTouchEvent(false)
                showThumbAndScheduleFade()
                invalidate()
                return true
            }
        }
        return false
    }

    private fun estimateAverageChildHeightPx(rv: RecyclerView): Float {
        val count = rv.childCount
        val lm = rv.layoutManager
        if (count <= 0 || lm == null) return 96f * density
        var sum = 0
        for (i in 0 until count) {
            sum += lm.getDecoratedMeasuredHeight(rv.getChildAt(i))
        }
        return (sum.toFloat() / count.toFloat()).coerceAtLeast(1f)
    }

    private fun scheduleBottomClamp(rv: RecyclerView, clampToVeryBottom: Boolean) {
        pendingClampRunnable?.let { rv.removeCallbacks(it) }
        val runnable = Runnable {
            pendingClampRunnable = null
            val itemCount = rv.adapter?.itemCount ?: return@Runnable
            if (itemCount <= 0) return@Runnable
            val lm = rv.layoutManager ?: return@Runnable
            val listBottom = rv.height - rv.paddingBottom

            var maxChildBottom = Int.MIN_VALUE
            var maxPos = RecyclerView.NO_POSITION
            for (i in 0 until rv.childCount) {
                val child = rv.getChildAt(i)
                val pos = rv.getChildAdapterPosition(child)
                val childBottom = lm.getDecoratedBottom(child)
                if (pos == itemCount - 1) {
                    maxPos = pos
                    maxChildBottom = maxOf(maxChildBottom, childBottom)
                }
            }

            if (maxPos == itemCount - 1 && maxChildBottom != Int.MIN_VALUE) {
                val delta = maxChildBottom - listBottom
                if (delta < 0 && rv.canScrollVertically(-1)) {
                    // Never allow blank empty space beyond the bottom of the last note.
                    rv.scrollBy(0, delta)
                } else if (clampToVeryBottom && delta > 0) {
                    rv.scrollBy(0, delta)
                }
            } else if (clampToVeryBottom) {
                rv.scrollToPosition(itemCount - 1)
                rv.post {
                    val lastVh = rv.findViewHolderForAdapterPosition(itemCount - 1)?.itemView ?: return@post
                    val finalBottom = lm.getDecoratedBottom(lastVh)
                    val delta = finalBottom - listBottom
                    if ((delta < 0 && rv.canScrollVertically(-1)) || delta > 0) {
                        rv.scrollBy(0, delta)
                    }
                }
            }
        }
        pendingClampRunnable = runnable
        rv.post(runnable)
    }

    internal data class ScrubTarget(
        val targetPosition: Int,
        val topOffsetPx: Int
    )

    companion object {
        private const val AUTO_HIDE_DELAY_MS = 2500L
        private const val FADE_OUT_MS = 250L

        internal fun computeScrubTarget(
            fraction: Float,
            itemCount: Int,
            spanCount: Int,
            viewportHeightPx: Int,
            avgRowHeightPx: Float
        ): ScrubTarget {
            if (itemCount <= 0) return ScrubTarget(0, 0)
            val safeFraction = fraction.coerceIn(0f, 1f)
            val safeSpan = spanCount.coerceAtLeast(1)
            val safeRowHeight = avgRowHeightPx.coerceAtLeast(1f)
            val totalRows = (itemCount + safeSpan - 1) / safeSpan
            val maxScrollPx = (totalRows * safeRowHeight - viewportHeightPx.coerceAtLeast(0)).coerceAtLeast(0f)
            val targetScrollPx = safeFraction * maxScrollPx
            val exactRow = targetScrollPx / safeRowHeight
            val targetRow = exactRow.toInt().coerceIn(0, (totalRows - 1).coerceAtLeast(0))
            val targetPos = (targetRow * safeSpan).coerceIn(0, itemCount - 1)
            val topOffsetPx = -((exactRow - targetRow) * safeRowHeight).roundToInt()
            return ScrubTarget(targetPosition = targetPos, topOffsetPx = topOffsetPx)
        }
    }
}
