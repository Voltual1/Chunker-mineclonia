import org.jetbrains.kotlin.gradle.dsl.JvmTarget
plugins {
    alias(libs.plugins.android.multiplatform.library)    
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.kotlin.serialization)    
    id("org.jetbrains.kotlinx.binary-compatibility-validator") version "0.14.0"
}

version = "1.0"

kotlin {
    jvm()
    
        android {
        namespace = "me.voltual.chunker.nativeio"
        compileSdk = 37
        minSdk = 24
        
        androidResources {
            enable = true
        }

        compilerOptions {
            jvmTarget.set(JvmTarget.JVM_17)
        }
    }
        
    sourceSets {
        val commonMain by getting {
            dependencies {
                implementation(kotlin("stdlib")) 
            }
        }
        
        androidMain {
            dependencies {
            }
        }
       
        val jvmMain by getting {
            dependencies {
            }
        }
    }
}