package com.music.streamx.desktop

import com.music.streamx.data.innertube.InnerTubeXResolver
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.util.Properties
import java.util.UUID

/**
 * Persistent OS-appropriate configuration and cache paths for the desktop client.
 */
object DesktopStore {
    private val isWindows = System.getProperty("os.name").orEmpty().contains("Windows", ignoreCase = true)

    val configDir: File = run {
        val base = if (isWindows) {
            System.getenv("APPDATA")?.takeIf { it.isNotBlank() }?.let(::File)
                ?: File(System.getProperty("user.home"), "AppData/Roaming")
        } else {
            System.getenv("XDG_CONFIG_HOME")?.takeIf { it.isNotBlank() }?.let(::File)
                ?: File(System.getProperty("user.home"), ".config")
        }
        File(base, "StreamX").apply { mkdirs() }
    }

    val cacheDir: File = run {
        val base = if (isWindows) {
            System.getenv("LOCALAPPDATA")?.takeIf { it.isNotBlank() }?.let(::File)
                ?: File(System.getProperty("user.home"), "AppData/Local")
        } else {
            System.getenv("XDG_CACHE_HOME")?.takeIf { it.isNotBlank() }?.let(::File)
                ?: File(System.getProperty("user.home"), ".cache")
        }
        File(base, if (isWindows) "StreamX/cache" else "StreamX").apply { mkdirs() }
    }

    private val configFile = File(configDir, "config.properties")
    private val itxFile = File(configDir, "innertubex.properties")
    private val lock = Any()
    private val props = Properties()

    private val _streamxServerUrl = MutableStateFlow(DEFAULT_SERVER)
    val streamxServerUrl: StateFlow<String> = _streamxServerUrl.asStateFlow()

    private val _streamxToken = MutableStateFlow("")
    val streamxToken: StateFlow<String> = _streamxToken.asStateFlow()

    private val _jamServerUrl = MutableStateFlow(DEFAULT_SERVER)
    val jamServerUrl: StateFlow<String> = _jamServerUrl.asStateFlow()

    private val _jamNickname = MutableStateFlow(defaultNickname())
    val jamNickname: StateFlow<String> = _jamNickname.asStateFlow()

    private val _darkTheme = MutableStateFlow(true)
    val darkTheme: StateFlow<Boolean> = _darkTheme.asStateFlow()

    private val _volume = MutableStateFlow(1f)
    val volume: StateFlow<Float> = _volume.asStateFlow()

    private val _cacheLimitBytes = MutableStateFlow(DEFAULT_CACHE_LIMIT_BYTES)
    val cacheLimitBytes: StateFlow<Long> = _cacheLimitBytes.asStateFlow()

    val deviceId: String

    init {
        synchronized(lock) {
            if (configFile.isFile) {
                configFile.inputStream().use { props.load(it) }
            }
            val existingDevice = props.getProperty(KEY_DEVICE_ID).orEmpty().trim()
            deviceId = existingDevice.ifBlank {
                UUID.randomUUID().toString().also {
                    props.setProperty(KEY_DEVICE_ID, it)
                    saveLocked()
                }
            }
            _streamxServerUrl.value = normalizeUrl(props.getProperty(KEY_STREAMX_URL) ?: DEFAULT_SERVER)
            _streamxToken.value = props.getProperty(KEY_STREAMX_TOKEN).orEmpty()
            _jamServerUrl.value = normalizeUrl(props.getProperty(KEY_JAM_URL) ?: DEFAULT_SERVER)
            _jamNickname.value = props.getProperty(KEY_JAM_NICKNAME)?.takeIf { it.isNotBlank() } ?: defaultNickname()
            _darkTheme.value = props.getProperty(KEY_DARK_THEME)?.toBooleanStrictOrNull() ?: true
            _volume.value = props.getProperty(KEY_VOLUME)?.toFloatOrNull()?.coerceIn(0f, 1f) ?: 1f
            _cacheLimitBytes.value = props.getProperty(KEY_CACHE_LIMIT_BYTES)?.toLongOrNull()
                ?.coerceAtLeast(512L * 1024 * 1024) ?: DEFAULT_CACHE_LIMIT_BYTES
        }
    }

