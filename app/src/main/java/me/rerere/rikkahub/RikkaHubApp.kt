package me.rerere.rikkahub

import android.app.Application
import android.content.ComponentCallbacks2
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.os.Build
import android.util.Log
import android.widget.Toast
import androidx.compose.foundation.ComposeFoundationFlags
import androidx.compose.runtime.Composer
import androidx.compose.runtime.tooling.ComposeStackTraceMode
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.ProcessLifecycleOwner
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import me.rerere.common.android.appTempFolder
import me.rerere.rikkahub.data.ai.MemoryConsolidationScheduler
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.files.FileFolders
import me.rerere.rikkahub.data.files.FilesManager
import me.rerere.rikkahub.data.remote.ModelsDevUpdater
import me.rerere.rikkahub.data.repository.WorkspaceRepository
import me.rerere.rikkahub.data.skills.SkillManager
import me.rerere.rikkahub.data.sync.BackupManager
import me.rerere.rikkahub.data.sync.RestoreFailedException
import me.rerere.rikkahub.di.appModule
import me.rerere.rikkahub.di.dataSourceModule
import me.rerere.rikkahub.di.repositoryModule
import me.rerere.rikkahub.di.viewModelModule
import me.rerere.rikkahub.service.MediaCreationService
import me.rerere.rikkahub.service.WebServerService
import me.rerere.rikkahub.utils.CrashHandler
import me.rerere.rikkahub.utils.DatabaseUtil
import me.rerere.rikkahub.utils.DiagAuth
import me.rerere.rikkahub.utils.JsonInstant
import me.rerere.rikkahub.utils.LaunchGuard
import me.rerere.workspace.WorkspaceManager
import org.koin.android.ext.android.get
import org.koin.android.ext.koin.androidContext
import org.koin.android.ext.koin.androidLogger
import org.koin.androidx.workmanager.koin.workManagerFactory
import org.koin.core.context.startKoin
import java.io.File

private const val TAG = "RikkaHubApp"

const val CHAT_COMPLETED_NOTIFICATION_CHANNEL_ID = "chat_completed"
const val CHAT_LIVE_UPDATE_NOTIFICATION_CHANNEL_ID = "chat_live_update"
const val WEB_SERVER_NOTIFICATION_CHANNEL_ID = "web_server"
const val MEDIA_CREATION_NOTIFICATION_CHANNEL_ID = "media_creation"
const val MEMORY_DREAM_NOTIFICATION_CHANNEL_ID = "memory_dream"

