package com.yousef.voiceassistant

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import com.yousef.voiceassistant.ui.AssistantScreen
import com.yousef.voiceassistant.ui.VoiceTheme
import com.yousef.voiceassistant.voice.AssistantViewModel

class MainActivity : ComponentActivity() {
    private val vm: AssistantViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            VoiceTheme {
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                    AssistantScreen(vm)
                }
            }
        }
        if (intent?.getBooleanExtra("selftest", false) == true) {
            vm.selfTest()
        }
        if (intent?.getBooleanExtra("simulate", false) == true) {
            vm.simulate()
        }
    }
}
