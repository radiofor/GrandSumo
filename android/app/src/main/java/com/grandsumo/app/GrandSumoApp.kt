package com.grandsumo.app

import android.app.Application
import android.content.ComponentCallbacks2
import android.net.Uri
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.mutableStateListOf
import com.grandsumo.app.data.LiveRefreshResult
import com.grandsumo.app.data.SumoDatabase
import com.grandsumo.app.data.SyncEngine
import com.grandsumo.app.data.SyncProgress
import com.grandsumo.app.ui.theme.clearLocalBitmapCache
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean

@Immutable
data class SyncUiState(
    val progress: SyncProgress = SyncProgress(),
    val bannerMessage: String? = null,
    val bannerError: Boolean = false,
    val latestJumpTarget: Pair<String, Int>? = null
)

class GrandSumoApp : Application() {

    lateinit var database: SumoDatabase
        private set

    lateinit var syncEngine: SyncEngine
        private set

    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    /** Navigation back stack retained across Activity configuration changes. */
    val navBackStack = mutableStateListOf<AppRoute>(AppRoute.Home)

    private val _dataRevision = MutableStateFlow(0)
    val dataRevision: StateFlow<Int> = _dataRevision.asStateFlow()

    private val _imageReloadTick = MutableStateFlow(0)
    val imageReloadTick: StateFlow<Int> = _imageReloadTick.asStateFlow()

    private val _syncState = MutableStateFlow(SyncUiState())
    val syncState: StateFlow<SyncUiState> = _syncState.asStateFlow()

    private val syncInFlight = AtomicBoolean(false)

