package com.bhumiha22.ghostroom.ui.navigation

import android.net.Uri
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.bhumiha22.ghostroom.data.crypto.KeyWipe
import com.bhumiha22.ghostroom.data.local.GhostDatabase
import com.bhumiha22.ghostroom.ui.call.CallScreen
import com.bhumiha22.ghostroom.ui.chat.ChatScreen
import com.bhumiha22.ghostroom.ui.chats.ChatsScreen
import com.bhumiha22.ghostroom.ui.lock.LockScreen
import com.bhumiha22.ghostroom.ui.pair.QrPairingScreen
import com.bhumiha22.ghostroom.ui.theme.GhostBg
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

object GhostRoutes {
    const val LOCK = "lock"
    const val CHATS = "chats"
    const val PAIR = "pair"
    const val CHAT = "chat/{peerId}"
    const val CALL = "call/{peerId}?video={isVideo}"

    const val ARG_PEER_ID = "peerId"
    const val ARG_IS_VIDEO = "isVideo"

    fun chat(peerId: String): String = "chat/${Uri.encode(peerId)}"

    fun call(peerId: String, isVideo: Boolean): String =
        "call/${Uri.encode(peerId)}?video=$isVideo"
}

/**
 * Top-level Compose navigation graph for GhostRoom.
 * Strictly defers [GhostDatabase.getInstance] until after successful unlock in [LockScreen].
 */
@Composable
fun AppNavGraph(
    navController: NavHostController = rememberNavController(),
    autoLockTrigger: Int = 0,
    pendingInviteRaw: String? = null,
    onConsumePendingInvite: () -> Unit = {}
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var isUnlocked by remember { mutableStateOf(false) }

    LaunchedEffect(autoLockTrigger) {
        if (autoLockTrigger > 0) {
            isUnlocked = false
            navController.navigate(GhostRoutes.LOCK) {
                popUpTo(0) { inclusive = true }
                launchSingleTop = true
            }
        }
    }

    // Open deep-linked invite straight into Pair screen once unlocked.
    LaunchedEffect(isUnlocked, pendingInviteRaw) {
        if (isUnlocked && !pendingInviteRaw.isNullOrBlank()) {
            navController.navigate(GhostRoutes.PAIR) {
                launchSingleTop = true
            }
        }
    }

    NavHost(
        navController = navController,
        startDestination = GhostRoutes.LOCK,
        modifier = Modifier
            .fillMaxSize()
            .background(GhostBg),
        enterTransition = { fadeIn() },
        exitTransition = { fadeOut() }
    ) {
        composable(route = GhostRoutes.LOCK) {
            LockScreen(
                onUnlocked = {
                    scope.launch {
                        withContext(Dispatchers.IO) {
                            GhostDatabase.getInstance(context)
                        }
                        isUnlocked = true
                        if (!pendingInviteRaw.isNullOrBlank()) {
                            navController.navigate(GhostRoutes.PAIR) {
                                popUpTo(GhostRoutes.LOCK) { inclusive = true }
                                launchSingleTop = true
                            }
                        } else {
                            navController.navigate(GhostRoutes.CHATS) {
                                popUpTo(GhostRoutes.LOCK) { inclusive = true }
                                launchSingleTop = true
                            }
                        }
                    }
                },
                onDecoyWipe = {
                    isUnlocked = false
                    withContext(Dispatchers.IO) {
                        KeyWipe.wipeAll(context)
                    }
                }
            )
        }

        composable(route = GhostRoutes.CHATS) {
            ChatsScreen(
                onOpenChat = { peerId ->
                    navController.navigate(GhostRoutes.chat(peerId))
                },
                onStartCall = { peerId, isVideo ->
                    navController.navigate(GhostRoutes.call(peerId, isVideo))
                },
                onOpenPair = {
                    navController.navigate(GhostRoutes.PAIR)
                },
                onLock = {
                    isUnlocked = false
                    navController.navigate(GhostRoutes.LOCK) {
                        popUpTo(GhostRoutes.CHATS) { inclusive = true }
                        launchSingleTop = true
                    }
                }
            )
        }

        composable(route = GhostRoutes.PAIR) {
            QrPairingScreen(
                initialInviteRaw = pendingInviteRaw,
                onConsumeInitialInvite = onConsumePendingInvite,
                onBack = { navController.popBackStack() },
                onPeerReady = { peerId ->
                    onConsumePendingInvite()
                    navController.navigate(GhostRoutes.chat(peerId)) {
                        popUpTo(GhostRoutes.PAIR) { inclusive = true }
                        launchSingleTop = true
                    }
                }
            )
        }

        composable(
            route = GhostRoutes.CHAT,
            arguments = listOf(
                navArgument(GhostRoutes.ARG_PEER_ID) {
                    type = NavType.StringType
                }
            )
        ) { backStackEntry ->
            val peerId = Uri.decode(
                backStackEntry.arguments?.getString(GhostRoutes.ARG_PEER_ID).orEmpty()
            )
            ChatScreen(
                peerId = peerId,
                onBack = { navController.popBackStack() },
                onVerifyPeer = { navController.navigate(GhostRoutes.PAIR) },
                onStartCall = { isVideo ->
                    navController.navigate(GhostRoutes.call(peerId, isVideo))
                }
            )
        }

        composable(
            route = GhostRoutes.CALL,
            arguments = listOf(
                navArgument(GhostRoutes.ARG_PEER_ID) {
                    type = NavType.StringType
                },
                navArgument(GhostRoutes.ARG_IS_VIDEO) {
                    type = NavType.BoolType
                    defaultValue = false
                }
            )
        ) { backStackEntry ->
            val peerId = Uri.decode(
                backStackEntry.arguments?.getString(GhostRoutes.ARG_PEER_ID).orEmpty()
            )
            val isVideo = backStackEntry.arguments?.getBoolean(GhostRoutes.ARG_IS_VIDEO) ?: false
            CallScreen(
                peerId = peerId,
                initialVideo = isVideo,
                onCallEnded = { navController.popBackStack() }
            )
        }
    }
}
