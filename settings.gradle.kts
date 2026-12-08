rootProject.name = "Nuvio"
enableFeaturePreview("TYPESAFE_PROJECT_ACCESSORS")

pluginManagement {
    repositories {
        google {
            mavenContent {
                includeGroupAndSubgroups("androidx")
                includeGroupAndSubgroups("com.android")
                includeGroupAndSubgroups("com.google")
            }
        }
        mavenCentral()
        gradlePluginPortal()
        // Maven Central sometimes refuses whole networks (HTTP 404 with a ~24h Retry-After, e.g. busy office IPs).
        // Gradle then tries the next repository: Google's official Maven Central mirror. Other networks never get here.
        maven("https://maven-central.storage-download.googleapis.com/maven2/") { name = "MavenCentralGoogleMirror" }
    }
}

dependencyResolutionManagement {
    repositories {
        google {
            mavenContent {
                includeGroupAndSubgroups("androidx")
                includeGroupAndSubgroups("com.android")
                includeGroupAndSubgroups("com.google")
            }
        }
        mavenCentral()
        // Fallback for networks Maven Central refuses (see pluginManagement above).
        maven("https://maven-central.storage-download.googleapis.com/maven2/") { name = "MavenCentralGoogleMirror" }
    }
}

include(":composeApp")

// :androidApp builds native code, so the Android Gradle plugin needs the Android SDK *and* NDK just to configure it.
// iOS builds (Xcode's embedAndSignAppleFrameworkForXcode, scripts/nuviolf-build-ipa-mac.sh) only need :composeApp,
// so on a Mac with Xcode but no Android SDK, leave the Android-only modules out instead of failing.
val androidSdkAvailable = run {
    val localProperties = java.util.Properties()
    val localPropertiesFile = settingsDir.resolve("local.properties")
    if (localPropertiesFile.isFile) localPropertiesFile.inputStream().use(localProperties::load)
    listOfNotNull(
        localProperties.getProperty("sdk.dir"),
        providers.environmentVariable("ANDROID_HOME").orNull,
        providers.environmentVariable("ANDROID_SDK_ROOT").orNull,
    ).any { it.isNotBlank() && java.io.File(it).isDirectory }
}
if (androidSdkAvailable) {
    include(":androidApp")
    include(":baselineprofile")
} else {
    logger.warn("No Android SDK found (sdk.dir / ANDROID_HOME / ANDROID_SDK_ROOT): skipping :androidApp and :baselineprofile.")
}