    override fun onCreate() {
        super.onCreate()
        database = SumoDatabase(applicationContext)
        syncEngine = SyncEngine(applicationContext, database)
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) {
            clearLocalBitmapCache()
            database.trimMemoryCaches()
        }
    }

    override fun onLowMemory() {
        super.onLowMemory()
        clearLocalBitmapCache()
        database.trimMemoryCaches()
    }

    fun notifyDataUpdated(alsoClearImages: Boolean = false) {
        database.invalidateCaches()
        if (alsoClearImages) {
            clearLocalBitmapCache()
            _imageReloadTick.value += 1
        }
        _dataRevision.value += 1
    }

    fun notifyImagesUpdated() {
        clearLocalBitmapCache()
        appScope.launch(Dispatchers.IO) {
            database.refreshImageInventory()
            _imageReloadTick.value += 1
        }
    }

    fun dismissBanner() {
        _syncState.value = _syncState.value.copy(
            bannerMessage = null,
            bannerError = false,
            latestJumpTarget = null
        )
    }

    fun startUnifiedRefresh(onComplete: ((LiveRefreshResult) -> Unit)? = null) {
        if (!syncInFlight.compareAndSet(false, true)) return
        _syncState.value = SyncUiState(
            progress = SyncProgress(true, "最新データを確認中..."),
            bannerMessage = null,
            bannerError = false,
            latestJumpTarget = null
        )
        appScope.launch {
            try {
                val res = syncEngine.syncAllLatest { p ->
                    _syncState.value = _syncState.value.copy(progress = p)
                }
                res.onSuccess { live ->
                    if (live.changed) {
                        notifyDataUpdated(alsoClearImages = live.patchAppliedCount > 0)
                    }
                    _syncState.value = SyncUiState(
                        progress = SyncProgress(),
                        bannerMessage = live.message,
                        bannerError = false,
                        latestJumpTarget = live.bashoId to live.dayParam
                    )
                    onComplete?.invoke(live)
                }.onFailure { err ->
                    _syncState.value = SyncUiState(
                        progress = SyncProgress(),
                        bannerMessage = "更新失敗: ${err.message ?: "通信エラー"}",
                        bannerError = true,
                        latestJumpTarget = null
                    )
                }
            } finally {
                _syncState.value = _syncState.value.copy(progress = SyncProgress())
                syncInFlight.set(false)
            }
        }
    }

    fun startCloudPatchCheck(silentIfNoChange: Boolean = false) {
        if (!syncInFlight.compareAndSet(false, true)) return
        if (!silentIfNoChange) {
            _syncState.value = _syncState.value.copy(
                progress = SyncProgress(true, "増分パッチを確認中..."),
                bannerMessage = null,
                bannerError = false
            )
        }
        appScope.launch {
            try {
                val res = syncEngine.checkAndApplyCloudPatches { p ->
                    if (!silentIfNoChange) {
                        _syncState.value = _syncState.value.copy(progress = p)
                    }
                }
                res.onSuccess { patchRes ->
                    if (patchRes.changed) {
                        notifyDataUpdated(alsoClearImages = true)
                        _syncState.value = SyncUiState(
                            progress = SyncProgress(),
                            bannerMessage = patchRes.message,
                            bannerError = false
                        )
                    } else if (!silentIfNoChange) {
                        _syncState.value = SyncUiState(
                            progress = SyncProgress(),
                            bannerMessage = patchRes.message,
                            bannerError = false
                        )
                    }
                }.onFailure { err ->
                    if (!silentIfNoChange) {
                        _syncState.value = SyncUiState(
                            progress = SyncProgress(),
                            bannerMessage = "パッチ確認失敗: ${err.message ?: "通信エラー"}",
                            bannerError = true
                        )
                    }
                }
            } finally {
                _syncState.value = _syncState.value.copy(progress = SyncProgress())
                syncInFlight.set(false)
            }
        }
    }

    fun startBaseDownload(includeImages: Boolean) {
        if (!syncInFlight.compareAndSet(false, true)) return
        _syncState.value = SyncUiState(
            progress = SyncProgress(true, "完全パックを取得準備中...")
        )
        appScope.launch {
            try {
                val res = syncEngine.downloadBasePackage(includeImages = includeImages) { p ->
                    _syncState.value = _syncState.value.copy(progress = p)
                }
                res.onSuccess { msg ->
                    notifyDataUpdated(alsoClearImages = includeImages)
                    _syncState.value = SyncUiState(
                        progress = SyncProgress(),
                        bannerMessage = msg,
                        bannerError = false
                    )
                }.onFailure { err ->
                    _syncState.value = SyncUiState(
                        progress = SyncProgress(),
                        bannerMessage = "取得失敗: ${err.message ?: "通信エラー"}",
                        bannerError = true
                    )
                }
            } finally {
                _syncState.value = _syncState.value.copy(progress = SyncProgress())
                syncInFlight.set(false)
            }
        }
    }

    fun startDayLiveRefresh(bashoId: String, dayParam: Int) {
        if (!syncInFlight.compareAndSet(false, true)) return
        _syncState.value = SyncUiState(
            progress = SyncProgress(true, "${bashoId} の最新取組を取得中...")
        )
        appScope.launch {
            try {
                val res = syncEngine.refreshDayLive(bashoId, dayParam) { p ->
                    _syncState.value = _syncState.value.copy(progress = p)
                }
                res.onSuccess { msg ->
                    val changed = !msg.contains("公開されていません")
                    if (changed) notifyDataUpdated(alsoClearImages = false)
                    _syncState.value = SyncUiState(
                        progress = SyncProgress(),
                        bannerMessage = msg,
                        bannerError = false,
                        latestJumpTarget = if (changed) bashoId to dayParam else null
                    )
                }.onFailure { err ->
                    _syncState.value = SyncUiState(
                        progress = SyncProgress(),
                        bannerMessage = "取得失敗: ${err.message ?: "通信エラー"}",
                        bannerError = true
                    )
                }
            } finally {
                _syncState.value = _syncState.value.copy(progress = SyncProgress())
                syncInFlight.set(false)
            }
        }
    }

    fun startLocalDbImport(uri: Uri) {
        if (!syncInFlight.compareAndSet(false, true)) return
        _syncState.value = SyncUiState(
            progress = SyncProgress(true, "データベースを読み込み中...")
        )
        appScope.launch {
            try {
                val res = syncEngine.importLocalDatabase(uri) { p ->
                    _syncState.value = _syncState.value.copy(progress = p)
                }
                res.onSuccess { msg ->
                    notifyDataUpdated(alsoClearImages = false)
                    _syncState.value = SyncUiState(
                        progress = SyncProgress(),
                        bannerMessage = msg,
                        bannerError = false
                    )
                }.onFailure { err ->
                    _syncState.value = SyncUiState(
                        progress = SyncProgress(),
                        bannerMessage = "取込失敗: ${err.message ?: "読込エラー"}",
                        bannerError = true
                    )
                }
            } finally {
                _syncState.value = _syncState.value.copy(progress = SyncProgress())
                syncInFlight.set(false)
            }
        }
    }

    fun startLocalImagesImport(uri: Uri) {
        if (!syncInFlight.compareAndSet(false, true)) return
        _syncState.value = SyncUiState(
            progress = SyncProgress(true, "画像パックを展開中...")
        )
        appScope.launch {
            try {
                val res = syncEngine.importLocalImagesZip(uri) { p ->
                    _syncState.value = _syncState.value.copy(progress = p)
                }
                res.onSuccess { msg ->
                    notifyImagesUpdated()
                    _syncState.value = SyncUiState(
                        progress = SyncProgress(),
                        bannerMessage = msg,
                        bannerError = false
                    )
                }.onFailure { err ->
                    _syncState.value = SyncUiState(
                        progress = SyncProgress(),
                        bannerMessage = "取込失敗: ${err.message ?: "展開エラー"}",
                        bannerError = true
                    )
                }
            } finally {
                _syncState.value = _syncState.value.copy(progress = SyncProgress())
                syncInFlight.set(false)
            }
        }
    }
}
