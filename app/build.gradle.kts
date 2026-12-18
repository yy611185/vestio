import java.net.URI
import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "com.example.myapplication"
    compileSdk {
        version = release(37)
    }

    val localPropsText = providers.fileContents(rootProject.layout.projectDirectory.file("local.properties")).asText.orNull
    val localProps = Properties().apply {
        if (!localPropsText.isNullOrEmpty()) load(localPropsText.reader())
    }
    val rawServerUrl = (providers.environmentVariable("LEDGER_SERVER_URL").orNull
        ?: providers.gradleProperty("ledger.serverUrl").orNull
        ?: localProps.getProperty("ledger.serverUrl")
        ?: "").trim().trimEnd('/')
    if (rawServerUrl.isNotEmpty()) {
        val uri = URI(rawServerUrl)
        require(uri.scheme in setOf("https", "http") && !uri.host.isNullOrBlank() && uri.rawPath.isNullOrEmpty() &&
            uri.rawUserInfo == null && uri.rawQuery == null && uri.rawFragment == null) {
            "LEDGER_SERVER_URL / ledger.serverUrl 须为不含路径的有效地址，例如 https://ledger.example.com"
        }
        require(uri.scheme == "https" || uri.host in setOf("10.0.2.2", "127.0.0.1", "localhost")) {
            "远程 LEDGER_SERVER_URL / ledger.serverUrl 须使用 HTTPS"
        }
    }
    val escapedServerUrl = rawServerUrl.replace("\\", "\\\\").replace("\"", "\\\"")

    defaultConfig {
        applicationId = "com.example.myapplication"
        minSdk = 24
        targetSdk = 37
        val name = providers.gradleProperty("vestio.versionName")
            .orElse(providers.environmentVariable("VESTIO_VERSION_NAME")).getOrElse("1.0.0")
        require(name.matches(Regex("[0-9]+[.][0-9]{1,2}[.][0-9]{1,2}")))
        val (major, minor, patch) = name.split(".").map { it.toInt() }
        val mapped = major * 10000L + minor * 100 + patch
        val code = providers.gradleProperty("vestio.versionCode")
            .orElse(providers.environmentVariable("VESTIO_VERSION_CODE")).getOrElse(mapped.toString()).toInt()
        require(mapped in 1L..2100000000L && code.toLong() == mapped)
        versionCode = code
        versionName = name
        buildConfigField("String", "DEFAULT_SERVER_URL", "\"$escapedServerUrl\"")

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    val releaseStorePath = providers.environmentVariable("LEDGER_KEYSTORE_FILE").orNull
    val releaseStorePassword = providers.environmentVariable("LEDGER_KEYSTORE_PASSWORD").orNull
    val releaseKeyAlias = providers.environmentVariable("LEDGER_KEY_ALIAS").orNull
    val releaseKeyPassword = providers.environmentVariable("LEDGER_KEY_PASSWORD").orNull

    val signingValues = listOf(releaseStorePath, releaseStorePassword, releaseKeyAlias, releaseKeyPassword)
    require(signingValues.all { it.isNullOrBlank() } || signingValues.none { it.isNullOrBlank() }) {
        "Release 签名参数不完整，请同时设置密钥库路径、密码、别名和密钥密码"
    }
    signingConfigs {
        if (!releaseStorePath.isNullOrBlank() &&
            !releaseStorePassword.isNullOrBlank() &&
            !releaseKeyAlias.isNullOrBlank() &&
            !releaseKeyPassword.isNullOrBlank()
        ) {
            create("release") {
                storeFile = file(releaseStorePath)
                storePassword = releaseStorePassword
                keyAlias = releaseKeyAlias
                keyPassword = releaseKeyPassword
            }
        }
    }

    buildTypes {
        release {
            signingConfigs.findByName("release")?.let { signingConfig = it }
            optimization {
                enable = true
            }
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
}

dependencies {
    implementation(libs.haze)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    testImplementation(libs.junit)
    testImplementation("org.json:json:20240303")
    tasks.withType<Test>().configureEach {
        providers.environmentVariable("LEDGER_ANDROID_TEST_ADDRESS").orNull?.let {
            systemProperty("ledger.integration.address", it)
        }
        providers.environmentVariable("LEDGER_ANDROID_TEST_INVITE").orNull?.let {
            systemProperty("ledger.integration.invite", it)
        }
    }
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(libs.androidx.junit)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
    debugImplementation(libs.androidx.compose.ui.tooling)
}