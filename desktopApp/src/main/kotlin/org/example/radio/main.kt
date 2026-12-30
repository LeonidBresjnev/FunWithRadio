package org.example.radio

import androidx.compose.runtime.remember
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.rememberWindowState
import androidx.compose.ui.window.application
import java.awt.Dimension
import java.awt.EventQueue
import java.util.concurrent.Executors
import kotlinx.coroutines.asCoroutineDispatcher

fun main() = application {
    val viewModel = remember {
        RadioViewModel(
            NativeRadioReceiver.createOrUnavailable(),
            backendDispatcher = Executors.newSingleThreadExecutor { runnable ->
                Thread(runnable, "radio-backend").apply { isDaemon = true }
            }.asCoroutineDispatcher(),
        )
    }
    Window(
        onCloseRequest = {
            viewModel.closeAsync {
                EventQueue.invokeLater { exitApplication() }
            }
        },
        title = "Radio Receiver",
        state = rememberWindowState(size = DpSize(1000.dp, 900.dp)),
    ) {
        SideEffect {
            window.minimumSize = Dimension(760, 700)
        }
        App(viewModel)
    }
}
