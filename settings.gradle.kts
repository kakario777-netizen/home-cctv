pluginManagement {
    repositories { google(); mavenCentral(); gradlePluginPortal() }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
        // 안드로이드 4.4까지 지원하는 WebRTC(org.webrtc:google-webrtc)는 jcenter에만 있다
        @Suppress("DEPRECATION")
        jcenter { content { includeGroup("org.webrtc") } }
        maven("https://maven.aliyun.com/repository/jcenter") { content { includeGroup("org.webrtc") } }
    }
}
rootProject.name = "home-cctv"
include(":app")
