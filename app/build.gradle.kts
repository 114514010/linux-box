plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.fzyx.linuxbox"
    compileSdk = 36
    buildToolsVersion = "36.0.0"

    defaultConfig {
        applicationId = "com.fzyx.linuxbox"
        // 审计轮后收窄：代码里用 java.nio.file.Files.* / File#toPath / Process#isAlive，
        // 这些都是 API 26 才进 Android（旧代码留在 24，lint 会报 21 个 NewApi error，
        // 且在 Android 7.x 上直接 NoSuchMethodError）。
        minSdk = 26
        // 审计 L-4 相关：Android 10 起 targetSdk >= 29 会给私有目录挂 noexec，
        // proot 无法 exec rootfs 里的 busybox（退出码 126）。必须钉在 28。
        targetSdk = 28
        versionCode = 40
        versionName = "0.34-logprivacy"
        ndk {
            // 仅面向 arm64 手机/平板
            abiFilters += "arm64-v8a"
        }
    }

    lint {
        // targetSdk 28 是刻意的（见上方 noexec 说明），本应用侧载分发、不上架商店。
        disable += "ExpiredTargetSdkVersion"
        // 容器 rootfs 内的文件需要 644 语义，这是容器行为，不是宿主组件暴露。
        disable += "SetWorldReadable"
        abortOnError = true
    }

    buildTypes {
        debug {
            isMinifyEnabled = false
        }
        release {
            isMinifyEnabled = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    androidResources {
        // rootfs 已是 gzip 包，直接存储，避免再压一遍（也更省安装时的解压开销）
        noCompress += listOf("gz", "pkg")
    }
    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
        jniLibs {
            // 审计 L-4：proot 是从 nativeLibraryDir 以普通文件路径被 exec 的。
            // AGP 8 默认 extractNativeLibs=false，库不落地到文件系统，
            // 部分 ROM 能兼容、部分直接出 ENOENT/EACCES。显式改成落地部署。
            useLegacyPackaging = true
            // proot 是可执行文件，禁用 strip 以免破坏
            keepDebugSymbols += "**/libproot.so"
        }
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
}
