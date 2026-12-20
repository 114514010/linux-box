pluginManagement {
    repositories {
        // 审计 L-8：官方源在前，第三方镜像仅作兜底。
        // 镜像是"它返回什么就被当成什么"，优先级必须低于官方源。
        google()
        mavenCentral()
        gradlePluginPortal()
        maven { url = uri("https://maven.aliyun.com/repository/gradle-plugin") }
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        // 同上：官方源优先，阿里云仅当官方源不可达时兜底。
        google()
        mavenCentral()
        maven { url = uri("https://maven.aliyun.com/repository/public") }
    }
}
rootProject.name = "LinuxBox"
include(":app")
