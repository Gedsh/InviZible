/*
    This file is part of InviZible Pro.

    InviZible Pro is free software: you can redistribute it and/or modify
    it under the terms of the GNU General Public License as published by
    the Free Software Foundation, either version 3 of the License, or
    (at your option) any later version.

    InviZible Pro is distributed in the hope that it will be useful,
    but WITHOUT ANY WARRANTY; without even the implied warranty of
    MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
    GNU General Public License for more details.

    You should have received a copy of the GNU General Public License
    along with InviZible Pro.  If not, see <http://www.gnu.org/licenses/>.

    Copyright 2019-2026 by Garmatin Oleksandr invizible.soft@gmail.com
 */

package pan.alexander.tordnscrypt.utils.apps

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.LauncherApps
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.Drawable
import android.os.Build
import android.os.Process
import android.os.UserHandle
import android.os.UserManager
import android.util.LruCache
import android.widget.ImageView
import androidx.core.graphics.createBitmap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import pan.alexander.tordnscrypt.utils.logger.Logger.logw
import pan.alexander.tordnscrypt.domain.apps.InstalledAppsRepository
import kotlin.math.min
import kotlin.math.roundToInt

/** Owned by one adapter. All requests and cache access are confined to the main thread. */
class AppIconLoader @JvmOverloads constructor(
    context: Context,
    private val appsRepository: dagger.Lazy<InstalledAppsRepository>,
    private val dispatcherIo: CoroutineDispatcher = Dispatchers.IO.limitedParallelism(2),
    iconSize: Int = (60 * context.resources.displayMetrics.density).roundToInt(),
    private val source: ((String, Int) -> Drawable?)? = null
) {
    private val appContext = context.applicationContext
    private val size = iconSize.coerceAtLeast(1)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val requests = mutableMapOf<ImageView, Job>()
    private val boundIcons = mutableMapOf<ImageView, IconKey>()
    private var version = appsRepository.get().version
    private var closed = false
    private val cache = object : LruCache<IconKey, Bitmap>(1024 * 1024) {
        override fun sizeOf(key: IconKey, value: Bitmap) = value.allocationByteCount
    }

    private data class IconKey(val pack: String, val uid: Int, val version: Long)

    fun load(view: ImageView, pack: String, uid: Int) {
        if (closed) {
            return
        }
        val previous = boundIcons[view]
        val keepDisplayedIcon = previous != null
                && previous.pack == pack
                && previous.uid == uid
                && view.drawable != null
        cancelRequest(view)
        val currentVersion = appsRepository.get().version
        if (version != currentVersion) {
            cache.evictAll()
            version = currentVersion
        }
        val key = IconKey(pack, uid, currentVersion)
        boundIcons[view] = key
        val cached = cache.get(key)
        if (cached != null) {
            view.setImageBitmap(cached)
            return
        }
        if (!keepDisplayedIcon) {
            view.setImageResource(android.R.drawable.sym_def_app_icon)
        }
        val request = Any()
        view.tag = request
        val job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                val icon = withContext(dispatcherIo) {
                    val drawable = try {
                        source?.invoke(pack, uid) ?: loadInstalledIcon(pack, uid)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: PackageManager.NameNotFoundException) {
                        null
                    } catch (e: Exception) {
                        logw("AppIconLoader load icon", e)
                        null
                    }
                    ensureActive()
                    try {
                        render(drawable ?: appContext.packageManager.defaultActivityIcon)
                    } catch (e: Exception) {
                        logw("AppIconLoader render icon", e)
                        render(appContext.packageManager.defaultActivityIcon)
                    }
                }
                ensureActive()
                if (view.tag === request) {
                    if (key.version == appsRepository.get().version) {
                        cache.put(key, icon)
                        view.setImageBitmap(icon)
                    } else {
                        requests.remove(view)
                        view.tag = null
                        load(view, pack, uid)
                    }
                }
            } finally {
                if (view.tag === request) {
                    requests.remove(view)
                    view.tag = null
                }
            }
        }
        requests[view] = job
        job.start()
    }

    fun clear(view: ImageView) {
        cancelRequest(view)
        boundIcons.remove(view)
        view.setImageDrawable(null)
    }

    private fun cancelRequest(view: ImageView) {
        view.tag = null
        requests.remove(view)?.cancel()
    }

    fun close() {
        closed = true
        for (view in boundIcons.keys.toList()) {
            clear(view)
        }
        scope.cancel()
        cache.evictAll()
    }

    fun clearCache() {
        cache.evictAll()
    }

    private fun loadInstalledIcon(pack: String, uid: Int): Drawable? {
        val manager = appContext.packageManager
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            PackageManager.MATCH_UNINSTALLED_PACKAGES or PackageManager.MATCH_DISABLED_COMPONENTS
        } else {
            @Suppress("DEPRECATION")
            PackageManager.GET_UNINSTALLED_PACKAGES or PackageManager.GET_DISABLED_COMPONENTS
        }
        if (isAppInAnotherProfile(uid)) {
            val launcher = appContext.getSystemService(Context.LAUNCHER_APPS_SERVICE) as? LauncherApps
            val profile = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                UserHandle.getUserHandleForUid(uid)
            } else {
                val users = appContext.getSystemService(Context.USER_SERVICE) as? UserManager
                users?.userProfiles?.firstOrNull { it.toString() == "UserHandle{${uid / UIDS_PER_USER}}" }
            }
            if (launcher != null && profile != null) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    try {
                        val info = launcher.getApplicationInfo(pack, flags, profile)
                        if (info.uid == uid) {
                            return info.loadIcon(manager)
                        }
                    } catch (_: PackageManager.NameNotFoundException) {
                        // A launcher activity can still expose the profile's icon.
                    } catch (_: SecurityException) {
                        // Profile metadata may be more restricted than launcher visibility.
                    }
                }
                try {
                    val activity = launcher.getActivityList(pack, profile).firstOrNull {
                        it.applicationInfo.uid == uid
                    }
                    if (activity != null) {
                        return activity.getIcon(appContext.resources.displayMetrics.densityDpi)
                    }
                } catch (_: SecurityException) {
                    // Keep the local-package fallback used by legacy profile discovery.
                }
            }
        }
        val info: ApplicationInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            manager.getApplicationInfo(pack, PackageManager.ApplicationInfoFlags.of(flags.toLong()))
        } else {
            manager.getApplicationInfo(pack, flags)
        }
        return info.loadIcon(manager)
    }

    private fun isAppInAnotherProfile(uid: Int): Boolean =
        uid >= 0 && uid / UIDS_PER_USER != Process.myUid() / UIDS_PER_USER

    private fun render(source: Drawable): Bitmap {
        val drawable = source.constantState?.newDrawable(appContext.resources)?.mutate() ?: source
        val width = drawable.intrinsicWidth.coerceAtLeast(1)
        val height = drawable.intrinsicHeight.coerceAtLeast(1)
        val scale = min(size.toFloat() / width, size.toFloat() / height)
        val scaledWidth = (width * scale).roundToInt().coerceAtLeast(1)
        val scaledHeight = (height * scale).roundToInt().coerceAtLeast(1)
        val left = (size - scaledWidth) / 2
        val top = (size - scaledHeight) / 2
        val bitmap = createBitmap(size, size, Bitmap.Config.ARGB_8888)
        drawable.setBounds(left, top, left + scaledWidth, top + scaledHeight)
        drawable.draw(Canvas(bitmap))
        return bitmap
    }

    private companion object {
        const val UIDS_PER_USER = 100_000
    }
}
