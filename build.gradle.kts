plugins {
    id("com.android.library") version "9.0.1"
}

group = "dev.dottape"
version = "0.1.0"

android {
    namespace = "dev.dottape.tapekit"
    compileSdk = 36
    defaultConfig {
        minSdk = 30
        testInstrumentationRunner = "dev.dottape.tapekit.ReaderCheck"
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}
