package de.rea.scanpilot.ui

import android.net.Uri
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import de.rea.scanpilot.IncomingShare
import de.rea.scanpilot.data.ScanMode
import de.rea.scanpilot.ui.assistant.AssistantScreen
import de.rea.scanpilot.ui.common.CutoutSafe
import de.rea.scanpilot.ui.document.DocumentScreen
import de.rea.scanpilot.ui.editor.EditorScreen
import de.rea.scanpilot.ui.home.HomeScreen
import de.rea.scanpilot.ui.page.CropPageScreen
import de.rea.scanpilot.ui.page.PageScreen
import de.rea.scanpilot.ui.rebuild.RebuildScreen
import de.rea.scanpilot.ui.scan.ScanScreen
import de.rea.scanpilot.ui.settings.SettingsScreen
import de.rea.scanpilot.ui.signature.SignatureScreen
import de.rea.scanpilot.ui.text.TextScreen
import kotlinx.coroutines.flow.MutableStateFlow

@Composable
fun ScanPilotNavHost(incoming: MutableStateFlow<IncomingShare?>) {
    val nav = rememberNavController()
    var sharedImages by remember { mutableStateOf<List<Uri>>(emptyList()) }
    // Nie den Startbildschirm vom Stapel nehmen (sonst bleibt ein leerer Bildschirm).
    val back: () -> Unit = { if (nav.previousBackStackEntry != null) nav.popBackStack() }
    // Idempotent: wird ein Dokument gelöscht, landen alle betroffenen Bildschirme auf der Startseite.
    val toHome: () -> Unit = { nav.popBackStack("home", inclusive = false) }
    val docArg = navArgument("docId") { type = NavType.StringType }
    val pageArg = navArgument("pageId") { type = NavType.StringType }

    NavHost(navController = nav, startDestination = "home") {
        composable("home") {
            CutoutSafe {
                HomeScreen(
                    incomingShare = incoming,
                    onSharedImages = {
                        sharedImages = it
                        nav.navigate("scan?gallery=true")
                    },
                    onOpen = { id -> nav.navigate("doc/$id") { launchSingleTop = true } },
                    onSettings = { nav.navigate("settings") },
                    onScan = { mode, gallery, folder ->
                        nav.navigate("scan?mode=${mode.name}&gallery=$gallery" + folder?.let { "&folder=" + Uri.encode(it) }.orEmpty())
                    },
                )
            }
        }
        composable(
            "scan?mode={mode}&doc={doc}&gallery={gallery}&folder={folder}",
            listOf(
                navArgument("mode") { type = NavType.StringType; defaultValue = ScanMode.DOCUMENT.name },
                navArgument("doc") { type = NavType.StringType; nullable = true; defaultValue = null },
                navArgument("folder") { type = NavType.StringType; nullable = true; defaultValue = null },
                navArgument("gallery") { type = NavType.BoolType; defaultValue = false },
            ),
        ) { entry ->
            val args = entry.arguments!!
            val targetDoc = args.getString("doc")
            ScanScreen(
                initialMode = runCatching { ScanMode.valueOf(args.getString("mode")!!) }.getOrDefault(ScanMode.DOCUMENT),
                targetDocId = targetDoc,
                folder = args.getString("folder"),
                startWithGallery = args.getBoolean("gallery"),
                takeShared = { sharedImages.also { sharedImages = emptyList() } },
                onClose = back,
                onDone = { docId ->
                    if (targetDoc != null) {
                        nav.popBackStack()
                    } else {
                        nav.navigate("doc/$docId") { popUpTo("home") }
                    }
                },
            )
        }
        composable("doc/{docId}", listOf(docArg)) { entry ->
            val docId = entry.arguments!!.getString("docId")!!
            CutoutSafe {
                DocumentScreen(
                    docId = docId,
                    onBack = back,
                    onGone = toHome,
                    onOpenPage = { nav.navigate("page/$docId/$it") },
                    onText = { nav.navigate("text/$docId") },
                    onAssistant = { summarize -> nav.navigate("ai/$docId?summarize=$summarize") },
                    onRebuild = { nav.navigate("rebuild/$docId") },
                    onSign = { nav.navigate("edit/$docId/$it?sign=true") },
                    onScanMore = { gallery -> nav.navigate("scan?doc=$docId&gallery=$gallery") },
                )
            }
        }
        composable("page/{docId}/{pageId}", listOf(docArg, pageArg)) { entry ->
            val docId = entry.arguments!!.getString("docId")!!
            CutoutSafe {
                PageScreen(
                    docId = docId,
                    startPageId = entry.arguments!!.getString("pageId")!!,
                    onBack = back,
                    onGone = toHome,
                    onEdit = { nav.navigate("edit/$docId/$it?sign=false") },
                    onText = { nav.navigate("text/$docId") },
                    onCrop = { nav.navigate("crop/$docId/$it") },
                )
            }
        }
        composable("crop/{docId}/{pageId}", listOf(docArg, pageArg)) { entry ->
            CutoutSafe {
                CropPageScreen(entry.arguments!!.getString("docId")!!, entry.arguments!!.getString("pageId")!!, onDone = back)
            }
        }
        composable(
            "edit/{docId}/{pageId}?sign={sign}",
            listOf(docArg, pageArg, navArgument("sign") { type = NavType.BoolType; defaultValue = false }),
        ) { entry ->
            CutoutSafe {
                EditorScreen(
                    docId = entry.arguments!!.getString("docId")!!,
                    pageId = entry.arguments!!.getString("pageId")!!,
                    startWithSignature = entry.arguments!!.getBoolean("sign"),
                    onDone = back,
                    onCreateSignature = { nav.navigate("signature") },
                )
            }
        }
        composable("text/{docId}", listOf(docArg)) { entry ->
            CutoutSafe {
                TextScreen(entry.arguments!!.getString("docId")!!, onBack = back, onSettings = { nav.navigate("settings?ai=true") })
            }
        }
        composable("rebuild/{docId}", listOf(docArg)) { entry ->
            CutoutSafe {
                RebuildScreen(entry.arguments!!.getString("docId")!!, onBack = back, onSettings = { nav.navigate("settings?ai=true") })
            }
        }
        composable("ai/{docId}?summarize={summarize}", listOf(docArg, navArgument("summarize") { type = NavType.BoolType; defaultValue = false })) { entry ->
            CutoutSafe {
                AssistantScreen(entry.arguments!!.getString("docId")!!, entry.arguments!!.getBoolean("summarize"), onBack = back, onSettings = { nav.navigate("settings?ai=true") })
            }
        }
        composable("settings?ai={ai}", listOf(navArgument("ai") { type = NavType.BoolType; defaultValue = false })) { entry ->
            CutoutSafe {
                SettingsScreen(showAi = entry.arguments!!.getBoolean("ai"), onBack = back, onSignature = { nav.navigate("signature") })
            }
        }
        composable("signature") {
            CutoutSafe {
                SignatureScreen(onBack = back)
            }
        }
    }
}
