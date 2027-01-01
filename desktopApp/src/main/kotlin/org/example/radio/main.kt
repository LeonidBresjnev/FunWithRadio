package org.example.radio

import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyShortcut
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.MenuBar
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import java.awt.Dimension
import java.awt.EventQueue
import java.util.concurrent.Executors
import kotlinx.coroutines.asCoroutineDispatcher
import org.example.radio.marine.JsonAisVesselStore

fun main() = application {
    val vesselStore = remember { JsonAisVesselStore() }
    val viewModel = remember {
        RadioViewModel(
            receiver = NativeRadioReceiver.createOrUnavailable(),
            backendDispatcher = Executors.newSingleThreadExecutor { runnable ->
                Thread(runnable, "radio-backend").apply { isDaemon = true }
            }.asCoroutineDispatcher(),
            vesselStore = vesselStore,
        )
    }
    val saveAndClose: () -> Unit = {
        viewModel.saveAisVessels()
        viewModel.closeAsync {
            EventQueue.invokeLater { exitApplication() }
        }
    }

    Window(
        onCloseRequest = saveAndClose,
        title = "Radio Receiver",
        state = rememberWindowState(size = DpSize(1000.dp, 900.dp)),
    ) {
        MenuBar {
            Menu("Program", mnemonic = 'P') {
                Item(
                    text = "Save AIS Vessels",
                    shortcut = KeyShortcut(Key.S, ctrl = true),
                    onClick = { viewModel.saveAisVessels() },
                )
                Item(
                    text = "Clear Saved AIS Vessels",
                    onClick = { viewModel.clearAisVessels() },
                )
                Separator()
                Item(
                    text = "Close Program",
                    shortcut = KeyShortcut(Key.Q, ctrl = true),
                    onClick = saveAndClose,
                )
            }
        }
        SideEffect {
            window.minimumSize = Dimension(760, 700)
        }
        App(viewModel)
    }
}
