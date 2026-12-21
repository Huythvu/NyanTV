package com.nyantv.ui.home

import androidx.compose.runtime.*
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import com.nyantv.ui.utils.NetworkStatusContent
import com.nyantv.ui.widgets.HomeSections
import com.nyantv.viewmodel.AppViewModel

@Composable
fun HomeScreen(vm: AppViewModel, navController: NavController, detailOpen: Boolean, onDetailClick: (String) -> Unit) {
    val networkState by vm.networkState.collectAsStateWithLifecycle()
    val serviceType  by vm.serviceType.collectAsStateWithLifecycle()

    NetworkStatusContent(
        state       = networkState,
        serviceName = serviceType.name.lowercase().replaceFirstChar { it.uppercase() },
        onRetry     = { vm.retryLoad() }
    ) {
        HomeSections(vm, navController, detailOpen, onDetailClick)
    }
}
