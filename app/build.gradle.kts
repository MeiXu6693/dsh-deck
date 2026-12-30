import groovy.json.JsonOutput
import groovy.json.JsonSlurper
import java.security.KeyStore
import java.security.MessageDigest
import javax.inject.Inject

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    // 插件 manifest/注册表用 kotlinx.serialization(依赖已经在 libs 里,core 也在用)
    alias(libs.plugins.kotlin.serialization)
}

// 关于页上的构建编号:当前提交的短哈希;没有 git(如从源码包编译)时写 dev
val gitHash: String = runCatching {
    providers.exec { commandLine("git", "rev-parse", "--short=7", "HEAD") }.standardOutput.asText.get().trim()
}.getOrNull()?.takeIf { it.isNotEmpty() } ?: "dev"

// Export one data-only recipe. Never register the npm tools directory as an asset root.
abstract class StageInstallLock : DefaultTask() {
    @get:InputFile
    @get:PathSensitive(PathSensitivity.NAME_ONLY)
    abstract val lockFile: RegularFileProperty

    @get:OutputDirectory
    abstract val outputDirectory: DirectoryProperty

    @get:Inject
    abstract val files: FileSystemOperations

    @TaskAction
    fun stage() {
        files.sync {
            from(lockFile) { into("harness") }
            into(outputDirectory)
        }
    }
}

// Package only the default engine. The optional lab ID never changes the normal dev or release package.
val januxLab = providers.gradleProperty("januxLab").orNull
val runtime = providers.gradleProperty("deckRuntime").getOrElse("janux")
require(runtime in setOf("janux", "appine")) { "Unknown deckRuntime: $runtime" }
val useJanux = runtime == "janux"
val januxInput = rootProject.file(januxLab ?: "artifacts/janux/libjanux.so")
val januxRecipe = JsonSlurper().parse(rootProject.file("tools/janux/runtime.json")) as Map<*, *>
fun januxPin(item: String) = januxRecipe[item] as Map<*, *>
val januxSha = januxPin("libjanux")["sha256"] as String
val januxBytes = januxPin("libjanux")["bytes"].toString().toLong()
val januxBwrapSha = januxPin("bwrap")["sha256"] as String
val januxBwrapBytes = januxPin("bwrap")["bytes"].toString().toLong()

abstract class StageJanux : DefaultTask() {
    @get:InputFile @get:PathSensitive(PathSensitivity.NONE)
    abstract val executable: RegularFileProperty
    @get:Input abstract val relativePath: Property<String>
    @get:Input abstract val digest: Property<String>
    @get:Input abstract val byteCount: Property<Long>
    @get:OutputDirectory abstract val destination: DirectoryProperty

    @TaskAction
    fun stage() {
        val input = executable.get().asFile
        require(input.length() == byteCount.get()) { "Unexpected Janux size" }
        val bytes = input.readBytes()
        val actual = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        require(actual == digest.get()) { "Unexpected Janux digest" }
        val output = destination.file(relativePath.get()).get().asFile
        output.parentFile.mkdirs()
        output.writeBytes(bytes)
    }
}

androidComponents.onVariants { variant ->
    if (useJanux) {
        val suffix = variant.name.replaceFirstChar { it.uppercaseChar() }
        val library = tasks.register<StageJanux>("stage${suffix}Janux") {
            executable.set(januxInput)
            relativePath.set("arm64-v8a/libjanux.so")
            digest.set(januxSha)
            byteCount.set(januxBytes)
        }
        checkNotNull(variant.sources.jniLibs).addGeneratedSourceDirectory(library, StageJanux::destination)
        val bwrap = tasks.register<StageJanux>("stage${suffix}JanuxBwrap") {
            executable.set(rootProject.file("tools/janux/bwrap"))
            relativePath.set("janux/bwrap")
            digest.set(januxBwrapSha)
            byteCount.set(januxBwrapBytes)
        }
        checkNotNull(variant.sources.assets).addGeneratedSourceDirectory(bwrap, StageJanux::destination)
        val closure = tasks.register<StageJanux>("stage${suffix}JanuxClosure") {
            executable.set(file("src/janux/assets/janux/closure.json"))
            relativePath.set("janux/closure.json")
            digest.set(januxPin("closure")["sha256"] as String)
            byteCount.set(januxPin("closure")["bytes"].toString().toLong())
        }
        checkNotNull(variant.sources.assets).addGeneratedSourceDirectory(closure, StageJanux::destination)
        variant.packaging.jniLibs.excludes.add("**/libappine.so")
        variant.packaging.jniLibs.keepDebugSymbols.add("**/libjanux.so")
    }
    val stage = tasks.register<StageInstallLock>("stage${variant.name.replaceFirstChar { it.uppercaseChar() }}InstallLock") {
        lockFile.set(rootProject.layout.projectDirectory.file("tools/harness/package-lock.json"))
    }
    checkNotNull(variant.sources.assets).addGeneratedSourceDirectory(stage, StageInstallLock::outputDirectory)
}

