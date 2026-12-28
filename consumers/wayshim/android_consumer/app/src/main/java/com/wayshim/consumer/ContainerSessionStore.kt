package com.wayshim.consumer

import android.content.Context
import java.io.File
import java.util.Collections

/**
 * Discovers isolated container/compositor session directories under
 * `<cacheDir>/containers/<id>/wayland-0` without persisting stale offline
 * container preferences across restarts.
 */
object ContainerSessionStore {
    const val DEFAULT_CONTAINER_ID = "default"

    @Volatile
    private var sActiveContainerId: String? = null
    private val sDisabledContainers: MutableSet<String> =
        Collections.synchronizedSet(LinkedHashSet())

    @JvmStatic
    fun sanitizeContainerId(raw: String?): String {
        if (raw == null) return ""
        val sb = StringBuilder()
        for (c in raw) {
            if (sb.length >= 32) break
            if (c in 'A'..'Z' || c in 'a'..'z' || c in '0'..'9' || c == '.' || c == '_' || c == '-') {
                sb.append(c)
            }
        }
        val out = sb.toString()
        return if (out == "localhost") "" else out
    }

    @JvmStatic
    fun getContainersRoot(ctx: Context): File = File(ctx.cacheDir, "containers")

    @JvmStatic
    fun ensureContainersRoot(ctx: Context) {
        val root = getContainersRoot(ctx)
        if (!root.exists()) root.mkdirs()
        root.setReadable(true, false)
        root.setWritable(true, false)
        root.setExecutable(true, false)
    }

    @JvmStatic
    fun resolveSocketPath(ctx: Context, containerId: String?): String {
        val id = containerId?.trim()?.ifEmpty { null } ?: DEFAULT_CONTAINER_ID
        if (DEFAULT_CONTAINER_ID == id) {
            val manual = AppSettingsStore.prefs(ctx).getString(AppSettingsStore.KEY_SOCKET_PATH, "")?.trim()
            if (!manual.isNullOrEmpty()) return manual
            return File(ctx.cacheDir, "wayland-0").absolutePath
        }
        val clean = sanitizeContainerId(id)
        if (clean.isEmpty()) return File(ctx.cacheDir, "wayland-0").absolutePath
        return File(File(getContainersRoot(ctx), clean), "wayland-0").absolutePath
    }

    @JvmStatic
    fun extractContainerId(ctx: Context, socketPath: String?): String {
        if (socketPath.isNullOrBlank()) return DEFAULT_CONTAINER_ID
        val prefix = getContainersRoot(ctx).absolutePath + File.separator
        if (socketPath.startsWith(prefix)) {
            val rest = socketPath.substring(prefix.length)
            val slash = rest.indexOf(File.separatorChar)
            if (slash > 0) {
                val clean = sanitizeContainerId(rest.substring(0, slash))
                if (clean.isNotEmpty()) return clean
            }
        }
        return DEFAULT_CONTAINER_ID
    }

    @JvmStatic
    fun getActiveContainerId(ctx: Context): String {
        val id = sActiveContainerId?.trim()
        if (!id.isNullOrEmpty()) return id
        return discoverContainers(ctx).firstOrNull { it != DEFAULT_CONTAINER_ID } ?: DEFAULT_CONTAINER_ID
    }

    @JvmStatic
    fun getExplicitActiveContainerId(): String? = sActiveContainerId

    @JvmStatic
    fun setActiveContainerId(ctx: Context, containerId: String?) {
        val trimmed = containerId?.trim()
        if (trimmed.isNullOrEmpty()) {
            sActiveContainerId = null
            return
        }
        val id = if (DEFAULT_CONTAINER_ID == trimmed) {
            trimmed
        } else {
            sanitizeContainerId(trimmed).ifEmpty { DEFAULT_CONTAINER_ID }
        }
        sActiveContainerId = id
        sDisabledContainers.remove(id)
    }

    @JvmStatic
    fun discoverContainers(ctx: Context): List<String> {
        ensureContainersRoot(ctx)
        val sortedNamed = ArrayList<String>()
        getContainersRoot(ctx).listFiles()?.forEach { child ->
            if (child.isDirectory) {
                val clean = sanitizeContainerId(child.name)
                if (clean.isNotEmpty() && clean != DEFAULT_CONTAINER_ID) {
                    sortedNamed.add(clean)
                }
            }
        }
        sortedNamed.sortWith(String.CASE_INSENSITIVE_ORDER)
        val result = ArrayList<String>(sortedNamed.size + 1)
        val manual = AppSettingsStore.prefs(ctx).getString(AppSettingsStore.KEY_SOCKET_PATH, "")?.trim()
        if (sortedNamed.isEmpty() || !manual.isNullOrEmpty()) {
            result.add(DEFAULT_CONTAINER_ID)
        }
        result.addAll(sortedNamed)
        return result
    }

    @JvmStatic
    fun isContainerEnabled(ctx: Context, containerId: String?): Boolean {
        val id = containerId?.trim()?.ifEmpty { null } ?: DEFAULT_CONTAINER_ID
        if (id == sActiveContainerId) return true
        return !sDisabledContainers.contains(id)
    }

    @JvmStatic
    fun setContainerEnabled(ctx: Context, containerId: String?, on: Boolean) {
        val id = containerId?.trim()?.ifEmpty { null } ?: DEFAULT_CONTAINER_ID
        if (on) {
            sDisabledContainers.remove(id)
        } else if (id != sActiveContainerId) {
            sDisabledContainers.add(id)
        }
    }

    @JvmStatic
    fun removeContainer(ctx: Context, containerId: String?) {
        if (containerId == null || DEFAULT_CONTAINER_ID == containerId) return
        sDisabledContainers.add(containerId)
        if (containerId == sActiveContainerId) {
            sActiveContainerId = null
        }
    }

    @JvmStatic
    fun getEnabledSocketPaths(ctx: Context): List<String> {
        val all = discoverContainers(ctx)
        val seen = LinkedHashSet<String>()
        sActiveContainerId?.let { seen.add(resolveSocketPath(ctx, it)) }
        for (id in all) {
            if (isContainerEnabled(ctx, id)) {
                seen.add(resolveSocketPath(ctx, id))
            }
        }
        return seen.toList()
    }
}
