package com.sonytv.captions.ui

import androidx.compose.runtime.Composable
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.sonytv.captions.ui.screens.CaptionsScreen
import com.sonytv.captions.viewmodel.CaptionsViewModel

object Destinations {
    const val CAPTIONS = "captions"
}

@Composable
fun AppNavigation() {
    val navController = rememberNavController()
    val viewModel: CaptionsViewModel = viewModel()

    NavHost(
        navController = navController,
        startDestination = Destinations.CAPTIONS
    ) {
        composable(Destinations.CAPTIONS) {
            CaptionsScreen(viewModel = viewModel)
        }
    }
}
