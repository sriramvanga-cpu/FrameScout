buildscript {
    // LiteRT is built with a newer Kotlin than the Android plugin brings along.
    dependencies { classpath("org.jetbrains.kotlin:kotlin-gradle-plugin:2.4.21") }
}
plugins { id("com.android.application") version "9.5.3" apply false }
