plugins {
    id("com.android.library") version "9.5.3"
}

group = "dev.dottape"
version = "0.1.0"

android {
    namespace = "dev.dottape.tapekit"
    compileSdk { version = release(37) { minorApiLevel = 2 } }
    buildToolsVersion = "37.0.0"
    defaultConfig {
        minSdk = 30
        testInstrumentationRunner = "dev.dottape.tapekit.ReaderCheck"
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}
