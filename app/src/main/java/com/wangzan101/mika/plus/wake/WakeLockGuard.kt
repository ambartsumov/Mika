package com.wangzan101.mika.plus.wake

import android.app.Activity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.delay

/** Ставится в корень интерфейса главного окна: сообщает охране блокировки, открыта ли сейчас страница разговора. */
@Composable
fun WakeLockGuard(onVoicePage: Boolean) {
    val activity = LocalContext.current as? Activity ?: return
    LaunchedEffect(onVoicePage) { WakeLauncher.onVoicePage(activity, onVoicePage) }
    val wake by WakeLauncher.wakes.collectAsState()
    LaunchedEffect(wake) {
        if (wake == 0) return@LaunchedEffect
        delay(WakeLauncher.GRACE_MS)
        WakeLauncher.graceExpired(activity)
    }
}
