package com.example.myapplication2

import android.content.Context
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.WindowManager
import android.widget.TextView
import androidx.appcompat.view.ContextThemeWrapper
import androidx.core.content.ContextCompat

object AlertOverlay {
	@Volatile private var isShowing = false
	private var overlayView: View? = null
	private var wm: WindowManager? = null
	private var appContext: Context? = null
	private val handler = Handler(Looper.getMainLooper())
	private var autoDismissRunnable: Runnable? = null
	private const val DEFAULT_AUTO_DISMISS_MS = 3000L

	fun canDrawOverlays(context: Context): Boolean =
		Build.VERSION.SDK_INT < Build.VERSION_CODES.M || Settings.canDrawOverlays(context)

	/** Try to show overlay; returns true if shown, false if lacking permission. */
	fun tryShow(
		context: Context,
		distanceMeters: Double,
		thresholdMeters: Double,
		autoDismissMs: Long? = DEFAULT_AUTO_DISMISS_MS
	): Boolean {
		if (!canDrawOverlays(context)) return false
		val ctx = context.applicationContext
		ContextCompat.getMainExecutor(ctx).execute {
			appContext = ctx
			if (!isShowing) {
				showInternal(ctx)
			}
			updateTexts(distanceMeters, thresholdMeters)
			scheduleAutoDismiss(autoDismissMs)
		}
		return true
	}

	private fun showInternal(context: Context) {
		val themedContext = ContextThemeWrapper(context, R.style.Theme_MyApplication2)
		val inflater = LayoutInflater.from(themedContext)
		val view = inflater.inflate(R.layout.view_alert_overlay, null)
		overlayView = view
		wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager

		view.findViewById<TextView>(R.id.tv_title).text = "距离太近"
		view.findViewById<TextView>(R.id.tv_message).text = "请把手机拿远一点，\n保护眼睛。"

		view.findViewById<View>(R.id.btn_ok).setOnClickListener { dismiss() }
		view.findViewById<View>(R.id.overlay_scrim)?.setOnClickListener { dismiss() }

		val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
			WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
		else
			WindowManager.LayoutParams.TYPE_PHONE

		val params = WindowManager.LayoutParams(
			WindowManager.LayoutParams.MATCH_PARENT,
			WindowManager.LayoutParams.MATCH_PARENT,
			type,
			0,
			PixelFormat.TRANSLUCENT
		)
		params.gravity = Gravity.CENTER
		params.flags = params.flags or
				WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
				WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS

		try {
			wm?.addView(view, params)
			isShowing = true
		} catch (_: Throwable) {
			isShowing = false
			overlayView = null
		}
	}

	private fun updateTexts(distanceMeters: Double, thresholdMeters: Double) {
		val view = overlayView ?: return
		val detail = view.findViewById<TextView>(R.id.tv_detail)
		val d = String.format("%.2f", distanceMeters)
		val t = String.format("%.2f", thresholdMeters)
		detail.text = "靠近程度：$d（阈值 $t）"
	}

	private fun scheduleAutoDismiss(delayMs: Long?) {
		autoDismissRunnable?.let { handler.removeCallbacks(it) }
		if (delayMs == null || delayMs <= 0L) {
			autoDismissRunnable = null
			return
		}
		val runnable = Runnable { dismiss() }
		autoDismissRunnable = runnable
		handler.postDelayed(runnable, delayMs)
	}

	fun dismiss() {
		val ctx = appContext
		val action = Runnable {
			val w = wm
			val v = overlayView
			if (w != null && v != null) {
				try { w.removeView(v) } catch (_: Throwable) {}
			}
			overlayView = null
			wm = null
			isShowing = false
			autoDismissRunnable?.let { handler.removeCallbacks(it) }
			autoDismissRunnable = null
		}
		if (ctx != null) {
			ContextCompat.getMainExecutor(ctx).execute(action)
		} else {
			action.run()
		}
	}

	fun isOverlayShowing(): Boolean = isShowing
}