class RikkaHubApp : Application() {
    override fun onCreate() {
        super.onCreate()
        // 崩溃标记与启动健康度必须最先装上：下面任何一步（备份恢复、Koin、数据库）崩了都要能进安全模式。
        // 放在 startKoin 之后的话，SettingsStore 读盘失败 halt(1) 这类「非异常死亡」会完全不留痕迹。
        // 总闸关闭时整段跳过，等于这套逃生机制不存在。
        val hatchDisabled = LaunchGuard.isHatchDisabled(this)
        if (!hatchDisabled) {
            CrashHandler.install(this)
            LaunchGuard.onLaunchStart(this)
            LaunchGuard.startWatchdog(this)
        } else {
            Log.i(TAG, "escape hatch disabled, skipping crash handler and launch guard")
        }
        if (!hatchDisabled) {
            registerComponentCallbacks(object : ComponentCallbacks2 {
                override fun onConfigurationChanged(newConfig: Configuration) = Unit
                @Suppress("OVERRIDE_DEPRECATION")
                override fun onLowMemory() = LaunchGuard.noteMemoryPressure(this@RikkaHubApp, 0)
                override fun onTrimMemory(level: Int) {
                    // 只计数不分配：内存告急时任何额外分配都可能直接把进程推到 OOM
                    LaunchGuard.noteMemoryPressure(this@RikkaHubApp, level)
                }
            })
        }

        // Restore files and settings before eager Koin singletons or workers can access them.
        try {
            val restored = runBlocking(Dispatchers.IO) {
                BackupManager.applyPendingRestore(this@RikkaHubApp, JsonInstant)
            }
            if (restored) {
                Toast.makeText(this, R.string.backup_page_restore_success, Toast.LENGTH_LONG).show()
            }
        } catch (e: RestoreFailedException) {
            Log.e(TAG, "Backup restore rolled back", e)
            Toast.makeText(this, "备份恢复失败，已保留原数据。请重新导入备份。", Toast.LENGTH_LONG).show()
        }
        // 诊断模式 PIN：只在应用入口读一次库，缓存进内存。之后诊断模式只比对缓存，不再查库。
        runCatching { DiagAuth.loadOnce(this) }
            .onFailure { Log.e(TAG, "diag auth load failed", it) }

        // Koin 起来之后才能 get<>()：上面这些步骤炸了不要把整个进程带走，只记日志
        runCatching {
            startKoin {
                androidLogger()
                androidContext(this@RikkaHubApp)
                workManagerFactory()
                modules(appModule, viewModelModule, dataSourceModule, repositoryModule)
            }
        }.onFailure { Log.e(TAG, "startKoin failed", it) }

        // 健康判定挂在进程上而不是 Activity 上：放在 Activity 的 LaunchedEffect 里的话，
        // 旋转 / 切走 / 系统重建 Activity 会取消协程，in-progress 永远清不掉，
        // 下次启动就会被误判成一次坏启动，两次就误进最小模式。
        // 必须放在 startKoin 之后：get<AppScope>() 需要 Koin 已启动。
        runCatching {
            if (!hatchDisabled) {
                get<AppScope>().launch {
                    delay(LaunchGuard.HEALTHY_WINDOW_MS)
                    LaunchGuard.markHealthy(this@RikkaHubApp)
                }
                // 把用户在设置里的开关镜像到独立的 escape_hatch：启动时 SettingsStore 还不存在，
                // 而且设置文件本身可能已损坏，逃生出口不能依赖 DataStore。
                get<AppScope>().launch {
                    get<SettingsStore>().settingsFlow.collect { settings ->
                        if (settings.init) return@collect
                        LaunchGuard.syncFromSettings(
                            context = this@RikkaHubApp,
                            enabled = settings.enableLaunchGuard,
                            watchdog = settings.launchGuardWatchdog,
                            autoMinimalMode = settings.launchGuardAutoMinimalMode,
                            stallTimeoutSec = settings.launchGuardStallTimeoutSec,
                            badLaunchThreshold = settings.launchGuardBadLaunchThreshold,
                        )
                    }
                }
            }
        }.onFailure { Log.e(TAG, "launch guard wiring failed", it) }

        // 以下都是「有就更好、没有也不影响启动」的重活，统一包 runCatching：
        // 某一步在内存紧张时失败，不该把整个进程带走。
        runCatching { this.createNotificationChannel() }.onFailure { Log.e(TAG, "createNotificationChannel failed", it) }
        runCatching { DatabaseUtil.setCursorWindowSize(32 * 1024 * 1024) }.onFailure { Log.e(TAG, "setCursorWindowSize failed", it) }
        runCatching { deleteTempFiles() }.onFailure { Log.e(TAG, "deleteTempFiles failed", it) }
        runCatching { cleanupToolOutputs() }.onFailure { Log.e(TAG, "cleanupToolOutputs failed", it) }
        runCatching { cleanupWorkspaceTempDirs() }.onFailure { Log.e(TAG, "cleanupWorkspaceTempDirs failed", it) }
        runCatching { checkWorkspaceIntegrity() }.onFailure { Log.e(TAG, "checkWorkspaceIntegrity failed", it) }
        runCatching { syncManagedFiles() }.onFailure { Log.e(TAG, "syncManagedFiles failed", it) }
        runCatching { extractBuiltinSkills() }.onFailure { Log.e(TAG, "extractBuiltinSkills failed", it) }

        // 加载已启用的插件（单个插件加载失败只记录错误，插件保持未运行），并同步插件提供的能力
        // 最小模式 / 用户在安全模式里关掉插件时整段跳过：插件能声明 native / hook 权限反射进宿主，
        // 是「一启动就崩」最可能的来源，必须有一条不经过 DataStore 的独立关闭路径。
        runCatching {
            if (LaunchGuard.forceDisablePlugins(this)) {
                Log.w(TAG, "plugins are force-disabled by the escape hatch, skipping startEnabled()")
            } else {
                get<AppScope>().launch {
                    val host = get<me.rerere.plugin.host.PluginHost>()
                    host.startEnabled()
                    runCatching { me.rerere.rikkahub.data.plugin.PluginCapabilitySync.sync(host, get()) }
                }
            }
        }.onFailure { Log.e(TAG, "plugin startup failed", it) }

        // 界面自定义：保存的编译结果与代码不符的预设在后台重新编译（总开关关闭时不工作）
        runCatching {
            if (LaunchGuard.forceDisableCustomUi(this)) {
                Log.w(TAG, "custom UI is force-disabled by the escape hatch, skipping preset compile sync")
            } else {
                me.rerere.rikkahub.ui.custom.UIPresetCompileSync.start(get<AppScope>(), get())
            }
        }.onFailure { Log.e(TAG, "custom UI sync failed", it) }

        runCatching { updateModelsDev() }.onFailure { Log.e(TAG, "updateModelsDev failed", it) }
        runCatching { startWebServerIfEnabled() }.onFailure { Log.e(TAG, "startWebServerIfEnabled failed", it) }
        runCatching { resumeMediaCreations() }.onFailure { Log.e(TAG, "resumeMediaCreations failed", it) }
        runCatching { resumeMemoryConsolidation() }.onFailure { Log.e(TAG, "resumeMemoryConsolidation failed", it) }
        runCatching { incrementLaunchCount() }.onFailure { Log.e(TAG, "incrementLaunchCount failed", it) }
    }

