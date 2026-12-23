plugins {
    `java-library`
    alias(libs.plugins.kotlin.jvm)
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

dependencies {
    implementation(kotlin("stdlib"))
//    api(project(":cli"))
//rust-wrapper-jvm模块应该是被cli引用而不是主动引用cli，不然会循环依赖	
}