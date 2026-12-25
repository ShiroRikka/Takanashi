// SPDX-License-Identifier: GPL-3.0-only
plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "com.github.shirorikka.takanashi"
    compileSdk {
        version = release(37)
    }

    defaultConfig {
        applicationId = "com.github.shirorikka.takanashi"
        minSdk = 31
        targetSdk = 37
        versionCode = 11
        versionName = "1.1.4"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    signingConfigs {
        // 发布工作流把 Secrets 中的 release keystore 解码到临时文件并通过环境变量传入；
        // 本地开发 / 单测没有这些变量时不创建 release 签名配置，debug 构建照常工作。
        val releaseKeystorePath = System.getenv("RELEASE_KEYSTORE_FILE")?.takeIf { it.isNotBlank() }
        val releaseStorePassword = System.getenv("RELEASE_STORE_PASSWORD")?.takeIf { it.isNotBlank() }
        val releaseKeyAlias = System.getenv("RELEASE_KEY_ALIAS")?.takeIf { it.isNotBlank() }
        val releaseKeyPassword = System.getenv("RELEASE_KEY_PASSWORD")?.takeIf { it.isNotBlank() }
        if (releaseKeystorePath != null && releaseStorePassword != null &&
            releaseKeyAlias != null && releaseKeyPassword != null
        ) {
            create("release") {
                storeFile = file(releaseKeystorePath)
                storePassword = releaseStorePassword
                keyAlias = releaseKeyAlias
                keyPassword = releaseKeyPassword
            }
        }
    }

    buildTypes {
        release {
            signingConfig = signingConfigs.findByName("release")
            // AGP 9 用 optimization.enable 取代旧的 minifyEnabled：开启 R8 缩减 + 混淆。
            //
            // 不要在这里设置 packageScope：一旦设置，AGP 就走 gradual shrinking
            // （PartialShrinkingConfig），只缩减列出的包，并把其余类钉在原包里保持包名。
            // 这种混合模式下 Kotlin 多文件 facade 类的继承链会被拆到两个包
            // （子类 SequencesKt___SequencesJvmKt 重打包到默认包、父类
            // SequencesKt__SequenceBuilderKt 留在 kotlin.sequences），而
            // proguard-android-optimize 的 -allowaccessmodification 又把父类削弱成包私有，
            // 于是冷启动初始化 Dispatchers.Main 时抛
            // IllegalAccessError: Class kotlin.sequences.X extended by class Y is inaccessible，
            // release 包一启动就闪退（debug 不走 R8 所以正常）。
            // 默认的 packageScope = ["**"]（整体缩减）会一致地重打包整条继承链，是安全的。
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
    }
    testOptions {
        // JVM 单测里 media3 的 MediaItem.fromUri 会调 android.net.Uri.parse；
        // 返回默认值使其可在纯 JVM 上构造媒体项，便于验证下发给播放器的地址。
        unitTests.isReturnDefaultValues = true
    }
}

dependencies {
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.core)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.work.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    implementation(libs.squareup.okhttp)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.androidx.media3.exoplayer)
    implementation(libs.androidx.media3.exoplayer.hls)
    implementation(libs.androidx.media3.ui)
    implementation(libs.coil.compose)
    implementation(libs.jupnp.android)
    implementation(libs.jupnp.support)
    implementation(libs.slf4j.android)
    implementation(libs.icons.material.symbols.rounded.filled.cmp)
    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(libs.androidx.junit)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
    debugImplementation(libs.androidx.compose.ui.tooling)
}