    private fun resumeMediaCreations() {
        get<AppScope>().launch(Dispatchers.IO) {
            runCatching {
                get<MediaCreationService>().resumePending()
            }.onFailure {
                Log.e(TAG, "resumeMediaCreations failed", it)
            }
        }
    }

    private fun resumeMemoryConsolidation() {
        // 应用被切走后进程随时可能被冻结，等不到空闲计时结束，这时直接开始整理
        ProcessLifecycleOwner.get().lifecycle.addObserver(
            LifecycleEventObserver { _, event ->
                when (event) {
                    Lifecycle.Event.ON_START -> {
                        get<me.rerere.rikkahub.data.plugin.PluginBridge>().emit(
                            "app.foreground",
                            kotlinx.serialization.json.JsonObject(emptyMap()),
                        )
                    }
                    Lifecycle.Event.ON_STOP -> {
                        get<MemoryConsolidationScheduler>().onAppHidden()
                        get<me.rerere.rikkahub.data.plugin.PluginBridge>().emit(
                            "app.background",
                            kotlinx.serialization.json.JsonObject(emptyMap()),
                        )
                    }
                    else -> Unit
                }
            }
        )
        get<AppScope>().launch(Dispatchers.IO) {
            runCatching {
                get<MemoryConsolidationScheduler>().resumePending()
            }.onFailure {
                Log.e(TAG, "resumeMemoryConsolidation failed", it)
            }
        }
    }

    private fun incrementLaunchCount() {
        get<AppScope>().launch {
            runCatching {
                val count = get<SettingsStore>().incrementLaunchCount()
                Log.i(TAG, "incrementLaunchCount: $count")
            }.onFailure {
                Log.e(TAG, "incrementLaunchCount failed", it)
            }
        }
    }

    private fun cleanupWorkspaceTempDirs() {
        get<AppScope>().launch(Dispatchers.IO) {
            runCatching {
                get<WorkspaceManager>().cleanupAllTempDirs()
            }.onFailure {
                Log.e(TAG, "cleanupWorkspaceTempDirs failed", it)
            }
        }
    }

    private fun checkWorkspaceIntegrity() {
        get<AppScope>().launch(Dispatchers.IO) {
            runCatching {
                get<WorkspaceRepository>().checkIntegrity()
            }.onFailure {
                Log.e(TAG, "checkWorkspaceIntegrity failed", it)
            }
        }
    }

    private fun deleteTempFiles() {
        get<AppScope>().launch(Dispatchers.IO) {
            val dir = appTempFolder
            if (dir.exists()) {
                dir.deleteRecursively()
            }
        }
    }

    private fun cleanupToolOutputs() {
        get<AppScope>().launch(Dispatchers.IO) {
            runCatching {
                val dir = File(filesDir, FileFolders.TOOL_OUTPUTS)
                if (dir.exists()) {
                    dir.deleteRecursively()
                }
            }
        }
    }

    private fun extractBuiltinSkills() {
        get<AppScope>().launch(Dispatchers.IO) {
            get<SkillManager>().ensureBuiltinSkillsExtracted()
        }
    }

    private fun updateModelsDev() {
        get<AppScope>().launch {
            get<ModelsDevUpdater>().start()
        }
    }

