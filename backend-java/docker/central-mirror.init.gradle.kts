// Image builds only (the Dockerfile copies this into ~/.gradle/init.d): Maven Central answers shared CI addresses with
// 429, and a cache-less image build fetches every dependency again. Google's mirror of Central is asked first; Central
// (declared by the build) and the plugin portal stay as fallbacks, so a gap in the mirror still resolves.
val centralMirror = "https://maven-central.storage-download.googleapis.com/maven2/"

beforeSettings {
    pluginManagement.repositories {
        maven { setUrl(centralMirror) }
        gradlePluginPortal()
    }
}

allprojects {
    repositories { maven { setUrl(centralMirror) } }
}
