package com.davidlg.iptvplayer

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.davidlg.iptvplayer.data.AppPrefs
import com.davidlg.iptvplayer.data.Channel
import com.davidlg.iptvplayer.data.EpgStore
import com.davidlg.iptvplayer.data.IptvRepository
import com.davidlg.iptvplayer.data.JsonKv
import com.davidlg.iptvplayer.data.Playlist
import com.davidlg.iptvplayer.data.PanelApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.Job
import com.davidlg.iptvplayer.data.Profile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Pantallas de nivel superior. Main = OttShell o ClassicShell según el estilo del perfil. */
enum class Screen { Login, AuthChecking, Profiles, Main, Settings, Player }

/** Pestañas de la barra superior del estilo OTT (igual que .ottTab de la versión web). */
enum class OttTab { Start, Movie, Series, Anime, Live, Epg, Fav }

class MainViewModel(app: Application) : AndroidViewModel(app) {
    val prefs = AppPrefs(app)
    private val repo = IptvRepository(app)
    private val panelApi = PanelApi(app)

    // ---------------- Navegación ----------------
    var screen by mutableStateOf(if (prefs.panelToken().isBlank()) Screen.Login else Screen.AuthChecking)
    val panelBusy = MutableStateFlow(false)
    val panelError = MutableStateFlow("")
    val panelAccount = MutableStateFlow(prefs.panelEmail())
    val panelConnected = MutableStateFlow(prefs.panelToken().isNotBlank())
    var pairingCode by mutableStateOf("")
    var pairingStatus by mutableStateOf("")
    var pairingBusy by mutableStateOf(false)
    private var panelMonitorJob: Job? = null
    /** "launch" = al abrir la app (Atrás sale); "switch" = cambio de perfil desde dentro (Atrás vuelve). */
    var profileMode by mutableStateOf("launch")
    var ottTab by mutableStateOf(OttTab.Start)
    var returnTo: Screen = Screen.Main

    // ---------------- Perfiles ----------------
    val profiles = MutableStateFlow(prefs.profiles())
    val activeProfile = MutableStateFlow(profiles.value.first { it.id == prefs.activeProfileId })

    fun showProfileSwitcher() { returnTo = screen; profileMode = "switch"; screen = Screen.Profiles }

    fun selectProfile(id: String) {
        prefs.setActiveProfile(id)
        activeProfile.value = profiles.value.first { it.id == id }
        refreshProfileState()
        ottTab = OttTab.Start
        screen = returnTo
    }

    fun addProfile(name: String, av: Int): Boolean {
        if (profiles.value.size >= AppPrefs.MAX_PROFILES) return false
        val id = "p" + (System.currentTimeMillis() % 100000000L)
        profiles.value = profiles.value + Profile(id, name.ifBlank { "Perfil" }, av)
        prefs.saveProfiles(profiles.value, prefs.activeProfileId)
        return true
    }

    fun editProfile(id: String, name: String, av: Int) {
        profiles.value = profiles.value.map { if (it.id == id) it.copy(name = name.ifBlank { it.name }, av = av) else it }
        prefs.saveProfiles(profiles.value, prefs.activeProfileId)
        if (activeProfile.value.id == id) activeProfile.value = profiles.value.first { it.id == id }
    }

    fun setProfilePin(id: String, pin: String) {
        profiles.value = profiles.value.map { if (it.id == id) it.copy(pin = pin) else it }
        prefs.saveProfiles(profiles.value, prefs.activeProfileId)
        if (activeProfile.value.id == id) activeProfile.value = profiles.value.first { it.id == id }
    }

    /** No se puede eliminar el último perfil. */
    fun deleteProfile(id: String): Boolean {
        if (profiles.value.size <= 1) return false
        prefs.purgeProfile(id)
        val left = profiles.value.filter { it.id != id }
        profiles.value = left
        val act = if (prefs.activeProfileId == id) left[0].id else prefs.activeProfileId
        prefs.saveProfiles(left, act)
        activeProfile.value = left.first { it.id == act }
        refreshProfileState()
        return true
    }

    // ---------------- Ajustes por perfil (mismas claves que la web) ----------------
    /** davidlgVodSettings: style ("ott"|"classic"), theme, fastZap ("on"|"off"), titles, tmdbKey, sort... */
    val vodSettings = MutableStateFlow(prefs.getKv("davidlgVodSettings"))
    /** playbackPrefs: clock, audio, subs, quality, fps, channelQuality. */
    val playbackPrefs = MutableStateFlow(prefs.getKv("playbackPrefs"))
    val recents = MutableStateFlow(prefs.recents())

