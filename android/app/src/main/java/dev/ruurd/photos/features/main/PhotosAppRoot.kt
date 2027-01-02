package dev.ruurd.photos.features.main

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.ruurd.photos.di.AppContainer
import dev.ruurd.photos.domain.model.AuthState
import dev.ruurd.photos.features.auth.AuthScreen
import dev.ruurd.photos.features.auth.AuthViewModel
import dev.ruurd.photos.features.onboarding.OnboardingScreen
import dev.ruurd.photos.features.onboarding.OnboardingViewModel
import kotlinx.coroutines.launch

/**
 * The app's composition root: auth gate that delegates authenticated sessions to
 * [AuthenticatedSession] and keeps per-user ViewModel stores in [SessionViewModelStoreHolder].
 */
@Composable
fun PhotosAppRoot(container: AppContainer) {
    // Read directly from SessionManager so Frame 1 never instantiates Retrofit/OkHttp/NetworkMonitor.
    val authState by container.sessionManager.authState.collectAsState()
    val onboardingCompleted by container.sessionManager.onboardingCompleted.collectAsState()
    val sessionHolder: SessionViewModelStoreHolder = viewModel(
        factory = SessionViewModelStoreHolder.FACTORY,
    )

    when (val state = authState) {
        is AuthState.Loading -> {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(MaterialTheme.colorScheme.background),
                contentAlignment = Alignment.Center,
            ) {
                CircularProgressIndicator()
            }
        }

        is AuthState.Unauthenticated -> {
            LaunchedEffect(Unit) {
                sessionHolder.clearStore()
            }
            val authViewModel: AuthViewModel = viewModel(
                factory = container.authViewModelFactory(),
            )
            AuthScreen(viewModel = authViewModel)
        }

        is AuthState.Authenticated -> if (onboardingCompleted) {
            AuthenticatedSession(
                container = container,
                sessionHolder = sessionHolder,
                user = state.user,
            )
        } else {
            val onboardingViewModel: OnboardingViewModel = viewModel(
                factory = container.onboardingViewModelFactory(),
            )
            val scope = rememberCoroutineScope()
            OnboardingScreen(
                viewModel = onboardingViewModel,
                onComplete = {
                    scope.launch { container.sessionManager.completeOnboarding() }
                },
            )
        }
    }
}