android {
    namespace = "com.meixu6693.dshdeck"
    compileSdk = 36
    buildToolsVersion = "36.0.0"

    defaultConfig {
        applicationId = "com.meixu6693.dshdeck"
        // One signed recipe supplies both installer metadata and the APK audit.
        val recipe = JsonSlurper().parse(file("src/main/assets/appine/MANIFEST.json")) as Map<*, *>
        val image = recipe["rootfs"] as Map<*, *>
        val nodeDist = recipe["nodeDist"] as Map<*, *>
        val nativeLib = recipe["libappine"] as Map<*, *>
        fun recipeString(key: String, value: Any?) {
            require(value is String && value.matches(Regex("[a-zA-Z0-9.-]+")))
            buildConfigField("String", key, "\"$value\"")
        }
        recipeString("RUNTIME_VERSION", recipe["activity"])
        recipeString("NODE_DIST_VERSION", nodeDist["version"])
        recipeString("NODE_MAJOR", recipe["node"])
        recipeString("ROOTFS_SHA", image["sha256"])
        recipeString("ROOTFS_SWR_SHA", (image["swr"] as Map<*, *>)["sha256"])
        val installManifest = JsonSlurper().parse(rootProject.file("tools/harness/package.json")) as Map<*, *>
        recipeString("INSTALL_DSH_VERSION", (installManifest["dependencies"] as Map<*, *>)["@deepseek-ai/dsh"])
        recipeString("INSTALL_LOCK_SHA", (recipe["installLock"] as Map<*, *>)["sha256"])
        recipeString("APPINE_SHA", nativeLib["sha256"])
        val legacyUrl = nativeLib["url"] as String
        require(Regex("https://github[.]com/MeiXu6693/dsh-deck/releases/download/[a-zA-Z0-9.-]+/libappine[.]so").matches(legacyUrl))
        buildConfigField("String", "APPINE_URL", "\"$legacyUrl\"")
        recipeString("GUEST_BACKEND", runtime)
        recipeString("GUEST_SHA", if (useJanux) januxSha else nativeLib["sha256"])
        val oronix = januxPin("oronix")
        val tag = "v${oronix["version"]}"
        require(oronix["url"] == "https://github.com/Era-Nova/oronix/releases/download/$tag/oronix-$tag.apk")
        recipeString("ORONIX_VERSION", oronix["version"])
        val sourceCommit = oronix["commit"] as String
        require(sourceCommit.matches(Regex("[0-9a-f]{40}")))
        recipeString("ORONIX_COMMIT", sourceCommit.take(12))
        // Receipt compatibility only. StageJanux still requires the exact current binary.
        val writers = listOf(januxSha) + (januxRecipe["previousStoreWriters"] as List<*>)
        require(writers.all { it is String && it.matches(Regex("[0-9a-f]{64}")) })
        buildConfigField("String", "JANUX_STORE_WRITERS", JsonOutput.toJson(writers.joinToString(",")))
        recipeString("JANUX_BWRAP_SHA", januxBwrapSha)
        buildConfigField("long", "JANUX_BWRAP_BYTES", "${januxBwrapBytes}L")
        buildConfigField("long", "GUEST_BYTES", if (useJanux) "${januxBytes}L" else "${nativeLib["bytes"]}L")
        buildConfigField("int", "NODE_ABI", recipe["nodeAbi"].toString())
        buildConfigField("long", "ROOTFS_BYTES", "${image["bytes"]}L")
        buildConfigField("long", "APPINE_BYTES", "${nativeLib["bytes"]}L")
        manifestPlaceholders["guestBackendEnabled"] = false
        minSdk = 29
        targetSdk = 35
        ndk { abiFilters += recipe["abi"] as String }
        versionCode = 126
        versionName = "0.1.126"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        buildConfigField("String", "GIT_HASH", "\"$gitHash\"")
        val changes = providers.fileContents(rootProject.layout.projectDirectory.file("CHANGELOG.md"))
            .asText.get().replace("\r\n", "\n").substringAfter("## v$versionName\n", "").substringBefore("\n## ").trim()
        buildConfigField("String", "DECK_CHANGES", JsonOutput.toJson(changes))
        // 关于页版本号后的 Beta 标记;出正式版时改成 false
        buildConfigField("boolean", "BETA", "false")
        buildConfigField("boolean", "ADB_LOGS", "false")
    }

    // All variants use the ABI declared by the Appine runtime.
    // 沙箱程序要从 nativeLibraryDir 直接执行,安装时必须解到磁盘
    packaging {
        jniLibs {
            useLegacyPackaging = true
            keepDebugSymbols += "**/libappine.so"
            excludes += setOf("**/arm64-v8a/libproot.so", "**/arm64-v8a/libproot_loader.so")
        }
    }

    // Appine 镜像已经压缩，保留资产字节和扩展名。
    // The Android asset merger removes .gz suffixes and decompresses their bytes.
    androidResources { noCompress += setOf("xz", "tgz") }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    // 评测任务集(仓库根目录 eval/tasks)打进测试包的 assets,真机评测跑器从那里读题
    sourceSets.getByName("androidTest").assets.srcDir(rootProject.file("eval/tasks"))

    // 发布签名：CI 用仓库里的密钥（base64 解码到 $RUNNER_TEMP），本地可以指到自己的 keystore。
    // 口令/别名默认沿用 debug 的（android / androiddebugkey），换专用发布密钥时用环境变量覆盖。
    // 证书指纹默认锁死已发布版本；要换签名身份必须显式给 DECK_ANDROID_CERT_SHA256，
    // 否则会签出覆盖不上的包。
    // 空的 secret 在 workflow 里会变成「存在但为空」的环境变量，不能当成已设置。
    fun envOrNull(name: String): String? =
        providers.environmentVariable(name).orNull?.takeIf { it.isNotBlank() }

    val deckCertSha256 = envOrNull("DECK_ANDROID_CERT_SHA256")
        ?: "d4cfd1eda7a057e5d269d399d481d3284efe2c9f98bf37c1e77db594359ca3ec"
    val deckSigning = providers.environmentVariable("DECK_ANDROID_KEYSTORE").orNull?.let { path ->
        val keystore = file(path)
        signingConfigs.getByName("debug").apply {
            val store = envOrNull("DECK_ANDROID_STORE_PASSWORD") ?: storePassword ?: "android"
            val alias = envOrNull("DECK_ANDROID_KEY_ALIAS") ?: keyAlias ?: "androiddebugkey"
            val certificate = KeyStore.getInstance(keystore, store.toCharArray()).getCertificate(alias)
            checkNotNull(certificate) { "The Deck signing key alias is missing" }
            val fingerprint = MessageDigest.getInstance("SHA-256").digest(certificate.encoded)
                .joinToString("") { "%02x".format(it) }
            check(fingerprint == deckCertSha256) {
                "DECK_ANDROID_KEYSTORE does not match the installed DSH Deck releases (SHA-256: $fingerprint)"
            }
            storeFile = keystore
            storePassword = store
            keyAlias = alias
            keyPassword = envOrNull("DECK_ANDROID_KEY_PASSWORD") ?: store
        }
    }

    val devVersionSuffix = providers.gradleProperty("devVersionSuffix").orNull

    buildTypes {
        if (deckSigning != null) getByName("release").signingConfig = deckSigning
        // Opt-in until the shrunk variant passes the same JNI and WebView device suite.
        if (providers.gradleProperty("deckShrink").orNull == "true") {
            getByName("release") {
                isMinifyEnabled = true
                isShrinkResources = true
                proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            }
        }
        getByName("debug") {
            val sideBySide = providers.gradleProperty("devInstall").isPresent
            if (sideBySide) applicationIdSuffix = ".dev"
            if (devVersionSuffix != null) versionNameSuffix = devVersionSuffix
            if (providers.gradleProperty("unsignedDevBuild").isPresent) signingConfig = null
            resValue("string", "app_name", if (sideBySide) "DSH Deck Dev" else "DSH Deck")
        }
        // 看流畅度用的包:和发布版一样不可调试(调试包不做预先编译,界面慢好几倍,手感不作数),
        // 用本机调试签名,能直接覆盖调试包、保留数据;可被性能工具采样。./gradlew :app:assemblePerf
        create("perf") {
            val releaseType = getByName("release")
            initWith(releaseType)
            // AGP's initWith copies minification but can drop the resource shrinker flag.
            isShrinkResources = releaseType.isShrinkResources
            signingConfig = signingConfigs.getByName("debug")
            isProfileable = true
            matchingFallbacks += "release"
            // 真机比较滑动手感也用优化包,仍覆盖 .dev 测试版并保留它的数据。
            if (providers.gradleProperty("devInstall").isPresent) {
                applicationIdSuffix = ".dev"
                if (providers.gradleProperty("unsignedDevBuild").isPresent) signingConfig = null
                resValue("string", "app_name", "DSH Deck Dev")
            }
            if (devVersionSuffix != null) versionNameSuffix = devVersionSuffix
        }
        // 本地日志检查包：并排安装，允许 adb run-as，首次启动即记录详细 Trace。
        create("logs") {
            initWith(getByName("perf"))
            applicationIdSuffix = ".logs"
            versionNameSuffix = "-logs"
            isDebuggable = true
            isProfileable = false
            resValue("string", "app_name", "DSH Deck Logs")
            buildConfigField("boolean", "ADB_LOGS", "true")
            matchingFallbacks += "release"
        }
        if (januxLab != null) {
            require(useJanux && januxLab.isNotBlank() && providers.gradleProperty("unsignedDevBuild").isPresent &&
                providers.gradleProperty("devInstall").isPresent && devVersionSuffix?.matches(Regex("-dev[.][0-9]+")) == true
            ) { "Janux requires a versioned unsigned development build" }
            getByName("perf") {
                applicationIdSuffix = ".jx"
                resValue("string", "app_name", "Deck Janux")
            }
        }
    }

    if (useJanux) {
        buildTypes.configureEach {
            sourceSets.getByName(name).manifest.srcFile("src/janux/AndroidManifest.xml")
        }
    }
    testOptions.unitTests.all {
        if (useJanux) it.systemProperty("deck.januxInput", januxInput.absolutePath)
    }

    buildFeatures {
        compose = true
        aidl = true
        buildConfig = true
    }
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    implementation(project(":core"))
    implementation(project(":appine"))
    implementation(project(":install"))
    implementation(project(":web-contract"))
    implementation(libs.snakeyaml)
    implementation(libs.protobuf.lite)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.material3)
    implementation(libs.androidx.activity.compose)
    // androidx.test (Espresso/Compose tests) needs androidx.tracing.Trace.forceEnableAppTracing().
    implementation("androidx.tracing:tracing:1.2.0")
    implementation(libs.androidx.window)
    implementation(libs.androidx.webkit)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.okhttp)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.xz)
    implementation(libs.commonmark)
    implementation(libs.commonmark.ext.gfm.tables)
    implementation(libs.commonmark.ext.gfm.strikethrough)
    // 两种识别模型都随 APK 安装；首次使用不依赖 Play 服务下载。
    implementation(libs.mlkit.text.recognition)
    implementation(libs.mlkit.text.recognition.chinese)
    // 微信绑定二维码只在本机编码，不调用在线图片服务。
    implementation(libs.zxing.core)
    implementation(libs.shizuku.api)
    implementation(libs.shizuku.provider)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.okhttp.mockwebserver)
    // 沙箱路径契约(core 的 testFixtures):AndroidSandbox 在 JVM 与真机上都跑同一套
    testImplementation(testFixtures(project(":core")))
    androidTestImplementation(testFixtures(project(":core")))

    androidTestImplementation(platform(libs.compose.bom))
    androidTestImplementation(libs.compose.ui.test.junit4)
    // Older transitive Espresso reflects on InputManager.getInstance(), removed on newer devices.
    androidTestImplementation(libs.androidx.test.espresso)
    debugImplementation(libs.compose.ui.test.manifest)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.ext.junit)
    // Compose BOM 的旧传递版本在 Android 17 上调用已移除的 InputManager.getInstance。
    androidTestImplementation(libs.androidx.test.espresso)
    androidTestImplementation(libs.okhttp.mockwebserver)
    testImplementation(libs.commons.compress)
    androidTestImplementation(libs.commons.compress)
    androidTestImplementation(libs.junit)
}

// LicensesTest 读仓库的 licenses/THIRD_PARTY_NOTICES.md:让它参与测试的增量判断
tasks.withType<Test>().configureEach {
    inputs.file(rootProject.file("licenses/THIRD_PARTY_NOTICES.md")).withPropertyName("thirdPartyNotices")
}