    val isClassic: Boolean get() = vodSettings.value.str("style", "ott") == "classic"

    fun putVodSetting(k: String, v: Any?) {
        val n = vodSettings.value.with(k, v)
        prefs.putKv("davidlgVodSettings", n); vodSettings.value = n; syncFmt()
    }

    fun putPlaybackPref(k: String, v: Any?) {
        val n = playbackPrefs.value.with(k, v)
        prefs.putKv("playbackPrefs", n); playbackPrefs.value = n; syncFmt()
    }

    /** Migra preferencias con los nombres de clave usados por la versión anterior sin borrar los originales. */
    private fun migratePlaybackPrefs() {
        val current = playbackPrefs.value
        val aliases = listOf(
            "engine" to "playerEngine",
            "matchFps" to "matchFrameRate",
            "ua" to "userAgent",
            "epgClock" to "timeFormat",
        )
        aliases.forEach { (newKey, oldKey) ->
            if (!current.has(newKey) && current.has(oldKey)) putPlaybackPref(newKey, current.str(oldKey))
        }
    }

    private fun syncFmt() {
        com.davidlg.iptvplayer.data.Fmt.mode = playbackPrefs.value.str("epgClock", "auto")
        com.davidlg.iptvplayer.data.Fmt.classic = isClassic
        com.davidlg.iptvplayer.ui.ott.OttPalette.key = vodSettings.value.str("theme", "champan")
    }

    private fun refreshProfileState() {
        vodSettings.value = prefs.getKv("davidlgVodSettings")
        playbackPrefs.value = prefs.getKv("playbackPrefs")
        recents.value = prefs.recents()
        syncFmt()
    }

    // ---------------- Listas y canales ----------------
    val playlists = MutableStateFlow(prefs.playlists())
    val activeIds = MutableStateFlow(prefs.activeIds().ifEmpty { prefs.playlists().take(1).map { it.id } })
    /** "all" o el id de una lista (filtro de fuente del inicio). */
    val sourceFilter = MutableStateFlow(prefs.sourceFilter())

    /** Todos los canales en vivo / VOD de las listas activas (sin filtro de fuente). */
    val allLive = MutableStateFlow<List<Channel>>(emptyList())
    val allVod = MutableStateFlow<List<Channel>>(emptyList())
    /** Con el filtro de fuente aplicado. Los números de canal se recalculan sobre esta lista. */
    val live = MutableStateFlow<List<Channel>>(emptyList())
    val vod = MutableStateFlow<List<Channel>>(emptyList())

    val status = MutableStateFlow("")
    val errors = MutableStateFlow<List<String>>(emptyList())
    val epgVersion: StateFlow<Int> = EpgStore.version

    private var byId: Map<String, Channel> = emptyMap()
    private val tvgByPlaylist = HashMap<String, String>()

    init {
        migratePlaybackPrefs()
        syncFmt()
        if (vodSettings.value.str("landing", "hero") == "catalog") ottTab = OttTab.Movie
        if (prefs.panelToken().isBlank()) {
            screen = Screen.Login
            reload(false)
        } else {
            viewModelScope.launch {
                try {
                    withContext(Dispatchers.IO) { panelApi.validateSession(prefs.panelBaseUrl(), prefs.panelToken()) }
                    panelConnected.value = true
                    panelAccount.value = prefs.panelEmail()
                    if (screen == Screen.AuthChecking) screen = Screen.Profiles
                    reload(true)
                    startPanelMonitor()
                } catch (e: Exception) {
                    prefs.clearPanelSession(); panelConnected.value = false; panelAccount.value = ""; panelMonitorJob?.cancel(); panelMonitorJob = null
                    panelError.value = e.message ?: "La sesión del panel ya no es válida"
                    screen = Screen.Login
                    reload(false)
                }
            }
        }
    }

