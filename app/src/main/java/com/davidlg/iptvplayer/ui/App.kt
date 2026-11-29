package com.davidlg.iptvplayer.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import com.davidlg.iptvplayer.MainViewModel
import com.davidlg.iptvplayer.Screen
import com.davidlg.iptvplayer.ui.auth.PanelLoginScreen
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.davidlg.iptvplayer.ui.classic.ClassicShell
import com.davidlg.iptvplayer.ui.ott.OttShell
import com.davidlg.iptvplayer.ui.player.PlayerScreen
import com.davidlg.iptvplayer.ui.profiles.ProfilesScreen
import com.davidlg.iptvplayer.ui.settings.SettingsScreen

@Composable
fun App(vm: MainViewModel) {
    val vs by vm.vodSettings.collectAsState()
    when (vm.screen) {
        Screen.Login -> PanelLoginScreen(vm)
        Screen.AuthChecking -> Box(
            Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color(0xFF071426), Color(0xFF070B16), Color(0xFF101329)))),
            contentAlignment = Alignment.Center,
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text("DAVIDLG IPTV", color = Color.White, fontSize = 28.sp, fontWeight = FontWeight.ExtraBold, letterSpacing = 2.sp)
                Spacer(Modifier.height(24.dp))
                CircularProgressIndicator(color = Color(0xFF35D5F2), strokeWidth = 3.dp)
                Text("Verificando tu cuenta y dispositivo…", color = Color(0xFF9EACC3), fontSize = 14.sp, modifier = Modifier.padding(top = 18.dp))
            }
        }
        Screen.Profiles -> ProfilesScreen(vm)
        Screen.Player -> PlayerScreen(vm)
        Screen.Settings -> SettingsScreen(vm) { vm.screen = Screen.Main }
        Screen.Main -> if (vs.str("style", "ott") == "classic") ClassicShell(vm) else OttShell(vm)
    }
}
