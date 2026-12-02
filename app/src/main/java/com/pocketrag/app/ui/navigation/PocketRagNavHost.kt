package com.pocketrag.app.ui.navigation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.pocketrag.app.data.local.entity.IndexedItemEntity
import com.pocketrag.app.data.local.entity.MediaType
import com.pocketrag.app.ui.rag.RagAssistantBottomSheet
import com.pocketrag.app.ui.rag.RagViewModel
import com.pocketrag.app.ui.search.DocumentPreviewDialog
import com.pocketrag.app.ui.search.PhotoPreviewDialog
import com.pocketrag.app.ui.search.SearchScreen
import com.pocketrag.app.ui.search.SearchViewModel
import com.pocketrag.app.ui.settings.SettingsScreen
import com.pocketrag.app.ui.settings.SettingsViewModel

private object Routes {
    const val SEARCH = "search"
    const val SETTINGS = "settings"
}

@Composable
fun PocketRagNavHost() {
    val navController = rememberNavController()
    val searchViewModel: SearchViewModel = hiltViewModel()
    val ragViewModel: RagViewModel = hiltViewModel()

    var showRagSheet by remember { mutableStateOf(false) }
    var citedPhoto by remember { mutableStateOf<IndexedItemEntity?>(null) }
    var citedDocument by remember { mutableStateOf<IndexedItemEntity?>(null) }

    NavHost(
        navController = navController,
        startDestination = Routes.SEARCH,
    ) {
        composable(Routes.SEARCH) {
            SearchScreen(
                viewModel = searchViewModel,
                onOpenSettings = { navController.navigate(Routes.SETTINGS) },
                onAskAi = { items ->
                    ragViewModel.attachContextItems(items)
                    showRagSheet = true
                },
            )
        }

        composable(Routes.SETTINGS) {
            val settingsViewModel: SettingsViewModel = hiltViewModel()
            SettingsScreen(
                viewModel = settingsViewModel,
                onNavigateBack = { navController.popBackStack() },
            )
        }
    }

    if (showRagSheet) {
        RagAssistantBottomSheet(
            viewModel = ragViewModel,
            onDismiss = { showRagSheet = false },
            onOpenSettings = {
                ragViewModel.stopGeneration()
                showRagSheet = false
                navController.navigate(Routes.SETTINGS)
            },
            onOpenCitationItem = { item ->
                if (item.mediaType == MediaType.DOCUMENT_CHUNK) {
                    citedDocument = item
                } else {
                    citedPhoto = item
                }
            },
        )
    }

    citedPhoto?.let { photo ->
        PhotoPreviewDialog(
            item = photo,
            onDismiss = { citedPhoto = null },
            onFindSimilar = { selected ->
                citedPhoto = null
                ragViewModel.stopGeneration()
                showRagSheet = false
                navController.popBackStack(Routes.SEARCH, inclusive = false)
                searchViewModel.findSimilarTo(selected)
            },
            onAnalyzeWithAi = { selected ->
                ragViewModel.attachContextItems(listOf(selected))
                showRagSheet = true
            },
        )
    }

    citedDocument?.let { doc ->
        DocumentPreviewDialog(
            item = doc,
            query = "",
            onDismiss = { citedDocument = null },
            onAnalyzeWithAi = { selected ->
                ragViewModel.attachContextItems(listOf(selected))
                showRagSheet = true
            },
        )
    }
}