    fun connectPanel(baseUrl: String, email: String, password: String, activationCode: String = "", name: String = "", register: Boolean = false) {
        viewModelScope.launch {
            panelBusy.value = true; panelError.value = ""
            try {
                val session = withContext(Dispatchers.IO) {
                    val created = if (register) panelApi.register(baseUrl, name, email, password) else panelApi.login(baseUrl, email, password)
                    panelApi.validateSession(baseUrl, created.token)
                    created
                }
                prefs.savePanelSession(baseUrl, session.token, session.email.ifBlank { email })
                panelAccount.value = session.email.ifBlank { session.userName }; panelConnected.value = true
                screen = Screen.Profiles
                if (activationCode.isNotBlank()) {
                    try { withContext(Dispatchers.IO) { panelApi.redeem(baseUrl, session.token, activationCode) } }
                    catch (e: Exception) { panelError.value = e.message ?: "No se pudo canjear el código" }
                }
                reload(true)
                startPanelMonitor()
            } catch (e: Exception) { panelError.value = e.message ?: "No se pudo conectar con el panel" }
            finally { panelBusy.value = false }
        }
    }

    fun activatePanelWithCode(baseUrl: String, code: String) {
        viewModelScope.launch {
            panelBusy.value = true; panelError.value = ""
            try {
                val session = withContext(Dispatchers.IO) {
                    val created = panelApi.activate(baseUrl, code)
                    panelApi.validateSession(baseUrl, created.token)
                    created
                }
                prefs.savePanelSession(baseUrl, session.token, session.email)
                panelAccount.value = session.email.ifBlank { session.userName }; panelConnected.value = true
                screen = Screen.Profiles; reload(true); startPanelMonitor()
            } catch (e: Exception) { panelError.value = e.message ?: "No se pudo activar el dispositivo" }
            finally { panelBusy.value = false }
        }
    }

    fun startDevicePairing(baseUrl: String = prefs.panelBaseUrl()) {
        if (pairingBusy) return
        viewModelScope.launch {
            pairingBusy = true; pairingStatus = "Generando código seguro…"; pairingCode = ""
            try {
                val challenge = withContext(Dispatchers.IO) { panelApi.createQrChallenge(baseUrl) }
                pairingCode = challenge.code; pairingStatus = "Introduce este código en un dispositivo donde ya hayas iniciado sesión."
                while (System.currentTimeMillis() < challenge.expires && pairingBusy) {
                    delay(2000)
                    val result = withContext(Dispatchers.IO) { panelApi.pollQrChallenge(baseUrl, challenge.code) }
                    if (result.status == "authorized") {
                        if (result.token.isBlank()) error("El panel no entregó el token del dispositivo vinculado")
                        prefs.savePanelSession(baseUrl, result.token, result.email)
                        panelAccount.value = result.email.ifBlank { result.userName }; panelConnected.value = true
                        pairingStatus = "Dispositivo vinculado correctamente"; pairingBusy = false; screen = Screen.Profiles
                        reload(true); startPanelMonitor(); return@launch
                    }
                    if (result.status == "denied" || result.status == "expired") error("El código venció o fue rechazado")
                }
                if (pairingBusy) pairingStatus = "El código venció. Genera uno nuevo."
            } catch (e: Exception) { pairingStatus = e.message ?: "No se pudo vincular el dispositivo" }
            finally { pairingBusy = false }
        }
    }

    fun cancelDevicePairing() { pairingBusy = false; pairingCode = ""; pairingStatus = "Vinculación cancelada" }

    fun authorizeDeviceCode(code: String) {
        viewModelScope.launch {
            panelBusy.value = true; panelError.value = ""
            try { withContext(Dispatchers.IO) { panelApi.authorizeQr(prefs.panelBaseUrl(), prefs.panelToken(), code.trim().uppercase()) }; panelError.value = "Dispositivo autorizado. Se conectará automáticamente." }
            catch (e: Exception) { panelError.value = e.message ?: "No se pudo autorizar el código" }
            finally { panelBusy.value = false }
        }
    }

