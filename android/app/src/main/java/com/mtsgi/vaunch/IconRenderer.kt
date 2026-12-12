package com.mtsgi.vaunch

import android.content.ComponentName
import android.content.Context
import android.content.pm.LauncherApps
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Path
import android.graphics.RectF
import android.graphics.drawable.AdaptiveIconDrawable
import android.graphics.drawable.Drawable
import android.os.Build
import android.os.Process
import android.util.DisplayMetrics
import java.io.ByteArrayOutputStream
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Android の LauncherActivityInfo / PackageManager からアプリアイコンを取得し、
 * 128x128 px の透過付き WebP (品質 90) へ変換するレンダラー。
 */
object IconRenderer {
    private const val WEBP_QUALITY = 90
    private const val ROUNDED_RADIUS_RATIO = 0.22f

    fun lookupPackageVersion(context: Context, packageName: String): PackageVersionLookup {
        val pm = context.packageManager
        return try {
            val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(0L))
            } else {
                @Suppress("DEPRECATION")
                pm.getPackageInfo(packageName, 0)
            }
            val versionCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                info.longVersionCode
            } else {
                @Suppress("DEPRECATION")
                info.versionCode.toLong()
            }
            PackageVersionLookup.Found(
                PackageVersionStamp(
                    versionCode = versionCode,
                    lastUpdateTime = info.lastUpdateTime,
                ),
            )
        } catch (_: PackageManager.NameNotFoundException) {
            PackageVersionLookup.NotFound
        } catch (_: SecurityException) {
            PackageVersionLookup.NotFound
        } catch (_: Exception) {
            PackageVersionLookup.Error
        }
    }

    fun renderIcon(
        context: Context,
        componentName: String,
        maskShape: IconMaskShape,
    ): IconRenderOutcome {
        val component = ComponentName.unflattenFromString(componentName)
            ?: return IconRenderOutcome.Unavailable

        val drawableResult = loadDrawable(context, component)
        if (drawableResult !is DrawableLookup.Found) {
            return when (drawableResult) {
                is DrawableLookup.NotFound -> IconRenderOutcome.NotFound
                is DrawableLookup.Unavailable -> IconRenderOutcome.Unavailable
                is DrawableLookup.Error -> IconRenderOutcome.Error
                is DrawableLookup.Found -> IconRenderOutcome.Error
            }
        }

        val targetPx = IconCacheKeyBuilder.TARGET_PX
        var bitmap: Bitmap? = null
        return try {
            bitmap = Bitmap.createBitmap(targetPx, targetPx, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)
            canvas.drawColor(Color.TRANSPARENT)

            drawDrawable(canvas, drawableResult.drawable, targetPx, maskShape)

            val output = ByteArrayOutputStream(4096)
            val format = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                Bitmap.CompressFormat.WEBP_LOSSY
            } else {
                @Suppress("DEPRECATION")
                Bitmap.CompressFormat.WEBP
            }
            val compressed = bitmap.compress(format, WEBP_QUALITY, output)
            if (!compressed) {
                return IconRenderOutcome.Error
            }
            val bytes = output.toByteArray()
            if (!WebpValidator.isValidWebp(bytes)) {
                IconRenderOutcome.Error
            } else {
                IconRenderOutcome.Success(bytes)
            }
        } catch (_: OutOfMemoryError) {
            IconRenderOutcome.Error
        } catch (_: Exception) {
            IconRenderOutcome.Error
        } finally {
            bitmap?.recycle()
        }
    }

    private sealed class DrawableLookup {
        data class Found(val drawable: Drawable) : DrawableLookup()
        data object NotFound : DrawableLookup()
        data object Unavailable : DrawableLookup()
        data object Error : DrawableLookup()
    }

    private fun loadDrawable(context: Context, component: ComponentName): DrawableLookup {
        val launcherApps = context.getSystemService(LauncherApps::class.java)
        val userHandle = Process.myUserHandle()
        val pm = context.packageManager

        var matchedInfo = false
        if (launcherApps != null) {
            try {
                val activities = launcherApps.getActivityList(component.packageName, userHandle)
                val info = activities.firstOrNull { it.componentName == component }
                if (info != null) {
                    matchedInfo = true
                    try {
                        info.getBadgedIcon(DisplayMetrics.DENSITY_XXXHIGH)?.let {
                            return DrawableLookup.Found(it)
                        }
                    } catch (_: Exception) {
                        // Fall through to getIcon(0)
                    }
                    try {
                        info.getIcon(0)?.let {
                            return DrawableLookup.Found(it)
                        }
                    } catch (_: Exception) {
                        // Fall through to PackageManager fallback
                    }
                }
            } catch (_: SecurityException) {
                return DrawableLookup.Unavailable
            } catch (_: Exception) {
                // Fall through to PackageManager fallback
            }
        }

        try {
            pm.getActivityIcon(component)?.let {
                return DrawableLookup.Found(it)
            }
        } catch (_: PackageManager.NameNotFoundException) {
            if (!matchedInfo) {
                return DrawableLookup.NotFound
            }
        } catch (_: SecurityException) {
            return DrawableLookup.Unavailable
        } catch (_: Exception) {
            // Fall through to application icon fallback
        }

        return try {
            val appDrawable = pm.getApplicationIcon(component.packageName)
            DrawableLookup.Found(appDrawable)
        } catch (_: PackageManager.NameNotFoundException) {
            DrawableLookup.NotFound
        } catch (_: SecurityException) {
            DrawableLookup.Unavailable
        } catch (_: Exception) {
            DrawableLookup.Error
        }
    }

    private fun drawDrawable(
        canvas: Canvas,
        drawable: Drawable,
        sizePx: Int,
        maskShape: IconMaskShape,
    ) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && drawable is AdaptiveIconDrawable) {
            drawAdaptiveIcon(canvas, drawable, sizePx, maskShape)
            return
        }
        drawLegacyDrawableCentered(canvas, drawable, sizePx)
    }

    private fun drawAdaptiveIcon(
        canvas: Canvas,
        drawable: AdaptiveIconDrawable,
        sizePx: Int,
        maskShape: IconMaskShape,
    ) {
        if (maskShape == IconMaskShape.SYSTEM || Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            drawable.setBounds(0, 0, sizePx, sizePx)
            drawable.draw(canvas)
            return
        }

        val background = drawable.background
        val foreground = drawable.foreground
        if (background == null && foreground == null) {
            drawable.setBounds(0, 0, sizePx, sizePx)
            drawable.draw(canvas)
            return
        }

        val saveCount = canvas.save()
        try {
            val clipPath = Path()
            val bounds = RectF(0f, 0f, sizePx.toFloat(), sizePx.toFloat())
            when (maskShape) {
                IconMaskShape.ROUNDED -> {
                    val radius = sizePx * ROUNDED_RADIUS_RATIO
                    clipPath.addRoundRect(bounds, radius, radius, Path.Direction.CW)
                }
                IconMaskShape.CIRCLE -> {
                    clipPath.addOval(bounds, Path.Direction.CW)
                }
                IconMaskShape.SYSTEM -> Unit
            }
            canvas.clipPath(clipPath)

            // AdaptiveIconDrawable の 108dp キャンバス中 72dp 可視領域へ合わせる (1.5 倍フルブリード)
            val extraFraction = AdaptiveIconDrawable.getExtraInsetFraction()
            val layerInset = (sizePx * extraFraction / (1f - 2f * extraFraction)).roundToInt()
            val left = -layerInset
            val top = -layerInset
            val right = sizePx + layerInset
            val bottom = sizePx + layerInset

            background?.let { bg ->
                bg.setBounds(left, top, right, bottom)
                bg.draw(canvas)
            }
            foreground?.let { fg ->
                fg.setBounds(left, top, right, bottom)
                fg.draw(canvas)
            }
        } finally {
            canvas.restoreToCount(saveCount)
        }
    }

    private fun drawLegacyDrawableCentered(
        canvas: Canvas,
        drawable: Drawable,
        sizePx: Int,
    ) {
        val intrinsicW = drawable.intrinsicWidth
        val intrinsicH = drawable.intrinsicHeight
        if (intrinsicW <= 0 || intrinsicH <= 0 || intrinsicW == intrinsicH) {
            drawable.setBounds(0, 0, sizePx, sizePx)
            drawable.draw(canvas)
            return
        }

        val scale = min(sizePx.toFloat() / intrinsicW.toFloat(), sizePx.toFloat() / intrinsicH.toFloat())
        val drawW = (intrinsicW * scale).roundToInt().coerceIn(1, sizePx)
        val drawH = (intrinsicH * scale).roundToInt().coerceIn(1, sizePx)
        val left = (sizePx - drawW) / 2
        val top = (sizePx - drawH) / 2
        drawable.setBounds(left, top, left + drawW, top + drawH)
        drawable.draw(canvas)
    }
}