    private fun syncManagedFiles() {
        get<AppScope>().launch(Dispatchers.IO) {
            runCatching {
                get<FilesManager>().syncFolder()
            }.onFailure {
                Log.e(TAG, "syncManagedFiles failed", it)
            }
        }
    }

    private fun startWebServerIfEnabled() {
        get<AppScope>().launch {
            runCatching {
                delay(500)
                val settings = get<SettingsStore>().awaitLoaded()
                if (settings.webServerEnabled) {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                        ContextCompat.checkSelfPermission(
                            this@RikkaHubApp,
                            android.Manifest.permission.POST_NOTIFICATIONS
                        ) != PackageManager.PERMISSION_GRANTED
                    ) {
                        Log.w(TAG, "startWebServerIfEnabled: notification permission not granted, skipping")
                        return@launch
                    }
                    if (Build.VERSION.SDK_INT >= 37 &&
                        !settings.webServerLocalhostOnly &&
                        ContextCompat.checkSelfPermission(
                            this@RikkaHubApp,
                            android.Manifest.permission.ACCESS_LOCAL_NETWORK
                        ) != PackageManager.PERMISSION_GRANTED
                    ) {
                        Log.w(TAG, "startWebServerIfEnabled: local network permission not granted, skipping")
                        return@launch
                    }
                    val intent = Intent(this@RikkaHubApp, WebServerService::class.java).apply {
                        action = WebServerService.ACTION_START
                        putExtra(WebServerService.EXTRA_PORT, settings.webServerPort)
                        putExtra(WebServerService.EXTRA_LOCALHOST_ONLY, settings.webServerLocalhostOnly)
                    }
                    startForegroundService(intent)
                }
            }.onFailure {
                Log.e(TAG, "startWebServerIfEnabled failed", it)
            }
        }
    }

    private fun createNotificationChannel() {
        val notificationManager = NotificationManagerCompat.from(this)
        val chatCompletedChannel = NotificationChannelCompat
            .Builder(
                CHAT_COMPLETED_NOTIFICATION_CHANNEL_ID,
                NotificationManagerCompat.IMPORTANCE_HIGH
            )
            .setName(getString(R.string.notification_channel_chat_completed))
            .setVibrationEnabled(true)
            .build()
        notificationManager.createNotificationChannel(chatCompletedChannel)

        val chatLiveUpdateChannel = NotificationChannelCompat
            .Builder(
                CHAT_LIVE_UPDATE_NOTIFICATION_CHANNEL_ID,
                NotificationManagerCompat.IMPORTANCE_LOW
            )
            .setName(getString(R.string.notification_channel_chat_live_update))
            .setVibrationEnabled(false)
            .build()
        notificationManager.createNotificationChannel(chatLiveUpdateChannel)

        val webServerChannel = NotificationChannelCompat
            .Builder(WEB_SERVER_NOTIFICATION_CHANNEL_ID, NotificationManagerCompat.IMPORTANCE_LOW)
            .setName(getString(R.string.notification_channel_web_server))
            .setVibrationEnabled(false)
            .setShowBadge(false)
            .build()
        notificationManager.createNotificationChannel(webServerChannel)

        val mediaCreationChannel = NotificationChannelCompat
            .Builder(MEDIA_CREATION_NOTIFICATION_CHANNEL_ID, NotificationManagerCompat.IMPORTANCE_DEFAULT)
            .setName(getString(R.string.media_creation_title))
            .build()
        notificationManager.createNotificationChannel(mediaCreationChannel)

        val memoryDreamChannel = NotificationChannelCompat
            .Builder(MEMORY_DREAM_NOTIFICATION_CHANNEL_ID, NotificationManagerCompat.IMPORTANCE_LOW)
            .setName(getString(R.string.memory_dream_title))
            .setVibrationEnabled(false)
            .setShowBadge(false)
            .build()
        notificationManager.createNotificationChannel(memoryDreamChannel)
    }

    override fun onTerminate() {
        super.onTerminate()
        get<AppScope>().cancel()
        stopService(Intent(this, WebServerService::class.java))
    }
}

class AppScope : CoroutineScope by CoroutineScope(
    SupervisorJob() +
        Dispatchers.Main +
        CoroutineName("AppScope") +
        CoroutineExceptionHandler { _, e ->
            Log.e(TAG, "AppScope exception", e)
        }
)