    private fun startPanelMonitor() {
        if (panelMonitorJob?.isActive == true) return
        panelMonitorJob = viewModelScope.launch {
            while (panelConnected.value) {
                delay(120_000)
                val token = prefs.panelToken()
                if (token.isBlank()) break
                try {
                    withContext(Dispatchers.IO) { panelApi.validateSession(prefs.panelBaseUrl(), token) }
                } catch (e: Exception) {
                    val failure = e as? PanelApi.PanelApiException
                    if (failure?.code in setOf("full_block", "device_blocked", "auth", "account_suspended")) {
                        prefs.clearPanelSession(); panelConnected.value = false; panelAccount.value = ""; panelMonitorJob?.cancel(); panelMonitorJob = null
                        allLive.value = allLive.value.filterNot { it.sourceId == "panel" }
                        allVod.value = allVod.value.filterNot { it.sourceId == "panel" }
                        if (sourceFilter.value == "panel") setSourceFilter("all") else applyFilter()
                        panelError.value = failure?.message ?: "La cuenta o el dispositivo ya no están autorizados."
                        if (screen != Screen.Login) screen = Screen.Login
                        break
                    }
                    panelError.value = e.message ?: "No se pudo verificar la sesión del panel"
                }
            }
        }
    }

    fun disconnectPanel() {
        val token = prefs.panelToken(); val base = prefs.panelBaseUrl()
        prefs.clearPanelSession(); panelConnected.value = false; panelAccount.value = ""; panelMonitorJob?.cancel(); panelMonitorJob = null
        viewModelScope.launch { if (token.isNotBlank()) withContext(Dispatchers.IO) { runCatching { panelApi.logout(base, token) } } }
        allLive.value = allLive.value.filterNot { it.sourceId == "panel" }; allVod.value = allVod.value.filterNot { it.sourceId == "panel" }
        if (sourceFilter.value == "panel") setSourceFilter("all") else applyFilter()
        screen = Screen.Login
    }

    fun reload(force: Boolean) {
        viewModelScope.launch {
            val all = playlists.value
            val act = activeIds.value.filter { id -> all.any { it.id == id } }.ifEmpty { all.take(1).map { it.id } }
            val pls = all.filter { it.id in act }
            status.value = "Cargando listas…"
            val errs = ArrayList<String>()
            val liveAcc = ArrayList<Channel>()
            val vodAcc = ArrayList<Channel>()
            for (pl in pls) {
                try {
                    val r = withContext(Dispatchers.IO) { repo.loadPlaylist(pl, force) }
                    tvgByPlaylist[pl.id] = r.urlTvg
                    for (c0 in r.channels) {
                        val c = c0.copy(sourceName = pl.name)
                        if (c.isVod) vodAcc.add(c) else liveAcc.add(c)
                    }
                } catch (e: Exception) {
                    errs.add("${pl.name}: ${e.message ?: e.javaClass.simpleName}")
                }
            }
            var panelEpgUrls: List<Pair<String, String>> = emptyList()
            val panelToken = prefs.panelToken()
            if (panelToken.isNotBlank()) {
                try {
                    val remote = withContext(Dispatchers.IO) { panelApi.content(prefs.panelBaseUrl(), panelToken) }
                    liveAcc.addAll(remote.channels); vodAcc.addAll(remote.vod); panelEpgUrls = remote.epgUrls
                    panelError.value = ""
                } catch (e: Exception) {
                    panelError.value = e.message ?: "No se pudo cargar el catálogo del panel"
                    val failure = e as? PanelApi.PanelApiException
                    if (failure?.code in setOf("full_block", "device_blocked", "auth", "account_suspended")) {
                        prefs.clearPanelSession(); panelConnected.value = false; panelAccount.value = ""; panelMonitorJob?.cancel(); panelMonitorJob = null; screen = Screen.Login
                    }
                    if (sourceFilter.value == "panel") setSourceFilter("all")
                    errs.add("Panel DAVIDLG: ${e.message ?: e.javaClass.simpleName}")
                }
            }
            allLive.value = liveAcc
            allVod.value = vodAcc
            errors.value = errs
            applyFilter()
            status.value = ""
            loadEpg(force, pls, panelEpgUrls)
        }
    }

    private fun applyFilter() {
        val f = sourceFilter.value
        val l = if (f == "all") allLive.value else allLive.value.filter { it.sourceId == f }
        val v = if (f == "all") allVod.value else allVod.value.filter { it.sourceId == f }
        live.value = l.mapIndexed { i, c -> c.copy(number = i + 1) }
        vod.value = v.mapIndexed { i, c -> c.copy(number = i + 1) }
        byId = (live.value + vod.value).associateBy { it.id }
    }

    fun setSourceFilter(id: String) {
        sourceFilter.value = id; prefs.saveSourceFilter(id); applyFilter()
    }