    fun setStreamxServerUrl(url: String) {
        val clean = normalizeUrl(url)
        _streamxServerUrl.value = clean
        updateProperty(KEY_STREAMX_URL, clean)
    }

    fun setStreamxToken(token: String) {
        val clean = token.trim()
        _streamxToken.value = clean
        updateProperty(KEY_STREAMX_TOKEN, clean)
    }

    fun setJamServerUrl(url: String) {
        val clean = normalizeUrl(url)
        _jamServerUrl.value = clean
        updateProperty(KEY_JAM_URL, clean)
    }

    fun setJamNickname(name: String) {
        val clean = name.trim().take(40).ifBlank { defaultNickname() }
        _jamNickname.value = clean
        updateProperty(KEY_JAM_NICKNAME, clean)
    }

    fun setDarkTheme(dark: Boolean) {
        _darkTheme.value = dark
        updateProperty(KEY_DARK_THEME, dark.toString())
    }

    fun setVolume(value: Float) {
        val clamped = value.coerceIn(0f, 1f)
        _volume.value = clamped
        updateProperty(KEY_VOLUME, clamped.toString())
    }

    fun setCacheLimitBytes(bytes: Long) {
        val clamped = bytes.coerceAtLeast(512L * 1024 * 1024)
        _cacheLimitBytes.value = clamped
        updateProperty(KEY_CACHE_LIMIT_BYTES, clamped.toString())
    }

    private fun updateProperty(key: String, value: String) {
        synchronized(lock) {
            props.setProperty(key, value)
            saveLocked()
        }
    }

    private fun saveLocked() {
        val tmp = File(configDir, "config.properties.tmp")
        tmp.outputStream().use { props.store(it, "StreamX Desktop") }
        tmp.renameTo(configFile)
    }

    fun innerTubeXConfigStore(): InnerTubeXResolver.ConfigStore = object : InnerTubeXResolver.ConfigStore {
        private val itxLock = Any()
        private val itxProps = Properties().apply {
            if (itxFile.isFile) itxFile.inputStream().use { load(it) }
        }

        override fun getString(key: String): String? = synchronized(itxLock) { itxProps.getProperty(key) }

        override fun getLong(key: String): Long? = synchronized(itxLock) {
            itxProps.getProperty(key)?.toLongOrNull()
        }

        override fun putString(key: String, value: String) = synchronized(itxLock) {
            itxProps.setProperty(key, value)
            saveItxLocked()
        }

        override fun putLong(key: String, value: Long) = synchronized(itxLock) {
            itxProps.setProperty(key, value.toString())
            saveItxLocked()
        }

        private fun saveItxLocked() {
            val tmp = File(configDir, "innertubex.properties.tmp")
            tmp.outputStream().use { itxProps.store(it, null) }
            tmp.renameTo(itxFile)
        }
    }

    private fun normalizeUrl(url: String): String =
        url.trim().trimEnd('/').ifBlank { DEFAULT_SERVER }

    private fun defaultNickname(): String =
        System.getProperty("user.name")?.trim()?.takeIf { it.isNotBlank() }?.take(40) ?: "Desktop"

    const val DEFAULT_SERVER = "https://music.161.118.206.223.sslip.io"
    const val DEFAULT_CACHE_LIMIT_BYTES = 10L * 1024 * 1024 * 1024

    private const val KEY_DEVICE_ID = "device_id"
    private const val KEY_STREAMX_URL = "streamx_server_url"
    private const val KEY_STREAMX_TOKEN = "streamx_token"
    private const val KEY_JAM_URL = "jam_server_url"
    private const val KEY_JAM_NICKNAME = "jam_nickname"
    private const val KEY_DARK_THEME = "dark_theme"
    private const val KEY_VOLUME = "volume"
    private const val KEY_CACHE_LIMIT_BYTES = "cache_limit_bytes"
}
