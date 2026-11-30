package com.meixu6693.dshdeck.harness

import android.os.Bundle
import android.util.Log
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import com.meixu6693.dshdeck.core.model.Capabilities
import com.meixu6693.dshdeck.core.model.ModelRole
import com.meixu6693.dshdeck.settings.ProviderConfig
import com.meixu6693.dshdeck.settings.ProviderStore
import com.meixu6693.dshdeck.settings.RoleChoice
import com.meixu6693.dshdeck.settings.choose
import com.meixu6693.dshdeck.settings.connect
import com.meixu6693.dshdeck.settings.save
import java.io.File
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Debug-only: seed one OpenCode Go provider from files/provider-key.txt. */
class SeedProviderDebugActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        lifecycleScope.launch {
            val result = runCatching {
                withContext(Dispatchers.IO) {
                    val key = File(filesDir, "provider-key.txt").readText().trim()
                    require(key.isNotEmpty()) { "provider-key.txt missing" }
                    val store = ProviderStore.get(this@SeedProviderDebugActivity)
                    val provider = store.connect(
                        name = "OpenCode Go",
                        kind = ProviderConfig.Kind.OpenAiCompat,
                        baseUrl = "https://opencode.ai/zen/go/v1",
                        apiKey = key,
                        models = emptyList(),
                        untested = true,
                    )
                    val config = ProviderConfig(
                        id = UUID.randomUUID().toString(),
                        kind = provider.kind,
                        baseUrl = provider.baseUrl,
                        model = "deepseek-v4.1-flash",
                        capabilities = Capabilities(toolCalls = true, vision = false, contextTokens = 128000, reasoning = false),
                        name = provider.name,
                        providerId = provider.id,
                    )
                    store.save(config, apiKey = null)
                    store.choose(ModelRole.Main, RoleChoice.Model(config.id))
                    HarnessSettings(this@SeedProviderDebugActivity).provider = HarnessProvider.OpenCodeGo
                }
            }
            if (result.isFailure) Log.e("SeedProvider", "seed failed", result.exceptionOrNull())
            Toast.makeText(
                this@SeedProviderDebugActivity,
                if (result.isSuccess) "provider seeded" else "seed failed: " + result.exceptionOrNull()?.message,
                Toast.LENGTH_LONG,
            ).show()
            finish()
        }
    }
}