    fun cycleSource() {
        val opts = listOf("all") + activeIds.value + if (panelConnected.value) listOf("panel") else emptyList()
        val i = opts.indexOf(sourceFilter.value).coerceAtLeast(0)
        setSourceFilter(opts[(i + 1) % opts.size])
    }

    private fun loadEpg(force: Boolean, pls: List<Playlist>, panelUrls: List<Pair<String, String>> = emptyList()) {
        viewModelScope.launch {
            val urls = pls.mapNotNull { pl ->
                val u = pl.epgUrl.ifBlank { tvgByPlaylist[pl.id] ?: "" }
                if (u.isBlank()) null else Triple(pl.id, u, pl.epgShift)
            }.toMutableList()
            panelUrls.forEach { (id, url) -> urls.add(Triple(id, url, 0)) }
            if (urls.isEmpty()) return@launch
            withContext(Dispatchers.IO) { repo.loadEpg(urls, force) }
        }
    }

    fun addPlaylist(p: Playlist) {
        playlists.value = playlists.value + p
        prefs.savePlaylists(playlists.value)
        if (activeIds.value.size < AppPrefs.MAX_PROFILES) { activeIds.value = activeIds.value + p.id; prefs.saveActiveIds(activeIds.value) }
        reload(true)
    }

    fun updatePlaylist(p: Playlist) {
        playlists.value = playlists.value.map { if (it.id == p.id) p else it }
        prefs.savePlaylists(playlists.value)
        reload(true)
    }

    fun removePlaylist(id: String) {
        playlists.value = playlists.value.filter { it.id != id }
        activeIds.value = activeIds.value.filter { it != id }
        prefs.savePlaylists(playlists.value); prefs.saveActiveIds(activeIds.value)
        if (sourceFilter.value == id) setSourceFilter("all")
        reload(false)
    }

    /** Activa/desactiva una lista (máximo 5 activas, como en la web). */
    fun toggleActive(id: String) {
        val cur = activeIds.value
        activeIds.value = if (id in cur) cur.filter { it != id } else (cur + id).take(5)
        prefs.saveActiveIds(activeIds.value)
        reload(false)
    }

    fun clearAllSources() {
        prefs.clearAllSources(); repo.clearCache()
        playlists.value = emptyList(); activeIds.value = emptyList(); sourceFilter.value = "all"
        reload(false)
    }

    fun clearCacheAndReload() { repo.clearCache(); reload(true) }

    // ---------------- Recientes ----------------
    fun markWatched(c: Channel) {
        if (c.isVod) return
        val l = recents.value.toMutableList()
        l.remove(c.id); l.add(0, c.id)
        recents.value = l.take(30); prefs.saveRecents(recents.value)
    }

    fun recentChannels(): List<Channel> = recents.value.mapNotNull { byId[it] }.filter { !it.isVod }
    fun channelById(id: String): Channel? = byId[id]

    // ---------------- Reproducción ----------------
    var current by mutableStateOf<Channel?>(null)
    var queue: List<Channel> = emptyList()
    /** Posición inicial (ms) para reanudar VOD; la consume el reproductor. */
    var startPositionMs: Long = 0L

    fun play(c: Channel, from: List<Channel>, startMs: Long = 0L) {
        if (screen != Screen.Player) returnTo = screen
        current = c; queue = from; startPositionMs = startMs
        screen = Screen.Player
    }

    fun zap(delta: Int) {
        val q = queue; val c = current ?: return
        if (q.isEmpty()) return
        val i = q.indexOfFirst { it.id == c.id }.let { if (it < 0) 0 else it }
        current = q[((i + delta) % q.size + q.size) % q.size]
    }

    fun closePlayer() { screen = returnTo }

    /** El reproductor registra aquí su manejo de teclas del mando (CH+/−, números, flechas). */
    var keyHook: ((android.view.KeyEvent) -> Boolean)? = null

    // ---------------- Progreso VOD (davidlgVodProgress) ----------------
    fun vodProgress(id: String): Long = try { prefs.getKv("davidlgVodProgress").json().optLong(id, 0L) } catch (_: Exception) { 0L }
    fun saveVodProgress(id: String, posMs: Long, durMs: Long) {
        val o = prefs.getKv("davidlgVodProgress").json()
        if (durMs > 0 && posMs > durMs * 0.95) o.remove(id) else o.put(id, posMs)
        prefs.putString("davidlgVodProgress", o.toString())
    }
}
