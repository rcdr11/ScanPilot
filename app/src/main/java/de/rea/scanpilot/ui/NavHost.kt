package de.rea.scanpilot.ui

import androidx.compose.runtime.Composable
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import de.rea.scanpilot.ui.assistant.AssistantScreen
import de.rea.scanpilot.ui.document.DocumentScreen
import de.rea.scanpilot.ui.editor.EditorScreen
import de.rea.scanpilot.ui.home.HomeScreen
import de.rea.scanpilot.ui.page.CropPageScreen
import de.rea.scanpilot.ui.page.PageScreen
import de.rea.scanpilot.ui.rebuild.RebuildScreen
import de.rea.scanpilot.ui.scan.ScanScreen
import de.rea.scanpilot.data.ScanMode
import de.rea.scanpilot.ui.settings.SettingsScreen
import de.rea.scanpilot.ui.signature.SignatureScreen
import de.rea.scanpilot.ui.text.TextScreen

@Composable
fun ScanPilotNavHost() {
    val nav = rememberNavController()
    // Nie den Startbildschirm vom Stapel nehmen (sonst bleibt ein leerer Bildschirm).
    val back: () -> Unit = { if (nav.previousBackStackEntry != null) nav.popBackStack() }
    // Idempotent: wird ein Dokument gelöscht, landen alle betroffenen Bildschirme auf der Startseite.
    val toHome: () -> Unit = { nav.popBackStack("home", inclusive = false) }
    val docArg = navArgument("docId") { type = NavType.StringType }
    val pageArg = navArgument("pageId") { type = NavType.StringType }

    NavHost(navController = nav, startDestination = "home") {
        composable("home") {
            HomeScreen(
                onOpen = { id -> nav.navigate("doc/$id") { launchSingleTop = true } },
                onSettings = { nav.navigate("settings") },
                onScan = { mode, gallery -> nav.navigate("scan?mode=${mode.name}&gallery=$gallery") },
            )
        }
        composable(
            "scan?mode={mode}&doc={doc}&gallery={gallery}",
            listOf(
                navArgument("mode") { type = NavType.StringType; defaultValue = ScanMode.DOCUMENT.name },
                navArgument("doc") { type = NavType.StringType; nullable = true; defaultValue = null },
                navArgument("gallery") { type = NavType.BoolType; defaultValue = false },
            ),
        ) { entry ->
            val args = entry.arguments!!
            val targetDoc = args.getString("doc")
            ScanScreen(
                initialMode = runCatching { ScanMode.valueOf(args.getString("mode")!!) }.getOrDefault(ScanMode.DOCUMENT),
                targetDocId = targetDoc,
                startWithGallery = args.getBoolean("gallery"),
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
            DocumentScreen(
                docId = docId,
                onBack = back,
                onGone = toHome,
                onOpenPage = { nav.navigate("page/$docId/$it") },
                onText = { nav.navigate("text/$docId") },
                onAssistant = { nav.navigate("ai/$docId") },
                onRebuild = { nav.navigate("rebuild/$docId") },
                onSign = { nav.navigate("edit/$docId/$it?sign=true") },
                onScanMore = { gallery -> nav.navigate("scan?doc=$docId&gallery=$gallery") },
            )
        }
        composable("page/{docId}/{pageId}", listOf(docArg, pageArg)) { entry ->
            val docId = entry.arguments!!.getString("docId")!!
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
        composable("crop/{docId}/{pageId}", listOf(docArg, pageArg)) { entry ->
            CropPageScreen(entry.arguments!!.getString("docId")!!, entry.arguments!!.getString("pageId")!!, onDone = back)
        }
        composable(
            "edit/{docId}/{pageId}?sign={sign}",
            listOf(docArg, pageArg, navArgument("sign") { type = NavType.BoolType; defaultValue = false }),
        ) { entry ->
            EditorScreen(
                docId = entry.arguments!!.getString("docId")!!,
                pageId = entry.arguments!!.getString("pageId")!!,
                startWithSignature = entry.arguments!!.getBoolean("sign"),
                onDone = back,
                onCreateSignature = { nav.navigate("signature") },
            )
        }
        composable("text/{docId}", listOf(docArg)) { entry ->
            TextScreen(entry.arguments!!.getString("docId")!!, onBack = back, onSettings = { nav.navigate("settings") })
        }
        composable("rebuild/{docId}", listOf(docArg)) { entry ->
            RebuildScreen(entry.arguments!!.getString("docId")!!, onBack = back, onSettings = { nav.navigate("settings") })
        }
        composable("ai/{docId}", listOf(docArg)) { entry ->
            AssistantScreen(entry.arguments!!.getString("docId")!!, onBack = back, onSettings = { nav.navigate("settings") })
        }
        composable("settings") {
            SettingsScreen(onBack = back, onSignature = { nav.navigate("signature") })
        }
        composable("signature") {
            SignatureScreen(onBack = back)
        }
    }
}
