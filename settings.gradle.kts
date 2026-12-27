pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
        // JitPack só para o Tesseract (nenhum outro artefato pode vir de lá).
        maven("https://jitpack.io") {
            content { includeGroup("cz.adaptech.tesseract4android") }
        }
        // Mozilla só para o GeckoView (segundo motor de navegação).
        maven("https://maven.mozilla.org/maven2") {
            content { includeGroup("org.mozilla.geckoview") }
        }
    }
}
rootProject.name = "QuilProduction"
include(":app")
