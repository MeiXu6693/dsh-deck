package com.meixu6693.dshdeck.harness

import android.net.Uri
import android.os.Bundle
import android.util.Log
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Debug-only: import the signed runtime zip already copied to files/runtime-import.zip. */
class InstallRuntimeDebugActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val file = File(filesDir, "runtime-import.zip")
        lifecycleScope.launch {
            val result = runCatching {
                withContext(Dispatchers.IO) {
                    require(file.isFile) { "runtime-import.zip missing in filesDir" }
                    HarnessRuntime(this@InstallRuntimeDebugActivity).install(Uri.fromFile(file))
                }
            }
            if (result.isFailure) Log.e("InstallRuntime", "runtime import failed", result.exceptionOrNull())
            Toast.makeText(
                this@InstallRuntimeDebugActivity,
                if (result.isSuccess) "runtime installed" else "runtime failed: " + result.exceptionOrNull()?.message,
                Toast.LENGTH_LONG,
            ).show()
            finish()
        }
    }
}
