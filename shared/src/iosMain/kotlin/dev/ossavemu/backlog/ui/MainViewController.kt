package dev.ossavemu.backlog.ui

import androidx.compose.ui.window.ComposeUIViewController
import app.cash.sqldelight.driver.native.NativeSqliteDriver
import dev.ossavemu.backlog.db.TaskDb
import platform.Foundation.NSUserDefaults
import platform.UIKit.UIViewController

private class IosKeyValueStore : KeyValueStore {
    private val defaults = NSUserDefaults.standardUserDefaults
    override fun get(key: String): String? = defaults.stringForKey(key)
    override fun putAll(values: Map<String, String>) {
        values.forEach { (k, v) -> defaults.setObject(v, forKey = k) }
    }
}

private val container by lazy {
    BacklogContainer(
        driver = NativeSqliteDriver(TaskDb.Schema, "phone-tasks.db"),
        kv = IosKeyValueStore(),
        defaults = AppSettings(),
    )
}

@Suppress("FunctionName", "unused") // Called from Swift as MainViewControllerKt.MainViewController()
// iOS polls while the app is open; background refresh and notifications come with the iOS build.
fun MainViewController(): UIViewController = ComposeUIViewController { App(container) }.also { container.onForeground() }
