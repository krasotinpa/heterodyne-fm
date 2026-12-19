package fm.heterodyne.testing

import android.graphics.Bitmap
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.PixelCopy
import android.view.WindowInsets
import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.AndroidComposeTestRule
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.printToString
import androidx.test.ext.junit.rules.ActivityScenarioRule
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import java.io.File
import java.util.concurrent.CompletableFuture
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import org.json.JSONArray
import org.json.JSONObject
import org.junit.rules.TestWatcher
import org.junit.runner.Description

/** Runs inside the Compose rule, while its Activity is still available. */
internal class UiFailureEvidence<A : ComponentActivity>(
    private val compose: AndroidComposeTestRule<ActivityScenarioRule<A>, A>,
    private val activityType: Class<A>,
) : TestWatcher() {
    private var checkpoint: String? = null
    private var action: String? = null
    private var actionElapsedMs: Long? = null

    fun mark(action: String, screen: String? = null) {
        if (screen != null) checkpoint = screen
        this.action = action
        actionElapsedMs = SystemClock.elapsedRealtime()
    }

    fun <T> record(action: String, run: () -> T): T {
        mark(action)
        return run()
    }

    override fun starting(description: Description) {
        checkpoint = null
        mark("Начать ${description.methodName}")
    }

    override fun failed(error: Throwable, description: Description) {
        // TestWatcher must leave the original failure and stack as the only test failure.
        runCatching {
            val arguments = InstrumentationRegistry.getArguments()
            val id = arguments.getString("uiFailureId") ?: return
            require(id.matches(Regex("[0-9a-f]{32}"))) { "invalid invocation ID" }
            val commit = arguments.getString("uiFailureCommit")
            require(commit?.matches(Regex("[0-9a-f]{40}")) == true) { "missing or invalid source SHA" }
            val instrumentation = InstrumentationRegistry.getInstrumentation()
            instrumentation.sendStatus(0, Bundle().apply {
                putString("ui_failure_stack", Log.getStackTraceString(error))
            })
            val context = instrumentation.targetContext
            val directory = File(context.filesDir, "ui-failures/$id")
            check(directory.mkdirs()) { "could not create evidence directory" }
            val metadata = JSONObject()
                .put("phase", description.methodName)
                .put("test_class", description.className)
                .put("source_commit", commit)
                .put("activity", activityType.simpleName)
                .put("screen_checkpoint", checkpoint ?: JSONObject.NULL)
                .put("last_action", action ?: JSONObject.NULL)
                .put("last_action_elapsed_ms", actionElapsedMs ?: JSONObject.NULL)
                .put("failure_epoch_ms", System.currentTimeMillis())
                .put("failure_elapsed_ms", SystemClock.elapsedRealtime())
                .put("image", "window capture did not complete")
                .put("tree", "Compose inspection did not complete")
            val metadataFile = File(directory, "metadata.json")
            metadataFile.writeText(metadata.toString())

            capture(metadata, "image") {
                val main = Handler(Looper.getMainLooper())
                val pixelCopy = FutureTask {
                    val activity = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)
                        .singleOrNull(activityType::isInstance)
                    checkNotNull(activity) { "resumed app Activity unavailable" }
                    val window = activity.window
                    val decor = window.decorView
                    val bounds = window.windowManager.currentWindowMetrics.bounds
                    val insets = decor.rootWindowInsets
                    val ime = insets?.getInsets(WindowInsets.Type.ime())
                    val geometry = JSONObject().put("window_bounds_px", JSONArray(listOf(bounds.left, bounds.top, bounds.right, bounds.bottom)))
                        .put("window_size_px", JSONArray(listOf(decor.width, decor.height)))
                        .put("ime_visible", insets?.isVisible(WindowInsets.Type.ime()) ?: JSONObject.NULL)
                        .put("ime_insets_px", ime?.let { JSONArray(listOf(it.left, it.top, it.right, it.bottom)) } ?: JSONObject.NULL)
                        .put("ime_top_in_window_px", ime?.takeIf { it.bottom > 0 }?.let { decor.height - it.bottom } ?: JSONObject.NULL)
                    val copied = CompletableFuture<Bitmap>()
                    if (!decor.isShown || decor.width <= 0 || decor.height <= 0) {
                        copied.completeExceptionally(IllegalStateException("app window unavailable"))
                        return@FutureTask geometry to copied
                    }
                    val bitmap = Bitmap.createBitmap(decor.width, decor.height, Bitmap.Config.ARGB_8888)
                    runCatching {
                        PixelCopy.request(window, bitmap, { result ->
                            if (result == PixelCopy.SUCCESS) copied.complete(bitmap)
                            else copied.completeExceptionally(IllegalStateException("PixelCopy status $result"))
                        }, main)
                    }.onFailure { copied.completeExceptionally(it) }
                    geometry to copied
                }
                check(main.post(pixelCopy)) { "app UI thread unavailable" }
                val (geometry, copy) = try {
                    pixelCopy.get(2, TimeUnit.SECONDS)
                } catch (timeout: TimeoutException) {
                    throw IllegalStateException("app UI thread did not respond within 2 seconds", timeout)
                } finally {
                    main.removeCallbacks(pixelCopy)
                }
                metadata.put("window", geometry)
                val bitmap = copy.get(2, TimeUnit.SECONDS)
                metadata.put("image_elapsed_ms", SystemClock.elapsedRealtime())
                val png = File(directory, "window.png.tmp")
                png.outputStream().use { output ->
                    check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)) { "PNG encoding failed" }
                }
                check(png.renameTo(File(directory, "window.png"))) { "could not publish complete PNG" }
            }
            metadataFile.writeText(metadata.toString())
            capture(metadata, "tree") {
                val tree = inspectCompose {
                    compose.onAllNodes(isRoot(), useUnmergedTree = true).printToString()
                }
                File(directory, "compose.txt").writeText(tree)
                metadata.put("tree_elapsed_ms", SystemClock.elapsedRealtime())
            }
            metadataFile.writeText(metadata.toString())
            capture(metadata, "screen") {
                val visible = inspectCompose {
                    val nodes = compose.onAllNodes(SemanticsMatcher("nodes with visible bounds") {
                        !it.boundsInWindow.isEmpty
                    }, useUnmergedTree = true).fetchSemanticsNodes()
                    visibleScreen(nodes)
                }
                metadata.put("screen_name", visible ?: JSONObject.NULL)
                checkNotNull(visible) { "no known screen marker in the visible Compose nodes" }
            }
            capture(metadata, "scroll") {
                val axes = inspectCompose {
                    val nodes = compose.onAllNodes(SemanticsMatcher("a scroll range") {
                        it.config.getOrNull(SemanticsProperties.VerticalScrollAxisRange) != null ||
                            it.config.getOrNull(SemanticsProperties.HorizontalScrollAxisRange) != null
                    }, useUnmergedTree = true).fetchSemanticsNodes()
                    JSONArray(nodes.flatMap { node ->
                        listOf(
                            "vertical" to node.config.getOrNull(SemanticsProperties.VerticalScrollAxisRange),
                            "horizontal" to node.config.getOrNull(SemanticsProperties.HorizontalScrollAxisRange),
                        ).mapNotNull { (axis, range) ->
                            range?.let {
                                JSONObject().put("axis", axis).put("node", node.id)
                                    .put("tag", node.config.getOrNull(SemanticsProperties.TestTag) ?: JSONObject.NULL)
                                    .put("value", it.value().toString()).put("max", it.maxValue().toString())
                                    .put("reverse", it.reverseScrolling)
                            }
                        }
                    })
                }
                metadata.put("scroll_axes", axes)
            }
            metadataFile.writeText(metadata.toString())
            note("UI failure evidence: files/ui-failures/$id")
        }.onFailure { failure ->
            runCatching { note("UI failure evidence unavailable: ${failure.javaClass.simpleName}") }
        }
    }

    private fun visibleScreen(nodes: List<SemanticsNode>): String? {
        val tags = nodes.mapNotNull { it.config.getOrNull(SemanticsProperties.TestTag) }.toSet()
        return when {
            "city-query" in tags -> "Выбор города"
            "station-frequency" in tags -> "Редактор Станции"
            "selection-name" in tags -> "Редактор названия Подборки"
            "efir-topbar" in tags -> "Эфир"
            else -> nodes.firstOrNull { node ->
                node.config.getOrNull(SemanticsProperties.Role) == Role.Tab &&
                    node.config.getOrNull(SemanticsProperties.Selected) == true &&
                    generateSequence(node.parent) { it.parent }.any {
                        it.config.getOrNull(SemanticsProperties.TestTag) == "parking-menu"
                    }
            }?.let(::nodeText)
        }
    }

    private fun nodeText(node: SemanticsNode): String? =
        node.config.getOrNull(SemanticsProperties.Text)?.firstOrNull()?.text
            ?: node.children.firstNotNullOfOrNull(::nodeText)

    private fun <T> inspectCompose(inspect: () -> T): T {
        val task = FutureTask(inspect)
        val worker = Thread(task, "ui-failure-semantics").apply { isDaemon = true }
        worker.start()
        return try {
            task.get(3, TimeUnit.SECONDS)
        } catch (timeout: TimeoutException) {
            throw IllegalStateException("Compose inspection did not finish within 3 seconds", timeout)
        } finally {
            task.cancel(true)
        }
    }

    private fun note(message: String) {
        InstrumentationRegistry.getInstrumentation().sendStatus(0, Bundle().apply {
            putString("stream", "$message\n")
        })
    }

    private fun capture(metadata: JSONObject, field: String, block: () -> Unit) {
        val result = runCatching(block)
        metadata.put(field, result.exceptionOrNull()?.let { failure ->
            "${failure.javaClass.simpleName}: ${failure.message.orEmpty()}"
        } ?: "captured")
    }
}
