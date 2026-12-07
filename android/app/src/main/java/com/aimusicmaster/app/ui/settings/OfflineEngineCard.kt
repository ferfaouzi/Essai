package com.aimusicmaster.app.ui.settings

import android.app.ActivityManager
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.aimusicmaster.app.R
import com.aimusicmaster.app.flavor.Flavor
import com.aimusicmaster.app.ui.components.PremiumCard
import com.aimusicmaster.app.ui.components.SectionTitle
import com.aimusicmaster.app.ui.theme.Gold
import com.aimusicmaster.app.ui.theme.TextDim
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Offline edition: what runs on the phone (AI lyrics model, local lyricist, music engine). No keys, no account. */
@Composable
fun OfflineEngineCard() {
    val context = LocalContext.current
    var reason by remember { mutableStateOf<String?>("checking") }
    var ramGb by remember { mutableStateOf(0.0) }
    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) {
            val mi = ActivityManager.MemoryInfo()
            context.getSystemService(ActivityManager::class.java).getMemoryInfo(mi)
            ramGb = mi.totalMem / 1e9
            reason = Flavor.localLlm(context)?.unavailableReason() ?: (if (Flavor.localLlm(context) == null) "model_missing" else null)
        }
    }
    val llm = Flavor.localLlm(context)
    PremiumCard {
        SectionTitle(stringResource(R.string.offline_engine))
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(stringResource(R.string.offline_no_internet), color = Gold, style = MaterialTheme.typography.bodyMedium)
            val status = when (reason) {
                "checking" -> stringResource(R.string.offline_ai_checking)
                null -> stringResource(R.string.offline_ai_ready, llm?.modelName ?: "")
                "not_enough_ram" -> stringResource(R.string.offline_ai_low_ram, "%.1f".format(ramGb))
                else -> stringResource(R.string.offline_ai_unavailable, reason ?: "")
            }
            Text(status, modifier = Modifier.testTag("offline_ai_status"))
            Text(stringResource(R.string.offline_lyricist_fallback), color = TextDim, style = MaterialTheme.typography.bodySmall)
            Text(stringResource(R.string.offline_music_engine), color = TextDim, style = MaterialTheme.typography.bodySmall)
        }
    }
}
