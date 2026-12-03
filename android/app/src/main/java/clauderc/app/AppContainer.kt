package clauderc.app

import android.content.Context
import android.os.Build
import androidx.datastore.preferences.preferencesDataStore
import clauderc.app.chat.ChatCache
import clauderc.app.chat.GallerySaver
import clauderc.app.chat.ImageSaver
import clauderc.app.data.CredentialStore
import clauderc.app.data.DraftStore
import clauderc.app.data.Fleet
import clauderc.app.data.KeystoreCipher
import clauderc.app.data.ProfileNameStore
import clauderc.app.data.ThemeStore
import clauderc.app.net.RelayAddress
import clauderc.app.net.RelayConnection
import clauderc.app.net.RelayHub
import clauderc.app.pair.OkHttpPairingApi
import clauderc.app.pair.PairingApi
import clauderc.app.protocol.Machine
import clauderc.app.sessions.InkListTab
import clauderc.app.settings.AndroidApkVerifier
import clauderc.app.settings.AndroidUpdateHost
import clauderc.app.settings.PrefsPendingUpdateStore
import clauderc.app.settings.UpdateController
import java.io.File
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient

private val Context.credentialData by preferencesDataStore("credential")
private val Context.settingsData by preferencesDataStore("settings")
private val Context.draftData by preferencesDataStore("drafts")

enum class MainTab { Sessions, Git, Settings }

/** What the top-level tabs share: the open tab, the chosen machine, directory filter, and each machine's git directory. */
class Selection {
    val tab = MutableStateFlow(MainTab.Sessions)
    val machineId = MutableStateFlow<String?>(null)
    val gitDirs = MutableStateFlow<Map<String, String>>(emptyMap())
    /** Optional working directory filter set by 浮墨's left drawer; null shows all directories. */
    val sessionDir = MutableStateFlow<String?>(null)
    /** 浮墨's 「活跃 / 全部」 on the Sessions page: back from a chat or from another tab, it is as it was left. */
    val sessionTab = MutableStateFlow(InkListTab.Active)

    fun selectMachine(machineId: String) {
        if (this.machineId.value != machineId) {
            this.machineId.value = machineId
            sessionDir.value = null
        }
    }

    fun openSessions(machineId: String) {
        selectMachine(machineId)
        tab.value = MainTab.Sessions
    }

    /** Picks a directory from 浮墨's drawer and switches to 会话 in one step; a specific directory lands on 「全部」. */
    fun openSessionDir(dir: String?) {
        sessionDir.value = dir
        if (dir != null) sessionTab.value = InkListTab.All
        tab.value = MainTab.Sessions
    }

    fun setGitDir(machineId: String, dir: String) = gitDirs.update { it + (machineId to dir) }

    fun openGit(machineId: String, dir: String) {
        selectMachine(machineId)
        setGitDir(machineId, dir)
        tab.value = MainTab.Git
    }

    /**
     * The machine shown by the 会话 and git tabs: the fixed choice if it still exists in [machines],
     * otherwise the first online machine.
     */
    fun effectiveMachine(machines: List<Machine>?): String? {
        val current = machineId.value
        if (current != null && (machines == null || machines.any { it.id == current })) return current
        return machines?.firstOrNull { it.online }?.id
    }

    /**
     * Fixes the automatically picked default machine once a machine-scoped tab is open, so that machine
     * going offline does not switch the tab to another one; drops a choice whose machine was unpaired.
     */
    fun syncMachines(machines: List<Machine>?, onMachineTab: Boolean) {
        val current = machineId.value
        if (current != null && machines != null && machines.none { it.id == current }) {
            machineId.value = null
        }
        if (machineId.value == null && onMachineTab) {
            machines?.firstOrNull { it.online }?.id?.let { machineId.value = it }
        }
    }
}

/** Hand-wired dependencies for the whole app. */
class AppContainer(context: Context) {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val http = OkHttpClient.Builder()
        .pingInterval(20, TimeUnit.SECONDS)
        .connectTimeout(15, TimeUnit.SECONDS)
        .build()
    private val updateHttp = http.newBuilder()
        .pingInterval(0, TimeUnit.MILLISECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()
    val credentials = CredentialStore(context.credentialData, KeystoreCipher())

    /** One connection per paired relay; view models talk to it as a single relay. */
    val connection = RelayHub(scope) { c ->
        runCatching { RelayAddress.parse(c.relay) }.getOrNull()?.let { address ->
            RelayConnection(http, scope).apply { setCredential(address, c.token) }
        }
    }
    val profileNames = ProfileNameStore(context.settingsData)
    val drafts = DraftStore(context.draftData)
    val theme = ThemeStore(context.settingsData)
    val pairing: PairingApi = OkHttpPairingApi(http)
    val fleet = Fleet(connection, scope)
    val selection = Selection()
    val chatCache = ChatCache()

    /** Where the picture viewer saves pictures: the phone's gallery. */
    val gallery: ImageSaver = GallerySaver(context.contentResolver)

    private val _notices = Channel<String>(Channel.BUFFERED)

    /** Short notes for the machine page, e.g. a relay that revoked this phone; kept until the page reads them. */
    val notices: Flow<String> = _notices.receiveAsFlow()

    fun notice(text: String) {
        _notices.trySend(text)
    }

    val update = UpdateController(
        http = updateHttp,
        scope = scope,
        updatesDir = File(context.filesDir, "updates"),
        verifier = AndroidApkVerifier(context),
        host = AndroidUpdateHost(context),
        pendingUpdateStore = PrefsPendingUpdateStore(context),
        onToast = ::notice,
    )

    init {
        scope.launch { update.cleanUpOnStart() }
        scope.launch { credentials.credentials.collect(connection::setCredentials) }
        // A relay that refuses the token forgets this phone; drop only that credential (machine-access spec).
        scope.launch {
            connection.revoked.collect { relay ->
                credentials.remove(relay)
                notice("${runCatching { RelayAddress.parse(relay).host }.getOrDefault(relay)} 吊销了这台手机的访问")
            }
        }
    }
}

/** The name the relay lists for this phone, e.g. 「Pixel 9」. */
fun deviceName(): String {
    val maker = Build.MANUFACTURER.orEmpty().replaceFirstChar { it.uppercase() }
    val model = Build.MODEL.orEmpty()
    return if (model.startsWith(maker, ignoreCase = true)) model else "$maker $model".trim()
}
